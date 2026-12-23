package io.github.quintond.wristline

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray?.objects(): List<JSONObject> =
  if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONArray?.strings(): List<String> =
  if (this == null) emptyList() else (0 until length()).map(::getString)

/** Android's optString returns the text "null" for a field that is null. */
internal fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)

internal fun newId() = UUID.randomUUID().toString()
