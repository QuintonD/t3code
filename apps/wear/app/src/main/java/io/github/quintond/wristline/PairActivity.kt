package io.github.quintond.wristline

import android.app.Application
import android.os.Bundle
import android.security.NetworkSecurityPolicy
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import io.github.quintond.wristline.RefusedException.Reason
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import okhttp3.HttpUrl

private const val SLOW_MILLIS = 5_000L

/** What an address in a private network ends in, where T3 Connect helps. */
private val UNREACHABLE =
  setOf(R.string.pair_no_such_name, R.string.pair_not_found, R.string.pair_not_https)

class PairActivity : ComponentActivity() {
  private val model by viewModels<PairModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent { WristlineTheme { PairScreen(model, onDone = ::finish) } }
  }
}

internal sealed interface PairState {
  /** [problem] is why the last try failed. Every try makes a new form, which starts at its top. */
  class Form(@StringRes val problem: Int? = null) : PairState

  data object Working : PairState

  /** The computer is known at another address, and a stranger's can claim to be a known one. */
  class Moved(val from: String, val to: HttpUrl, val code: String, val id: String) : PairState

  class Paired(val address: String) : PairState
}

/** Only the address outlives the process: the code, and a link that carries it, stay in memory. */
internal class PairModel(application: Application, private val saved: SavedStateHandle) :
  AndroidViewModel(application) {
  var link by mutableStateOf(saved[ADDRESS] ?: "")
    private set
  var code by mutableStateOf("")
  var state by mutableStateOf<PairState>(PairState.Form())
    private set
  private val pairings = Pairings(application)

  fun enterLink(text: String) {
    link = text
    val address = PairingLink.read(text)?.address
    val holdsCode = address != null && CODE_IN_HOST.containsMatchIn(address.host)
    saved[ADDRESS] = if (holdsCode) null else address?.shown()
  }

  fun pair() {
    val target = PairingLink.read(link)
    val code = target?.code ?: code.trim()
    when {
      target == null -> state = PairState.Form(R.string.pair_bad_address)
      code.isEmpty() -> state = PairState.Form(R.string.pair_no_code)
      !target.address.isHttps && !mayUseHttp(target.address.host) ->
        state = PairState.Form(R.string.pair_not_https)
      else -> inBackground { find(target.address, code) }
    }
  }

  fun useNewAddress(moved: PairState.Moved) = inBackground {
    finish(moved.to, moved.code, moved.id)
  }

  fun startOver() {
    if (state != PairState.Working) state = PairState.Form()
  }

  /** Sends the code only to a computer that is new or at its known address. */
  private fun find(address: HttpUrl, code: String): PairState {
    val id = try {
      EnvironmentClient.identify(address)
    } catch (error: IOException) {
      return PairState.Form(reason(error))
    }
    val known = pairings.all().find { it.environmentId == id }?.address
    return if (known == null || known.origin() == address.origin()) {
      finish(address, code, id)
    } else {
      PairState.Moved(known.shown(), address, code, id)
    }
  }

  /** Why no T3 Code was found, as far as [error] tells. */
  @StringRes
  private fun reason(error: IOException): Int {
    val causes = generateSequence<Throwable>(error) { it.cause }
    return when {
      error is UnexpectedAnswerException -> R.string.pair_not_t3
      error is UnknownHostException -> R.string.pair_no_such_name
      causes.any { it is CertificateException || it is SSLPeerUnverifiedException } ->
        R.string.pair_bad_certificate
      else -> R.string.pair_not_found
    }
  }

  private fun finish(address: HttpUrl, code: String, id: String): PairState {
    pairings.save(EnvironmentClient.pair(address, code, ProofKey.ofThisWatch(), id))
    // Only one T3 Code answers at an address, so the one before was set up afresh or replaced.
    pairings.all()
      .filter { it.environmentId != id && it.address.origin() == address.origin() }
      .forEach { removePairing(getApplication(), it) }
    return PairState.Paired(address.shown())
  }

  /** Goes on when the screen is left, because the code works only once. */
  private fun inBackground(work: () -> PairState) {
    if (state == PairState.Working) return
    state = PairState.Working
    thread {
      state = try {
        work()
      } catch (_: IOException) {
        PairState.Form(R.string.pair_unfinished)
      } catch (error: RefusedException) {
        PairState.Form(
          when (error.reason) {
            Reason.SIGN_IN, Reason.NOT_PAIRED -> R.string.pair_code_refused
            Reason.CLOCK -> R.string.pair_clock
            Reason.VERSION, Reason.SPEECH, Reason.MODEL -> R.string.pair_version
            Reason.REQUEST -> R.string.pair_not_allowed
            Reason.HOUR -> R.string.pair_one_hour
          }
        )
      }
    }
  }

  private fun mayUseHttp(host: String) =
    NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)

  private companion object {
    const val ADDRESS = "address"

    /**
     * A pairing code (packages/contracts/src/auth.ts) typed as the address or into it, whole or in
     * groups of four. Without a letter after f it is taken for the ID in a T3 Connect address.
     */
    val CODE_IN_HOST = "[2-9a-hj-np-z]".let { sign ->
      Regex("(?=[2-9a-f-]*[g-z])($sign{12}|$sign{4}-$sign{4}-$sign{4})")
    }
  }
}

@Composable
private fun PairScreen(model: PairModel, onDone: () -> Unit) {
  when (val state = model.state) {
    is PairState.Form -> key(state) { Form(model, state.problem) }
    PairState.Working -> Working()
    is PairState.Moved -> ScrollingColumn {
      Announced(stringResource(R.string.pair_moved))
      Announced(
        stringResource(R.string.pair_moved_detail, state.from, state.to.shown()),
        MaterialTheme.typography.bodySmall
      )
      Button(onClick = { model.useNewAddress(state) }) {
        Text(stringResource(R.string.pair_use_new), textAlign = TextAlign.Center)
      }
      FilledTonalButton(onClick = model::startOver) { Text(stringResource(R.string.cancel)) }
    }
    is PairState.Paired -> ScrollingColumn {
      Announced(stringResource(R.string.paired_with, state.address))
      Button(onClick = onDone) { Text(stringResource(R.string.done)) }
    }
  }
}

/** An address that nobody answers at can take half a minute, which looks like a screen that hangs. */
@Composable
private fun Working() {
  var isSlow by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    delay(SLOW_MILLIS)
    isSlow = true
  }
  KeepAwake()
  ScrollingColumn {
    Announced(stringResource(R.string.pair_working))
    if (isSlow) Announced(stringResource(R.string.pair_slow), MaterialTheme.typography.bodySmall)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Form(model: PairModel, @StringRes problem: Int?) {
  // Without this, Back while typing closes the form and loses the text (Wear OS 6).
  val keyboard = LocalSoftwareKeyboardController.current
  BackHandler(enabled = WindowInsets.isImeVisible) { keyboard?.hide() }
  ScrollingColumn {
    Announced(stringResource(problem ?: R.string.pair_a_computer))
    if (problem in UNREACHABLE) Detail(stringResource(R.string.pair_private))
    Field(
      R.string.pair_link,
      model.link,
      onChange = model::enterLink,
      KeyboardOptions(
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Uri,
        imeAction = ImeAction.Done
      )
    )
    if (PairingLink.read(model.link)?.code == null) {
      Field(
        R.string.pair_code,
        model.code,
        onChange = { model.code = it },
        KeyboardOptions(
          capitalization = KeyboardCapitalization.Characters,
          autoCorrectEnabled = false,
          imeAction = ImeAction.Done
        )
      )
    }
    Text(
      stringResource(R.string.pair_warning),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodySmall,
      textAlign = TextAlign.Center
    )
    Button(onClick = model::pair) { Text(stringResource(R.string.pair)) }
  }
}

@Composable
internal fun Announced(
  text: String,
  style: TextStyle = MaterialTheme.typography.titleMedium
) {
  Text(
    text,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    // Some languages have words that are longer than a line.
    style = style.copy(hyphens = Hyphens.Auto),
    textAlign = TextAlign.Center
  )
}

@Composable
private fun Field(
  @StringRes label: Int,
  value: String,
  onChange: (String) -> Unit,
  keyboard: KeyboardOptions
) {
  val name = stringResource(label)
  val colors = MaterialTheme.colorScheme
  BasicTextField(
    value,
    onChange,
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
    keyboardOptions = keyboard,
    singleLine = true,
    cursorBrush = SolidColor(colors.primary),
    decorationBox = { field ->
      Column(
        Modifier
          .background(colors.surfaceContainerLow, RoundedCornerShape(18.dp))
          .padding(horizontal = 14.dp, vertical = 8.dp)
      ) {
        Text(name, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        field()
      }
    }
  )
}
