package io.github.quintond.wristline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/** Switches the alerts on and off. A second quick tap must not undo the first. */
@Composable
internal fun FollowButton(question: NotifyQuestion) {
  val context = LocalContext.current
  if (FollowService.isRunning) {
    FilledTonalButton(
      onClick = { FollowService.stop(context) },
      modifier = Modifier.fillMaxWidth().withoutHastyTaps()
    ) { Centred(R.string.stop_following) }
    return
  }
  FilledTonalButton(
    onClick = question::onWanted,
    modifier = Modifier.fillMaxWidth().withoutHastyTaps()
  ) {
    Column {
      Text(stringResource(R.string.follow))
      Text(
        stringResource(R.string.follow_detail),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall
      )
    }
  }
  if (question.isDenied) Detail(stringResource(R.string.follow_denied))
}
