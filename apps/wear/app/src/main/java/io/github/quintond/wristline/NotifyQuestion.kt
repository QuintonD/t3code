package io.github.quintond.wristline

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * Asks for the permission to notify: when the user wants alerts, or while something is sent, because
 * whoever leaves then can only be told of a failure with it. [follow] starts the alerts. It is also
 * called when the user allows them only after what was sent has arrived.
 */
internal class NotifyQuestion(
  private val activity: ComponentActivity,
  private val follow: () -> Unit = {}
) {
  /** On a watch it covers the whole screen, which Android then stops as if the user had left. */
  var isOpen = false
    private set

  /** The user wants alerts, but Android does not allow them. */
  var isDenied by mutableStateOf(false)
    private set
  private var wasAsked = false
  private var isWanted = false
  private val permission = activity.registerForActivityResult(RequestPermission()) {
    isOpen = false
    isDenied = isWanted && !Notices.allowed(activity)
    follow()
  }

  /**
   * For as long as something is sent. "Allow" would otherwise come to lie where the second of two
   * quick taps lands, or over what the user reads once it is done. Someone who has refused is not
   * asked again.
   */
  suspend fun ask() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      delay(REST_MILLIS)
      val isRefused = activity.shouldShowRequestPermissionRationale(PERMISSION)
      if (wasAsked || isRefused || Notices.allowed(activity)) return@repeatOnLifecycle
      wasAsked = true
      open()
    }
  }

  /** The user asks for alerts. */
  fun onWanted() {
    isWanted = true
    isDenied = false
    when {
      Notices.allowed(activity) -> follow()
      Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> isDenied = true
      else -> open()
    }
  }

  /** Android answers a second question at once with a no, while the first is still open. */
  private fun open() {
    if (isOpen) return
    isOpen = true
    permission.launch(PERMISSION)
  }

  private companion object {
    const val PERMISSION = Manifest.permission.POST_NOTIFICATIONS
  }
}
