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

internal sealed interface ThreadState {
  data object Loading : ThreadState

  class Failed(@StringRes val problem: Int) : ThreadState

  /** [refusal] is why the environment did not take the last message. */
  class Open(val glance: Glance, val refusal: String? = null) : ThreadState

  data object Sending : ThreadState

  /** The agent stands still for [ask], and would get the [message] only after that. */
  class Held(val message: FollowUp, val ask: Ask) : ThreadState

  /** The [message] may have arrived unless it [isUnsent]. It is safe to send again. */
  class Unsure(val message: FollowUp, @StringRes val problem: Int, val isUnsent: Boolean) :
    ThreadState

  data object Sent : ThreadState
}

/** Shows one thread in short, and sends what the user says to it. */
internal class ThreadModel(
  application: Application,
  private val environmentId: String,
  private val threadId: String
) : AndroidViewModel(application) {
  var state by mutableStateOf<ThreadState>(ThreadState.Loading)
    private set
  private val pairings = Pairings(application)
  val hearing = Hearing(pairings, environmentId)
  private val main = Handler(Looper.getMainLooper())

  /** Shows what is known already until the new is there. */
  fun load() {
    (state as? ThreadState.Held)?.let(::recheck)
    if (state is ThreadState.Failed) state = ThreadState.Loading
    val before = state
    // A refusal stays until the user has done something about it.
    val isOpen = before is ThreadState.Open && before.refusal == null
    if (!isOpen && before != ThreadState.Loading) return
    thread {
      val next = read()
      main.post { if (state === before) state = next }
    }
  }

  /** The user may have answered what the agent waited for, and then decides about the reply again. */
  private fun recheck(held: ThreadState.Held) = thread {
    val glance = attempt({ null }) { pairings.client(environmentId).glance(threadId) }
      ?: return@thread
    main.post {
      if (state === held) {
        state = if (glance.ask == null) {
          hearing.recall(held.message.words, held.message.recording)
          ThreadState.Open(glance)
        } else {
          ThreadState.Held(held.message, glance.ask)
        }
      }
    }
  }

  fun send(words: String, recording: File) = sendUnlessHeld(FollowUp(threadId, words, recording))

  fun send(unsure: ThreadState.Unsure) =
    if (unsure.isUnsent) sendUnlessHeld(unsure.message) else send(unsure.message)

  /** Whatever the agent waits for. */
  fun send(message: FollowUp) = work { deliver(message) }

  private fun sendUnlessHeld(message: FollowUp) = work { holdFor(message) ?: deliver(message) }

  /** A second tap can come before the screen has changed. */
  private fun work(action: () -> ThreadState) {
    if (state == ThreadState.Sending || state == ThreadState.Sent) return
    state = ThreadState.Sending
    thread {
      val next = action()
      main.post { state = next }
    }
  }

  private fun holdFor(message: FollowUp): ThreadState? =
    attempt({ ThreadState.Unsure(message, it ?: R.string.send_unreachable, isUnsent = true) }) {
      try {
        pairings.client(environmentId).glance(threadId).ask?.let { ThreadState.Held(message, it) }
      } catch (_: ThreadGoneException) {
        ThreadState.Failed(R.string.thread_gone)
      }
    }

  private fun deliver(message: FollowUp): ThreadState =
    attempt({
      ThreadState.Unsure(message, it ?: R.string.approval_unconfirmed, isUnsent = false)
    }) {
      try {
        message.send(pairings.client(environmentId))
        message.recording.delete()
        Notices(getApplication()).clearEnded(environmentId, threadId)
        FollowService.start(getApplication())
        ThreadState.Sent
      } catch (error: AnsweredException) {
        read(error.message)
      }
    }

  private fun read(refusal: String? = null): ThreadState =
    attempt({ ThreadState.Failed(it ?: R.string.send_unreachable) }) {
      try {
        ThreadState.Open(pairings.client(environmentId).glance(threadId), refusal)
      } catch (_: ThreadGoneException) {
        ThreadState.Failed(R.string.thread_gone)
      }
    }
}
