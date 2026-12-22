package io.github.quintond.wristline

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

internal const val PRIMARY = 0xFF346BF1

private val colors = ColorScheme(
  primary = Color(PRIMARY),
  onPrimary = Color.White,
  background = Color.Black,
  onBackground = Color(0xFFF5F5F5),
  onSurface = Color(0xFFF5F5F5),
  onSurfaceVariant = Color(0xFF9A9A9A)
)

@Composable
internal fun WristlineTheme(content: @Composable () -> Unit) {
  MaterialTheme(colorScheme = colors) { AppScaffold { content() } }
}
