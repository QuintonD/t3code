package io.github.quintond.wristline

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import io.github.quintond.wristline.RefusedException.Reason
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

internal sealed interface SendState {
  /** [problem] is why the last try failed before a thread could have started. */
  class Choose(@StringRes val problem: Int? = null) : SendState

  data object PickEnvironment : SendState

  data object PickProject : SendState

  data object Delete : SendState

  class Working(@StringRes val step: Int) : SendState

  /** The thread may have started. Sending it again is safe, starting over can make a second one. */
  class Unsure(@StringRes val problem: Int, val answer: String? = null) : SendState

  data object Started : SendState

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
  private val saved = startOf(recording)
  private val choices = application.getSharedPreferences("destination", Context.MODE_PRIVATE)
  private val main = Handler(Looper.getMainLooper())

  init {
    when {
      // Android can open this screen again after the thread was confirmed.
      !recording.exists() -> state = SendState.Gone
      saved.exists() -> sendAgain()
      else -> chooseLast()
    }
  }

  /** An environment is known by its address until it has told its name. */
  fun nameOf(pairing: Pairing): String =
    choices.getString(NAME + pairing.environmentId, null) ?: pairing.address.shown()

  fun show(next: SendState) {
    if (state !is SendState.Working) state = next
  }

  /** The first computer can be paired from this screen. */
  fun lookForPairing() {
    if (environments.isNotEmpty()) return
    environments = pairings.all()
    if (state is SendState.Choose) chooseLast()
  }

  private fun chooseLast() {
    val last = choices.getString(LAST_ENVIRONMENT, null)
    (environments.find { it.environmentId == last } ?: environments.firstOrNull())?.let(::choose)
  }

  fun choose(chosen: Pairing) {
    environment = chosen
    project = null
    offer = Offer.Loading
    show(SendState.Choose())
    thread {
      val answer = attempt({ Offer.Failed(it ?: R.string.send_unreachable) }) {
        Offer.Ready(Projects.of(client(chosen.environmentId)))
      }
      main.post { if (environment === chosen && offer == Offer.Loading) receive(chosen, answer) }
    }
  }

  private fun receive(from: Pairing, answer: Offer) {
    offer = answer
    if (answer !is Offer.Ready) return
    answer.projects.name?.let { choices.edit { putString(NAME + from.environmentId, it) } }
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
        val words = client(from).transcribe(recording)
        if (words.isBlank()) return@attempt SendState.Choose(R.string.send_no_words)
        ThreadStart.save(saved, words, destination)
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

  fun delete() = whenFree { recording.delete() }

  /** A second screen for the same recording may be sending it, or have sent it already. */
  private fun whenFree(action: () -> Unit) {
    when {
      recording in working -> show(SendState.Choose(R.string.send_transcribing))
      !recording.exists() -> state = SendState.Gone
      else -> action()
    }
  }

  private fun deliver(): SendState =
    attempt({ SendState.Unsure(it ?: R.string.send_unconfirmed) }) {
      val start = ThreadStart.load(saved)
      try {
        start.send(client(start.environmentId)) { recording.delete() }
        SendState.Started
      } catch (error: AnsweredException) {
        SendState.Unsure(R.string.send_answered, error.message)
      }
    }

  /** Goes on when the screen is left. */
  private fun work(@StringRes step: Int, action: () -> SendState) {
    state = SendState.Working(step)
    working[recording] = this
    thread {
      val next = action()
      main.post {
        working.remove(recording)
        state = next
      }
    }
  }

  /** [failed] gets the reason, or nothing when the environment could not be reached. */
  private fun <T> attempt(failed: (reason: Int?) -> T, action: () -> T): T = try {
    action()
  } catch (_: IOException) {
    failed(null)
  } catch (error: RefusedException) {
    failed(
      when (error.reason) {
        Reason.SIGN_IN, Reason.HOUR -> R.string.send_signed_out
        Reason.CLOCK -> R.string.pair_clock
        Reason.VERSION -> R.string.pair_version
        Reason.REQUEST -> R.string.send_refused
        Reason.SPEECH -> R.string.send_no_speech
        Reason.MODEL -> R.string.send_no_model
      }
    )
  }

  /** Reads the pairing again, because an earlier client may have renewed its sign-in. */
  private fun client(environmentId: String): EnvironmentClient {
    val pairing = pairings.all().find { it.environmentId == environmentId }
      ?: throw RefusedException(Reason.SIGN_IN, "This watch is not paired with that environment.")
    return EnvironmentClient(pairing, ProofKey.ofThisWatch(), pairings::save)
  }

  companion object {
    private const val LAST_ENVIRONMENT = "environment"
    private const val LAST_PROJECT = "project:"
    private const val NAME = "name:"

    /** So that a screen that is opened again shows the work under way and does not start it twice. */
    private val working = HashMap<File, SendModel>()

    fun of(application: Application, recording: File) =
      working[recording] ?: SendModel(application, recording)

    /** The recordings that were not sent, newest first. */
    fun unsent(context: Context): List<File> {
      val files = File(context.filesDir, "recordings").listFiles().orEmpty()
      val recordings = files.filter { it.extension == "pcm" && it.length() > 0 }
      // The recording goes first once its thread is confirmed, so a start without one is done.
      files.filter { it.extension == "json" && recordingOf(it) !in files }.forEach(File::delete)
      return recordings.sortedByDescending { it.name }
    }

    private fun startOf(recording: File) =
      File(recording.parentFile, "${recording.nameWithoutExtension}.json")

    private fun recordingOf(start: File) =
      File(start.parentFile, "${start.nameWithoutExtension}.pcm")
  }
}
