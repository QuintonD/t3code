package io.github.quintond.wristline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import java.io.File

/** What fits the smallest round watch together with a title and buttons. */
private const val GLANCE_LENGTH = 80
private const val GLANCE_LINES = 3
private const val QUESTION_LENGTH = 500
private const val SUMMARY_LENGTH = 140
private const val REQUEST = "request"
private const val BARE = "bare"
private const val PROJECT = "project"
private const val APPROVES = "approves"

/** The notifications of this app: one for each thread that needs the user or has ended. */
internal class Notices(private val context: Context) {
  private val manager = context.getSystemService(NotificationManager::class.java)

  init {
    channel(Channel.WAITING, R.string.channel_waiting, NotificationManager.IMPORTANCE_HIGH)
    channel(Channel.ENDED, R.string.channel_ended, NotificationManager.IMPORTANCE_DEFAULT)
    channel(Channel.FOLLOWING, R.string.channel_following, NotificationManager.IMPORTANCE_LOW)
  }

  /**
   * Says what [waiting] needs. Without [ask] its details are unknown, and opening it loads them.
   * An [isUpdate] of what is shown makes no sound.
   */
  fun show(waiting: Waiting, ask: Ask?, isUpdate: Boolean = false) {
    val open = if (waiting.isElsewhere) {
      Intent(context, MainActivity::class.java)
    } else {
      AskActivity.intent(context, waiting, waiting.requestId)
    }
    val place = placeOf(context, waiting.environmentId, waiting.project)
    val notice = builder(Channel.WAITING, open)
      .setContentTitle(context.getString(title(waiting, ask)))
      .setSubText(listOfNotNull(place, waiting.title).joinToString(": "))
      .addExtras(
        Bundle().apply {
          putString(REQUEST, waiting.requestId)
          putBoolean(BARE, ask == null && !waiting.isElsewhere)
        }
      )
      .setOnlyAlertOnce(isUpdate)
    when (ask) {
      is Approval -> show(notice, open, waiting, ask)
      is Questions -> {
        notice.say(ask.glance())
        val label = if (ask.canAnswer) R.string.reply else R.string.open
        notice.addAction(0, context.getString(label), activity(open))
      }
      null -> notice.say(
        if (waiting.isElsewhere) context.getString(R.string.approval_elsewhere) else waiting.title
      )
    }
    manager.notify(tag(waiting.environmentId, waiting.threadId), WAITING, notice.build())
  }

  /** Only what shows as a whole can be approved here. For the rest the screen has room. */
  private fun show(
    notice: NotificationCompat.Builder,
    open: Intent,
    waiting: Waiting,
    approval: Approval
  ) {
    val all = approval.whole
    val fits = approval.text != null && all.length <= GLANCE_LENGTH &&
      all.lines().size <= GLANCE_LINES
    notice.say(
      when {
        approval.text == null -> listOfNotNull(
          context.getString(questionOf(approval)),
          context.getString(R.string.approval_unreadable),
          approval.app
        ).joinToString("\n")
        fits -> all
        else -> all.shortened(GLANCE_LENGTH)
      }
    )
    if (!fits) notice.addAction(0, context.getString(R.string.open), activity(open))

    fun offer(@StringRes label: Int, approves: Boolean) = notice.addAction(
      NotificationCompat.Action.Builder(
        0,
        context.getString(label),
        activity(AskActivity.intent(context, waiting, approval, approves))
      ).setAuthenticationRequired(true).build()
    )
    if (fits && approval.canApprove) offer(R.string.approve, true)
    if (fits && approval.canDecline) offer(R.string.decline, false)
  }

  /** [words] are the last of the agent, or what went wrong. */
  fun show(ended: Ended, words: String?) {
    val text = words?.let { drawn(summary(it)) }.orEmpty()
    val say = ThreadActivity.intent(context, ended, says = true)
    val notice = builder(Channel.ENDED, ThreadActivity.intent(context, ended, says = false))
      .setContentTitle(ended.title)
      .setSubText(placeOf(context, ended.environmentId, ended.project))
      .say(
        when {
          ended.hasFailed -> context.getString(R.string.ended_failed, text).trim()
          text.isEmpty() -> context.getString(R.string.ended_done)
          else -> text
        }
      )
      .addAction(
        NotificationCompat.Action.Builder(0, context.getString(R.string.reply), activity(say))
          .setAuthenticationRequired(true)
          .build()
      )
      // Only here is the reason of a failure.
      .setAutoCancel(!ended.hasFailed)
    manager.notify(tag(ended.environmentId, ended.threadId), ENDED, notice.build())
  }

  /** The user has not seen yet what became of the request [requestId], which they answered too late. */
  fun showTooLate(subject: NamedThread, requestId: String, @StringRes text: Int) {
    val notice = builder(Channel.ENDED, Intent(context, MainActivity::class.java))
      .setContentTitle(subject.title)
      .setSubText(placeOf(context, subject.environmentId, subject.project))
      .say(context.getString(text))
      .setAutoCancel(true)
    manager.notify(tag(subject, requestId), TOO_LATE, notice.build())
  }

  fun clearTooLate(subject: NamedThread, requestId: String) =
    manager.cancel(tag(subject, requestId), TOO_LATE)

  /** What was sent has not arrived as far as anyone knows, for the reason in [text]. */
  fun showUnsent(outgoing: Outgoing, text: String) {
    val recording = outgoing.recording
    val subject = outgoing.subject
    val open = when (outgoing) {
      is Outgoing.Message -> SendActivity.intent(context, outgoing.recording)
      is Outgoing.Reply ->
        recording?.let { SendActivity.intent(context, it) }
          ?: AskActivity.intent(context, outgoing.subject, outgoing.requestId)
    }
    // It waits for the user, as an agent does.
    val notice = builder(Channel.WAITING, open)
      .setContentTitle(subject?.title ?: recording?.let { recordedAt(context, it) })
      .setSubText(subject?.run { placeOf(context, environmentId, project) })
      .say(text)
      .addAction(0, context.getString(R.string.open), activity(open))
      .setAutoCancel(true)
    (outgoing as? Outgoing.Reply)?.approves?.let { approves ->
      notice.extras.putString(PROJECT, subject?.project)
      notice.extras.putBoolean(APPROVES, approves)
    }
    manager.notify(tag(outgoing), UNSENT, notice.build())
  }

  /** The decision on the request [requestId] that did not arrive, while the user is still told so. */
  fun unsentDecision(environmentId: String, threadId: String, requestId: String): Outgoing.Reply? {
    val tag = "${tag(environmentId, threadId)}/$requestId"
    val extras = active(UNSENT).find { it.tag == tag }?.notification?.extras
    if (extras?.containsKey(APPROVES) != true) return null
    val title = "${extras.getCharSequence(Notification.EXTRA_TITLE)}"
    val subject = NamedThread(environmentId, threadId, title, extras.getString(PROJECT))
    return Outgoing.Reply(subject, requestId, approves = extras.getBoolean(APPROVES))
  }

  fun clearUnsent(outgoing: Outgoing) {
    manager.cancel(tag(outgoing), UNSENT)
    // What was said as an answer can have failed as a new thread too.
    outgoing.recording?.let { manager.cancel(it.name, UNSENT) }
  }

  /** The request is answered or closed, so an answer that failed does not matter any more. */
  fun clearUnsent(environmentId: String, threadId: String, requestId: String) =
    manager.cancel("${tag(environmentId, threadId)}/$requestId", UNSENT)

  /** Silence would read as "nothing needs you". Each [reason] shows, one for each computer. */
  fun showStopped(reason: String) = showSilence(STOPPED, reason, R.string.follow_stopped, reason)

  fun clearStopped(except: Set<String> = emptySet()) =
    active(STOPPED).filter { it.tag !in except }.forEach { manager.cancel(it.tag, it.id) }

  fun clearStopped(reason: String) = manager.cancel(reason, STOPPED)

  /** The computer [name] does not answer, but this app still tries to reach it. */
  fun showAway(name: String) = showSilence(
    AWAY,
    name,
    R.string.follow_away,
    context.getString(R.string.follow_away_detail, name)
  )

  /** Takes that back for the computer [name], or for all without one. */
  fun clearAway(name: String? = null) {
    // One that was just posted may not be among the active yet.
    val names = if (name == null) active(AWAY).map { it.tag } else listOf(name)
    for (each in names) manager.cancel(each, AWAY)
  }

  private fun showSilence(id: Int, tag: String, @StringRes title: Int, text: String) =
    manager.notify(
      tag,
      id,
      builder(Channel.WAITING, Intent(context, MainActivity::class.java))
        .setContentTitle(context.getString(title))
        .say(text)
        .setAutoCancel(true)
        .build()
    )

  /** For when nobody follows [environmentId], or any without one: an answer would not clear them. */
  fun clearWaiting(environmentId: String? = null) = active(WAITING)
    .filter { environmentId == null || it.tag.startsWith(tag(environmentId, "")) }
    .forEach { manager.cancel(it.tag, it.id) }

  /** Leaves the notification of a newer request than [requestId], or clears any without one. */
  fun clear(environmentId: String, threadId: String, requestId: String? = null) {
    if (requestId != null && shown(environmentId)[threadId] != requestId) return
    manager.cancel(tag(environmentId, threadId), WAITING)
  }

  /** Everything about a computer that the user has removed, because none of it can be opened. */
  fun clearAll(pairing: Pairing) {
    val name = pairing.address.shown()
    val reasons = setOf(name, context.getString(R.string.not_checked, name))
    manager.activeNotifications.filter { notice ->
      val tag = notice.tag.orEmpty()
      tag in reasons || tag.startsWith("$name: ") || tag.startsWith(tag(pairing.environmentId, ""))
    }.forEach { manager.cancel(it.tag, it.id) }
  }

  fun clearEnded(environmentId: String, threadId: String) =
    manager.cancel(tag(environmentId, threadId), ENDED)

  /** The requests that are shown now, by thread. */
  fun shown(environmentId: String): Map<String, String> = active(WAITING)
    .filter { it.tag.startsWith(tag(environmentId, "")) }
    .associate {
      val request = it.notification.extras.getString(REQUEST).orEmpty()
      it.tag.removePrefix(tag(environmentId, "")) to request
    }

  /** The threads whose alert lacks what is asked. */
  fun bare(environmentId: String): Set<String> = active(WAITING)
    .filter { it.tag.startsWith(tag(environmentId, "")) }
    .filter { it.notification.extras.getBoolean(BARE) }
    .map { it.tag.removePrefix(tag(environmentId, "")) }
    .toSet()

  fun following(text: String): Notification {
    val stop = Intent(context, FollowService::class.java).setAction(FollowService.STOP)
    return ongoing(R.string.following) {
      say(text).addAction(
        0,
        context.getString(R.string.stop),
        PendingIntent.getService(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
      )
    }
  }

  fun sending() = ongoing(R.string.sending)

  /** Shows on the watch face for as long as this app keeps a connection. */
  private fun ongoing(
    @StringRes title: Int,
    more: NotificationCompat.Builder.() -> Unit = {}
  ): Notification {
    val notice = builder(Channel.FOLLOWING, Intent(context, MainActivity::class.java))
      .setContentTitle(context.getString(title))
      .setOngoing(true)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .apply(more)
    OngoingActivity.Builder(context, FOLLOWING, notice)
      .setStatus(Status.forPart(Status.TextPart(context.getString(title))))
      .build()
      .apply(context)
    return notice.build()
  }

  private fun active(id: Int) = manager.activeNotifications.filter { it.id == id }

  private fun title(waiting: Waiting, ask: Ask?) = when {
    waiting.isElsewhere -> R.string.needs_you
    waiting.isQuestion || ask is Questions -> R.string.has_question
    ask is Approval -> titleOf(ask)
    else -> R.string.needs_approval
  }

  private fun Questions.glance() = list.joinToString("\n") { question ->
    val choices = question.choices.joinToString(" / ") { it.label }
    listOf(question.text, choices).filter(String::isNotEmpty).joinToString("\n")
  }.shortened(QUESTION_LENGTH)

  private fun NotificationCompat.Builder.say(text: String) =
    setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))

  private fun builder(channel: Channel, opens: Intent) =
    NotificationCompat.Builder(context, channel.name)
      .setSmallIcon(R.drawable.ic_notice)
      .setContentIntent(activity(opens))

  /**
   * Always a new screen. Without the flag, a second tap on one notification can bring the app
   * forward with the screen of another, and the user would answer the wrong agent.
   */
  private fun activity(intent: Intent) = PendingIntent.getActivity(
    context,
    0,
    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
  )

  private fun channel(channel: Channel, @StringRes name: Int, importance: Int) =
    manager.createNotificationChannel(
      NotificationChannel(channel.name, context.getString(name), importance)
    )

  private fun tag(environmentId: String, threadId: String) = "$environmentId/$threadId"

  /** One thread can have several such requests. */
  private fun tag(subject: NamedThread, requestId: String) =
    "${tag(subject.environmentId, subject.threadId)}/$requestId"

  private fun tag(outgoing: Outgoing) = when (outgoing) {
    is Outgoing.Message -> outgoing.recording.name
    is Outgoing.Reply -> outgoing.key
  }

  private enum class Channel { WAITING, ENDED, FOLLOWING }

  companion object {
    const val FOLLOWING = 1
    private const val WAITING = 2
    private const val ENDED = 3
    private const val STOPPED = 4
    private const val AWAY = 5
    private const val TOO_LATE = 6
    private const val UNSENT = 7

    fun allowed(context: Context) =
      NotificationManagerCompat.from(context).areNotificationsEnabled()
  }
}

/** The first thing an agent says at the end is what it did. Its Markdown would show as signs. */
internal fun summary(text: String): String {
  val line = plain(text).lineSequence().first()
  val end = Regex("""[.!?](?=\s+\p{Lu})""").find(line)?.range?.last
  return (if (end == null) line else line.take(end + 1)).shortened(SUMMARY_LENGTH)
}

/** Of headings, quotes and lists. The space tells them from a minus, an option or a number. */
private val MARKS = Regex("""^\s*((#{1,6}|>|[*+-])\s+){1,9}""")
private val BOLD = Regex("""(?<![\w*])\*\*(\S(?:.*?\S)??)\*\*(?![\w*])""")

/** An agent can write anything, and these patterns take very long for some long lines. */
private const val READ_LENGTH = 4000

/** The words in Markdown, one paragraph or item to a line, without code. */
internal fun plain(text: String) = text.take(READ_LENGTH)
  .replace(Regex("(?s)```.*?(```|$)"), "").lineSequence()
  .map { it.replace(MARKS, "").replace(BOLD, "$1").replace("`", "") }
  .map { it.replace(Regex("""!?\[([^]]*)]\([^)]*\)"""), "$1").trim() }
  .filter(String::isNotEmpty)
  .joinToString("\n")

/** Cut between words where it can be, and never through an emoji. */
internal fun String.shortened(length: Int): String {
  if (this.length <= length) return this
  val cut = take(length - 1)
  val space = cut.lastIndexOf(' ').takeIf { it > length / 2 }
  return cut.take(space ?: cut.length).trimEnd { it.isWhitespace() || it.isHighSurrogate() } + "…"
}
