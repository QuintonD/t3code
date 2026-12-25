package io.github.quintond.wristline

import android.content.Context
import java.io.File

/**
 * Tells why sending a [recording] failed if the user has not seen it: whoever leaves while it is
 * sent would take it for done. Only for the main thread.
 */
internal class UnsentNotice(context: Context, private var recording: File?) {
  private val notices = Notices(context)
  private var problem: String? = null
  private var isOnScreen = false

  /** Another screen may have sent or deleted it since. */
  val isGone get() = recording?.exists() == false

  fun onSend(recording: File) {
    this.recording = recording
    problem = null
    notices.clearUnsent(recording)
  }

  /** Without a [problem] it has arrived. */
  fun onEnd(problem: String?) {
    this.problem = problem
    if (problem == null) recording?.let(notices::clearUnsent) else tell()
  }

  fun onScreen(isOnScreen: Boolean) {
    if (this.isOnScreen == isOnScreen) return
    this.isOnScreen = isOnScreen
    if (isOnScreen) {
      problem = null
      recording?.let(notices::clearUnsent)
    } else {
      tell()
    }
  }

  /** The user is done with what the screen says. */
  fun onRead() {
    problem = null
  }

  private fun tell() {
    val recording = recording ?: return
    val problem = problem ?: return
    if (!isOnScreen && !isGone) notices.showUnsent(recording, problem)
  }
}
