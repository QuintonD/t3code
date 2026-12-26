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
import java.io.IOException
import kotlin.concurrent.thread

internal sealed interface AskState {
  data object Loading : AskState

  /**
   * The next try is about the same request, if any, and what the user has just [given] to it, with
   * the [refusal] of that. Then the words of the [answer], if they were known, can go.
   */
  class Failed(
    @StringRes val problem: Int,
    val requestId: String? = null,
    val given: Verdict? = null,
    val refusal: String? = null,
    val answer: Answer? = null
  ) : AskState

  /** [refusal] is why the environment did not take the last answer, which was [tried] in vain. */
  class Open(val ask: Ask, val refusal: String? = null, val tried: Verdict? = null) : AskState {
    /** The answers to the first of several questions. Null is one that was skipped. */
    var given by mutableStateOf(emptyList<Given?>())
  }

  data object Sending : AskState

  /** The answer may have arrived. The same [answer] is safe to send again. */
  class Unsure(val answer: Answer, @StringRes val problem: Int) : AskState

  class Answered(@StringRes val done: Int) : AskState

  /**
   * Answered or ended, as [text] says. The user has just answered the request [refusedId], if any,
   * and nobody can say that this counted.
   */
  class Closed(@StringRes val text: Int, val refusedId: String? = null) : AskState {
    /** The user has closed the screen that said so, or come back to it. */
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
 * Shows what the thread [subject] waits for, or only the request [shownId] if the user was told of
 * that one, and sends the answer, never later than the user asked for.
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
  private val notice = UnsentNotice(
    application,
    shownId?.let { Outgoing.Reply(subject, it, unsent?.recording) }
  )
  private val main = Handler(Looper.getMainLooper())

  /** Whether the user can see it. */
  private var isOnScreen = false

  init {
    val sent = unsent?.run {
      ReplyTo.of(recording)?.takeIf { it.asked == asked }?.sent?.let { Answer(it, recording) }
    }
    when {
      tapped != null -> answer(tapped)
      sent != null -> {
        state = AskState.Unsure(sent, R.string.approval_unconfirmed)
        if (unsent.asksToSend) send(sent)
      }
      else -> work(AskState.Loading, shownId) { read(shownId) }
    }
  }

  /** Only once for two taps: a second one would not know any more which request it is about. */
  fun retry() {
    val failed = state as? AskState.Failed ?: return
    val claimed = failed.answer?.recordings.orEmpty().filter(SendModel::claim)
    val again = {
      val next = read(failed.requestId, failed.refusal, failed.given, failed.answer)
      if (next is AskState.Answered) forget(claimed)
      next
    }
    if (failed.requestId == null || failed.given == null) {
      work(AskState.Loading, failed.requestId, claimed, action = again)
    } else {
      // Whoever leaves now may think that this sends the answer.
      finishUnseen(AskState.Loading, failed.requestId, failed.given, claimed, again)
    }
  }

  /** Its words have counted. One that may have arrived as a reply as well keeps its note. */
  private fun forget(recordings: List<File>) =
    recordings.filter { ReplyTo.of(it)?.sent == null }.forEach(::discard)

  fun onScreen(isOnScreen: Boolean) {
    val isBack = isOnScreen && !this.isOnScreen
    this.isOnScreen = isOnScreen
    notice.onScreen(isOnScreen)
    tellTooLate()
    if (isOnScreen) recheck()
    // Whoever comes back to it reads it now. Told again, it would buzz each time the wrist drops.
    if (isBack) (state as? AskState.Closed)?.isRead = true
  }

  /**
   * Someone else can have answered while this lay behind other screens. Only that is shown: another
   * request that took its place could get a tap that was meant for this one.
   */
  private fun recheck() {
    val open = state as? AskState.Open ?: return
    val requestId = open.ask.requestId
    thread {
      val next = read(requestId, given = open.tried)
      val isOver = next is AskState.Closed || next is AskState.Answered
      main.post { if (state === open && isOver) settle(next, requestId) }
    }
  }

  /** The user is done with what the screen says. */
  fun onRead() {
    notice.onRead()
    (state as? AskState.Closed)?.isRead = true
  }

  /** The next alert can remove a screen that nobody has read, and the user would trust their answer. */
  private fun tellTooLate() {
    val closed = state as? AskState.Closed ?: return
    if (closed.refusedId == null || closed.isRead) return
    if (isOnScreen) {
      notices.clearTooLate(subject, closed.refusedId)
    } else {
      notices.showTooLate(subject, closed.refusedId, closed.text)
    }
  }

  /** Reads the request first. One that says something else by now is shown instead. */
  private fun answer(tapped: Tapped) {
    val given = Verdict(tapped.approves)
    finishUnseen(AskState.Sending, tapped.requestId, given) {
      val now = read(tapped.requestId, given = given)
      val approval = (now as? AskState.Open)?.ask as? Approval
      val isSame = approval?.whole == tapped.text
      if (approval != null && isSame) deliver(Answer(approval, tapped.approves)) else now
    }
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
    finishUnseen(AskState.Sending, answer.requestId, answer.verdict, claimed) {
      when {
        !recordings.all(File::exists) ->
          AskState.Failed(R.string.send_gone, answer.requestId, answer.verdict)
        // Then the request is closed.
        recordings.any(::isReply) -> read(answer.requestId, given = answer.verdict, answer = answer)
          .also { if (it is AskState.Answered) forget(recordings) }
        else -> deliver(answer)
      }
    }
  }

  /** Another screen can have seen that the question is closed, see [keepForThread]. */
  private fun isReply(recording: File) = ReplyTo.of(recording)?.run { asked == null } ?: false

  /**
   * An earlier one with the same recording may have arrived. Then it goes first, or its words would
   * be offered again as never sent. While the request is open, the user has replaced it.
   */
  private fun deliver(answer: Answer): AskState {
    val earlier = answer.sentBefore() ?: return deliver(answer, first = answer)
    return when (val now = read(answer.requestId)) {
      is AskState.Open -> deliver(answer, first = answer)
      is AskState.Failed -> AskState.Unsure(answer, now.problem)
      else -> deliver(answer, first = earlier)
    }
  }

  private fun deliver(answer: Answer, first: Answer): AskState =
    attempt({ AskState.Unsure(answer, it ?: R.string.approval_unconfirmed) }) {
      val next = try {
        val client = pairings.client(environmentId)
        first.mark(isSent = true)
        first.send(client)
        first.forget()
        outcome(answer.requestId, first.verdict, answer.verdict)
      } catch (error: AnsweredException) {
        first.mark(isSent = false)
        read(answer.requestId, error.message, answer.verdict, answer)
      }
      if (next is AskState.Answered) answer.forget()
      next
    }

  /** The user has just [given] something, and [counted] is what the environment took. */
  private fun outcome(requestId: String?, counted: Verdict, given: Verdict) =
    if (counted == given) {
      AskState.Answered(counted.done)
    } else {
      AskState.Closed(counted.instead, requestId)
    }

  /**
   * After a refusal, only the request that was answered is of interest. The user has just [given]
   * something to it. It can be closed because of that: the confirmation of the first try can have
   * been lost, or a second tap can overtake it.
   */
  private fun read(
    requestId: String?,
    refusal: String? = null,
    given: Verdict? = null,
    answer: Answer? = null
  ): AskState =
    attempt({
      AskState.Failed(it ?: R.string.send_unreachable, requestId, given, refusal, answer)
    }) {
      val requests = pairings.client(environmentId).requestsLeft(threadId)
      val ask = requests.open.find { requestId == null || it.requestId == requestId }
      val known = requestId?.let(requests::verdictOf)
      when {
        ask != null -> AskState.Open(ask, refusal, given)
        // Whoever comes from the news that their answer may have arrived wants to know what counted.
        given == null -> AskState.Closed(known?.already ?: R.string.approval_closed)
        known == null -> AskState.Closed(R.string.approval_closed, requestId)
        else -> outcome(requestId, known, given)
      }
    }

  /** As [work], for what the user has answered. It goes on when they leave, and then tells a failure. */
  private fun finishUnseen(
    during: AskState,
    requestId: String,
    given: Verdict,
    claimed: List<File> = emptyList(),
    action: () -> AskState
  ) {
    notice.onSend(Outgoing.Reply(subject, requestId, claimed.firstOrNull(), given.approves))
    FollowService.beginSend(getApplication())
    val onEnd = { next: AskState ->
      problemOf(next)?.let(notice::onEnd)
      FollowService.endSend(getApplication())
    }
    work(during, requestId, claimed, onEnd, action)
  }

  /** Why the answer did not count or may not have. [tellTooLate] does so for one that is closed. */
  private fun problemOf(state: AskState): String? {
    val app = getApplication<Application>()
    return when (state) {
      is AskState.Unsure -> app.getString(state.problem)
      is AskState.Failed ->
        state.refusal?.let { app.getString(R.string.send_answered, it) }
          ?: app.getString(state.problem)
      is AskState.Open ->
        state.refusal?.let { app.getString(R.string.send_answered, it) } ?: app.getString(
          if (state.ask is Questions) R.string.has_question else R.string.needs_approval
        )
      else -> null
    }
  }

  /**
   * [requestId] is the one it is about, or nothing if about whatever the thread waits for. The
   * [claimed] recordings are free again after it.
   */
  private fun work(
    during: AskState,
    requestId: String? = null,
    claimed: List<File> = emptyList(),
    onEnd: (AskState) -> Unit = {},
    action: () -> AskState
  ) {
    state = during
    thread {
      val next = action()
      main.post {
        claimed.forEach(SendModel::release)
        settle(next, requestId)
        onEnd(next)
      }
    }
  }

  private fun settle(next: AskState, requestId: String?) {
    state = next
    // What was kept would cover the refusal.
    if (next is AskState.Open && next.refusal == null) ask(next, next.given)
    if (next !is AskState.Answered && next !is AskState.Closed) return
    notices.clear(environmentId, threadId, requestId)
    requestId?.let { notice.onSettled(Outgoing.Reply(subject, it)) }
    tellTooLate()
    requestId?.let(::keepForThread)
  }

  /**
   * What else was said to the request [closedId] can no longer answer it, but still go to the thread.
   * One that may have arrived is left to its next try, which finds out whether it counted.
   */
  private fun keepForThread(closedId: String) {
    for (recording in SendModel.unsent(getApplication()).filter(SendModel::claim)) {
      val replyTo = ReplyTo.of(recording)?.takeIf { it.isFor(environmentId, closedId) }
      try {
        if (replyTo?.sent == null) replyTo?.withoutQuestion()?.save(recording)
      } catch (_: IOException) {
        // Without room for this it says once more that the question is closed.
      }
      SendModel.release(recording)
    }
  }
}
