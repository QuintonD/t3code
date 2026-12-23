package io.github.quintond.wristline

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

internal const val PEAKS_SHOWN = 30

internal sealed interface DictationState {
  data object Starting : DictationState

  /** [words] is empty until the watch recognizes some, and stays so where it cannot. */
  data class Listening(val seconds: Int, val words: String, val peaks: List<Float>) :
    DictationState
}

/** What the screen says while it does not listen, over a button for [action]. */
internal enum class DictationMessage(
  @param:StringRes val text: Int,
  @param:StringRes val action: Int
) : DictationState {
  SAVED(R.string.saved, R.string.done),
  SAVED_AT_LIMIT(R.string.saved_at_limit, R.string.done),
  INTERRUPTED(R.string.microphone_interrupted, R.string.done),
  NOTHING_HEARD(R.string.nothing_heard, R.string.try_again),
  FAILED(R.string.microphone_failed, R.string.try_again),
  MICROPHONE_NEEDED(R.string.microphone_needed, R.string.allow),

  /** Asking again did not help, so this offers the settings. */
  MICROPHONE_BLOCKED(R.string.microphone_needed, R.string.settings)
}

@Composable
internal fun DictationScreen(
  state: DictationState,
  onStop: () -> Unit,
  onDone: () -> Unit,
  onSettings: () -> Unit,
  onRetry: () -> Unit
) {
  when (state) {
    DictationState.Starting -> Listening(R.string.starting, 0, "", emptyList(), onStop)
    is DictationState.Listening -> {
      val silent = state.peaks.size == PEAKS_SHOWN && state.peaks.all { it == 0f }
      val title = if (silent) R.string.no_sound else R.string.listening
      Listening(title, state.seconds, state.words, state.peaks, onStop)
    }
    is DictationMessage -> {
      val onAction = when (state) {
        DictationMessage.SAVED,
        DictationMessage.SAVED_AT_LIMIT,
        DictationMessage.INTERRUPTED -> onDone
        DictationMessage.NOTHING_HEARD,
        DictationMessage.FAILED,
        DictationMessage.MICROPHONE_NEEDED -> onRetry
        DictationMessage.MICROPHONE_BLOCKED -> onSettings
      }
      Message(state.text, state.action, onAction)
    }
  }
}

@Composable
private fun Listening(
  @StringRes title: Int,
  seconds: Int,
  words: String,
  peaks: List<Float>,
  onStop: () -> Unit
) {
  ScreenScaffold {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(start = 32.dp, top = 30.dp, end = 32.dp, bottom = 12.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.SpaceBetween
    ) {
      Text(
        stringResource(title),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.titleMedium
      )
      if (words.isEmpty()) {
        Text(
          "%d:%02d".format(seconds / 60, seconds % 60),
          style = MaterialTheme.typography.numeralMedium
        )
        // Gives way first, so that large text never pushes Stop off the screen.
        Waveform(peaks, Modifier.weight(1f, fill = false).fillMaxWidth().height(28.dp))
      } else {
        LatestWords(words, Modifier.weight(1f).fillMaxWidth())
        Waveform(peaks, Modifier.fillMaxWidth().height(20.dp))
      }
      val stop = stringResource(R.string.stop)
      IconButton(
        onClick = onStop,
        modifier = Modifier.size(52.dp).semantics { contentDescription = stop },
        colors = IconButtonDefaults.filledIconButtonColors()
      ) {
        Box(
          Modifier.size(16.dp)
            .background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(2.dp))
        )
      }
    }
  }
}

/** Shows the last whole lines that fit, because the newest words are the ones to check. */
@Composable
private fun LatestWords(words: String, modifier: Modifier) {
  val style = MaterialTheme.typography.titleMedium
  BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
    val line = with(LocalDensity.current) { style.lineHeight.toDp() }
    val lines = (maxHeight / line).toInt().coerceAtLeast(1)
    Text(
      words,
      modifier = Modifier
        .heightIn(max = line * lines)
        .clipToBounds()
        .wrapContentHeight(Alignment.Bottom, unbounded = true),
      style = style
    )
  }
}

@Composable
private fun Waveform(peaks: List<Float>, modifier: Modifier) {
  val color = MaterialTheme.colorScheme.primary
  Canvas(modifier) {
    val step = size.width / PEAKS_SHOWN
    val stroke = step / 2
    repeat(PEAKS_SHOWN) { index ->
      val peak = peaks.getOrElse(index - PEAKS_SHOWN + peaks.size) { 0f }
      val half = (peak * size.height).coerceAtMost(size.height - stroke).coerceAtLeast(stroke) / 2
      val x = (index + 0.5f) * step
      drawLine(
        color,
        Offset(x, center.y - half),
        Offset(x, center.y + half),
        stroke,
        StrokeCap.Round
      )
    }
  }
}

@Composable
private fun Message(@StringRes text: Int, @StringRes action: Int, onAction: () -> Unit) {
  val scroll = rememberScrollState()
  val focus = remember { FocusRequester() }
  ScreenScaffold(scrollState = scroll) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .requestFocusOnHierarchyActive()
        .rotaryScrollable(RotaryScrollableDefaults.behavior(scroll), focus)
        .verticalScroll(scroll)
        .padding(horizontal = 28.dp, vertical = 32.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
      Text(
        stringResource(text),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center
      )
      Button(onClick = onAction) { Text(stringResource(action)) }
    }
  }
}
