package io.github.quintond.wristline

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import kotlin.concurrent.thread

internal sealed interface AskState {
  data object Loading : AskState

  class Failed(@StringRes val problem: Int) : AskState

  /** [refusal] is why the environment did not take the last answer. */
  class Open(val ask: Ask, val refusal: String? = null) : AskState

  data object Sending : AskState

  /** The answer may have arrived. The same [answer] is safe to send again. */
  class Unsure(val answer: Answer, @StringRes val problem: Int) : AskState

  class Answered(@StringRes val done: Int) : AskState

  /** Answered or ended elsewhere. */
  data object Closed : AskState
}

/** Shows what one thread waits for and sends the answer, never later than the user asked for. */
internal class AskModel(
  application: Application,
  private val environmentId: String,
  private val threadId: String
) : AndroidViewModel(application) {
  var state by mutableStateOf<AskState>(AskState.Loading)
    private set
  private val pairings = Pairings(application)
  private val main = Handler(Looper.getMainLooper())

  init {
    load()
  }

  fun load() = work(AskState.Loading) { read() }

  fun send(answer: Answer) {
    if (state !is AskState.Open && state !is AskState.Unsure) return
    work(AskState.Sending) {
      attempt({ AskState.Unsure(answer, it ?: R.string.approval_unconfirmed) }) {
        try {
          answer.send(pairings.client(environmentId))
          AskState.Answered(answer.done)
        } catch (error: AnsweredException) {
          read(answer.requestId, error.message)
        }
      }
    }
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
        open.firstOrNull()
      } else {
        open.find { it.requestId == requestId }
      }
      ask?.let { AskState.Open(it, refusal) } ?: AskState.Closed
    }

  private fun work(during: AskState, action: () -> AskState) {
    state = during
    thread {
      val next = action()
      main.post { state = next }
    }
  }
}
