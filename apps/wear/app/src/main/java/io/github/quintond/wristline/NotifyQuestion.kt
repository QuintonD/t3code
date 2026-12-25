package io.github.quintond.wristline

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * Asks for the permission to notify while something is sent, because whoever leaves then can only be
 * told of a failure with it. Someone who has refused it is not asked again. If they allow it only
 * after what was sent [hasArrived], the alerts start then.
 */
internal class NotifyQuestion(
  private val activity: ComponentActivity,
  private val hasArrived: () -> Boolean = { false }
) {
  /** On a watch it covers the whole screen, which Android then stops as if the user had left. */
  var isOpen = false
    private set
  private var wasAsked = false
  private val permission = activity.registerForActivityResult(RequestPermission()) { isAllowed ->
    isOpen = false
    if (isAllowed && hasArrived()) FollowService.start(activity)
  }

  /**
   * For as long as something is sent. "Allow" would otherwise come to lie where the second of two
   * quick taps lands, or over what the user reads once it is done.
   */
  suspend fun ask() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val name = Manifest.permission.POST_NOTIFICATIONS
    activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      delay(REST_MILLIS)
      val isRefused = activity.shouldShowRequestPermissionRationale(name)
      if (wasAsked || isRefused || Notices.allowed(activity)) return@repeatOnLifecycle
      wasAsked = true
      isOpen = true
      permission.launch(name)
    }
  }
}
