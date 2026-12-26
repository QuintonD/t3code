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

  /** The recording was sent or deleted meanwhile, on another screen. */
  data object Gone : ThreadState
}

/**
 * Shows one thread in short, and sends what the user says to it. [unsent] is a reply that did not
 * get to its end on an earlier screen. One that may have arrived is sent again at once if the user
 * [asksToSend].
 */
internal class ThreadModel(
  application: Application,
  private val environmentId: String,
  private val threadId: String,
  unsent: File? = null,
  asksToSend: Boolean = true
) : AndroidViewModel(application) {
  var state by mutableStateOf<ThreadState>(ThreadState.Loading)
    private set
  private val pairings = Pairings(application)
  val hearing = Hearing(pairings, environmentId)
  private val main = Handler(Looper.getMainLooper())

  /** Why the environment did not take the last message. It stays until the user sends another. */
  @Volatile private var refusal: String? = null

  /** What starts the alerts about the reply, once it has arrived. */
  @Volatile private var followReply: (() -> Unit)? = null

  private val notice = UnsentNotice(application, unsent?.let(Outgoing::Message))
  private var looks = 0

  /** The newest look at a held reply that the environment answered. */
  private var answeredLook = 0

  init {
    unsent?.takeIf(File::exists)?.let { resume(it, asksToSend) }
  }

  private fun resume(recording: File, asksToSend: Boolean) {
    val sent = ReplyTo.of(recording)?.sent
    if (sent == null) {
      hearing.hear(asked = "", recording)
      return
    }
    val message = FollowUp(sent, recording)
    state = ThreadState.Unsure(message, R.string.approval_unconfirmed, isUnsent = false)
    if (asksToSend) send(message)
  }

  fun onScreen(isOnScreen: Boolean) {
    notice.onScreen(isOnScreen)
    if (!isOnScreen) return
    if (notice.isGone) forgetUnsent()
    load()
  }

  fun onRead() = notice.onRead()

  /** The agent can have ended before the user allowed the alerts, so they must know the reply. */
  fun follow() {
    followReply?.invoke()
  }

  /** Another screen has sent or deleted it, and what is said of it here is no longer true. */
  private fun forgetUnsent() {
    if (refusal == null && state !is ThreadState.Unsure && state !is ThreadState.Held) return
    refusal = null
    state = ThreadState.Loading
  }

  private fun problemOf(state: ThreadState): String? {
    val app = getApplication<Application>()
    // The thread may be unreadable after it.
    refusal?.let { return app.getString(R.string.send_answered, it) }
    return when (state) {
      is ThreadState.Unsure -> app.getString(state.problem)
      is ThreadState.Held -> app.getString(R.string.reply_unsent)
      is ThreadState.Failed -> app.getString(state.problem)
      else -> null
    }
  }

  /** Shows what is known already until the new is there. */
  fun load() {
    (state as? ThreadState.Held)?.let(::recheck)
    if (state is ThreadState.Failed) {
      notice.onRead()
      state = ThreadState.Loading
    }
    val before = state
    if (before !is ThreadState.Open && before != ThreadState.Loading) return
    val look = ++looks
    thread {
      val next = read()
      // An older look can end first, with a request that is closed by now.
      main.post { if (look == looks && state === before) state = next }
    }
  }

  /** The user may have answered what the agent waited for, and then decides about the reply again. */
  private fun recheck(held: ThreadState.Held) {
    val look = ++looks
    thread {
      val glance = attempt({ null }) { pairings.client(environmentId).glance(threadId) }
        ?: return@thread
      main.post {
        // The newest can fail, and then an older one still tells more than none.
        val isHeld = (state as? ThreadState.Held)?.message === held.message
        if (look < answeredLook || !isHeld) return@post
        answeredLook = look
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
  fun send(message: FollowUp) = work(message, ::deliver)

  private fun sendUnlessHeld(message: FollowUp) = work(message) { holdFor(it) ?: deliver(it) }

  /** A second tap can come before the screen has changed, and another screen can send the same. */
  private fun work(message: FollowUp, action: (FollowUp) -> ThreadState) {
    if (state == ThreadState.Sending || state == ThreadState.Sent) return
    val recording = message.recording
    if (!SendModel.claim(recording)) {
      state = ThreadState.Unsure(message, R.string.send_elsewhere, isUnsent = true)
      return
    }
    state = ThreadState.Sending
    refusal = null
    notice.onSend(Outgoing.Message(recording))
    FollowService.beginSend(getApplication())
    thread {
      // One that may have arrived goes first, because the environment knows only its own IDs.
      val sent = ReplyTo.of(recording)?.sent?.let { FollowUp(it, recording) }
      val next = if (recording.exists()) action(sent ?: message) else ThreadState.Gone
      main.post {
        SendModel.release(recording)
        state = next
        notice.onEnd(problemOf(next))
        FollowService.endSend(getApplication())
      }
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
      val replyTo = ReplyTo.of(message.recording)
      try {
        val client = pairings.client(environmentId)
        replyTo?.with(message.command)?.save(message.recording)
        val sequence = message.send(client)
        discard(message.recording)
        followReply = {
          FollowService.start(getApplication(), environmentId, threadId, sequence)
        }
        follow()
        ThreadState.Sent
      } catch (error: AnsweredException) {
        // The environment can repeat its answer to the same message for good.
        replyTo?.with(sent = null)?.save(message.recording)
        refusal = error.message
        read()
      }
    }

  private fun read(): ThreadState =
    attempt({ ThreadState.Failed(it ?: R.string.send_unreachable) }) {
      try {
        ThreadState.Open(pairings.client(environmentId).glance(threadId), refusal)
      } catch (_: ThreadGoneException) {
        ThreadState.Failed(R.string.thread_gone)
      }
    }
}
