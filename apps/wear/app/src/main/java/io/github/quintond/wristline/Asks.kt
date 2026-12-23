package io.github.quintond.wristline

import androidx.annotation.StringRes
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** More than this is not read on a watch before it is approved. */
private const val READABLE_LENGTH = 2_000

private const val QUESTION = "user_input"

/** Kinds that no T3 Code app shows as something to answer. */
private val OTHER_KINDS = setOf("auth_refresh", "dynamic_tool_call")

/** These draw as nothing or reorder the text beside them, which can hide part of a command. */
private const val UNDRAWN =
  """(?![\n\t])[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\x{34F}\x{115F}\x{1160}\x{17B4}\x{17B5}""" +
    """\x{180B}-\x{180F}\x{2065}\x{3164}\x{FE00}-\x{FE0F}\x{FFA0}\x{FFF0}-\x{FFF8}""" +
    """\x{E0000}-\x{E0FFF}]"""

private const val PICTURE =
  """[\x{203C}\x{2049}\x{2122}\x{2139}\x{2190}-\x{21FF}\x{2600}-\x{27BF}\x{2B00}-\x{2BFF}""" +
    """\x{1F000}-\x{1FAFF}]\x{FE0F}?[\x{1F3FB}-\x{1F3FF}]?"""

/** Within an emoji such characters are part of the picture. */
private const val EMOJI = """$PICTURE(?:\x{200D}$PICTURE)*+|[0-9#*]\x{FE0F}\x{20E3}"""

private val EMOJI_OR_UNDRAWN = Regex("($EMOJI)|$UNDRAWN")

/** A thread that waits until the user approves something or answers a question. */
internal data class Waiting(
  val environmentId: String,
  val threadId: String,
  val title: String,
  val project: String?,
  val isQuestion: Boolean
)

/** Something an agent waits for. */
internal sealed class Ask(val threadId: String, request: JSONObject) {
  val requestId: String = request.getString("id")
}

/** What an agent asks to do: a pending [request] of a thread, and the [item] that describes it. */
internal class Approval(
  threadId: String,
  request: JSONObject,
  item: JSONObject?
) : Ask(threadId, request) {
  val kind: String = request.getString("kind")
  val app = item?.text("appName")?.let(::drawn)

  /** All of it, or nothing if this watch cannot show all. */
  val text = item?.text("prompt")?.takeIf(String::isNotBlank)?.let(::drawn)
    ?.takeIf { it.length <= READABLE_LENGTH }
  private val offered = item?.optJSONArray("options")?.objects()
    ?.associate { it.text("decision") to it.text("warning") }
    ?: mapOf("accept" to null, "decline" to null)

  /** Nobody may approve here what they cannot read here. */
  val canApprove = text != null && "accept" in offered
  val canDecline = "decline" in offered

  /** Why it asks, and what to beware of. */
  val remarks = listOfNotNull(item?.text("reason"), offered["accept"], offered["decline"])
    .map(::drawn)
}

/** The threads that wait for the user, longest waiting first. Blocks its thread. */
internal fun EnvironmentClient.waiting(): List<Waiting> {
  val shell = read(listOf("shell"), "threads", "omitIdleSubagents", "omitOlderSettled")
  return try {
    val projects = shell.optJSONArray("projects").objects()
      .associate { it.text("id") to it.text("title") }
    shell.getJSONArray("threads").objects()
      .mapNotNull { thread -> thread.optJSONObject("pendingRuntimeRequest")?.let { thread to it } }
      // A card for a password or a link needs a keyboard and a browser.
      .filter { (_, request) ->
        request.text("kind") !in OTHER_KINDS && !request.optBoolean("userOnly")
      }
      .sortedBy { (_, request) -> request.text("createdAt") }
      .map { (thread, request) ->
        Waiting(
          environmentId,
          thread.getString("id"),
          drawn(thread.getString("title")),
          projects[thread.text("projectId")]?.let(::drawn),
          isQuestion = request.text("kind") == QUESTION
        )
      }
  } catch (error: JSONException) {
    throw IOException("The environment sent an unreadable thread.", error)
  }
}

/**
 * What [threadId] waits for. Approvals come first, as the list of threads names them, and of each
 * kind what this watch can take. Blocks its thread.
 */
internal fun EnvironmentClient.asks(threadId: String): List<Ask> {
  // Whatever else is left out, the environment always sends what a pending request asks.
  val answer = read(
    listOf("threads", threadId, "bounded"),
    "projection",
    "deferWork",
    "deferTurns",
    "compactItemBodies",
    "pruneOffWindowMessages"
  )
  return try {
    val thread = answer.getJSONObject("projection")
    val items = thread.getJSONArray("turnItems").objects()
    thread.getJSONArray("runtimeRequests").objects()
      .filter { it.text("status") == "pending" && it.text("kind") !in OTHER_KINDS }
      // Without its agent process a request can no longer be answered.
      .filter { it.getJSONObject("responseCapability").text("type") != "not_resumable" }
      .mapNotNull { request ->
        val isQuestion = request.text("kind") == QUESTION
        val type = if (isQuestion) "user_input_request" else "approval_request"
        val id = request.getString("id")
        val item = items.findLast { it.text("type") == type && it.text("requestId") == id }
        when {
          !isQuestion -> Approval(threadId, request, item)
          item != null -> Questions(threadId, request, item.getJSONArray("questions").objects())
          else -> null
        }
      }
      .sortedBy {
        when {
          it is Approval -> if (it.canApprove) 0 else 1
          it is Questions && it.canAnswer -> 2
          else -> 3
        }
      }
  } catch (error: JSONException) {
    throw IOException("The environment sent an unreadable request.", error)
  }
}

/** [text] with a name in place of every character that a screen would not draw. */
internal fun drawn(text: String) =
  EMOJI_OR_UNDRAWN.replace(text) {
    if (it.groups[1] != null) it.value else "U+%04X".format(it.value.codePointAt(0))
  }

/** The answer to one question: a text or a list of texts. */
internal class Given(val value: Any, val recording: File? = null)

/**
 * An answer to one request. The environment applies it once however often it is sent, and refuses
 * it when the request was closed in the meantime. [done] is what to say once it arrived.
 */
internal class Answer private constructor(
  ask: Ask,
  @StringRes val done: Int,
  field: String,
  value: Any,
  /** They hold what was spoken for it, and can go once it arrived. */
  val recordings: List<File> = emptyList()
) {
  constructor(approval: Approval, approves: Boolean) : this(
    approval,
    if (approves) R.string.approved else R.string.declined,
    "decision",
    if (approves) "accept" else "decline"
  )

  /** [given] has an answer for each of the [questions], or nothing for one that was skipped. */
  constructor(questions: Questions, given: List<Given?>) : this(
    questions,
    R.string.answered,
    "answers",
    JSONObject().apply {
      for ((question, answer) in questions.list.zip(given)) put(question.id, answer?.value)
    },
    given.mapNotNull { it?.recording }
  )

  val requestId = ask.requestId
  private val command = JSONObject()
    .put("type", "runtime-request.respond")
    .put("commandId", newId())
    .put("threadId", ask.threadId)
    .put("requestId", ask.requestId)
    .put(field, value)
    .put("creationSource", "mobile")

  /** Blocks its thread. */
  fun send(client: EnvironmentClient) {
    client.request("orchestration.dispatchCommand", command)
  }
}
