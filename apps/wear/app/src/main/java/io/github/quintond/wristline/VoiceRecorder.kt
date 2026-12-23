package io.github.quintond.wristline

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresPermission
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs

internal const val SAMPLE_RATE = 16_000
private const val BYTES_PER_SECOND = SAMPLE_RATE * 2

/** The longest recording, as docs/user/voice-input.md gives it. */
private const val LIMIT_BYTES = 5 * 60 * BYTES_PER_SECOND

/**
 * Records 16 kHz mono 16-bit PCM straight to [file]. The file has no header to finish, so whatever
 * was written survives the app being killed. A screen that takes over sets [listener].
 */
internal class VoiceRecorder(private val file: File, @Volatile var listener: Listener) {
  interface Listener {
    /**
     * A tenth of a second was captured: the first [count] bytes of [audio], which is used again
     * afterwards. [peak] is its loudest sample, from 0 to 1. Runs on the capture thread.
     */
    fun onAudio(audio: ByteArray, count: Int, seconds: Int, peak: Float)

    /**
     * The microphone is released; [silent] means nothing was heard at all. Runs on the main thread.
     */
    fun onFinished(savedBytes: Long, silent: Boolean, ending: Ending)
  }

  enum class Ending { STOPPED, LIMIT, INTERRUPTED }

  @Volatile var stopping = false
    private set

  /** Set only while it may be stopped from another thread. */
  private var microphone: AudioRecord? = null

  @Volatile private var ending = Ending.STOPPED

  /** Nothing was heard so far. */
  @Volatile var silent = true
    private set

  @RequiresPermission(Manifest.permission.RECORD_AUDIO)
  fun start() {
    thread(name = "voice-recorder") {
      val ending = try {
        capture()
      } catch (error: IOException) {
        interrupted(error)
      } catch (error: IllegalStateException) {
        interrupted(error)
      } catch (error: IllegalArgumentException) {
        interrupted(error)
      } catch (error: UnsupportedOperationException) {
        interrupted(error)
      }
      val savedBytes = file.length()
      if (savedBytes == 0L) file.delete()
      // Read there, because the screen can be replaced until then.
      Handler(Looper.getMainLooper()).post { listener.onFinished(savedBytes, silent, ending) }
    }
  }

  /** Stops the microphone itself too, which ends a read that is waiting on a stalled one. */
  @Synchronized
  fun stop(reason: Ending = Ending.STOPPED) {
    if (!stopping) ending = reason
    stopping = true
    microphone?.stop()
  }

  private fun interrupted(error: Exception): Ending {
    Log.w("VoiceRecorder", "The recording ended early", error)
    return Ending.INTERRUPTED
  }

  @RequiresPermission(Manifest.permission.RECORD_AUDIO)
  private fun capture(): Ending {
    val minimum = AudioRecord.getMinBufferSize(
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    val format = AudioFormat.Builder()
      .setSampleRate(SAMPLE_RATE)
      .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
      .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
      .build()
    val microphone = AudioRecord.Builder()
      .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
      .setAudioFormat(format)
      .setBufferSizeInBytes(maxOf(minimum, BYTES_PER_SECOND))
      // Keeps the microphone ours if a recognizer opens it instead of reading what LiveWords sends.
      .setPrivacySensitive(true)
      .build()
    try {
      microphone.startRecording()
      check(microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
        "The microphone is in use."
      }
      synchronized(this) { this.microphone = microphone }
      return FileOutputStream(file).use { output ->
        copy(microphone, output).also { output.fd.sync() }
      }
    } finally {
      synchronized(this) { this.microphone = null }
      microphone.release()
    }
  }

  private fun copy(microphone: AudioRecord, output: FileOutputStream): Ending {
    val buffer = ByteArray(BYTES_PER_SECOND / 10)
    var total = 0L
    var draining = false
    while (true) {
      if (total >= LIMIT_BYTES) stop(Ending.LIMIT)
      if (stopping && !draining) {
        microphone.stop()
        draining = true
      }
      val mode = if (draining) AudioRecord.READ_NON_BLOCKING else AudioRecord.READ_BLOCKING
      val count = microphone.read(buffer, 0, buffer.size, mode)
      if (count < 0) throw IOException("Reading the microphone failed: $count")
      if (count == 0) {
        if (draining) return ending
        if (!stopping) throw IOException("The microphone stopped supplying audio.")
        continue
      }
      val peak = peak(buffer, count)
      // While a call has the microphone, Android supplies zeros instead of an error.
      if (peak == 0f && microphone.activeRecordingConfiguration?.isClientSilenced == true) {
        stop(Ending.INTERRUPTED)
        return ending
      }
      output.write(buffer, 0, count)
      total += count
      if (peak > 0f) silent = false
      listener.onAudio(buffer, count, (total / BYTES_PER_SECOND).toInt(), peak)
    }
  }
}

private fun peak(buffer: ByteArray, count: Int): Float {
  var peak = 0
  for (i in 0 until count - 1 step 2) {
    val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
    peak = maxOf(peak, abs(sample))
  }
  return peak / 32_768f
}
