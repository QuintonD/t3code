package io.github.quintond.wristline

import io.github.quintond.wristline.RefusedException.Reason
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Names the wire format of the requests below; a server that speaks another one answers 426. */
private const val PROTOCOL = 2
private const val REPLY_SECONDS = 30L
private const val NO_ANSWER = "The environment failed to answer."
private const val UNREADABLE = "The environment sent an unreadable answer."
private const val TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
private const val PAIRING_CODE_TYPE = "urn:t3:params:oauth:token-type:environment-bootstrap"
private val SCOPES = listOf("orchestration:read", "orchestration:operate")

/** What this watch keeps to reach an environment it is paired with. */
internal data class Pairing(val address: HttpUrl, val environmentId: String, val token: String) {
  /** Without the token, so that it cannot end up in a log. */
  override fun toString() = "Pairing($environmentId)"
}

/**
 * The environment turned a request away before doing any of it, except that a pairing code which
 * cannot start work is used up and leaves a sign-in behind. After an [IOException] it may have
 * done part or all of it, even when the message is its own.
 */
internal class RefusedException(val reason: Reason, message: String) : Exception(message) {
  /** [CLOCK]: the watch is over five minutes off, which pairing again does not solve. */
  enum class Reason { SIGN_IN, CLOCK, VERSION, REQUEST }
}

/**
 * Talks to one environment. Every call blocks its thread. [onRenewed] gets the pairing to keep
 * from then on, because an access token lasts an hour.
 */
internal class EnvironmentClient(
  private var pairing: Pairing,
  private val key: ProofKey,
  private val onRenewed: (Pairing) -> Unit
) {
  val environmentId get() = pairing.environmentId

  /** Sends one request over a socket of its own and returns the value of its answer. */
  @Synchronized
  fun request(method: String, payload: JSONObject): Any? {
    // Another machine can have taken over the address, and the payload is what the user said.
    if (describe(pairing.address).getString("environmentId") != pairing.environmentId) {
      throw IOException("Another environment answers at ${pairing.address.host}.")
    }
    return try {
      send(method, payload)
    } catch (_: SignInExpiredException) {
      val renewed = exchange(pairing.address, key, pairing.token, TOKEN_TYPE)
      pairing = pairing.copy(token = renewed.getString("access_token"))
      onRenewed(pairing)
      send(method, payload)
    }
  }

  private fun send(method: String, payload: JSONObject): Any? {
    val route = pairing.address.at("ws")
    val request = Request.Builder()
      .url(route.newBuilder().addQueryParameter("orchestrationProtocol", "$PROTOCOL").build())
      .header("Authorization", "DPoP ${pairing.token}")
      .header("DPoP", key.proof("GET", "$route", pairing.token))
      .build()
    val message = JSONObject()
      .put("_tag", "Request")
      .put("id", "1")
      .put("tag", method)
      .put("payload", payload)
      .put("headers", JSONArray())
    val reply = Reply("$message")
    val socket = http.newWebSocket(request, reply)
    try {
      return reply.exit.get(REPLY_SECONDS, TimeUnit.SECONDS).valueOrThrow()
    } catch (error: ExecutionException) {
      throw error.cause ?: error
    } catch (error: TimeoutException) {
      throw IOException("The environment did not answer in time.", error)
    } finally {
      socket.cancel()
    }
  }

  private class Reply(private val message: String) : WebSocketListener() {
    val exit = CompletableFuture<JSONObject>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
      webSocket.send(message)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      try {
        val frames = JSONArray(if (text.startsWith("[")) text else "[$text]")
        for (index in 0 until frames.length()) {
          val frame = frames.getJSONObject(index)
          when (frame.getString("_tag")) {
            "Exit" -> exit.complete(frame.getJSONObject("exit"))
            "Defect", "ClientProtocolError" -> exit.completeExceptionally(IOException(NO_ANSWER))
          }
        }
      } catch (_: JSONException) {
        exit.completeExceptionally(IOException(UNREADABLE))
      }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
      exit.completeExceptionally(IOException("The environment closed the connection ($code)."))
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      val error = when (response?.code) {
        401 -> SignInExpiredException()
        426 -> RefusedException(Reason.VERSION, "The environment needs another app version.")
        else -> IOException("The connection to the environment failed.", t)
      }
      exit.completeExceptionally(error)
    }
  }

  /**
   * Also what a repeated proof gets: OkHttp sends a request again by itself, for example to the
   * second address of a host. So only a refused renewal means that the pairing has ended.
   */
  private class SignInExpiredException : IOException("The environment refused the sign-in.")

  companion object {
    private val http = OkHttpClient.Builder()
      // A redirect could lead away from the paired address, or from HTTPS to HTTP.
      .followRedirects(false)
      .pingInterval(10, TimeUnit.SECONDS)
      .build()

    /**
     * Uses up the one-time [code]. After an [IOException] it may be used up too, and it is after
     * a refusal because it cannot start work. The sign-in can read and start work, nothing else.
     */
    fun pair(address: HttpUrl, code: String, key: ProofKey): Pairing {
      val environment = describe(address)
      val capabilities = environment.optJSONObject("capabilities")
      val fits = environment.optInt("orchestrationProtocolVersion") == PROTOCOL &&
        capabilities?.optBoolean("accessTokenRenewal") == true
      if (!fits) throw RefusedException(Reason.VERSION, "The environment needs an update.")
      val granted = exchange(address, key, code, PAIRING_CODE_TYPE) {
        add("scope", SCOPES.joinToString(" "))
        add("client_label", "Wristline")
        add("client_device_type", "mobile")
        add("client_os", "Wear OS")
      }
      // The environment leaves out what the code does not allow, without an error.
      if (!granted.optString("scope").split(" ").containsAll(SCOPES)) {
        throw RefusedException(Reason.REQUEST, "This pairing code cannot start work.")
      }
      val token = granted.getString("access_token")
      return Pairing(address, environment.getString("environmentId"), token)
    }

    private fun describe(address: HttpUrl): JSONObject {
      val request = Request.Builder().url(address.at(".well-known/t3/environment")).build()
      return answer(request, "environmentId")
    }

    private fun exchange(
      address: HttpUrl,
      key: ProofKey,
      credential: String,
      type: String,
      details: FormBody.Builder.() -> Unit = {}
    ): JSONObject {
      val route = address.at("oauth/token")
      val form = FormBody.Builder()
        .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
        .add("subject_token", credential)
        .add("subject_token_type", type)
        .add("requested_token_type", TOKEN_TYPE)
        .apply(details)
        .build()
      val proof = key.proof("POST", "$route", null)
      val request = Request.Builder().url(route).header("DPoP", proof).post(OneShot(form)).build()
      return answer(request, "access_token", ::signInRefusal)
    }

    /** [refusal] says which error answers are final. After any other the outcome is unknown. */
    private fun answer(
      request: Request,
      field: String,
      refusal: (Response) -> RefusedException? = { null }
    ): JSONObject = http.newCall(request).execute().use { reply ->
      refusal(reply)?.let { throw it }
      if (!reply.isSuccessful) throw IOException("The environment answered ${reply.code}.")
      val json = parse(reply.body!!.string())
      if (json?.has(field) == true) json else throw IOException(UNREADABLE)
    }

    private fun signInRefusal(reply: Response): RefusedException? {
      val reason = when (reply.code) {
        400, 403 -> Reason.REQUEST
        401 -> when (parse(reply.body!!.string())?.optString("dpopFailureReason")) {
          "time_window" -> Reason.CLOCK
          // These are about the proof of this one request, not about the sign-in.
          "replay", "request_mismatch", "invalid_proof" -> null
          else -> Reason.SIGN_IN
        }
        else -> null
      }
      return reason?.let { RefusedException(it, "The environment refused this sign-in.") }
    }
  }
}

/**
 * Keeps OkHttp from repeating a request whose answer was lost: the environment takes a pairing code
 * once, so the repeat would report a code that worked as refused.
 */
private class OneShot(private val body: RequestBody) : RequestBody() {
  override fun contentType() = body.contentType()

  override fun contentLength() = body.contentLength()

  override fun writeTo(sink: BufferedSink) = body.writeTo(sink)

  override fun isOneShot() = true
}

/** Android quotes the text in its [JSONException], so that is never passed on. */
private fun parse(text: String) = try {
  JSONObject(text)
} catch (_: JSONException) {
  null
}

/** Only the origin is used: a pasted pairing link can carry its code in the rest. */
private fun HttpUrl.at(path: String) =
  HttpUrl.Builder().scheme(scheme).host(host).port(port).encodedPath("/$path").build()

private fun JSONObject.valueOrThrow(): Any? {
  if (optString("_tag") == "Success") return opt("value")
  val causes = optJSONArray("cause")
  for (index in 0 until (causes?.length() ?: 0)) {
    val error = causes!!.optJSONObject(index)?.optJSONObject("error") ?: continue
    val tag = error.optString("_tag")
    val message = error.optString("message", tag)
    val unauthorized = tag == "EnvironmentAuthorizationError"
    throw if (unauthorized) RefusedException(Reason.REQUEST, message) else IOException(message)
  }
  throw IOException(NO_ANSWER)
}
