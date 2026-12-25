package io.github.quintond.wristline

import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/**
 * The thread that a recording is meant for, kept beside it until the reply has arrived. The screen
 * that asked for the reply can be gone by then. [asked] is the question that it answers, if any,
 * see [Questions.keyOf]. [sent] is the reply once it may have arrived.
 */
internal class ReplyTo(
  val environmentId: String,
  val threadId: String,
  val title: String,
  val project: String?,
  val asked: String? = null,
  val sent: JSONObject? = null
) {
  private constructor(saved: JSONObject) : this(
    saved.getString("environmentId"),
    saved.getString("threadId"),
    saved.getString("title"),
    saved.text("project"),
    saved.text("asked"),
    saved.optJSONObject("sent")
  )

  val subject get() = NamedThread(environmentId, threadId, title, project)

  /** What a button to go on with it says. */
  val label get() = if (asked == null) R.string.send_reply else R.string.send_answer

  /** Blocks its thread for a moment. */
  fun save(recording: File) = replaceFile(besides(recording), "$this")

  /** Without [sent], the next try is a new message. */
  fun with(sent: JSONObject?) = ReplyTo(environmentId, threadId, title, project, asked, sent)

  fun withoutQuestion() = ReplyTo(environmentId, threadId, title, project)

  /** Whether it answers a question of the request [requestId]. */
  fun isFor(environmentId: String, requestId: String) =
    environmentId == this.environmentId && asked?.let(Questions::requestOf) == requestId

  override fun toString() = JSONObject()
    .put("environmentId", environmentId)
    .put("threadId", threadId)
    .put("title", title)
    .put("project", project)
    .put("asked", asked)
    .put("sent", sent)
    .toString()

  companion object {
    const val EXTENSION = "reply"

    fun of(recording: File): ReplyTo? = try {
      of(besides(recording).readText())
    } catch (_: IOException) {
      // There is none, or another screen has just sent it.
      null
    }

    /** Nothing if [text] is damaged. The recording can still start a thread. */
    fun of(text: String): ReplyTo? = try {
      ReplyTo(JSONObject(text))
    } catch (_: JSONException) {
      null
    }

    fun forget(recording: File) = besides(recording).delete()

    private fun besides(recording: File) =
      File(recording.parentFile, "${recording.nameWithoutExtension}.$EXTENSION")
  }
}

/** Its words have arrived, or nobody wants them. */
internal fun discard(recording: File) {
  recording.delete()
  ReplyTo.forget(recording)
}
