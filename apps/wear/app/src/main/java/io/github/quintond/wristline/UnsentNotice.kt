package io.github.quintond.wristline

import android.content.Context
import java.io.File

/** What the user sends, and how they get back to it. */
internal sealed interface Outgoing {
  val recording: File?
  val subject: NamedThread?

  /** A recording has only one, also when it is sent as something else the next time. */
  val id: String

  class Message(override val recording: File) : Outgoing {
    override val subject get() = ReplyTo.of(recording)?.subject
    override val id get() = recording.name
  }

  /**
   * To the request [requestId], without a [recording] if it was only tapped. For an approval it
   * holds whether the user [approves].
   */
  class Reply(
    override val subject: NamedThread,
    val requestId: String,
    override val recording: File? = null,
    val approves: Boolean? = null
  ) : Outgoing {
    val key = "${subject.environmentId}/${subject.threadId}/$requestId"
    override val id get() = recording?.name ?: key
  }

  companion object {
    fun of(recording: File): Outgoing = ReplyTo.of(recording)?.run {
      asked?.let { Reply(subject, Questions.requestOf(it), recording) }
    } ?: Message(recording)
  }
}

/**
 * Tells why sending something failed if the user has not seen it: whoever leaves while it is sent
 * would take it for done. Only for the main thread.
 */
internal class UnsentNotice(context: Context, private var outgoing: Outgoing?) {
  private val notices = Notices(context)
  private val underWay = UnderWay(context)
  private var problem: String? = null
  private var isOnScreen = false
  private var isNew = true
  private var mark: String? = null

  /** Another screen may have sent or deleted it since. */
  val isGone get() = outgoing?.recording?.exists() == false

  fun onSend(outgoing: Outgoing) {
    this.outgoing = outgoing
    problem = null
    if (outgoing is Outgoing.Reply) settled -= outgoing.key
    mark = underWay.begin(outgoing)
    notices.clearUnsent(outgoing)
  }

  /** The request is answered or closed, so an earlier try that failed does not matter any more. */
  fun onSettled(request: Outgoing.Reply) {
    problem = null
    settled += request.key
    unmark()
    underWay.forget(request)
    notices.clearUnsent(request)
  }

  /** Without a [problem] it has arrived. */
  fun onEnd(problem: String?) {
    this.problem = problem
    unmark()
    if (problem == null) outgoing?.let(notices::clearUnsent) else tell()
  }

  fun onScreen(isOnScreen: Boolean) {
    if (this.isOnScreen == isOnScreen) return
    this.isOnScreen = isOnScreen
    if (isOnScreen) {
      // The user has seen what it says, and goes on here with the same. What fails later is news.
      front?.takeIf { it.outgoing?.id == outgoing?.id }?.problem = null
      // An older screen that comes back does not show what failed on another one.
      if (isNew || problem != null) outgoing?.let(notices::clearUnsent)
      isNew = false
      problem = null
      front = this
    } else {
      if (front === this) front = null
      tell()
    }
  }

  /** The user is done with what the screen says. */
  fun onRead() {
    problem = null
  }

  fun onDeleted() {
    outgoing?.let(notices::clearUnsent)
  }

  private fun unmark() {
    mark?.let(underWay::end)
    mark = null
  }

  private fun tell() {
    val outgoing = outgoing ?: return
    val problem = problem ?: return
    val isSettled = outgoing is Outgoing.Reply && outgoing.key in settled
    if (!isOnScreen && !isGone && !isSettled) notices.showUnsent(outgoing, problem)
  }

  private companion object {
    /** Another screen can still wait for its own try, or be left only later. */
    val settled = HashSet<String>()

    /** The screen that came up last. Android stops the one below only after that. */
    var front: UnsentNotice? = null
  }
}
