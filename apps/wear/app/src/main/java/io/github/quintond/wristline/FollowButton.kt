package io.github.quintond.wristline

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/**
 * Switches the alerts on and off, and asks for the permission they need. A second quick tap must not
 * undo the first, also on home, which takes such taps.
 */
@Composable
internal fun FollowButton() {
  val context = LocalContext.current
  var isDenied by remember { mutableStateOf(false) }
  val permission = rememberLauncherForActivityResult(RequestPermission()) {
    isDenied = !Notices.allowed(context)
    FollowService.start(context)
  }
  if (FollowService.isRunning) {
    FilledTonalButton(
      onClick = { FollowService.stop(context) },
      modifier = Modifier.fillMaxWidth().withoutHastyTaps()
    ) { Centred(R.string.stop_following) }
    return
  }
  FilledTonalButton(
    onClick = {
      when {
        Notices.allowed(context) -> FollowService.start(context)
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> isDenied = true
        else -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    },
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
  if (isDenied) Detail(stringResource(R.string.follow_denied))
}
