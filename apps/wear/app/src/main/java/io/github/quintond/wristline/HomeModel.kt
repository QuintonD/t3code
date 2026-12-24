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

/** What home shows. Asks every environment which threads wait for the user when it is opened. */
internal class HomeModel(application: Application) : AndroidViewModel(application) {
  var paired by mutableStateOf(emptyList<Pairing>())
    private set
  var unsent by mutableStateOf(emptyList<File>())
    private set

  private var answers by mutableStateOf(emptyMap<String, Reply>())
  private var asked = emptySet<String>()
  val waiting
    get() = paired.flatMap { answers[it.environmentId]?.waiting.orEmpty() }
      .sortedBy(Waiting::isElsewhere)

  val working get() = paired.flatMap { answers[it.environmentId]?.working.orEmpty() }

  /** Whether an agent may need the user soon. */
  val isActive get() = answers.values.any { it.isActive }

  // These two are said, because silence would read as "nothing waits for you".
  val isAsking get() = paired.any { it.environmentId !in answers }
  val failed
    get() = paired.mapNotNull { pairing ->
      answers[pairing.environmentId]?.takeIf { it.waiting == null }?.let { pairing to it.problem }
    }
  private val pairings = Pairings(application)
  private val main = Handler(Looper.getMainLooper())

  fun refresh() {
    paired = pairings.all()
    unsent = SendModel.unsent(getApplication())
    for (id in paired.map(Pairing::environmentId) - asked) {
      asked += id
      thread {
        val answer = attempt({ Reply(null, it) }) { Reply(pairings.client(id).shell()) }
        main.post {
          asked -= id
          answers += id to answer
        }
      }
    }
  }

  /** Without [waiting] the environment did not answer, or refused for the reason in [problem]. */
  private class Reply(shell: Shell?, @StringRes val problem: Int? = null) {
    val waiting = shell?.waiting()
    val working = shell?.working()
    val isActive = waiting.orEmpty().any { !it.isStale() } || !shell?.busy().isNullOrEmpty()
  }
}
