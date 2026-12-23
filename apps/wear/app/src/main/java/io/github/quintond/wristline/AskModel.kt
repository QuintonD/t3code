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

  /** Answered or ended elsewhere. */
  data object Closed : AskState
}

/**
 * What the user said to the question [asked]. Its [words] are missing until they are known, or for
 * the reason in [problem].
 */
internal class Spoken(
  val asked: String,
  val recording: File,
  val words: String? = null,
  @StringRes val problem: Int? = null
)

/** A decision on a request that a notification showed with this [text], which was all of it. */
internal class Tapped(val requestId: String, val text: String, val approves: Boolean)

/**
 * Shows what one thread waits for, the request [shownId] before any other, and sends the answer,
 * never later than the user asked for.
 */
internal class AskModel(
  application: Application,
  private val environmentId: String,
  private val threadId: String,
  private val shownId: String? = null,
  tapped: Tapped? = null
) : AndroidViewModel(application) {
  var state by mutableStateOf<AskState>(AskState.Loading)
    private set
  var spoken by mutableStateOf<Spoken?>(null)
    private set
  private val pairings = Pairings(application)
  private val main = Handler(Looper.getMainLooper())

  init {
    if (tapped == null) load() else answer(tapped)
  }

  fun load() = work(AskState.Loading) { read() }

  /** Reads the request first. One that says something else by now is shown instead. */
  private fun answer(tapped: Tapped) = work(AskState.Sending, tapped.requestId) {
    val now = read(tapped.requestId)
    val approval = (now as? AskState.Open)?.ask as? Approval
    val isSame = approval?.whole == tapped.text
    if (approval != null && isSame) deliver(Answer(approval, tapped.approves)) else now
  }

  fun send(answer: Answer) {
    if (state !is AskState.Open && state !is AskState.Unsure) return
    work(AskState.Sending, answer.requestId) { deliver(answer) }
  }

  private fun deliver(answer: Answer): AskState =
    attempt({ AskState.Unsure(answer, it ?: R.string.approval_unconfirmed) }) {
      try {
        answer.send(pairings.client(environmentId))
        answer.recordings.forEach(File::delete)
        AskState.Answered(answer.done)
      } catch (error: AnsweredException) {
        read(answer.requestId, error.message)
      }
    }

  /** The [recording] stays on home until an answer with its words arrived. */
  fun hear(asked: String, recording: File) {
    val heard = Spoken(asked, recording)
    spoken = heard
    thread {
      val next = attempt({ Spoken(asked, recording, problem = it ?: R.string.send_unfinished) }) {
        val words = pairings.client(environmentId).transcribe(recording).trim()
        if (words.isEmpty()) {
          Spoken(asked, recording, problem = R.string.send_no_words)
        } else {
          Spoken(asked, recording, words)
        }
      }
      main.post { if (spoken === heard) spoken = next }
    }
  }

  fun forgetWords() {
    spoken = null
  }

  /** After a refusal, only the request that was answered is of interest. */
  private fun read(requestId: String? = null, refusal: String? = null): AskState =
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
      ask?.let { AskState.Open(it, refusal) } ?: AskState.Closed
    }

  /** [requestId] is the one it is about, or nothing if about whatever the thread waits for. */
  private fun work(during: AskState, requestId: String? = null, action: () -> AskState) {
    state = during
    thread {
      val next = action()
      main.post { settle(next, requestId) }
    }
  }

  private fun settle(next: AskState, requestId: String?) {
    state = next
    if (next !is AskState.Answered && next != AskState.Closed) return
    Notices(getApplication()).clear(environmentId, threadId, requestId)
  }
}
