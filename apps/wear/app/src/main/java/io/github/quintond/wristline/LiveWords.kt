package io.github.quintond.wristline

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

/** Audio chunks the recognizer may leave unread, about 10 seconds. After that it is given up on. */
private const val UNREAD_LIMIT = 100

/**
 * Turns a recording into words while it is being made, on the watch itself. It works on a copy of
 * the audio, so a recognizer that is slow or fails costs the words and never the recording.
 */
internal class LiveWords(private val context: Context, private val onWords: (String) -> Unit) :
  RecognitionListener {
  private val pipe = ParcelFileDescriptor.createPipe().also {
    Os.fcntlInt(it[1].fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
  }
  private val unread = ArrayDeque<ByteBuffer>()
  private var recognizer: SpeechRecognizer? = null
  private var closed = false
  private var settled = ""

  /** Audio heard before this is kept, so finding a recognizer need not hold up the microphone. */
  fun start() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    ) {
      return close()
    }
    runCatching {
      recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
      recognizer?.setRecognitionListener(this)
      listen()
    }.onFailure {
      Log.w("LiveWords", "The recognizer did not start", it)
      close()
    }
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private fun listen() {
    recognizer?.startListening(
      Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(
          RecognizerIntent.EXTRA_LANGUAGE_MODEL,
          RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(
          RecognizerIntent.EXTRA_ENABLE_FORMATTING,
          RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY
        )
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
    )
  }

  /** Called on the capture thread, so it never waits for the recognizer. */
  @Synchronized
  fun hear(audio: ByteArray, count: Int) {
    if (closed) return
    unread += ByteBuffer.wrap(audio.copyOf(count))
    try {
      while (unread.isNotEmpty()) {
        Os.write(pipe[1].fileDescriptor, unread.first())
        if (!unread.first().hasRemaining()) unread.removeFirst()
      }
    } catch (error: ErrnoException) {
      if (error.errno == OsConstants.EAGAIN && unread.size < UNREAD_LIMIT) return
      Log.w("LiveWords", "The recognizer stopped reading", error)
      context.mainExecutor.execute(::end)
    }
  }

  /**
   * Leaves the reading end of the pipe to the garbage collector: a start that waits for the
   * recognizer to connect may still send it, which fails once it is closed.
   */
  fun close() {
    synchronized(this) {
      if (closed) return
      closed = true
      unread.clear()
      pipe[1].close()
    }
    recognizer?.destroy()
  }

  override fun onPartialResults(partialResults: Bundle?) = show(settled + best(partialResults))

  override fun onSegmentResults(segmentResults: Bundle) {
    settled += best(segmentResults)
    show(settled)
  }

  override fun onEndOfSegmentedSession() = end()

  /** Not every recognizer honors a segmented session: this one stopped at a pause. */
  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  override fun onResults(results: Bundle?) {
    settled += best(results)
    show(settled)
    if (!closed) listen()
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  override fun onError(error: Int) {
    val quiet = error == SpeechRecognizer.ERROR_NO_MATCH ||
      error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
    Log.w("LiveWords", "The recognizer stopped with error $error")
    when {
      closed -> Unit
      quiet -> listen()
      else -> end()
    }
  }

  override fun onReadyForSpeech(params: Bundle?) = Unit

  override fun onBeginningOfSpeech() = Unit

  override fun onRmsChanged(rmsdB: Float) = Unit

  override fun onBufferReceived(buffer: ByteArray?) = Unit

  override fun onEndOfSpeech() = Unit

  override fun onEvent(eventType: Int, params: Bundle?) = Unit

  /** Old words that stand still would look as if the watch had stopped listening. */
  private fun end() {
    show("")
    close()
  }

  private fun show(words: String) {
    if (!closed) onWords(words.trim())
  }

  private fun best(results: Bundle?): String {
    val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
    return texts?.firstOrNull()?.trim()?.let { "$it " }.orEmpty()
  }
}
