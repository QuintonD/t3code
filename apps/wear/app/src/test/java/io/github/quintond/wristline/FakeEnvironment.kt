package io.github.quintond.wristline

import android.content.Context
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyPairGenerator
import java.security.KeyPairGeneratorSpi
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.ECGenParameterSpec
import java.util.Collections
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject

internal const val ENVIRONMENT = "environment"
internal const val THREAD = "thread"
internal const val REQUEST = "request"

/** A token that has to be renewed first. */
internal const val EXPIRED = "expired"

/** T3 Code on a computer, with one project and a thread that waits for an approval of [prompt]. */
internal class FakeEnvironment(@Volatile var prompt: String) : Dispatcher() {
  private val server = MockWebServer()

  /** The commands that arrived, repeated ones included. */
  val commands = CopyOnWriteArrayList<JSONObject>()

  @Volatile var isPending = true

  /** Another one means that the thread waits for the next request by now. */
  @Volatile var requestId = REQUEST

  /** Asks the same again. */
  fun reopen() {
    isPending = true
    taken = null
  }

  /** The command that answered the request. */
  @Volatile private var taken: JSONObject? = null

  /** What it asks in place of the approval. */
  @Volatile var question: String? = null

  /** It then cannot tell what its thread waits for. */
  @Volatile var hidesThreads = false

  /** It then takes nothing, and says so. */
  @Volatile var refuses = false

  /** It then does what it is asked, but the connection ends before it says so. */
  @Volatile var losesAnswers = false

  /** Starts it, and pairs this watch with it. */
  fun start(context: Context) {
    Security.addProvider(fakeKeystore)
    server.dispatcher = this
    server.start()
    Pairings(context).save(Pairing(server.url("/"), ENVIRONMENT, "token"))
  }

  fun stop() = server.shutdown()

  override fun dispatch(request: RecordedRequest): MockResponse =
    when (request.requestUrl!!.encodedPath) {
      "/.well-known/t3/environment" -> json(DESCRIPTION)
      "/oauth/token" -> json("""{"access_token": "renewed"}""")
      "/api/projects" ->
        if (request.getHeader("Authorization") == "DPoP $EXPIRED") {
          MockResponse().setResponseCode(401)
        } else {
          json("""{"projects": [$PROJECT]}""")
        }
      "/api/voice/status" -> json("""{"supported": true, "state": "ready"}""")
      "/api/voice/transcribe" -> json("""{"text": "Fix the login page"}""")
      "/api/orchestration/threads/$THREAD/bounded" ->
        if (hidesThreads) {
          MockResponse().setResponseCode(503)
        } else {
          json("""{"projection": ${thread()}}""")
        }
      "/ws" -> MockResponse().withWebSocketUpgrade(Socket())
      else -> MockResponse().setResponseCode(404)
    }

  private fun json(body: String) = MockResponse().setBody(body)

  private fun thread(): JSONObject {
    val request = JSONObject()
      .put("id", requestId)
      .put("kind", if (question == null) "command" else "user_input")
      .put("status", if (isPending) "pending" else "resolved")
      .put("responseCapability", JSONObject().put("type", "live"))
      .put("decision", taken?.opt("decision"))
      .put("answers", taken?.opt("answers"))
    val item = JSONObject()
      .put("type", if (question == null) "approval_request" else "user_input_request")
      .put("requestId", requestId)
      .put("prompt", prompt)
      .put("questions", JSONArray().apply { question?.let { put(JSONObject(it)) } })
    return JSONObject()
      .put("runtimeRequests", JSONArray().put(request))
      .put("turnItems", JSONArray().put(item))
      .put("messages", JSONArray())
      .put("runs", JSONArray())
  }

  private inner class Socket : WebSocketListener() {
    override fun onMessage(webSocket: WebSocket, text: String) {
      val ask = JSONObject(text)
      val exit = when (ask.getString("tag")) {
        "server.getConfig" -> """{"_tag": "Success", "value": $CONFIG}"""
        "orchestration.launchThread" -> {
          commands += ask.getJSONObject("payload")
          DONE
        }
        "orchestration.dispatchCommand" -> {
          val command = ask.getJSONObject("payload")
          val isRepeated = commands.any { "$it" == "$command" }
          commands += command
          val isOpen = isPending && command.optString("requestId", requestId) == requestId
          if (refuses || !(isOpen || isRepeated)) {
            REFUSED
          } else {
            if (isOpen) taken = command
            isPending = false
            DONE
          }
        }
        else -> error("This stands in for less than was asked: $text")
      }
      if (losesAnswers) {
        webSocket.cancel()
      } else {
        webSocket.send("""{"_tag": "Exit", "requestId": "${ask.getString("id")}", "exit": $exit}""")
      }
    }
  }

  private companion object {
    const val PROJECT = """{"id": "p", "title": "Web", "workspaceRoot": "/p"}"""
    const val DESCRIPTION = """{
      "environmentId": "$ENVIRONMENT",
      "label": "Computer",
      "orchestrationProtocolVersion": 2,
      "capabilities": {"accessTokenRenewal": true, "voicePcm16": true}
    }"""
    const val CONFIG = """{
      "environment": $DESCRIPTION,
      "settings": {
        "projectSettingsFolded": true,
        "defaultRuntimeMode": "approval-required",
        "defaultThreadEnvMode": "local",
        "defaultModelSelection": {"instanceId": "agent", "model": "m"}
      },
      "providers": [{
        "instanceId": "agent",
        "driver": "agent",
        "enabled": true,
        "installed": true,
        "auth": {"status": "authenticated"},
        "models": [{"slug": "m"}]
      }]
    }"""
    const val DONE = """{"_tag": "Success", "value": {"sequence": 1}}"""
    const val REFUSED = """{
      "_tag": "Failure",
      "cause": [{"_tag": "Fail", "error": {"message": "Runtime request $REQUEST is resolved."}}]
    }"""
  }
}

/** A JVM has no Android Keystore. This one makes a new key at every use, and nobody checks it. */
private val fakeKeystore = object : Provider("AndroidKeyStore", 1.0, "For tests") {
  init {
    put("KeyStore.AndroidKeyStore", EmptyKeystore::class.java.name)
    put("KeyPairGenerator.EC", FreshKeys::class.java.name)
  }
}

internal class FreshKeys : KeyPairGeneratorSpi() {
  // Robolectric puts providers first that do not know this curve.
  private val real = Security.getProviders("KeyPairGenerator.EC")
    .filter { it !== fakeKeystore }
    .firstNotNullOf { provider ->
      runCatching {
        KeyPairGenerator.getInstance("EC", provider).apply {
          initialize(ECGenParameterSpec("secp256r1"))
          generateKeyPair()
        }
      }.getOrNull()
    }

  override fun initialize(size: Int, random: SecureRandom?) = Unit

  override fun initialize(spec: AlgorithmParameterSpec?, random: SecureRandom?) = Unit

  override fun generateKeyPair() = real.generateKeyPair()!!
}

internal class EmptyKeystore : KeyStoreSpi() {
  override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit

  override fun engineGetKey(alias: String, password: CharArray?): Key? = null

  override fun engineGetCertificate(alias: String): Certificate? = null

  override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null

  override fun engineGetCertificateAlias(certificate: Certificate): String? = null

  override fun engineGetCreationDate(alias: String): Date? = null

  override fun engineContainsAlias(alias: String) = false

  override fun engineIsKeyEntry(alias: String) = false

  override fun engineIsCertificateEntry(alias: String) = false

  override fun engineAliases() = Collections.emptyEnumeration<String>()!!

  override fun engineSize() = 0

  override fun engineSetKeyEntry(
    alias: String,
    key: Key,
    password: CharArray?,
    chain: Array<Certificate>?
  ) = Unit

  override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?) = Unit

  override fun engineSetCertificateEntry(alias: String, certificate: Certificate) = Unit

  override fun engineDeleteEntry(alias: String) = Unit

  override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
}
