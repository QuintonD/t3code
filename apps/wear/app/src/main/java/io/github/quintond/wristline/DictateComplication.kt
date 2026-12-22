package io.github.quintond.wristline

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest

/** Opens Dictate from a watch face. */
class DictateComplication : ComplicationDataSourceService() {
  override fun onComplicationRequest(
    request: ComplicationRequest,
    listener: ComplicationRequestListener
  ) = listener.onComplicationData(data(request.complicationType))

  override fun getPreviewData(type: ComplicationType) = data(type)

  private fun data(type: ComplicationType): ComplicationData? {
    val label = PlainComplicationText.Builder(getString(R.string.dictate)).build()
    val icon = MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_microphone))
      .setAmbientImage(Icon.createWithResource(this, R.drawable.ic_microphone_outline))
      .build()
    val open = PendingIntent.getActivity(
      this,
      0,
      Intent(this, DictateActivity::class.java),
      PendingIntent.FLAG_IMMUTABLE
    )
    return when (type) {
      ComplicationType.MONOCHROMATIC_IMAGE ->
        MonochromaticImageComplicationData.Builder(icon, label).setTapAction(open).build()
      ComplicationType.SHORT_TEXT ->
        ShortTextComplicationData.Builder(label, label)
          .setMonochromaticImage(icon)
          .setTapAction(open)
          .build()
      else -> null
    }
  }
}
