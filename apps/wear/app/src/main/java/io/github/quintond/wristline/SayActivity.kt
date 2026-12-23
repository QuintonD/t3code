package io.github.quintond.wristline

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Listens as [DictateActivity] does, for the screen that opened it. A recording that this screen
 * does not get stays on home like any other, so nothing that was said is lost.
 */
class SayActivity : DictateActivity() {
  override fun handOver(recording: File) {
    setResult(RESULT_OK, Intent().putExtras(intent).putExtra(RECORDING, recording.path))
  }

  internal companion object {
    const val ASKED = "asked"
    const val RECORDING = "recording"

    /** The result has the recording and [asked], because the screen that asked can be rebuilt. */
    fun intent(context: Context, asked: String): Intent =
      Intent(context, SayActivity::class.java).putExtra(ASKED, asked)
  }
}
