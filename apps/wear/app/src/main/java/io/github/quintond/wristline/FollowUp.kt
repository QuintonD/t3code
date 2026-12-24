package io.github.quintond.wristline

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the user said to a thread: its agent gets it at once if it can take it while it works, or
 * else after that. The environment takes it once however often it is sent.
 */
internal class FollowUp(threadId: String, val words: String, val recording: File) {
  private val command = JSONObject()
    .put("type", "message.dispatch")
    .put("commandId", newId())
    .put("createdBy", "user")
    .put("creationSource", "mobile")
    .put("threadId", threadId)
    .put("messageId", newId())
    .put("text", words)
    .put("attachments", JSONArray())
    .put("deliveryIntent", "auto")
    .put("dispatchMode", JSONObject().put("type", "start_immediately"))

  /** Blocks its thread. */
  fun send(client: EnvironmentClient) {
    client.request("orchestration.dispatchCommand", command)
  }
}
