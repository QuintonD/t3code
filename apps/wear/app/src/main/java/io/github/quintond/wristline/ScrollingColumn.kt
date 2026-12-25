package io.github.quintond.wristline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.ScreenScaffold

/**
 * Centred when it fits, and scrolled by touch or crown when it does not. [subject] is what its
 * buttons are about, for [withoutHastyTaps]. Where [takesHastyTaps], they only open other screens.
 */
@Composable
internal fun ScrollingColumn(
  edge: Dp = 32.dp,
  gap: Dp = 8.dp,
  subject: Any? = null,
  takesHastyTaps: Boolean = false,
  content: @Composable ColumnScope.() -> Unit
) {
  val scroll = rememberScrollState()
  val focus = remember { FocusRequester() }
  val taps = if (takesHastyTaps) Modifier else Modifier.withoutHastyTaps(subject)
  ScreenScaffold(scrollState = scroll) {
    Column(
      modifier = taps
        .fillMaxSize()
        .requestFocusOnHierarchyActive()
        .rotaryScrollable(RotaryScrollableDefaults.behavior(scroll), focus)
        .verticalScroll(scroll)
        .padding(horizontal = 28.dp, vertical = edge),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
      content = content
    )
  }
}
