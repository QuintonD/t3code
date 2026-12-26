package io.github.quintond.wristline

import android.app.AlarmManager
import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.core.content.edit
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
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

/** After long sleep of the watch the first tries can fail because it has no network yet. */
private const val TRIES = 5

/** Between two tries to reach a computer that is most likely switched off. */
private val AWAY_PAUSE = 5.minutes.inWholeMilliseconds

/** Less than the 6 hours after which Android 15 ends the app. */
private val LIMIT = 5.hours.inWholeMilliseconds

/** The longest that one connection or one look at a request may keep the watch awake. */
private val AWAKE = 1.minutes.inWholeMilliseconds

/** Enough for all but a very slow upload, which then goes on only while the watch is awake. */
private val SENDING = 15.minutes.inWholeMilliseconds

/**
 * Tells the user when an agent needs them or ends. T3 Code's own alerts cannot reach this app, so
 * it keeps a connection to each environment, but only while an agent on any works or waits.
 *
 * It also runs while the app sends something. Android freezes an app without a service seconds after
 * the user leaves it, and cuts its connections.
 */
class FollowService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val links = HashMap<String, Link>()
  private lateinit var notices: Notices
  private var startedAt = 0L
  private var said: String? = null
  private val checks = AlarmManager.OnAlarmListener { check() }

  private val prefs by lazy { getSharedPreferences("follow", MODE_PRIVATE) }

  /** On disk, because Android brings this back without a word of what it did before. */
  private var hasFollowed
    get() = prefs.getBoolean(FOLLOWED, false)
    set(value) = prefs.edit { putBoolean(FOLLOWED, value) }

  /**
   * The threads whose end is still to be told, by environment. On disk, because an agent can end
   * after Android killed this and before it brings it back.
   */
  private val untold by lazy { untoldIn(this) }

  private val sendLock by lazy { lock("send") }

  /** Nothing can be read while the watch is locked, because the key of the sign-in is too. */
  private val unlocks = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (!isRunning) return
      links.values.forEach(Link::retry)
      check()
    }
  }

  override fun onBind(intent: Intent?) = null

  override fun onCreate() {
    super.onCreate()
    notices = Notices(this)
    // Of a service that Android killed.
    notices.clearAway()
    UnderWay(this).tellCutOff()
    ContextCompat.registerReceiver(
      this,
      unlocks,
      IntentFilter(Intent.ACTION_USER_PRESENT),
      // The lock screen sends it, which is another app to Android. No ordinary app may.
      ContextCompat.RECEIVER_EXPORTED
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when {
      // Android ended the app while it only sent, which onCreate has told.
      intent == null && !hasFollowed -> stopSelf(startId)
      intent?.action == STOP -> end()
      intent?.action == SEND -> hold(startId)
      intent?.action == FORGET -> forget(intent.getStringExtra(ENVIRONMENT))
      else -> {
        // Since an earlier start that Android never brought back, all of it is old.
        if (intent != null && !isRunning) untold.edit { clear() }
        follow(
          intent?.getStringExtra(ENVIRONMENT),
          intent?.getStringExtra(THREAD),
          intent?.getLongExtra(SEQUENCE, 0) ?: 0
        )
      }
    }
    hasFollowed = isRunning
    return if (isRunning || sends > 0) START_STICKY else START_NOT_STICKY
  }

  /** Keeps the app and the watch going until nothing is being sent any more. */
  private fun hold(startId: Int) {
    val isHeld = isRunning || showSending()
    if (isHeld && sends > 0) {
      sendLock.acquire(SENDING)
      return
    }
    if (sendLock.isHeld) sendLock.release()
    // Not if the next one has begun already.
    if (!isRunning) stopSelf(startId)
  }

  /** Without it Android may cut the sending off once the user leaves, but the recording stays. */
  private fun showSending() = try {
    show(getString(R.string.sending), notices::sending)
    true
  } catch (_: IllegalStateException) {
    false
  }

  /** The agent of [threadId] may end before the first look at its environment. */
  private fun follow(environmentId: String?, threadId: String?, sequence: Long) {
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
    // What the user does on one computer says nothing of the others, and one may be switched off.
    val (meant, others) = Pairings(this).all()
      .map { links.getOrPut(it.environmentId) { Link(it) } }
      .partition { environmentId == null || environmentId == it.environmentId }
    // One that never told of an earlier reply stays named until it answers.
    notices.clearStopped(except = others.map(Link::missed).toSet())
    for (link in meant) link.renew(threadId, sequence)
    for (link in meant + others) link.connect()
    check()
  }

  /** Android ends the app if this then goes on, even to send. */
  override fun onTimeout(startId: Int, fgsType: Int) {
    if (isRunning) notices.showStopped(getString(R.string.follow_limit))
    stopSelf()
  }

  override fun onDestroy() {
    unregisterReceiver(unlocks)
    unfollow()
    if (sendLock.isHeld) sendLock.release()
    isUp = false
    super.onDestroy()
  }

  private fun unfollow() {
    getSystemService(AlarmManager::class.java).cancel(checks)
    links.values.forEach(Link::close)
    links.clear()
    untold.edit { clear() }
    notices.clearWaiting()
    isRunning = false
    hasFollowed = false
  }

  private fun forget(environmentId: String?) {
    links.remove(environmentId)?.close()
    if (links.isEmpty()) end() else check()
  }

  /** Ends the alerts, but not what is being sent. */
  private fun end() {
    unfollow()
    if (sends == 0 || !showSending()) stopSelf()
  }

  /**
   * Wakes the watch, because a connection that died sends nothing that would. While the watch lies
   * still for long, Android puts this off until someone picks it up.
   */
  private fun check() {
    val now = elapsedRealtime()
    for (link in links.values) link.check(now)
    when {
      endsIdle(now) -> Unit
      // One that only waits for a last look ends right after it, without a word.
      !isIdle(now) && now - startedAt > LIMIT -> stop(R.string.follow_limit)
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

  /** Whether no computer needs this. */
  private fun isIdle(now: Long) = sends == 0 && links.values.all { it.isIdle(now) }

  /** Ends this once no computer needs it, and names those whose agents may still be at work. */
  private fun endsIdle(now: Long): Boolean {
    if (!isIdle(now) || links.values.any(Link::isLooking)) return false
    for (link in links.values.filter(Link::isMissed)) notices.showStopped(link.missed)
    stopSelf()
    return true
  }

  private fun say(text: String) = show(text) { notices.following(text) }

  private fun show(text: String, notice: () -> Notification) {
    if (text == said) return
    ServiceCompat.startForeground(
      this,
      Notices.FOLLOWING,
      notice(),
      ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    )
    said = text
    isUp = true
  }

  private fun stop(@StringRes reason: Int) {
    notices.showStopped(getString(reason))
    end()
  }

  private fun lock(name: String) = getSystemService(PowerManager::class.java)
    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:$name")
    .apply { setReferenceCounted(false) }

  private fun <T> awake(action: () -> T): T {
    val lock = lock("follow")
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
    val missed = getString(R.string.not_checked, name)

    /** When something was last known to need this connection. */
    @Volatile private var liveAt = 0L

    @Volatile private var isLive = false

    @Volatile private var heardAt = elapsedRealtime()

    /** Whether it gave a sign of life since the user last wanted alerts of it, if ever. */
    @Volatile private var hasAnswered = true

    @Volatile private var client: EnvironmentClient? = null

    @Volatile private var isUp = false

    @Volatile private var isClosed = false
    private val shown = HashMap(notices.shown(environmentId))
    private val bare = notices.bare(environmentId)

    /** The alerts that lack what is asked, because it could not be read, by thread. */
    private val unread = HashMap<String, Waiting>()

    /**
     * Threads that the user wrote to here, until their agent was seen at work or done,
     * each with the change that did it: before that they still show how an earlier run ended.
     */
    private val started = HashMap<String, Long>()

    /** What was still to be told when Android killed this, until the first look. */
    private var cutOff = untold.getStringSet(environmentId, null).orEmpty()

    /** The failed answers whose thread was read, with what it waited for then. */
    private val checked = HashMap<String, String>()

    /** The runs whose end was told. */
    private val told = HashSet<String>()

    /**
     * What was long there at the first look, or when the thread that it is in came back: no news,
     * and no reason to stay connected.
     */
    private var stale = emptySet<String>()
    private var heard: Shell? = null

    /** When a thread that was put off comes back, of which nobody sends word. */
    @Volatile private var wakesAt: Instant? = null
    private var busy = emptySet<String>()
    private var isConnecting = false
    private var isCompleting = false
    private var isAgain = false
    private var triedAt = 0L
    private var failures = 0

    /** When to read again what could not be read, and how long to wait after that. */
    @Volatile private var readAt = 0L

    @Volatile private var pause = CHECK

    /** How many failed answers it is asked about right now. */
    private val settling = AtomicInteger()

    /** It has not answered for so long that it alone is no reason to go on. */
    @Volatile private var isAway = false

    @Volatile private var upAt = 0L

    /** A connection that has been silent since the user asked may be dead, and hide a new thread. */
    private val isNeeded get() = isLive || !hasAnswered

    /** Nobody would take back the news of a failed answer after the end. */
    val isLooking get() = isCompleting || settling.get() > 0

    fun isIdle(now: Long) = (!isNeeded || isAway) && now - liveAt > IDLE

    /** An agent there may need the user or end without anyone here hearing of it. */
    val isMissed get() = isAway && isNeeded

    /** A single lost connection is normal, and is back before it matters. */
    val isLost get() = !isUp && elapsedRealtime() - heardAt > SILENCE

    /** The user wants alerts of this computer from now on, and may have written to [threadId]. */
    fun renew(threadId: String?, sequence: Long) {
      liveAt = elapsedRealtime()
      hasAnswered = false
      if (isAway) {
        isAway = false
        heardAt = liveAt
        failures = 0
        notices.clearAway(name)
      }
      thread { expect(threadId, sequence) }
    }

    /** The agent of [threadId] may have ended before this service was told of it. */
    @Synchronized
    private fun expect(threadId: String?, sequence: Long) {
      if (isClosed) return
      if (threadId != null) {
        started[threadId] = sequence
        keepUntold()
      }
      if (isUp) heard?.let(::look)
      // Until it answers, nobody knows whether the thread still works.
      if (!isUp && threadId != null) isLive = true
    }

    /** Does now what waits for a later check. */
    fun retry() {
      readAt = 0L
      pause = CHECK
      // The one under way may have failed already.
      isAgain = isCompleting
      connect()
    }

    fun connect() {
      if (isConnecting) return
      isConnecting = true
      triedAt = elapsedRealtime()
      thread {
        val problem = attempt({ it }) { follow() }
        main.post { onEnd(problem) }
      }
    }

    private fun follow(): Nothing {
      val next = Pairings(this@FollowService).client(environmentId)
      client = next
      if (isClosed) next.close()
      val shell = awake { next.shell().also(::begin) }
      main.post(::complete)
      next.follow(shell.sequence, onSign = ::hear) {
        synchronized(this) { shell.apply(it) }
        receive(shell)
      }
    }

    private fun hear() {
      heardAt = elapsedRealtime()
      hasAnswered = true
    }

    @Synchronized
    private fun begin(shell: Shell) {
      // What could not be read then may be readable now.
      checked.clear()
      if (heard == null) {
        val waiting = shell.waiting().associateBy(Waiting::threadId)
        stale = waiting.values.filter(::isOld).map(Waiting::requestId).toSet()
        unread += waiting.filter { (id, it) -> id in bare && shown[id] == it.requestId }
      }
      receive(shell)
      synchronized(notices) { if (!isClosed) notices.clearStopped(missed) }
      upAt = elapsedRealtime()
      isUp = true
    }

    private fun onEnd(@StringRes problem: Int?) {
      val wasSteady = isUp && elapsedRealtime() - upAt > CHECK
      failures = if (isUp) 0 else failures + 1
      isConnecting = false
      isUp = false
      when {
        links[environmentId] !== this -> Unit
        // A refusal does not go away by asking again.
        problem != null -> {
          end()
          if (isPaired()) notices.showStopped("$name: ${getString(problem)}")
          if (links.isEmpty()) this@FollowService.end()
        }
        // Any other waits for the next check, or a computer that hangs up would be asked for ever.
        wasSteady -> connect()
        !isAway && failures >= TRIES && elapsedRealtime() - heardAt > UNREACHABLE -> {
          isAway = true
          if (!endsIdle(elapsedRealtime()) && isNeeded) notices.showAway(name)
        }
      }
    }

    fun check(now: Long) {
      when {
        !isUp -> if (!isAway || now - triedAt > AWAY_PAUSE) connect()
        now - heardAt > SILENCE -> client?.close()
        else -> {
          complete()
          if (wakesAt?.isAfter(Instant.now()) == false) {
            wakesAt = null
            // What it needs may be all that is left to follow.
            liveAt = now
            thread { lookAgain() }
          }
        }
      }
    }

    @Synchronized
    private fun lookAgain() {
      if (!isClosed) heard?.let(::look)
    }

    /** Adds to the alerts what could not be read before. */
    private fun complete() {
      if (isCompleting) return
      isCompleting = true
      val isDue = elapsedRealtime() >= readAt
      thread {
        val late = synchronized(this) {
          // An answer can fail after the last word about its request.
          if (!isClosed) heard?.let(::settleUnsent)
          if (isDue) unread.values.toList() else emptyList()
        }
        for (waiting in late) awake { read(waiting)?.let { fill(waiting, it.ask) } }
        main.post { onCompleted(wasNeeded = late.isNotEmpty()) }
      }
    }

    private fun onCompleted(wasNeeded: Boolean) {
      isCompleting = false
      if (isAgain) {
        isAgain = false
        complete()
      } else if (wasNeeded) {
        // Some may never be readable.
        readAt = elapsedRealtime() + pause
        pause = minOf(pause * 2, UNREACHABLE)
      }
      onLooked()
    }

    /** The last check may have waited for this. */
    private fun onLooked() {
      if (links[environmentId] === this) endsIdle(elapsedRealtime())
    }

    @Synchronized
    private fun fill(waiting: Waiting, ask: Ask?) {
      if (!unread.remove(waiting.threadId, waiting)) return
      synchronized(notices) {
        // The user may have dismissed it.
        val isShown = notices.shown(environmentId)[waiting.threadId] == waiting.requestId
        if (isShown && !isClosed) notices.show(waiting, ask, isUpdate = true)
      }
    }

    fun close() {
      synchronized(notices) {
        isClosed = true
        untold.edit { remove(environmentId) }
        notices.clearWaiting(environmentId)
        notices.clearAway(name)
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
      hear()
      if (isAway) {
        isAway = false
        notices.clearAway(name)
      }
      heard = shell
      look(shell)
    }

    private fun isOld(waiting: Waiting) =
      waiting.isStale() && shown[waiting.threadId] != waiting.requestId

    private fun news(open: List<Waiting>, works: Set<String>): List<Waiting> {
      stale += open.filter { it.wasPutOff && isOld(it) }.map(Waiting::requestId)
      // An agent at work there may stand still for it.
      stale -= open.filter { it.threadId in works }.map(Waiting::requestId).toSet()
      return open.filter { it.requestId !in stale }
    }

    private fun look(shell: Shell) {
      wakesAt = shell.nextWake()
      val works = shell.busy()
      val waiting = news(shell.waiting(), works)
      val wasLive = isLive
      isLive = shell.isActive() || waiting.isNotEmpty()
      if (wasLive || isLive) liveAt = elapsedRealtime()
      (shown.keys - waiting.map(Waiting::threadId).toSet()).forEach(::onClosed)
      settleUnsent(shell)
      for (next in waiting.filter { shown[it.threadId] != it.requestId }) {
        if (isClosed) return
        shown[next.threadId] = next.requestId
        unread.remove(next.threadId)
        awake {
          val read = if (next.isElsewhere) Read(null) else read(next)
          if (read == null) {
            unread[next.threadId] = next
            readAt = 0L
            pause = CHECK
          }
          // Nothing would clear it after the end.
          synchronized(notices) { if (!isClosed) notices.show(next, read?.ask) }
        }
      }
      val expected = started.filter { (id, sequence) -> shell.knows(id, sequence) }.keys
      for (ended in shell.ended(busy + expected + cutOff)) {
        started -= ended.threadId
        val isNew = told.add("${ended.threadId}/${ended.runId}")
        if (isNew || ended.threadId in busy) awake { tell(ended) }
        // Reading the words of the next one can take long enough for another kill.
        busy -= ended.threadId
        cutOff -= ended.threadId
        keepUntold()
      }
      started -= works
      // What is shown of an earlier run is no longer true.
      for (threadId in works - busy) notices.clearEnded(environmentId, threadId)
      busy = works
      cutOff = emptySet()
      keepUntold()
    }

    /** Without the changes in [started]: a first look after a kill is newer than all of them. */
    private fun keepUntold() = synchronized(notices) {
      if (!isClosed) untold.edit { putStringSet(environmentId, busy + started.keys + cutOff) }
    }

    private fun onClosed(threadId: String) {
      shown.remove(threadId)
      unread.remove(threadId)
      notices.clear(environmentId, threadId)
    }

    /**
     * An answer that failed does not matter any more once its request is closed. The list names
     * only one request of each thread, so the thread is read each time that one changes.
     */
    private fun settleUnsent(shell: Shell) {
      val failed = notices.unsentAnswers(environmentId)
      checked.keys.retainAll(failed.map(Outgoing.Reply::key).toSet())
      if (failed.isEmpty()) return
      val waiting = shell.waiting().associate { it.threadId to it.requestId }
      for (answer in failed) {
        val next = waiting[answer.subject.threadId].orEmpty()
        if (next == answer.requestId || checked.put(answer.key, next) == next) continue
        settling.incrementAndGet()
        thread {
          awake { settle(answer) }
          settling.decrementAndGet()
          main.post(::onLooked)
        }
      }
    }

    /** Silently, unless someone decided the opposite. */
    private fun settle(failed: Outgoing.Reply) {
      // Without an answer the notification stays, and leads to a screen that says what counted.
      val requests = ask { it.requestsLeft(failed.subject.threadId) }
        ?.takeIf { left -> left.open.none { it.requestId == failed.requestId } } ?: return
      val counted = requests.verdictOf(failed.requestId)
      synchronized(notices) {
        // The user may have opened it meanwhile, where they were told.
        val given = notices.unsentAnswers(environmentId).find { it.key == failed.key }
        if (given == null || isClosed) return
        notices.clearUnsent(given)
        counted?.takeIf { it.approves != null && it.approves == given.approves?.not() }
          ?.let { notices.showTooLate(given.subject, given.requestId, it.instead) }
      }
    }

    private fun tell(ended: Ended) {
      val words = wordsOf(ended)
      if (isPaired()) notices.show(ended, words)
    }

    /** The user can remove the computer at any moment, and then wants to hear no more of it. */
    private fun isPaired() = environmentId in Pairings(this@FollowService)

    /** Returns nothing if the environment could not be asked. */
    private fun read(waiting: Waiting) = ask { client ->
      Read(client.asks(waiting.threadId).find { it.requestId == waiting.requestId })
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

  /** What the environment said of a request. Without [ask] this watch cannot show it. */
  private class Read(val ask: Ask?)

  companion object {
    internal const val STOP = "stop"
    private const val SEND = "send"
    private const val FORGET = "forget"
    private const val FOLLOWED = "followed"
    private const val ENVIRONMENT = "environment"
    private const val THREAD = "thread"
    private const val SEQUENCE = "sequence"

    private fun untoldIn(context: Context) =
      context.getSharedPreferences("untold", Context.MODE_PRIVATE)

    internal var isRunning by mutableStateOf(false)
      private set

    /** Whether it keeps the app in the foreground, to follow or only to send. */
    @Volatile private var isUp = false

    /** How many things are being sent. Only for the main thread. */
    private var sends = 0

    /** Before the first request of what the user sends, and each time with one [endSend] after it. */
    fun beginSend(context: Context) {
      sends++
      hold(context)
    }

    fun endSend(context: Context) {
      sends--
      if (isUp) hold(context)
    }

    private fun hold(context: Context) = try {
      launch(context, Intent(context, FollowService::class.java).setAction(SEND))
    } catch (_: IllegalStateException) {
      // The user has left the app already.
    }

    /** Android lets an app in the background talk to its service, but not start one like this. */
    private fun launch(context: Context, intent: Intent) {
      if (isUp) {
        context.startService(intent)
      } else {
        ContextCompat.startForegroundService(context, intent)
      }
    }

    /**
     * Does nothing without the permission to notify, which only a screen can ask for. [threadId]
     * is a thread that was just started or, with the change [sequence], replied to.
     */
    fun start(
      context: Context,
      environmentId: String? = null,
      threadId: String? = null,
      sequence: Long = 0
    ) {
      if (!Notices.allowed(context) || Pairings(context).all().isEmpty()) return
      try {
        launch(
          context,
          Intent(context, FollowService::class.java)
            .putExtra(ENVIRONMENT, environmentId)
            .putExtra(THREAD, threadId)
            .putExtra(SEQUENCE, sequence)
        )
      } catch (_: IllegalStateException) {
        // The user left the app before the thread had started.
        if (!isRunning) Notices(context).showStopped(context.getString(R.string.follow_ended))
      }
    }

    /** Before a lost sign-in there could be told as the end of the alerts. */
    internal fun forget(context: Context, environmentId: String) {
      untoldIn(context).edit { remove(environmentId) }
      if (!isRunning) return
      try {
        context.startService(
          Intent(context, FollowService::class.java)
            .setAction(FORGET)
            .putExtra(ENVIRONMENT, environmentId)
        )
      } catch (_: IllegalStateException) {
        // It has just ended by itself, and the user has left the app.
      }
    }

    internal fun stop(context: Context) {
      context.startService(Intent(context, FollowService::class.java).setAction(STOP))
    }
  }
}
