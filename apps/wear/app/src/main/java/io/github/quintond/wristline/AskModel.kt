package io.github.quintond.wristline

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File
import kotlin.concurrent.thread

internal sealed interface AskState {
  data object Loading : AskState

  class Failed(@StringRes val problem: Int) : AskState

  /** [refusal] is why the environment did not take the last answer. */
  class Open(val ask: Ask, val refusal: String? = null) : AskState {
    /** The answers to the first of several questions. Null is one that was skipped. */
    var given by mutableStateOf(emptyList<Given?>())
  }

  data object Sending : AskState

  /** The answer may have arrived. The same [answer] is safe to send again. */
  class Unsure(val answer: Answer, @StringRes val problem: Int) : AskState

  class Answered(@StringRes val done: Int) : AskState

  /** Answered or ended. With [isRefusal] the user has just answered it, and that changed nothing. */
  class Closed(val isRefusal: Boolean) : AskState {
    /** The user has closed the screen that said so. */
    var isRead = false
  }
}

/**
 * The [recording] of an answer to the question [asked] that did not get to its end. One that may
 * have arrived is sent again at once if the user [asksToSend].
 */
internal class Unsent(val asked: String, val recording: File, val asksToSend: Boolean)

/** A decision on a request that a notification showed with this [text], which was all of it. */
internal class Tapped(val requestId: String, val text: String, val approves: Boolean)

/**
 * Shows what the thread [subject] waits for, the request [shownId] before any other, and sends the answer,
 * never later than the user asked for. With an [unsent] answer only its own request will do.
 */
internal class AskModel(
  application: Application,
  private val subject: NamedThread,
  private val shownId: String? = null,
  tapped: Tapped? = null,
  private val unsent: Unsent? = null
) : AndroidViewModel(application) {
  var state by mutableStateOf<AskState>(AskState.Loading)
    private set
  private val environmentId = subject.environmentId
  private val threadId = subject.threadId
  private val pairings = Pairings(application)
  val hearing = Hearing(pairings, environmentId)
  private val notices = Notices(application)
  private val main = Handler(Looper.getMainLooper())

  /** Whether the user can see it. */
  private var isOnScreen = false

  init {
    val sent = unsent?.run { ReplyTo.of(recording)?.sent?.let { Answer(it, recording) } }
    when {
      tapped != null -> answer(tapped)
      sent != null -> {
        state = AskState.Unsure(sent, R.string.approval_unconfirmed)
        if (unsent.asksToSend) send(sent)
      }
      else -> load()
    }
  }

  fun load() {
    val only = shownId.takeIf { unsent != null }
    work(AskState.Loading, only) { read(only, isAnswer = false) }
  }

  fun onScreen(isOnScreen: Boolean) {
    this.isOnScreen = isOnScreen
    tellTooLate()
    if (isOnScreen) recheck()
  }

  /**
   * Someone else can have answered while this lay behind other screens. Only that is shown: another
   * request that took its place could get a tap that was meant for this one.
   */
  private fun recheck() {
    val open = state as? AskState.Open ?: return
    val requestId = open.ask.requestId
    thread {
      val next = read(requestId, isAnswer = false)
      main.post { if (state === open && next is AskState.Closed) settle(next, requestId) }
    }
  }

  /** The user is done with what the screen says. */
  fun onRead() {
    (state as? AskState.Closed)?.isRead = true
  }

  /** The next alert can remove a screen that nobody has read, and the user would trust their answer. */
  private fun tellTooLate() {
    val closed = state as? AskState.Closed ?: return
    if (!closed.isRefusal || closed.isRead) return
    if (isOnScreen) {
      notices.clearTooLate(subject)
    } else {
      notices.showTooLate(subject)
    }
  }

  /** Reads the request first. One that says something else by now is shown instead. */
  private fun answer(tapped: Tapped) = work(AskState.Sending, tapped.requestId) {
    val now = read(tapped.requestId)
    val approval = (now as? AskState.Open)?.ask as? Approval
    val isSame = approval?.whole == tapped.text
    if (approval != null && isSame) deliver(Answer(approval, tapped.approves)) else now
  }

  /** Goes to the question after those that were [given], with what was kept for it. */
  fun ask(open: AskState.Open, given: List<Given?>) {
    open.given = given
    val questions = open.ask as? Questions ?: return
    val next = questions.list.getOrNull(given.size)?.let(questions::keyOf)
    // What was just said for it may have come first, on a screen that was rebuilt.
    if (next == hearing.spoken?.asked) return
    unsent?.run { if (asked == next && recording.exists()) hearing.hear(asked, recording) }
  }

  /** Another screen can be sending what was said for it. */
  fun send(answer: Answer) {
    if (state !is AskState.Open && state !is AskState.Unsure) return
    val recordings = answer.recordings
    val claimed = recordings.takeWhile(SendModel::claim)
    if (claimed.size < recordings.size) {
      claimed.forEach(SendModel::release)
      state = AskState.Unsure(answer, R.string.send_elsewhere)
      return
    }
    work(AskState.Sending, answer.requestId, claimed) {
      if (recordings.all(File::exists)) deliver(answer) else AskState.Failed(R.string.send_gone)
    }
  }

  private fun deliver(answer: Answer): AskState =
    attempt({ AskState.Unsure(answer, it ?: R.string.approval_unconfirmed) }) {
      try {
        val client = pairings.client(environmentId)
        answer.mark(isSent = true)
        answer.send(client)
        answer.recordings.forEach {
          it.delete()
          ReplyTo.forget(it)
        }
        AskState.Answered(answer.done)
      } catch (error: AnsweredException) {
        answer.mark(isSent = false)
        read(answer.requestId, error.message)
      }
    }

  /**
   * After a refusal, only the request that was answered is of interest. With [isAnswer] the user
   * answered it just now.
   */
  private fun read(
    requestId: String?,
    refusal: String? = null,
    isAnswer: Boolean = true
  ): AskState =
    attempt({ AskState.Failed(it ?: R.string.send_unreachable) }) {
      val open = try {
        pairings.client(environmentId).asks(threadId)
      } catch (_: ThreadGoneException) {
        emptyList()
      }
      val ask = if (requestId == null) {
        open.find { it.requestId == shownId } ?: open.firstOrNull()
      } else {
        open.find { it.requestId == requestId }
      }
      ask?.let { AskState.Open(it, refusal) } ?: AskState.Closed(isRefusal = isAnswer)
    }

  /**
   * [requestId] is the one it is about, or nothing if about whatever the thread waits for. The
   * [claimed] recordings are free again after it.
   */
  private fun work(
    during: AskState,
    requestId: String? = null,
    claimed: List<File> = emptyList(),
    action: () -> AskState
  ) {
    state = during
    thread {
      val next = action()
      main.post {
        claimed.forEach(SendModel::release)
        settle(next, requestId)
      }
    }
  }

  private fun settle(next: AskState, requestId: String?) {
    state = next
    // What was kept would cover the refusal.
    if (next is AskState.Open && next.refusal == null) ask(next, next.given)
    if (next !is AskState.Answered && next !is AskState.Closed) return
    notices.clear(environmentId, threadId, requestId)
    tellTooLate()
  }
}
