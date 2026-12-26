package io.github.quintond.wristline

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import java.io.File
import kotlin.concurrent.thread

internal sealed interface SendState {
  /** It was said to a thread, and still can go there. */
  class Reply(val to: ReplyTo) : SendState

  /** [problem] is why the last try failed before a thread could have started. */
  class Choose(@StringRes val problem: Int? = null) : SendState

  data object PickEnvironment : SendState

  data object PickProject : SendState

  data object Delete : SendState

  class Working(@StringRes val step: Int) : SendState

  /** The thread may have started. Sending it again is safe, starting over can make a second one. */
  class Unsure(@StringRes val problem: Int, val answer: String? = null) : SendState

  data object Started : SendState

  /** Another screen is sending the recording. */
  data object Elsewhere : SendState

  /** The recording was sent or deleted before, here or on another screen. */
  data object Gone : SendState
}

/** What is known of the projects of the chosen environment. */
internal sealed interface Offer {
  data object Loading : Offer

  class Failed(@StringRes val problem: Int) : Offer

  class Ready(val projects: Projects) : Offer
}

/**
 * Turns [recording] into a thread. The words are saved beside it with the IDs of the thread before
 * they are first sent, and both files stay until the environment has confirmed the thread.
 */
internal class SendModel private constructor(application: Application, val recording: File) :
  AndroidViewModel(application) {
  private val pairings = Pairings(application)
  var environments by mutableStateOf(pairings.all())
    private set
  var environment by mutableStateOf<Pairing?>(null)
    private set
  var offer by mutableStateOf<Offer>(Offer.Loading)
    private set
  var project by mutableStateOf<Project?>(null)
    private set
  var state by mutableStateOf<SendState>(SendState.Choose())
    private set
  private var asksProject = false
  private val saved = startOf(recording)
  private var replyTo: ReplyTo? = null

  /** What starts the alerts about the thread, once there is one. */
  @Volatile private var followThread: (() -> Unit)? = null

  /** The user knows that the reply may have arrived. */
  private var isWarned = false
  private val notice = UnsentNotice(application, Outgoing.of(recording))
  private val names = Names(application)
  private val choices = choicesOf(application)
  private val main = Handler(Looper.getMainLooper())

  init {
    when {
      // Android can open this screen again after the thread was confirmed.
      !recording.exists() -> state = SendState.Gone
      saved.exists() -> sendAgain()
      else -> ReplyTo.of(recording)?.let(::offerReply) ?: chooseLast()
    }
  }

  fun onScreen(isOnScreen: Boolean) {
    notice.onScreen(isOnScreen)
    val isSettled = state is SendState.Working || state == SendState.Started
    if (isOnScreen && notice.isGone && !isSettled) state = SendState.Gone
  }

  fun onRead() = notice.onRead()

  /** Its agent can have ended before the user allowed the alerts, so they must know the thread. */
  fun follow() {
    followThread?.invoke()
  }

  private fun problemOf(state: SendState): String? {
    val app = getApplication<Application>()
    return when (state) {
      is SendState.Choose -> state.problem?.let(app::getString)
      is SendState.Unsure -> app.getString(state.problem, state.answer.orEmpty())
      else -> null
    }
  }

  fun nameOf(pairing: Pairing) = names.of(pairing, environments)

  /** From a question about the recording. */
  fun goBack() {
    show(replyTo?.let(SendState::Reply) ?: SendState.Choose())
    lookForPairings()
  }

  /** Starts a thread with what was said as a reply. */
  fun useForThread() = whenFree {
    replyTo = null
    state = SendState.Choose()
    chooseLast()
  }

  private fun offerReply(reply: ReplyTo) {
    replyTo = reply
    isWarned = reply.sent != null
    state = SendState.Reply(reply)
  }

  fun show(next: SendState) {
    notice.onRead()
    if (state !is SendState.Working) state = next
  }

  /** Computers can be paired and removed while this screen is left. */
  fun lookForPairings() {
    environments = pairings.all()
    val isKnown = environments.any { it.environmentId == environment?.environmentId }
    val isChoosing = state is SendState.Choose || state == SendState.PickEnvironment ||
      state == SendState.PickProject
    if (isKnown || !isChoosing) return
    environment = null
    show(SendState.Choose())
    chooseLast()
  }

  private fun chooseLast() {
    val last = choices.getString(LAST_ENVIRONMENT, null)
    (environments.find { it.environmentId == last } ?: environments.firstOrNull())?.let(::choose)
  }

  /** With [asksProject] the project is asked for next, once the projects are known. */
  fun choose(chosen: Pairing, asksProject: Boolean = false) {
    environment = chosen
    this.asksProject = asksProject
    project = null
    offer = Offer.Loading
    show(SendState.Choose())
    thread {
      val answer = attempt({ Offer.Failed(it ?: R.string.send_unreachable) }) {
        Offer.Ready(Projects.of(pairings.client(chosen.environmentId)))
      }
      main.post {
        if (environment !== chosen || offer != Offer.Loading) return@post
        receive(chosen, answer)
        val several = (answer as? Offer.Ready)?.projects?.list.orEmpty().size > 1
        if (asksProject && several && state is SendState.Choose) show(SendState.PickProject)
      }
    }
  }

  /** Whoever picked the computer still has to be asked for the project. */
  fun retry() {
    environment?.let { choose(it, asksProject) }
  }

  private fun receive(from: Pairing, answer: Offer) {
    offer = answer
    if (answer !is Offer.Ready) return
    // It can have been removed since it was asked.
    if (from.environmentId in pairings) {
      answer.projects.name?.let { names.save(from.environmentId, it) }
    }
    val last = choices.getString(LAST_PROJECT + from.environmentId, null)
    project = answer.projects.list.run { find { it.id == last } ?: firstOrNull() }
  }

  fun choose(chosen: Project) {
    project = chosen
    show(SendState.Choose())
  }

  fun start() = whenFree {
    if (saved.exists()) state = SendState.Unsure(R.string.send_unconfirmed) else startNew()
  }

  private fun startNew() {
    val projects = (offer as? Offer.Ready)?.projects ?: return
    val into = project ?: return
    val from = projects.environmentId
    choices.edit {
      putString(LAST_ENVIRONMENT, from)
      putString(LAST_PROJECT + from, into.id)
    }
    work(R.string.send_transcribing) {
      attempt({ SendState.Choose(it ?: R.string.send_unfinished) }) {
        // First, because it takes a moment and the recording can take minutes.
        val destination = projects.destination(into)
        val words = pairings.client(from).transcribe(recording)
        if (words.isBlank()) return@attempt SendState.Choose(R.string.send_no_words)
        ThreadStart.save(saved, words, destination)
        ReplyTo.forget(recording)
        main.post { state = SendState.Working(R.string.send_starting) }
        deliver()
      }
    }
  }

  fun sendAgain() = whenFree { work(R.string.send_starting, ::deliver) }

  fun startOver() = whenFree {
    saved.delete()
    state = SendState.Choose()
    chooseLast()
  }

  fun delete() = whenFree {
    discard(recording)
    notice.onDeleted()
  }

  /** Another screen for the same recording may be sending it, or have tried or done so already. */
  private fun whenFree(action: () -> Unit) {
    notice.onRead()
    val reply = ReplyTo.of(recording)
    when {
      recording in claimed -> show(SendState.Elsewhere)
      !recording.exists() -> state = SendState.Gone
      // Once saved, the thread is what the user chose.
      reply?.sent != null && !isWarned && !saved.exists() -> offerReply(reply)
      else -> action()
    }
  }

  private fun deliver(): SendState =
    attempt({ SendState.Unsure(it ?: R.string.send_unconfirmed) }) {
      val start = ThreadStart.load(saved)
      try {
        val threadId = start.send(pairings.client(start.environmentId)) { recording.delete() }
        // Not the start itself, which holds what the user said.
        val environmentId = start.environmentId
        followThread = { FollowService.start(getApplication(), environmentId, threadId) }
        follow()
        SendState.Started
      } catch (error: AnsweredException) {
        SendState.Unsure(R.string.send_answered, error.message)
      }
    }

  /** Goes on when the screen is left. */
  private fun work(@StringRes step: Int, action: () -> SendState) {
    state = SendState.Working(step)
    claimed += recording
    notice.onSend(Outgoing.Message(recording))
    working[recording] = this
    FollowService.beginSend(getApplication())
    thread {
      val next = action()
      main.post {
        working.remove(recording)
        release(recording)
        state = next
        notice.onEnd(problemOf(next))
        FollowService.endSend(getApplication())
      }
    }
  }

  companion object {
    /** What is kept beside a recording. */
    private val BESIDES = setOf("json", ReplyTo.EXTENSION)
    private const val LAST_ENVIRONMENT = "environment"
    private const val LAST_PROJECT = "project:"

    private fun choicesOf(context: Context) =
      context.getSharedPreferences("destination", Context.MODE_PRIVATE)

    /** What was last chosen on a computer that is removed. */
    fun forget(context: Context, environmentId: String) = choicesOf(context).run {
      edit {
        remove(LAST_PROJECT + environmentId)
        if (getString(LAST_ENVIRONMENT, null) == environmentId) remove(LAST_ENVIRONMENT)
      }
    }

    /** So that a screen that is opened again shows the work under way and does not start it twice. */
    private val working = HashMap<File, SendModel>()

    /** The recordings that a screen is sending right now, which only one may do at a time. */
    private val claimed = mutableStateSetOf<File>()

    /** For home, which can lie below such a screen or be opened meanwhile. */
    val sending: Set<File> get() = claimed.toSet()

    /**
     * For a reply, until [release]. False if another screen sends the [recording] or has made it a
     * thread. Only on the main thread.
     */
    fun claim(recording: File) = !startOf(recording).exists() && claimed.add(recording)

    fun release(recording: File) = claimed.remove(recording)

    fun of(application: Application, recording: File) =
      working[recording] ?: SendModel(application, recording)

    /** What is known of the end of a send that Android cut off, of a [recording] or only a tap. */
    @StringRes
    fun cutOff(recording: File?) = when {
      recording != null && startOf(recording).exists() -> R.string.send_unconfirmed
      recording == null || ReplyTo.of(recording)?.sent != null -> R.string.approval_unconfirmed
      else -> R.string.send_unfinished
    }

    /** The recordings that were not sent, newest first. */
    fun unsent(context: Context): List<File> {
      val files = File(context.filesDir, "recordings").listFiles().orEmpty()
      val recordings = files.filter { it.extension == "pcm" && it.length() > 0 }
      // The recording goes first once its thread is confirmed, so a start without one is done.
      files.filter { it.extension in BESIDES && recordingOf(it) !in files }.forEach(File::delete)
      return recordings.sortedByDescending { it.name }
    }

    private fun startOf(recording: File) =
      File(recording.parentFile, "${recording.nameWithoutExtension}.json")

    private fun recordingOf(start: File) =
      File(start.parentFile, "${start.nameWithoutExtension}.pcm")
  }
}
