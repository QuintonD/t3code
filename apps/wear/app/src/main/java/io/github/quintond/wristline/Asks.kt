package io.github.quintond.wristline

import androidx.annotation.StringRes
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** More than this is not read on a watch before it is approved. */
private const val READABLE_LENGTH = 2_000

internal const val QUESTION = "user_input"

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

  /** T3 Code itself asks this, before it pushes for an agent. */
  val isPushHooks = item?.optJSONObject("pushHooks") != null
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

  /** What made it ask although the thread runs with full access, if it does. */
  val override = item?.text("fullAccessOverride")

  /** Everything that belongs to the decision. */
  val whole = (listOfNotNull(app, text) + remarks).joinToString("\n")
}

/**
 * What was answered to a request: whether it [approves], or the [answers] to questions as JSON. The
 * environment keeps it with the request.
 */
internal data class Verdict(val approves: Boolean?, val answers: Map<String, String>? = null) {
  @get:StringRes
  val done
    get() = when (approves) {
      true -> R.string.approved
      false -> R.string.declined
      null -> R.string.answered
    }

  /** What to say to someone who comes back to it. Another may have answered in their place. */
  @get:StringRes
  val already
    get() = when (approves) {
      true -> R.string.approved_already
      false -> R.string.declined_already
      null -> R.string.answered_already
    }

  /** What to say to someone who has just answered something else. */
  @get:StringRes
  val instead
    get() = when (approves) {
      true -> R.string.approved_before
      false -> R.string.declined_before
      null -> R.string.answered_before
    }

  companion object {
    /** Of a request, or of the command that answers one. */
    fun of(saved: JSONObject): Verdict? = when (saved.text("decision")) {
      "accept", "acceptForSession", "acceptAlways" -> Verdict(approves = true)
      "decline", "cancel" -> Verdict(approves = false)
      else -> saved.optJSONObject("answers")?.let { answers ->
        Verdict(approves = null, answers.keys().asSequence().associateWith { "${answers.get(it)}" })
      }
    }
  }
}

/** The requests of a [thread]. */
internal class Requests(threadId: String, private val thread: JSONObject) {
  /**
   * What it waits for. Approvals come first, as the list of threads names them, and of each kind
   * what this watch can take.
   */
  val open = asksIn(threadId, thread)

  /** Nothing if [requestId] was closed without an answer, or is not known any more. */
  fun verdictOf(requestId: String): Verdict? {
    val request = thread.getJSONArray("runtimeRequests").objects()
      .find { it.text("id") == requestId } ?: return null
    // A question that somebody dismissed holds a decision too: "cancel".
    val isDismissed = request.text("kind") == QUESTION && request.isNull("answers")
    return if (isDismissed) null else Verdict.of(request)
  }
}

/** Blocks its thread. */
internal fun EnvironmentClient.requests(threadId: String) = readable {
  Requests(threadId, thread(threadId))
}

/** As [requests], but a thread that is gone has none. Blocks its thread. */
internal fun EnvironmentClient.requestsLeft(threadId: String) = try {
  requests(threadId)
} catch (_: ThreadGoneException) {
  Requests(threadId, JSONObject("""{"runtimeRequests": [], "turnItems": []}"""))
}

/** Blocks its thread. */
internal fun EnvironmentClient.asks(threadId: String): List<Ask> = requests(threadId).open

private fun asksIn(threadId: String, thread: JSONObject): List<Ask> {
  val items = thread.getJSONArray("turnItems").objects()
  return thread.getJSONArray("runtimeRequests").objects()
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
}

/** The last that the agent said in the run [runId], if it said anything. Blocks its thread. */
internal fun EnvironmentClient.lastWords(threadId: String, runId: String?): String? = readable {
  wordsIn(thread(threadId)) { it == runId }
}

private fun wordsIn(thread: JSONObject, isWanted: (runId: String?) -> Boolean) =
  thread.getJSONArray("messages").objects()
    .filter { it.text("role") == "assistant" && isWanted(it.text("runId")) }
    .maxByOrNull { it.getString("createdAt") }
    ?.text("text")

/** A thread in short: what it waits for, what its agent said last, and how its last run went. */
internal class Glance(val ask: Ask?, val words: String?, val status: String?)

/** Blocks its thread. */
internal fun EnvironmentClient.glance(threadId: String): Glance = readable {
  val thread = thread(threadId)
  val run = thread.getJSONArray("runs").objects().maxByOrNull { it.getInt("ordinal") }
  Glance(asksIn(threadId, thread).firstOrNull(), wordsIn(thread) { true }, run?.text("status"))
}

private inline fun <T> readable(read: () -> T): T = try {
  read()
} catch (error: JSONException) {
  throw IOException("The environment sent an unreadable thread.", error)
}

/** Whatever this leaves out, the environment always sends what a pending request asks. */
private fun EnvironmentClient.thread(threadId: String) = read(
  listOf("threads", threadId, "bounded"),
  "projection",
  "deferWork",
  "deferTurns",
  "compactItemBodies",
  "pruneOffWindowMessages"
).getJSONObject("projection")

/** [text] with a name in place of every character that a screen would not draw. */
internal fun drawn(text: String) =
  EMOJI_OR_UNDRAWN.replace(text) {
    if (it.groups[1] != null) it.value else "U+%04X".format(it.value.codePointAt(0))
  }

/** The answer to one question: a text or a list of texts. */
internal class Given(val value: Any, val recording: File? = null)

/**
 * An answer to one request. The environment applies it once however often it is sent, and refuses
 * it when the request was closed in the meantime.
 */
internal class Answer private constructor(
  private val command: JSONObject,
  /** They hold what was spoken for it, and can go once it arrived. */
  val recordings: List<File>
) {
  private constructor(
    ask: Ask,
    field: String,
    value: Any,
    recordings: List<File> = emptyList()
  ) : this(
    JSONObject()
      .put("type", "runtime-request.respond")
      .put("commandId", newId())
      .put("threadId", ask.threadId)
      .put("requestId", ask.requestId)
      .put(field, value)
      .put("creationSource", "mobile"),
    recordings
  )

  /** The answers that were [sent] before, with one [recording] that was spoken for them. */
  constructor(sent: JSONObject, recording: File) : this(sent, listOf(recording))

  constructor(approval: Approval, approves: Boolean) : this(
    approval,
    "decision",
    if (approves) "accept" else "decline"
  )

  /** [given] has an answer for each of the [questions], or nothing for one that was skipped. */
  constructor(questions: Questions, given: List<Given?>) : this(
    questions,
    "answers",
    JSONObject().apply {
      for ((question, answer) in questions.list.zip(given)) put(question.id, answer?.value)
    },
    given.mapNotNull { it?.recording }
  )

  val requestId: String = command.getString("requestId")
  val verdict = Verdict.of(command)!!

  /** Another answer that was sent with some of the same recordings, and may have arrived. */
  fun sentBefore(): Answer? = recordings.firstNotNullOfOrNull { ReplyTo.of(it)?.sent }
    ?.takeIf { "$it" != "$command" }
    ?.let { sent -> Answer(sent, recordings.filter { "${ReplyTo.of(it)?.sent}" == "$sent" }) }

  /** Notes beside its recordings whether it may have arrived, for home. */
  fun mark(isSent: Boolean) = recordings.forEach {
    ReplyTo.of(it)?.with(command.takeIf { isSent })?.save(it)
  }

  /** Lets go of its recordings, once it counted. */
  fun forget() = recordings.forEach(::discard)

  /** Blocks its thread. */
  fun send(client: EnvironmentClient) {
    client.request("orchestration.dispatchCommand", command)
  }
}
