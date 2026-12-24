package io.github.quintond.wristline

import android.content.Context
import android.content.Intent
import java.io.File
import java.io.IOException

/**
 * Listens as [DictateActivity] does, for the screen that opened it. A recording that this screen
 * does not get stays on home, so nothing that was said is lost. There a reply knows its thread.
 */
class SayActivity : DictateActivity() {
  /** From the start, because this app can end at any moment after it. */
  override fun onListen(recording: File) {
    val replyTo = intent.getStringExtra(REPLY_TO)?.let(ReplyTo::of) ?: return
    try {
      // Home clears away what lies beside no recording.
      recording.createNewFile()
      replyTo.save(recording)
    } catch (_: IOException) {
      // Without room for this it is a recording like any other.
    }
  }

  override fun handOver(recording: File) {
    setResult(RESULT_OK, Intent().putExtras(intent).putExtra(RECORDING, recording.path))
  }

  internal companion object {
    const val ASKED = "asked"
    const val RECORDING = "recording"
    private const val REPLY_TO = "replyTo"

    /** The result has the recording and [asked], because the screen that asked can be rebuilt. */
    fun intent(context: Context, asked: String, replyTo: ReplyTo? = null): Intent =
      Intent(context, SayActivity::class.java)
        .putExtra(ASKED, asked)
        .putExtra(REPLY_TO, replyTo?.toString())
  }
}
