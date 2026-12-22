package io.github.quintond.wristline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.security.keystore.KeyInfo
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import kotlin.concurrent.thread
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Check only, never in the app: starts threads over adb with the app's own code. */
class StartReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    val file = File(context.noBackupFilesDir, "start.json")
    val pairings = Pairings(File(context.noBackupFilesDir, "pairings.json"))
    thread {
      pending.resultData = try {
        when (intent.getStringExtra("op")) {
          "info" -> {
            val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("environment-proof", null) as PrivateKey
            val info = KeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)
            "level=${info.securityLevel} encoded=${key.encoded != null} pairings=${pairings.all().size} waiting=${file.exists()}"
          }
          // Uploads more than any buffer holds to a link that dies, and says how it ends. Too long for a broadcast to wait.
          "dead" -> {
            val said = File("/data/local/tmp/said.pcm").readBytes()
            val big = File(context.filesDir, "big.pcm").apply { outputStream().use { out -> repeat(60) { out.write(said) } } }
            val end = File(context.filesDir, "end").apply { delete() }
            thread(name = "upload") {
              val at = System.nanoTime()
              val to = Pairing(intent.getStringExtra("address")!!.toHttpUrl(), "slow", "t")
              val r = runCatching { EnvironmentClient(to, ProofKey.ofThisWatch()) {}.transcribe(big) }
              end.writeText("ended after ${(System.nanoTime() - at) / 1_000_000_000} s: ${r.exceptionOrNull()}")
            }
            "Going"
          }
          "end" -> File(context.filesDir, "end").run { if (exists()) readText() else "still going: ${stuck()}" }
          // Every OkHttp timeout runs on one thread. This one has nothing to do with a connection.
          "watchdog" -> {
            val wait = object : okio.AsyncTimeout() {
              val fired = java.util.concurrent.CountDownLatch(1)
              override fun timedOut() = fired.countDown()
            }
            wait.timeout(1, java.util.concurrent.TimeUnit.SECONDS)
            wait.enter()
            if (wait.fired.await(5, java.util.concurrent.TimeUnit.SECONDS)) "timed out" else "never: ${stuck()}"
          }
          else -> {
            val pairing = pairings.all().single()
            val client = EnvironmentClient(pairing, ProofKey.ofThisWatch(), pairings::save)
            if (intent.getStringExtra("op") == "terminal") {
              client.request("terminal.open", JSONObject().put("threadId", "x").put("terminalId", "x").put("cwd", "/tmp"))
              "Opened"
            } else {
              // "say" turns a recording into the words of the thread, as Dictate will.
              val text = if (intent.getStringExtra("op") == "say") {
                val recording = File(context.filesDir, "said.pcm")
                File("/data/local/tmp/said.pcm").copyTo(recording, overwrite = true)
                client.transcribe(recording)
              } else {
                intent.getStringExtra("text")
              }
              val start = if (intent.getStringExtra("op") == "send") ThreadStart.load(file) else {
                val model = JSONObject().put("instanceId", "devReplay").put("model", "showcase")
                val to = Destination(pairing.environmentId, intent.getStringExtra("project")!!, model, "approval-required", JSONObject().put("type", "root"))
                ThreadStart.save(file, text!!, to)
              }
              "Started ${start.send(client)}" + if (intent.getStringExtra("op") == "say") " heard=${text!!.length}" else ""
            }
          }
        }
      } catch (error: Exception) {
        "Failed: ${generateSequence(error as Throwable) { it.cause }.joinToString(" < ")}"
      }
      pending.finish()
    }
  }

  /** Where the upload and the thread of OkHttp's timeouts are. */
  private fun stuck() = Thread.getAllStackTraces().filterKeys { it.name == "upload" || "Watchdog" in it.name }
    .map { (thread, frames) -> thread.name + "=" + frames.take(14).joinToString(" ") { "${it.className.substringAfterLast('.')}.${it.methodName}" } }
    .joinToString(" | ")
}
