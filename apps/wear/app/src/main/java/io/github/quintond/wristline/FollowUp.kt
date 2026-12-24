package io.github.quintond.wristline

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the user said to a thread: its agent gets it at once if it can take it while it works, or
 * else after that. The environment takes it once however often it is sent.
 */
internal class FollowUp(val command: JSONObject, val recording: File) {
  constructor(threadId: String, words: String, recording: File) : this(
    JSONObject()
      .put("type", "message.dispatch")
      .put("commandId", newId())
      .put("createdBy", "user")
      .put("creationSource", "mobile")
      .put("threadId", threadId)
      .put("messageId", newId())
      .put("text", words)
      .put("attachments", JSONArray())
      .put("deliveryIntent", "auto")
      .put("dispatchMode", JSONObject().put("type", "start_immediately")),
    recording
  )

  val words: String get() = command.getString("text")

  /** Returns the number of the change that it made, see [Shell.knows]. Blocks its thread. */
  fun send(client: EnvironmentClient): Long {
    val done = client.request("orchestration.dispatchCommand", command) as? JSONObject
    return done?.optLong("sequence") ?: 0
  }
}
