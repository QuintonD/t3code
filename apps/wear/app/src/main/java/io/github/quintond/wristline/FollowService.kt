package io.github.quintond.wristline

import android.app.AlarmManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val CHECK = 1.minutes.inWholeMilliseconds

/** The environment gives a sign of life every 20 seconds. */
private val SILENCE = 50.seconds.inWholeMilliseconds

/** An agent takes a moment to start, and to go on after an answer. */
private val IDLE = 1.minutes.inWholeMilliseconds
private val UNREACHABLE = 30.minutes.inWholeMilliseconds

/** Less than the 6 hours after which Android 15 ends the app. */
private val LIMIT = 5.hours.inWholeMilliseconds

/** The longest that one connection or one look at a request may keep the watch awake. */
private val AWAKE = 1.minutes.inWholeMilliseconds

/**
 * Tells the user when an agent needs them or ends. T3 Code's own alerts cannot reach this app, so
 * it keeps a connection to each environment, but only while an agent on any works or waits.
 */
class FollowService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val links = HashMap<String, Link>()
  private lateinit var notices: Notices
  private var startedAt = 0L
  private var said: String? = null
  private val checks = AlarmManager.OnAlarmListener { check() }

  override fun onBind(intent: Intent?) = null

  override fun onCreate() {
    super.onCreate()
    notices = Notices(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == STOP) {
      stopSelf()
    } else {
      follow(intent?.getStringExtra(ENVIRONMENT), intent?.getStringExtra(THREAD))
    }
    return START_STICKY
  }

  /** The agent of [threadId] may end before the first look at its environment. */
  private fun follow(environmentId: String?, threadId: String?) {
    startedAt = elapsedRealtime()
    said = null
    try {
      say(getString(R.string.following_detail))
    } catch (_: IllegalStateException) {
      // Android can refuse this to an app that it brings back by itself.
      stop(R.string.follow_ended)
      return
    }
    isRunning = true
    notices.clearStopped()
    for (pairing in Pairings(this).all()) {
      val link = links.getOrPut(pairing.environmentId) { Link(pairing) }
      link.liveAt = elapsedRealtime()
      if (threadId != null && link.environmentId == environmentId) link.started += threadId
      link.connect()
    }
    check()
  }

  override fun onTimeout(startId: Int, fgsType: Int) = stop(R.string.follow_limit)

  override fun onDestroy() {
    getSystemService(AlarmManager::class.java).cancel(checks)
    links.values.forEach(Link::close)
    links.clear()
    notices.clearWaiting()
    isRunning = false
    super.onDestroy()
  }

  /**
   * Wakes the watch, because a connection that died sends nothing that would. While the watch lies
   * still for long, Android puts this off until someone picks it up.
   */
  private fun check() {
    val now = elapsedRealtime()
    for (link in links.values.toList()) link.check(now)
    when {
      links.values.all { it.isIdle(now) } -> stopSelf()
      now - startedAt > LIMIT -> stop(R.string.follow_limit)
      else -> {
        val lost = links.values.filter(Link::isLost)
        if (lost.isEmpty()) {
          say(getString(R.string.following_detail))
        } else {
          say(getString(R.string.not_checked, lost.joinToString { it.name }))
        }
        getSystemService(AlarmManager::class.java)
          .setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + CHECK, null, checks, main)
      }
    }
  }

  private fun say(text: String) {
    if (text == said) return
    ServiceCompat.startForeground(
      this,
      Notices.FOLLOWING,
      notices.following(text),
      ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    )
    said = text
  }

  private fun stop(@StringRes reason: Int) {
    notices.showStopped(getString(reason))
    stopSelf()
  }

  private fun <T> awake(action: () -> T): T {
    val lock = getSystemService(PowerManager::class.java)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:follow")
    lock.setReferenceCounted(false)
    lock.acquire(AWAKE)
    return try {
      action()
    } finally {
      lock.release()
    }
  }

  /** The connection to one environment. */
  private inner class Link(pairing: Pairing) {
    val environmentId = pairing.environmentId
    val name = pairing.address.shown()

    /** Threads that the user started here, until their agent was seen at work or done. */
    val started: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When something was last known to need this connection. */
    @Volatile var liveAt = 0L

    @Volatile private var isLive = true

    @Volatile private var heardAt = elapsedRealtime()

    @Volatile private var client: EnvironmentClient? = null

    @Volatile private var isUp = false

    @Volatile private var isClosed = false
    private val shown = HashMap(notices.shown(environmentId))
    private var busy = emptySet<String>()
    private var isConnecting = false

    @Volatile private var upAt = 0L

    fun isIdle(now: Long) = !isLive && now - liveAt > IDLE

    /** A single lost connection is normal, and is back before it matters. */
    val isLost get() = !isUp && elapsedRealtime() - heardAt > SILENCE

    fun connect() {
      if (isConnecting) return
      isConnecting = true
      thread {
        val problem = attempt({ it }) { follow() }
        main.post { onEnd(problem) }
      }
    }

    private fun follow(): Nothing {
      val next = Pairings(this@FollowService).client(environmentId)
      client = next
      if (isClosed) next.close()
      val shell = awake { next.shell().also(::receive) }
      upAt = elapsedRealtime()
      isUp = true
      next.follow(shell.sequence, onSign = { heardAt = elapsedRealtime() }) {
        shell.apply(it)
        receive(shell)
      }
    }

    private fun onEnd(@StringRes problem: Int?) {
      val wasSteady = isUp && elapsedRealtime() - upAt > CHECK
      isConnecting = false
      isUp = false
      when {
        links[environmentId] !== this -> Unit
        // A refusal does not go away by asking again.
        problem != null -> {
          end()
          notices.showStopped("$name: ${getString(problem)}")
          if (links.isEmpty()) stopSelf()
        }
        // Any other waits for the next check, or a computer that hangs up would be asked for ever.
        wasSteady -> connect()
      }
    }

    fun check(now: Long) {
      when {
        now - heardAt > UNREACHABLE -> {
          end()
          notices.showStopped(getString(R.string.not_checked, name))
        }
        !isUp -> connect()
        now - heardAt > SILENCE -> client?.close()
      }
    }

    fun close() {
      synchronized(notices) {
        isClosed = true
        notices.clearWaiting(environmentId)
      }
      client?.close()
    }

    private fun end() {
      links.remove(environmentId)
      close()
    }

    @Synchronized
    private fun receive(shell: Shell) {
      if (isClosed) return
      heardAt = elapsedRealtime()
      val waiting = shell.waiting()
      val works = shell.busy()
      val wasLive = isLive
      isLive = works.isNotEmpty() || waiting.isNotEmpty()
      if (wasLive || isLive) liveAt = heardAt
      for (gone in shown.keys - waiting.map(Waiting::threadId).toSet()) {
        shown.remove(gone)
        notices.clear(environmentId, gone)
      }
      for (next in waiting.filter { shown[it.threadId] != it.requestId }) {
        if (isClosed) return
        shown[next.threadId] = next.requestId
        awake {
          val ask = if (next.isElsewhere) null else askOf(next)
          // Nothing would clear it after the end.
          synchronized(notices) { if (!isClosed) notices.show(next, ask) }
        }
      }
      for (ended in shell.ended(busy + started)) {
        started -= ended.threadId
        awake { notices.show(ended, wordsOf(ended)) }
      }
      started -= works
      busy = works
    }

    private fun askOf(waiting: Waiting) = ask { client ->
      client.asks(waiting.threadId).find { it.requestId == waiting.requestId }
    }

    private fun wordsOf(ended: Ended) = if (ended.hasFailed) {
      ended.error
    } else {
      ask { it.lastWords(ended.threadId, ended.runId) }
    }

    /** With a client of its own, because this one is busy for as long as it follows. */
    private fun <T> ask(question: (EnvironmentClient) -> T?): T? =
      attempt({ null }) { question(Pairings(this@FollowService).client(environmentId)) }
  }

  companion object {
    internal const val STOP = "stop"
    private const val ENVIRONMENT = "environment"
    private const val THREAD = "thread"

    internal var isRunning by mutableStateOf(false)
      private set

    /**
     * Does nothing without the permission to notify, which only a screen can ask for. [threadId]
     * is a thread that was just started.
     */
    fun start(context: Context, environmentId: String? = null, threadId: String? = null) {
      if (!Notices.allowed(context) || Pairings(context).all().isEmpty()) return
      try {
        ContextCompat.startForegroundService(
          context,
          Intent(context, FollowService::class.java)
            .putExtra(ENVIRONMENT, environmentId)
            .putExtra(THREAD, threadId)
        )
      } catch (_: IllegalStateException) {
        // The user left the app before the thread had started.
        if (!isRunning) Notices(context).showStopped(context.getString(R.string.follow_ended))
      }
    }

    internal fun stop(context: Context) {
      context.stopService(Intent(context, FollowService::class.java))
    }
  }
}
