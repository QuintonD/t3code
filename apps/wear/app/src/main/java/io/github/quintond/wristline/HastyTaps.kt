package io.github.quintond.wristline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** Longer than the pause between two taps of someone who does not look in between. */
internal const val REST_MILLIS = 800L

private class Rest(isOver: Boolean) {
  var isOver by mutableStateOf(isOver)
  var hastyTaps by mutableIntStateOf(0)
}

/**
 * Lets a touch count only when the user could see for a moment what it does. The second of two quick
 * taps on "Try again" would otherwise approve what the first one brought, and nobody has read. Each
 * tap that comes too early is answered by a short vibration and starts the moment again. So does
 * another [subject], which is what the buttons are about, and coming back from another screen or
 * from a display that dozed.
 *
 * Where every button [onlyOpens] another screen, the moment is there for the second tap on what closed
 * the last one. So the first look at such a screen is free, unless Android had to rebuild it, and no
 * tap starts the moment again.
 */
@Composable
internal fun Modifier.withoutHastyTaps(subject: Any? = null, onlyOpens: Boolean = false): Modifier {
  var wasThere by rememberSaveable { mutableStateOf(false) }
  val rest = remember(subject) { Rest(isOver = onlyOpens && !wasThere) }
  val current by rememberUpdatedState(rest)
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  LaunchedEffect(rest, lifecycle, rest.hastyTaps) {
    wasThere = true
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      context.isAwake().collectLatest { isAwake ->
        if (!isAwake) {
          rest.isOver = false
          return@collectLatest
        }
        try {
          // The second frame starts when the first is drawn, which can take long on a watch.
          repeat(2) { withFrameNanos {} }
          delay(REST_MILLIS)
          // Taps that waited for a busy screen come before this frame.
          withFrameNanos {}
          rest.isOver = true
          awaitCancellation()
        } finally {
          rest.isOver = false
        }
      }
    }
  }
  return pointerInput(Unit) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
      val seen = current.takeIf { it.isOver }
      do {
        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
        val lifted = changes.filter { it.changedToUp() }
        if (current !== seen && lifted.isNotEmpty()) {
          // A button only counts a tap whose end it gets. Scrolling works too, but without a fling.
          lifted.forEach { it.consume() }
          val moved = (lifted.first().position - down.position).getDistance()
          if (moved <= viewConfiguration.touchSlop) {
            if (!onlyOpens) current.hastyTaps++
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
          }
        }
      } while (changes.any { it.pressed })
    }
  }
}

/** An always-on display keeps a screen resumed for hours while nobody looks. */
private fun Context.isAwake() = callbackFlow {
  val display = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      trySend(intent.action == Intent.ACTION_SCREEN_ON)
    }
  }
  registerReceiver(display, IntentFilter(Intent.ACTION_SCREEN_OFF))
  registerReceiver(display, IntentFilter(Intent.ACTION_SCREEN_ON))
  send(getSystemService(PowerManager::class.java).isInteractive)
  awaitClose { unregisterReceiver(display) }
  // The news that it went on can come after this was asked, and is none then.
}.distinctUntilChanged()
