package io.github.quintond.wristline

import android.content.ComponentName
import androidx.wear.protolayout.ActionBuilders.launchAction
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile

private val colors = ColorScheme(primary = PRIMARY.argb, onPrimary = 0xFFFFFFFF.argb)

/** Opens Dictate, for watches that cannot assign an app to a button. */
class DictateTile : Material3TileService(allowDynamicTheme = false, defaultColorScheme = colors) {
  override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
    val label = getString(R.string.dictate)
    val button = dp(deviceConfiguration.screenWidthDp * 0.42f)
    val glyph = dp(deviceConfiguration.screenWidthDp * 0.19f)
    val layout = primaryLayout(
      titleSlot = { text(label.layoutString) },
      mainSlot = {
        iconButton(
          onClick = clickable(
            launchAction(ComponentName(this@DictateTile, DictateActivity::class.java))
          ),
          modifier = LayoutModifier.contentDescription(label),
          width = button,
          height = button,
          iconContent = {
            icon(
              imageResource(androidImageResource(R.drawable.ic_microphone)),
              width = glyph,
              height = glyph
            )
          }
        )
      }
    )
    // Without a version of our own, tiles 1.6.2 loses the icon on renderers that fetch it separately.
    return tile(Timeline.fromLayoutElement(layout), resourcesVersion = "1")
  }
}
