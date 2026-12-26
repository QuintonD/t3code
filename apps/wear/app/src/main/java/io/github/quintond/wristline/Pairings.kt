package io.github.quintond.wristline

import android.content.Context
import io.github.quintond.wristline.RefusedException.Reason
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** The environments this watch is paired with. Without the [ProofKey] their tokens are useless. */
internal class Pairings(private val file: File) {
  constructor(context: Context) : this(File(context.noBackupFilesDir, "pairings.json"))

  /** Leaves out what is damaged, because only pairing again can repair it. */
  fun all(): List<Pairing> {
    val saved = (if (file.exists()) parse(file.readText()) else null) ?: return emptyList()
    return saved.keys().asSequence().mapNotNull { id ->
      val entry = saved.optJSONObject(id)
      val address = entry?.optString("address")?.toHttpUrlOrNull()
      val token = entry?.optString("token").orEmpty()
      if (address == null || token.isEmpty()) null else Pairing(address, id, token)
    }.toList()
  }

  /** Replaces an earlier pairing with the same environment. */
  fun save(pairing: Pairing) = synchronized(Pairings) {
    write(all().filter { it.environmentId != pairing.environmentId } + pairing)
  }

  operator fun contains(environmentId: String) = all().any { it.environmentId == environmentId }

  fun remove(environmentId: String) = synchronized(Pairings) {
    write(all().filter { it.environmentId != environmentId })
  }

  /**
   * A client that is still at work must not bring back what the user has removed or paired again.
   * Of two that renew the same sign-in the first is kept, because both tokens stay good for it.
   */
  private fun renew(old: Pairing, new: Pairing) = synchronized(Pairings) {
    if (old in all()) save(new)
  }

  private fun write(all: List<Pairing>) {
    val saved = JSONObject()
    for ((address, id, token) in all) {
      saved.put(id, JSONObject().put("address", "$address").put("token", token))
    }
    replaceFile(file, "$saved")
  }

  /** Reads the pairing again, because an earlier client may have renewed its sign-in. */
  fun client(environmentId: String): EnvironmentClient {
    val pairing = all().find { it.environmentId == environmentId }
      ?: throw RefusedException(Reason.SIGN_IN, "This watch is not paired with that environment.")
    var latest = pairing
    return EnvironmentClient(pairing, ProofKey.ofThisWatch()) {
      renew(latest, it)
      latest = it
    }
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
