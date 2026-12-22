package io.github.quintond.wristline

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject

/** The environments this watch is paired with. Without the [ProofKey] their tokens are useless. */
internal class Pairings(private val file: File) {
  /** A file that is damaged counts as empty, because only pairing again can repair it. */
  fun all(): List<Pairing> = try {
    val saved = if (file.exists()) JSONObject(file.readText()) else JSONObject()
    saved.keys().asSequence().mapNotNull { id ->
      val entry = saved.getJSONObject(id)
      val address = entry.getString("address").toHttpUrlOrNull()
      address?.let { Pairing(it, id, entry.getString("token")) }
    }.toList()
  } catch (_: JSONException) {
    emptyList()
  }

  /** Replaces an earlier pairing with the same environment. */
  fun save(pairing: Pairing) = synchronized(Pairings) {
    val others = all().filter { it.environmentId != pairing.environmentId }
    val saved = JSONObject()
    for ((address, id, token) in others + pairing) {
      saved.put(id, JSONObject().put("address", "$address").put("token", token))
    }
    replaceFile(file, "$saved")
  }

  private companion object
}

/** Renamed into place, so that a kill leaves either the old file or a whole new one. */
@Synchronized
internal fun replaceFile(file: File, text: String) {
  // One name for all, so that at most one leftover of a kill exists, until the next write.
  val part = File(file.parentFile, "part")
  FileOutputStream(part).use { output ->
    output.write(text.toByteArray())
    output.fd.sync()
  }
  Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
}
