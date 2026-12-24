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

private const val RETRY_MILLIS = 5_000L

/** What home shows. While it is looked at, every environment tells it which threads wait for the user. */
internal class HomeModel(application: Application) : AndroidViewModel(application) {
  var paired by mutableStateOf(emptyList<Pairing>())
    private set

  /** Recordings, each with the thread it replies to, if any. */
  var unsent by mutableStateOf(emptyList<Pair<File, ReplyTo?>>())
    private set

  private var answers by mutableStateOf(emptyMap<String, Reply>())
  private var links = emptyList<Link>()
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
  private val names = Names(application)
  private val main = Handler(Looper.getMainLooper())

  /** Only where this watch knows several. */
  fun computerOf(environmentId: String) = names.of(environmentId, paired)

  fun open() {
    close()
    paired = pairings.all()
    unsent = SendModel.unsent(getApplication()).map { it to ReplyTo.of(it) }
    links = paired.map { Link(it.environmentId) }.onEach(Link::follow)
  }

  fun close() = links.forEach(Link::close)

  /** The connection to one environment. A dead one shows old news until the next [open]. */
  private inner class Link(private val environmentId: String) {
    @Volatile private var client: EnvironmentClient? = null

    @Volatile private var isClosed = false

    fun close() {
      isClosed = true
      client?.close()
    }

    fun follow() {
      thread {
        var isTold = false
        val problem = attempt({ it }) {
          val next = pairings.client(environmentId)
          client = next
          if (isClosed) next.close()
          val shell = next.shell()
          tell(Reply(shell))
          isTold = true
          next.follow(shell.sequence, onSign = {}) {
            shell.apply(it)
            tell(Reply(shell))
          }
        }
        // A connection that was just lost is mostly back before it matters.
        if (problem != null || !isTold) tell(Reply(problem = problem))
        // A refusal does not go away by asking again.
        if (problem == null) main.postDelayed({ if (!isClosed) follow() }, RETRY_MILLIS)
      }
    }

    private fun tell(reply: Reply) = main.post {
      if (!isClosed) answers += environmentId to reply
    }
  }

  /** Without [waiting] the environment did not answer, or refused for the reason in [problem]. */
  private data class Reply(
    val waiting: List<Waiting>? = null,
    val working: List<Working>? = null,
    val isActive: Boolean = false,
    @StringRes val problem: Int? = null
  ) {
    constructor(shell: Shell) : this(
      shell.waiting(),
      shell.working(),
      isActive = shell.waiting().any { !it.isStale() } || shell.busy().isNotEmpty()
    )
  }
}
