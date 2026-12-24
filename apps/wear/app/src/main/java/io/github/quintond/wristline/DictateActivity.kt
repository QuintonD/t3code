package io.github.quintond.wristline

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import io.github.quintond.wristline.VoiceRecorder.Ending
import java.io.File

private const val ASKING_PERMISSION = "askingPermission"
private const val MESSAGE = "message"
private const val RECORDING = "recording"

/** Outlives a rebuild of the screen, so that the new one hears how the recording ended. */
internal class Running : ViewModel() {
  var recorder: VoiceRecorder? = null

  @Volatile var liveWords: LiveWords? = null
}

/**
 * Listens from the moment it opens until Android stops it, then saves. On Wear OS 6 and later an
 * always-on display keeps this screen visible while the watch dozes, and it goes on listening.
 * Once it was stopped as asked, [SendActivity] takes over.
 */
open class DictateActivity : ComponentActivity() {
  private var state by mutableStateOf<DictationState>(DictationState.Starting)
  private val running by viewModels<Running>()

  /** The last one, unless it is still being made. */
  private var recording: File? = null
  private var askingPermission = false
  private var listenAgain = false
  private var leaving = false

  private val permission =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      askingPermission = false
      if (granted || listenAgain) {
        listenAgain = false
        listen()
      } else {
        // Android does not tell a dismissed prompt from one it no longer shows, so ask twice.
        val askedTwice =
          state == DictationMessage.MICROPHONE_NEEDED ||
            state == DictationMessage.MICROPHONE_BLOCKED
        val canAsk = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        state = if (askedTwice && !canAsk) {
          DictationMessage.MICROPHONE_BLOCKED
        } else {
          DictationMessage.MICROPHONE_NEEDED
        }
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // By default Back only hides a screen that the launcher opened, and gives no leave hint.
    onBackPressedDispatcher.addCallback(this) { finish() }
    setContent {
      WristlineTheme {
        DictationScreen(
          state = state,
          onStop = { running.recorder?.stop() },
          onSend = ::send,
          onSettings = ::openSettings,
          onRetry = ::listen
        )
      }
    }
    running.recorder?.listener = RecorderListener()
    // Android can rebuild this screen long after it was left, which must not start the microphone.
    if (savedInstanceState == null) {
      listen()
    } else {
      askingPermission = savedInstanceState.getBoolean(ASKING_PERMISSION)
      recording = savedInstanceState.getString(RECORDING)?.let(::File)
      // While the recording is still being saved, only its end tells whether all of it was.
      if (running.recorder == null) {
        savedInstanceState.getString(MESSAGE)?.let { state = DictationMessage.valueOf(it) }
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(ASKING_PERMISSION, askingPermission)
    outState.putString(RECORDING, (running.recorder?.file ?: recording)?.path)
    // Its end is not known yet: Android keeps this through a call, and need not ask again.
    val message = running.recorder?.let { messageFor(it.silent, Ending.INTERRUPTED) }
      ?: state as? DictationMessage
    outState.putString(MESSAGE, message?.name)
  }

  /** The button was pressed again while this screen is open. */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    listen()
  }

  override fun onResume() {
    super.onResume()
    leaving = false
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    leaving = true
  }

  /**
   * A call that covers this screen gives no leave hint. The screen then stays to say how the
   * recording ended, unless it was saved as asked.
   */
  override fun onStop() {
    super.onStop()
    listenAgain = false
    val covered = !leaving && !isFinishing
    running.recorder?.stop(if (covered) Ending.INTERRUPTED else Ending.STOPPED)
    if (askingPermission || isChangingConfigurations) return
    val nothingToTell = when (state) {
      DictationMessage.MICROPHONE_NEEDED,
      DictationMessage.MICROPHONE_BLOCKED -> true
      else -> false
    }
    if (!covered || nothingToTell) finish()
  }

  private fun listen() {
    val current = running.recorder
    if (current != null || askingPermission) {
      // A press closes an open prompt, whose answer can arrive after it.
      listenAgain = current?.stopping ?: true
      return
    }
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
    val live = LiveWords(this) { words ->
      (state as? DictationState.Listening)?.let { state = it.copy(words = words) }
    }
    running.liveWords = live
    onListen(file)
    running.recorder = VoiceRecorder(file, RecorderListener()).also { it.start() }
    live.start()
  }

  /** After a kill there may be no sound in it, and from home it may be sent or deleted already. */
  private fun send() {
    recording?.takeIf { it.length() > 0 }?.let(::handOver)
    // Not kept below it, because the next press of the button would then close the send screen.
    finish()
  }

  /** Just before the microphone starts, so this has to be quick. */
  protected open fun onListen(recording: File) = Unit

  protected open fun handOver(recording: File) {
    startActivity(SendActivity.intent(this, recording))
  }

  private fun openSettings() {
    val app = Uri.fromParts("package", packageName, null)
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
  }

  private inner class RecorderListener : VoiceRecorder.Listener {
    override fun onAudio(audio: ByteArray, count: Int, seconds: Int, peak: Float) {
      running.liveWords?.hear(audio, count)
      runOnUiThread {
        val heard = state as? DictationState.Listening
        if (heard == null) reportFullyDrawn()
        val peaks = heard?.peaks.orEmpty() + peak
        state =
          DictationState.Listening(seconds, heard?.words.orEmpty(), peaks.takeLast(PEAKS_SHOWN))
      }
    }

    override fun onFinished(savedBytes: Long, silent: Boolean, ending: Ending) {
      recording = running.recorder?.file
      running.recorder = null
      running.liveWords?.close()
      running.liveWords = null
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      val message = if (savedBytes == 0L) DictationMessage.FAILED else messageFor(silent, ending)
      if (listenAgain) {
        listenAgain = false
        listen()
      } else if (savedBytes == 0L && ending == Ending.STOPPED) {
        finish()
      } else if (message == null) {
        // The screen can be left or covered between Stop and the end of saving. Back only finishes it.
        val visible = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (visible && !leaving && !isFinishing) send() else finish()
      } else {
        // Whoever is speaking may not be looking at the watch.
        if (ending != Ending.STOPPED) {
          window.decorView.performHapticFeedback(HapticFeedbackConstants.REJECT)
        }
        state = message
      }
    }
  }
}

/** Nothing if it was saved as asked. */
private fun messageFor(silent: Boolean, ending: Ending) = when {
  silent -> DictationMessage.NOTHING_HEARD
  ending == Ending.LIMIT -> DictationMessage.SAVED_AT_LIMIT
  ending == Ending.INTERRUPTED -> DictationMessage.INTERRUPTED
  else -> null
}
