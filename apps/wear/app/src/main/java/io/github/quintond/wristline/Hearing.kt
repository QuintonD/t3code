package io.github.quintond.wristline

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Text
import java.io.File
import kotlin.concurrent.thread

/**
 * What the user said to the question [asked]. Its [words] are missing until they are known, or for
 * the reason in [problem].
 */
internal class Spoken(
  val asked: String,
  val recording: File,
  val words: String? = null,
  @StringRes val problem: Int? = null
)

/** Has an environment turn what was said into words. */
internal class Hearing(private val pairings: Pairings, private val environmentId: String) {
  var spoken by mutableStateOf<Spoken?>(null)
    private set
  private val main = Handler(Looper.getMainLooper())

  /** The [recording] stays on home until a message with its words arrived. */
  fun hear(asked: String, recording: File) {
    val heard = Spoken(asked, recording)
    spoken = heard
    thread {
      val next = attempt({
        // Home can have sent or deleted it meanwhile.
        val other = if (recording.exists()) R.string.send_unfinished else R.string.send_gone
        Spoken(asked, recording, problem = it ?: other)
      }) {
        val words = pairings.client(environmentId).transcribe(recording).trim()
        if (words.isEmpty()) {
          Spoken(asked, recording, problem = R.string.send_no_words)
        } else {
          Spoken(asked, recording, words)
        }
      }
      main.post { if (spoken === heard) spoken = next }
    }
  }

  /** Shows [words] again that were understood before. */
  fun recall(words: String, recording: File) {
    spoken = Spoken(asked = "", recording, words)
  }

  fun forget() {
    spoken = null
  }
}

/**
 * The words are shown before they are sent, because they may have been misheard. [about] is what
 * they answer, and [send] names the button that passes them on.
 */
@Composable
internal fun SpokenWords(
  hearing: Hearing,
  spoken: Spoken,
  about: String,
  @StringRes send: Int,
  onSend: (words: String, recording: File) -> Unit
) {
  BackHandler(onBack = hearing::forget)
  if (spoken.problem == null && spoken.words == null) KeepAwake()
  ScrollingColumn(subject = spoken) {
    if (spoken.problem != null) {
      Announced(stringResource(spoken.problem))
      if (spoken.problem != R.string.send_gone) {
        Button(onClick = { hearing.hear(spoken.asked, spoken.recording) }) {
          Text(stringResource(R.string.try_again))
        }
      }
    } else if (spoken.words != null) {
      Detail(about)
      Announced(spoken.words)
      Button(
        onClick = {
          hearing.forget()
          onSend(spoken.words, spoken.recording)
        },
        modifier = Modifier.fillMaxWidth()
      ) { Centred(send) }
    } else {
      Announced(stringResource(R.string.send_transcribing))
    }
    FilledTonalButton(onClick = hearing::forget, modifier = Modifier.fillMaxWidth()) {
      Centred(R.string.cancel)
    }
  }
}
