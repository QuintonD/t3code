package io.github.quintond.wristline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Pairs over `adb`, until there is a screen for it. The README has the command. */
class PairReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val address = intent.getStringExtra("address")?.toHttpUrlOrNull()
    val code = intent.getStringExtra("code")
    if (address == null || code == null) {
      resultData = "Needs an address and a code"
      return
    }
    val pending = goAsync()
    val pairings = Pairings(File(context.noBackupFilesDir, "pairings.json"))
    thread {
      pending.resultData = try {
        val pairing = EnvironmentClient.pair(address, code, ProofKey.ofThisWatch())
        pairings.save(pairing)
        "Paired with ${pairing.environmentId}"
      } catch (error: IOException) {
        "Failed, and the code may be used up: $error"
      } catch (error: RefusedException) {
        "Refused: $error"
      }
      pending.finish()
    }
  }
}
