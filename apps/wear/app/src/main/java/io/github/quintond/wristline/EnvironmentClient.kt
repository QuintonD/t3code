package io.github.quintond.wristline

import io.github.quintond.wristline.RefusedException.Reason
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.fixedRateTimer
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Names the wire format of the requests below; a server that speaks another one answers 426. */
private const val PROTOCOL = 2
private const val REPLY_SECONDS = 30L
private const val STALL_MINUTES = 1L

/** As long as the longest recording: a computer that needs more is too slow to dictate to. */
private const val TRANSCRIPT_MINUTES = 5L
private const val NO_ANSWER = "The environment failed to answer."
private const val UNREADABLE = "The environment sent an unreadable answer."
private const val TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
private const val PAIRING_CODE_TYPE = "urn:t3:params:oauth:token-type:environment-bootstrap"
private val ACKNOWLEDGED = JSONObject().put("_tag", "Ack").put("requestId", "1")
private val SCOPES = listOf("orchestration:read", "orchestration:operate")

/** What T3 Code itself uses until the user changes it (`DEFAULT_SPEECH_TRANSCRIPTION_OPTIONS`). */
private val SPEECH_OPTIONS = JSONObject()
  .put("speechLanguage", "auto")
  .put("speechTranslateToEnglish", false)
  .put("speechCustomWords", JSONArray())
  .put("speechRemoveFillerWords", true)
  .put("speechSilenceFiltering", true)

/** What this watch keeps to reach an environment it is paired with. */
internal data class Pairing(val address: HttpUrl, val environmentId: String, val token: String) {
  /** Without the token, so that it cannot end up in a log. */
  override fun toString() = "Pairing($environmentId)"
}

/**
 * The environment turned a request away before doing any of it, except that a pairing code which
 * cannot start work or lasts an hour is used up and leaves a sign-in behind. After an [IOException]
 * it may have done part or all of it, even when the message is its own.
 */
internal class RefusedException(val reason: Reason, message: String) : Exception(message) {
  /**
   * [CLOCK]: the watch is over five minutes off, which pairing again does not solve. [SPEECH]: the
   * environment cannot turn speech into text until someone installs a model there, if it ever can.
   * [HOUR]: the pairing code gave a sign-in that ends after an hour. [MODEL]: no agent there is
   * ready to work. [NOT_PAIRED]: this watch has no pairing with it, or none any more.
   */
  enum class Reason { SIGN_IN, NOT_PAIRED, CLOCK, VERSION, REQUEST, SPEECH, HOUR, MODEL }
}

/** The environment took the request and answered with an error, whose text is for people. */
internal class AnsweredException(override val message: String) : IOException(message)

/** Something answers at the address, but not as T3 Code does. */
internal class UnexpectedAnswerException(message: String) : IOException(message)

/** The environment has no such thread any more. */
internal class ThreadGoneException : IOException("The environment does not know this thread.")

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

  @Volatile private var following: WebSocket? = null

  @Volatile private var isClosed = false

  /** Sends one request over a socket of its own and returns the value of its answer. */
  @Synchronized
  fun request(method: String, payload: JSONObject): Any? = signedIn { _ -> send(method, payload) }

  /**
   * Passes on what changes in the threads after [sequence], until the connection ends, which is
   * always an exception. [onSign] runs whenever the environment gives a sign of life, about every
   * 20 seconds. Only that tells a dead connection, and [close] ends one.
   */
  @Synchronized
  fun follow(sequence: Long, onSign: () -> Unit, onChange: (JSONObject) -> Unit): Nothing =
    signedIn { _ ->
      val from = JSONObject()
        .put("afterSequence", sequence)
        .put("httpSnapshotFallback", true)
        .put("acceptShellDeltas", true)
      val reply = Reply(message("orchestration.subscribeShell", from), onSign, onChange)
      val socket = quiet.newWebSocket(socketRequest(), reply)
      following = socket
      try {
        if (isClosed) throw IOException("Nobody follows this environment any more.")
        reply.exit.get().valueOrThrow()
        throw IOException("The environment ended the connection.")
      } catch (error: ExecutionException) {
        throw error.cause ?: error
      } finally {
        socket.cancel()
      }
    }

  /** Ends [follow] from another thread, for good. */
  fun close() {
    isClosed = true
    following?.cancel()
  }

  /** Returns the projects as the environment encodes them, archived ones included. */
  @Synchronized
  fun projects(): JSONArray = signedIn { _ ->
    val request = signed("GET", pairing.address.at("api/projects")).build()
    answer(http.newCall(request), "projects", ::refusal).optJSONArray("projects")
      ?: throw IOException(UNREADABLE)
  }

  /**
   * Reads what the environment knows of its threads, at [path] below that route. Each of [options]
   * is switched on. The answer must hold [field].
   */
  @Synchronized
  fun read(path: List<String>, field: String, vararg options: String): JSONObject = signedIn { _ ->
    val route = pairing.address.at("api/orchestration").newBuilder()
      .apply { path.forEach(::addPathSegment) }
      .build()
    val request = signed("GET", route)
      .url(route.newBuilder().apply { options.forEach { addQueryParameter(it, "1") } }.build())
      .header("x-t3-orchestration-protocol", "$PROTOCOL")
      .build()
    answer(http.newCall(request), field, ::refusal)
  }

  /**
   * Returns the words in a [recording] of [VoiceRecorder], or nothing if there are none. The
   * environment keeps neither, so after an [IOException] the same recording can be sent again.
   * It ends an upload after about five minutes, so a long recording needs Wi-Fi: Bluetooth may
   * carry 4 KB/s, enough for 40 seconds of speech.
   */
  @Synchronized
  fun transcribe(recording: File): String = signedIn { environment ->
    if (!recording.exists()) throw FileNotFoundException("There is no recording to send.")
    val upload = SpeechUpload(recording)
    if (upload.audioBytes == 0L) return@signedIn ""
    if (environment.optJSONObject("capabilities")?.optBoolean("voicePcm16") != true) {
      throw RefusedException(Reason.VERSION, "The environment needs an update.")
    }
    // Sending can take minutes, so an expired sign-in or a missing model is found out first.
    val question = signed("GET", pairing.address.at("api/voice/status")).build()
    val status = answer(http.newCall(question), "supported", ::refusal)
    if (!status.optBoolean("supported") || status.optString("state") == "missing-model") {
      throw noSpeech()
    }
    val request = signed("POST", pairing.address.at("api/voice/transcribe"))
      .post(upload)
      .build()
    val call = patient.newCall(request)
    val watchdog = fixedRateTimer(daemon = true, period = 1_000) {
      if (upload.isStuck()) call.cancel()
    }
    try {
      answer(call, "text", ::refusal).getString("text")
    } finally {
      watchdog.cancel()
    }
  }

  private fun <T> signedIn(call: (environment: JSONObject) -> T): T {
    // Another machine can have taken over the address, and what is sent is what the user said.
    val environment = describe(pairing.address)
    if (environment.getString("environmentId") != pairing.environmentId) {
      throw IOException("Another environment answers at ${pairing.address.host}.")
    }
    return try {
      call(environment)
    } catch (_: SignInExpiredException) {
      val renewed = exchange(pairing.address, key, pairing.token, TOKEN_TYPE)
      pairing = pairing.copy(token = renewed.token())
      onRenewed(pairing)
      call(environment)
    }
  }

  private fun signed(method: String, route: HttpUrl) = Request.Builder()
    .url(route)
    .header("Authorization", "DPoP ${pairing.token}")
    .header("DPoP", key.proof(method, "$route", pairing.token))

  private fun socketRequest(): Request {
    val route = pairing.address.at("ws")
    return signed("GET", route)
      .url(route.newBuilder().addQueryParameter("orchestrationProtocol", "$PROTOCOL").build())
      .build()
  }

  private fun message(method: String, payload: JSONObject) = JSONObject()
    .put("_tag", "Request")
    .put("id", "1")
    .put("tag", method)
    .put("payload", payload)
    .put("headers", JSONArray())

  private fun send(method: String, payload: JSONObject): Any? {
    val reply = Reply(message(method, payload))
    val socket = http.newWebSocket(socketRequest(), reply)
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

  private class Reply(
    private val message: JSONObject,
    private val onSign: () -> Unit = {},
    private val onValue: (JSONObject) -> Unit = {}
  ) : WebSocketListener() {
    val exit = CompletableFuture<JSONObject>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
      webSocket.send("$message")
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      onSign()
      try {
        val frames = JSONArray(if (text.startsWith("[")) text else "[$text]")
        for (index in 0 until frames.length()) {
          val frame = frames.getJSONObject(index)
          when (frame.getString("_tag")) {
            "Chunk" -> {
              frame.getJSONArray("values").objects().forEach(onValue)
              webSocket.send("$ACKNOWLEDGED")
            }
            "Exit" -> exit.complete(frame.getJSONObject("exit"))
            "Defect", "ClientProtocolError" -> exit.completeExceptionally(IOException(NO_ANSWER))
          }
        }
      } catch (_: JSONException) {
        exit.completeExceptionally(IOException(UNREADABLE))
      } catch (_: StackOverflowError) {
        exit.completeExceptionally(IOException(UNREADABLE))
      } catch (error: IOException) {
        exit.completeExceptionally(error)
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
      // The first question about speech after a start can take a computer over seven seconds.
      .readTimeout(REPLY_SECONDS, TimeUnit.SECONDS)
      .pingInterval(10, TimeUnit.SECONDS)
      // OkHttp keeps an unused connection for five minutes, and pings on it all that time.
      .connectionPool(ConnectionPool(5, 20, TimeUnit.SECONDS))
      .build()

    /**
     * For a slow upload, which HTTP/2 would end because its ping waits behind the audio. Without
     * OkHttp's timeouts: they close the TLS connection, which first waits for the write that is
     * stuck, on the one thread that runs every timeout. Cancelling a call closes the socket below.
     */
    private val patient = http.newBuilder()
      .protocols(listOf(Protocol.HTTP_1_1))
      // Keeps none for the next upload: the other end can have closed it by then, unnoticed, and
      // OkHttp does not repeat an upload.
      .connectionPool(ConnectionPool(0, 1, TimeUnit.MINUTES))
      .writeTimeout(0, TimeUnit.MINUTES)
      .readTimeout(0, TimeUnit.MINUTES)
      .build()

    /** Without pings, which would wake the radio of a sleeping watch. The environment sends some. */
    private val quiet = http.newBuilder().pingInterval(0, TimeUnit.SECONDS).build()

    /** Returns the ID of the environment that answers at [address], if this app can work with it. */
    fun identify(address: HttpUrl): String {
      val environment = describe(address)
      val capabilities = environment.optJSONObject("capabilities")
      val fits = environment.optInt("orchestrationProtocolVersion") == PROTOCOL &&
        capabilities?.optBoolean("accessTokenRenewal") == true
      if (!fits) throw RefusedException(Reason.VERSION, "This app and the environment do not fit.")
      return environment.getString("environmentId")
    }

    /**
     * Uses up the one-time [code]. After an [IOException] it may be used up too, and it is after
     * a refusal because it cannot start work or lasts an hour. The sign-in can read and start
     * work, nothing else.
     */
    fun pair(
      address: HttpUrl,
      code: String,
      key: ProofKey,
      environmentId: String = identify(address)
    ): Pairing {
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
      return Pairing(address.origin(), environmentId, lasting(address, key, granted.token()))
    }

    /** Only renewing tells a sign-in that lasts from the kind that a server prints as it starts. */
    private fun lasting(address: HttpUrl, key: ProofKey, token: String): String = try {
      exchange(address, key, token, TOKEN_TYPE).token()
    } catch (error: RefusedException) {
      if (error.reason != Reason.SIGN_IN) throw error
      throw RefusedException(Reason.HOUR, "This pairing code lasts an hour.")
    } catch (_: IOException) {
      // The answer is lost, but the first token still works, if only for an hour in the worst case.
      token
    }

    private fun describe(address: HttpUrl): JSONObject {
      val request = Request.Builder().url(address.at(".well-known/t3/environment")).build()
      return answer(http.newCall(request), "environmentId")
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
      // An idle connection can have been closed at the other end, for example while the user read a
      // question. OkHttp would still use it, and may not repeat this request when that fails.
      http.connectionPool.evictAll()
      val request = Request.Builder().url(route).header("DPoP", proof).post(OneShot(form)).build()
      return answer(http.newCall(request), "access_token", ::signInRefusal)
    }

    /** [refusal] says which error answers are final. After any other the outcome is unknown. */
    private fun answer(
      call: Call,
      field: String,
      refusal: (Response) -> Exception? = { null }
    ): JSONObject = call.execute().use { reply ->
      refusal(reply)?.let { throw it }
      if (!reply.isSuccessful) throw UnexpectedAnswerException("It answered ${reply.code}.")
      val json = parse(reply.body!!.string())
      // For a field that is null, Android returns the text "null".
      if (json?.isNull(field) == false) json else throw UnexpectedAnswerException(UNREADABLE)
    }

    /** OkHttp crashes on a header with a line break or another character that is not allowed. */
    private fun JSONObject.token(): String {
      val token = getString("access_token")
      return if (Regex("[!-~]+").matches(token)) token else throw IOException(UNREADABLE)
    }

    private fun refusal(reply: Response): Exception? = when (reply.code) {
      400 -> when (parse(reply.body!!.string())?.optString("reason")) {
        // Another recording or a model download is going on, which passes.
        "speech_busy" -> null
        "speech_unavailable", "invalid_command" -> noSpeech()
        else -> RefusedException(Reason.REQUEST, "The environment refused the request.")
      }
      401 -> SignInExpiredException()
      403 -> RefusedException(Reason.REQUEST, "This sign-in cannot start work.")
      404 -> ThreadGoneException().takeIf {
        parse(reply.body!!.string())?.optString("reason") == "thread_not_found"
      }
      // From a proxy in between; the environment's own limit is far higher.
      413 -> RefusedException(Reason.REQUEST, "The recording is too large to send.")
      else -> null
    }

    private fun noSpeech() =
      RefusedException(Reason.SPEECH, "The environment has no speech model to use.")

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

/**
 * The frame that `decodeSpeechUpload` in packages/shared/src/speech.ts reads. Never repeated by
 * OkHttp itself, because the environment takes a proof once.
 */
private class SpeechUpload(private val recording: File) : RequestBody() {
  private val options = "$SPEECH_OPTIONS".toByteArray()

  /** A kill can leave half a sample at the end. */
  val audioBytes = recording.length() / 2 * 2

  @Volatile private var deadline = minutesFromNow(STALL_MINUTES)

  /** Nothing has moved for a minute, or no answer has come for five after the last of it. */
  fun isStuck() = System.nanoTime() - deadline > 0

  override fun contentType() = "application/octet-stream".toMediaType()

  override fun contentLength() = Int.SIZE_BYTES + options.size + audioBytes

  override fun isOneShot() = true

  override fun writeTo(sink: BufferedSink) {
    // The highest bit says that the samples are 16-bit.
    sink.writeIntLe(options.size or Int.MIN_VALUE)
    sink.write(options)
    recording.source().use { audio ->
      var left = audioBytes
      while (left > 0) {
        val piece = minOf(left, PIECE_BYTES)
        sink.write(audio, piece)
        left -= piece
        deadline = minutesFromNow(STALL_MINUTES)
      }
    }
    sink.flush()
    deadline = minutesFromNow(TRANSCRIPT_MINUTES)
  }

  private fun minutesFromNow(minutes: Long) = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes)

  private companion object {
    const val PIECE_BYTES = 8_192L
  }
}

/** Android quotes the text in its [JSONException], so that is never passed on. */
internal fun parse(text: String) = try {
  JSONObject(text)
} catch (_: JSONException) {
  null
} catch (_: StackOverflowError) {
  // Android's parser calls itself for every level of nesting.
  null
}

/** Only the origin is used: a pasted pairing link can carry its code in the rest. */
private fun HttpUrl.at(path: String) =
  HttpUrl.Builder().scheme(scheme).host(host).port(port).encodedPath("/$path").build()

internal fun HttpUrl.origin() = at("")

/** The address as people know it. Only one that is not encrypted shows its scheme. */
internal fun HttpUrl.shown() = "${origin()}".removePrefix("https://").removeSuffix("/")

/**
 * Names of things in the database, which tell people nothing: "Thread 284094a2-... is archived."
 * One can hold others, with their colons as %3A, and those yet others, as %253A.
 */
private val ID = Regex(
  """\s["'`(]?([\w:%.-]*(:|%(25)*3A))?[\da-f]{8}-[\da-f-]{27}([:%][\w:%-]*)?["'`)]?(?![\w/-])"""
)

private fun JSONObject.valueOrThrow(): Any? {
  if (optString("_tag") == "Success") return opt("value")
  val causes = optJSONArray("cause")
  for (index in 0 until (causes?.length() ?: 0)) {
    val error = causes!!.optJSONObject(index)?.optJSONObject("error") ?: continue
    val tag = error.optString("_tag")
    val message = error.optString("message", tag)
    throw when (tag) {
      "EnvironmentAuthorizationError" -> RefusedException(Reason.REQUEST, message)
      else -> AnsweredException(message.replace(ID, ""))
    }
  }
  throw IOException(NO_ANSWER)
}
