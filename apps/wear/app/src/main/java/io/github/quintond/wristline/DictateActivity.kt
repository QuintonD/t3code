package io.github.quintond.wristline

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.quintond.wristline.VoiceRecorder.Ending
import java.io.File

/**
 * Listens from the moment it opens until Android stops it, then saves. On Wear OS 6 and later an
 * always-on display keeps this screen visible while the watch dozes, and it goes on listening.
 */
class DictateActivity : ComponentActivity() {
  private var state by mutableStateOf<DictationState>(DictationState.Starting)
  private var recorder: VoiceRecorder? = null
  private var askingPermission = false
  private var listenAgain = false

  private val permission =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      askingPermission = false
      if (granted) listen() else state = DictationState.MicrophoneNeeded
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      WristlineTheme {
        DictationScreen(
          state = state,
          onStop = { recorder?.stop() },
          onDone = ::finish,
          onAllow = ::askAgain,
          onRetry = ::listen
        )
      }
    }
    listen()
  }

  /** The button was pressed again while this screen is open. */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    listen()
  }

  override fun onStop() {
    super.onStop()
    listenAgain = false
    recorder?.stop()
    if (!askingPermission) finish()
  }

  private fun listen() {
    val current = recorder
    if (current != null) listenAgain = current.stopping
    if (current != null || askingPermission) return
    val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
    if (granted != PackageManager.PERMISSION_GRANTED) {
      askingPermission = true
      permission.launch(Manifest.permission.RECORD_AUDIO)
      return
    }
    state = DictationState.Starting
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val directory = File(filesDir, "recordings").apply { mkdirs() }
    val file = File(directory, "${System.currentTimeMillis()}.pcm")
    recorder = VoiceRecorder(file, RecorderListener()).also { it.start() }
  }

  /** Android stops showing the prompt after repeated refusals; only its settings can undo that. */
  private fun askAgain() {
    if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
      listen()
    } else {
      val app = Uri.fromParts("package", packageName, null)
      startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }
  }

  private inner class RecorderListener : VoiceRecorder.Listener {
    override fun onAudio(seconds: Int, peak: Float) = runOnUiThread {
      val heard = state as? DictationState.Listening
      if (heard == null) reportFullyDrawn()
      val peaks = heard?.peaks.orEmpty() + peak
      state = DictationState.Listening(seconds, peaks.takeLast(PEAKS_SHOWN))
    }

    override fun onFinished(savedBytes: Long, silent: Boolean, ending: Ending) = runOnUiThread {
      recorder = null
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      if (listenAgain) {
        listenAgain = false
        listen()
      } else if (savedBytes == 0L && ending == Ending.STOPPED) {
        finish()
      } else {
        state = when {
          savedBytes == 0L -> DictationState.Failed
          silent -> DictationState.NothingHeard
          else -> DictationState.Saved(ending)
        }
      }
    }
  }
}
