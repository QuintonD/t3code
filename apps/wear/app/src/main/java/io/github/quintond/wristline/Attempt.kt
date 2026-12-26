package io.github.quintond.wristline

import io.github.quintond.wristline.RefusedException.Reason
import java.io.IOException
import org.json.JSONException

/**
 * [failed] gets the text for the reason, or nothing when the environment could not be reached or
 * made no sense.
 */
internal fun <T> attempt(failed: (reason: Int?) -> T, action: () -> T): T = try {
  action()
} catch (_: IOException) {
  failed(null)
} catch (_: JSONException) {
  failed(null)
} catch (error: RefusedException) {
  failed(
    when (error.reason) {
      Reason.SIGN_IN, Reason.HOUR -> R.string.send_signed_out
      Reason.NOT_PAIRED -> R.string.send_not_paired
      Reason.CLOCK -> R.string.pair_clock
      Reason.VERSION -> R.string.pair_version
      Reason.REQUEST -> R.string.send_refused
      Reason.SPEECH -> R.string.send_no_speech
      Reason.MODEL -> R.string.send_no_model
    }
  )
}
