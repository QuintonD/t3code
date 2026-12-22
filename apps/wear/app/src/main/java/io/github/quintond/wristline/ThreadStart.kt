package io.github.quintond.wristline

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val ATTEMPTS = 3
private const val TITLE_LENGTH = 50

/** Where a new thread runs. [model] and [workspace] are as the environment encodes them. */
internal data class Destination(
  val environmentId: String,
  val projectId: String,
  val model: JSONObject,
  val runtimeMode: String,
  val workspace: JSONObject
)

/**
 * A thread to start, saved in [file] before it is first sent. Its IDs are part of it, so sending it
 * again after a lost answer or a killed app finds the same thread instead of starting a second one.
 */
internal class ThreadStart private constructor(
  private val file: File,
  val environmentId: String,
  private val request: JSONObject
) {
  /**
   * Returns the ID of the thread. Any failure keeps [file], to send again. None proves that there
   * is no thread: this send or an earlier one may have made it before it failed. The environment
   * can also repeat an error for the same IDs for good, so starting over is up to the user.
   */
  fun send(client: EnvironmentClient): String {
    require(client.environmentId == environmentId) { "This thread belongs to another environment." }
    var attempt = 1
    while (true) {
      try {
        client.request("orchestration.launchThread", request)
        file.delete()
        return request.getString("threadId")
      } catch (error: IOException) {
        if (attempt++ == ATTEMPTS) throw error
        Thread.sleep(1000)
      }
    }
  }

  companion object {
    fun save(file: File, text: String, destination: Destination): ThreadStart {
      val words = text.trim()
      require(words.isNotEmpty()) { "A thread starts with words." }
      check(!file.exists()) { "An unsent thread start would be lost." }
      val title = words.replace(Regex("\\s+"), " ").take(TITLE_LENGTH)
        // The cut can leave half an emoji.
        .trimEnd { it.isWhitespace() || it.isHighSurrogate() }
      val message = JSONObject()
        .put("messageId", newId())
        .put("text", words)
        .put("attachments", JSONArray())
      val request = JSONObject()
        .put("commandId", newId())
        .put("threadId", newId())
        .put("creationSource", "mobile")
        .put("projectId", destination.projectId)
        .put("title", title)
        .put("generateTitle", true)
        .put("modelSelection", destination.model)
        .put("runtimeMode", destination.runtimeMode)
        .put("interactionMode", "default")
        .put("workspaceStrategy", destination.workspace)
        .put("initialMessage", message)
      val saved = JSONObject()
        .put("environmentId", destination.environmentId)
        .put("request", request)
      // Renamed into place, so that a kill leaves either no file or a whole one.
      val part = File(file.path + ".part")
      FileOutputStream(part).use { output ->
        output.write("$saved".toByteArray())
        output.fd.sync()
      }
      Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
      return ThreadStart(file, destination.environmentId, request)
    }

    fun load(file: File): ThreadStart {
      try {
        val saved = JSONObject(file.readText())
        return ThreadStart(file, saved.getString("environmentId"), saved.getJSONObject("request"))
      } catch (_: JSONException) {
        // Its message can quote what the user said.
        throw IOException("The saved thread start is unreadable.")
      }
    }

    private fun newId() = UUID.randomUUID().toString()
  }
}
