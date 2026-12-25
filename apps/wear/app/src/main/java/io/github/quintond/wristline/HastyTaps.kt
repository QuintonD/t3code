package io.github.quintond.wristline

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** Longer than the pause between two taps of someone who does not look in between. */
private const val REST_MILLIS = 800L

private class Rest {
  var isOver by mutableStateOf(false)
  var hastyTaps by mutableIntStateOf(0)
}

/**
 * Lets a touch count only when the user could see for a moment what it does. The second of two quick
 * taps on "Try again" would otherwise approve what the first one brought, and nobody has read. Each
 * tap that comes too early starts the moment again. So does another [subject], which is what the
 * buttons are about, and coming back from another screen.
 */
@Composable
internal fun Modifier.withoutHastyTaps(subject: Any? = null): Modifier {
  val rest = remember(subject) { Rest() }
  val current by rememberUpdatedState(rest)
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(rest, lifecycle, rest.hastyTaps) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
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
          if (moved <= viewConfiguration.touchSlop) current.hastyTaps++
        }
      } while (changes.any { it.pressed })
    }
  }
}
