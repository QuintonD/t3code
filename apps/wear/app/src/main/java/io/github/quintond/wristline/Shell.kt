package io.github.quintond.wristline

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONObject

/** Kinds that no T3 Code app shows as something to answer. */
internal val OTHER_KINDS = setOf("auth_refresh", "dynamic_tool_call")

internal val BUSY = setOf("queued", "preparing", "starting", "running", "waiting")

/** As often a server that was left running as something to wait for, unless the agent says so. */
private val BACKGROUND = setOf("command", "monitor")
private val STALE = Duration.ofHours(1)

/**
 * A thread that waits until the user approves something, answers a question or, if [isElsewhere],
 * does what needs a keyboard or a browser.
 */
internal data class Waiting(
  val environmentId: String,
  val threadId: String,
  val requestId: String,
  val title: String,
  val project: String?,
  val isQuestion: Boolean,
  val isElsewhere: Boolean,
  private val since: String?,
  /** The user knew of it when they put the thread off, which is over now. */
  val wasPutOff: Boolean = false
) {
  /** A link or a sign-in outlives its run, and nobody may ever answer it. */
  fun isStale() = isElsewhere && timeOf(since)?.let { it < Instant.now() - STALE } ?: false
}

private fun timeOf(text: String?) = try {
  text?.let(Instant::parse)
} catch (_: DateTimeParseException) {
  null
}

private fun JSONObject.time(key: String) = timeOf(text(key))

/** A thread whose agent is at work. */
internal data class Working(
  val environmentId: String,
  val threadId: String,
  val title: String,
  val project: String?
)

/** A thread whose agent stopped by itself, after the run [runId]. */
internal data class Ended(
  val environmentId: String,
  val threadId: String,
  val runId: String?,
  val title: String,
  val project: String?,
  val hasFailed: Boolean,
  val error: String?
)

/** What an environment tells of its threads: a [snapshot], and then each change to it. */
internal class Shell(private val environmentId: String, snapshot: JSONObject) {
  val sequence = snapshot.optLong("snapshotSequence")

  /** The numbers of the last changes, by thread. Those of two threads can come out of order. */
  private val changes = HashMap<String, Long>()
  private val projects = snapshot.optJSONArray("projects").objects()
    .associateTo(HashMap()) { it.getString("id") to it.text("title") }
  private val threads = snapshot.getJSONArray("threads").objects()
    .associateByTo(HashMap()) { it.getString("id") }

  fun apply(change: JSONObject) {
    when (change.getString("kind")) {
      "thread.updated" -> {
        val thread = change.getJSONObject("thread")
        val id = thread.getString("id")
        if (change.text("location") == "active") threads[id] = thread else threads.remove(id)
        changes[id] = change.optLong("sequence")
      }
      "thread.patched" -> {
        val patch = change.getJSONObject("patch")
        val thread = threads[change.getString("threadId")]
        patch.keys().forEach { thread?.put(it, patch.get(it)) }
        changes[change.getString("threadId")] = change.optLong("sequence")
      }
      "thread.removed" -> threads.remove(change.getString("threadId"))
      "project.updated" -> change.getJSONObject("project").let {
        projects[it.getString("id")] = it.text("title")
      }
      "snapshot-required" -> throw IOException("The environment lost track of what was sent.")
      // Snapshots here only repeat the projects, with an empty list of threads.
    }
  }

  /** Whether this shows [threadId] as it was after the change [sequence] to it, or later. */
  fun knows(threadId: String, sequence: Long) =
    sequence <= maxOf(this.sequence, changes[threadId] ?: 0)

  /** The threads that wait for the user, who did not put them off, longest waiting first. */
  fun waiting(): List<Waiting> = threads.values
    .filterNot(::isSnoozed)
    .mapNotNull { thread -> need(thread)?.let { thread to it } }
    .sortedBy { (_, request) -> request.text("createdAt") }
    .map { (thread, request) ->
      Waiting(
        environmentId,
        thread.getString("id"),
        request.getString("id"),
        drawn(thread.getString("title")),
        projectOf(thread),
        isQuestion = request.text("kind") == QUESTION,
        isElsewhere = request.optBoolean("userOnly"),
        since = request.text("createdAt"),
        wasPutOff = wasPutOff(thread)
      )
    }

  /** The threads that work and do not wait for the user, the last one that changed first. */
  fun working(): List<Working> = threads.values
    .filter { isBusy(it) && need(it) == null && isListed(it) && !isSnoozed(it) }
    .sortedByDescending { it.text("updatedAt") }
    .map { thread ->
      Working(
        environmentId,
        thread.getString("id"),
        drawn(thread.getString("title")),
        projectOf(thread)
      )
    }

  /** The threads with an agent at work. */
  fun busy(): Set<String> = threads.filterValues(::isBusy).keys.toSet()

  /** Whether any agent goes on by itself. One that waits for an answer that was put off does not. */
  fun isActive(): Boolean = threads.values.any { thread ->
    val request = thread.optJSONObject("pendingRuntimeRequest")
    isBusy(thread) && !(request?.optBoolean("blocking") == true && isSnoozed(thread))
  }

  /** When the next thread that was put off comes back, of which the environment sends no change. */
  fun nextWake(): Instant? = Instant.now().let { now ->
    threads.values.mapNotNull { it.time("snoozedUntil") }.filter { it > now }.minOrNull()
  }

  /** Those of the threads that [were] busy whose end is news, by the rules of T3 Code's alerts. */
  fun ended(were: Set<String>): List<Ended> = were.mapNotNull(threads::get)
    .filter { !isBusy(it) && need(it) == null }
    .filter { isListed(it) && it.text("settledOverride") != "settled" }
    .mapNotNull { thread ->
      val hasFailed = thread.text("status") == "failed"
      val isDone = thread.text("status") == "completed" &&
        !thread.optBoolean("latestRunStopRequested") && !thread.optBoolean("latestRunQuiet") &&
        !isSnoozed(thread)
      Ended(
        environmentId,
        thread.getString("id"),
        thread.text("latestRunId"),
        drawn(thread.getString("title")),
        projectOf(thread),
        hasFailed,
        thread.text("lastError")
      ).takeIf { hasFailed || isDone }
    }

  private fun projectOf(thread: JSONObject) = projects[thread.text("projectId")]?.let(::drawn)

  /** What the [thread] needs from the user, by the same rules: a request, or work that waits. */
  private fun need(thread: JSONObject): JSONObject? = when {
    // One that the provider started itself asks in the thread of its parent.
    isSubagent(thread) && thread.text("creationSource") == "provider" -> null
    else -> request(thread) ?: newestMark(thread)
  }

  private fun request(thread: JSONObject) = thread.optJSONObject("pendingRuntimeRequest")?.takeIf {
    // The agent that started a subagent answers its questions, and what it wanted to do is over
    // with its run.
    val isForUser = if (it.text("kind") == QUESTION) {
      it.optBoolean("userOnly")
    } else {
      thread.text("activityRunStatus") != null
    }
    it.text("kind") !in OTHER_KINDS && (isForUser || !isSubagent(thread))
  }

  private fun newestMark(thread: JSONObject) = marks(thread)
    .map {
      val since = it.text("needsUserActionAt").orEmpty()
      JSONObject()
        .put("id", "${it.getString("taskId")}@$since")
        .put("createdAt", since)
        .put("userOnly", true)
    }
    .maxByOrNull { it.getString("createdAt") + it.getString("id") }

  /** Work in the background that only the user can end. */
  private fun marks(thread: JSONObject) = thread.optJSONArray("pendingBackgroundTasks").objects()
    .filter { it.optBoolean("needsUserAction") }

  /**
   * Whether the user put the [thread] off and nothing that came up since calls for them, by the
   * rules of `effectiveSnoozed` in packages/client-runtime.
   */
  private fun isSnoozed(thread: JSONObject) = wasPutOff(thread) &&
    thread.time("snoozedUntil")?.let { it > Instant.now() } == true

  /** The environment keeps the time after it has passed. */
  private fun wasPutOff(thread: JSONObject) = thread.time("snoozedUntil") != null &&
    // What a subagent needs is asked of the user all the same.
    !isSubagent(thread) && !hasNews(thread, thread.time("snoozedAt"))

  private fun hasNews(thread: JSONObject, since: Instant?): Boolean {
    val request = thread.optJSONObject("pendingRuntimeRequest")
    val asks = marks(thread).map { it.time("needsUserActionAt") } +
      listOfNotNull(request).map { it.time("createdAt") }
    val asked = asks.filterNotNull().maxOrNull()
    val hasFailed = statusOf(thread) == "failed"
    // Older environments do not say when it failed.
    val end = if (thread.has("latestRunCompletedAt")) "latestRunCompletedAt" else "updatedAt"
    val failed = thread.time(end)
    return when {
      request != null && request.text("kind") != QUESTION -> true
      thread.optInt("pendingGuestMessageCount") > 0 -> true
      since == null -> asks.isNotEmpty() || hasFailed
      // One without a time may be new.
      asks.isNotEmpty() && (asked == null || asked > since) -> true
      else -> hasFailed && failed != null && failed > since
    }
  }

  private fun statusOf(thread: JSONObject) =
    thread.text("activityRunStatus") ?: thread.text("status")

  private fun isBusy(thread: JSONObject): Boolean {
    val status = statusOf(thread)
    if (status != "completed") return status in BUSY
    return thread.optJSONArray("pendingBackgroundTasks").objects().any { task ->
      val kind = task.text("kind")
      val wakes = kind == "monitor" && thread.optBoolean("latestRunBackgroundWake") &&
        !task.getString("taskId").startsWith("pull-request-watch:") &&
        thread.text("settledOverride") != "settled"
      task.optBoolean("awaited") || kind !in BACKGROUND || wakes
    }
  }

  /** The others show in the thread that started them, which tells how they went. */
  private fun isListed(thread: JSONObject): Boolean {
    val lineage = thread.optJSONObject("lineage") ?: JSONObject()
    return !isSubagent(thread) && !lineage.optBoolean("sideChat") &&
      !lineage.optBoolean("workflowStep") && thread.isNull("delegatedFrom")
  }

  private fun isSubagent(thread: JSONObject) =
    thread.optJSONObject("lineage")?.text("relationshipToParent") == "subagent"
}

/** Blocks its thread. */
internal fun EnvironmentClient.shell() =
  Shell(environmentId, read(listOf("shell"), "threads", "omitIdleSubagents", "omitOlderSettled"))
