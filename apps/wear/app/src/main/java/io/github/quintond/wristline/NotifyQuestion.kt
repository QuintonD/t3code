package io.github.quintond.wristline

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission

/**
 * Asks for the permission to notify while something is sent, because whoever leaves then can only be
 * told of a failure with it. Someone who has refused it is not asked again. If they allow it only
 * after what was sent [hasArrived], the alerts start then.
 */
internal class NotifyQuestion(
  private val activity: ComponentActivity,
  private val hasArrived: () -> Boolean
) {
  /** On a watch it covers the whole screen, which Android then stops as if the user had left. */
  var isOpen = false
    private set
  private val permission = activity.registerForActivityResult(RequestPermission()) { isAllowed ->
    isOpen = false
    if (isAllowed && hasArrived()) FollowService.start(activity)
  }

  fun ask() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || Notices.allowed(activity)) return
    val name = Manifest.permission.POST_NOTIFICATIONS
    if (isOpen || activity.shouldShowRequestPermissionRationale(name)) return
    isOpen = true
    permission.launch(name)
  }
}
