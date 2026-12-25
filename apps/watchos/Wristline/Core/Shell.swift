import Foundation

/// A thread that waits until the user approves something or answers a question.
struct Waiting: Hashable, Identifiable, Sendable {
  let environmentID: String
  let threadID: String
  let requestID: String
  let title: String
  let project: String?
  let isQuestion: Bool
  /// It needs a keyboard or a browser, so T3 Code itself.
  let isElsewhere: Bool
  fileprivate let since: String

  var id: String { "\(environmentID) \(requestID)" }
}

extension Waiting {
  /// The request that `thread` was found to wait for.
  init(_ ask: Ask, in thread: AgentThread) {
    environmentID = thread.environmentID
    threadID = thread.threadID
    requestID = ask.requestID
    title = thread.title
    project = thread.project
    if case .questions = ask { isQuestion = true } else { isQuestion = false }
    isElsewhere = false
    since = ""
  }
}

/// A thread that does not wait for the user.
struct AgentThread: Hashable, Codable, Identifiable, Sendable {
  enum Status: Codable {
    case working, failed, idle

    /// Of a run, or of a thread as its last run left it.
    init(_ status: String?) {
      self = busy.contains(status ?? "") ? .working : status == "failed" ? .failed : .idle
    }
  }

  let environmentID: String
  let threadID: String
  let title: String
  let project: String?
  let status: Status

  var id: String { "\(environmentID) \(threadID)" }
}

/// The threads of one environment that a watch shows.
struct Shell: Sendable {
  /// Longest waiting first, without the ones that the user put off.
  let waiting: [Waiting]
  /// The ones at work, and then a few that ended, the last one that changed first.
  let others: [AgentThread]

  static func of(_ client: EnvironmentClient) async throws -> Shell {
    let shell = try await client.read("shell", "omitIdleSubagents", "omitOlderSettled")
    return try Shell(shell, of: client.environmentID)
  }

  init(_ shell: JSON, of environmentID: String, now: Date = .now) throws {
    let now = now.formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: true))
    let titles = Dictionary(shell["projects"].items.map { ($0["id"], $0["title"].text) }) { $1 }
    let threads = try shell.neededItems("threads")
    waiting =
      try threads
      .filter { !isSnoozed($0, now) }
      .compactMap { thread in
        guard let request = need(thread) else { return nil }
        return Waiting(
          environmentID: environmentID, threadID: try thread.needed("id"),
          requestID: try request.needed("id"), title: drawn(try thread.needed("title")),
          project: titles[thread["projectId"]]?.map(drawn),
          isQuestion: request["kind"].text == questionKind,
          isElsewhere: request["userOnly"].isTrue, since: request["createdAt"].text ?? "")
      }
      .sorted { $0.since < $1.since }
    let others =
      try threads
      .filter { need($0) == nil && isListed($0) && !isSnoozed($0, now) }
      .sorted { ($0["updatedAt"].text ?? "") > ($1["updatedAt"].text ?? "") }
      .map { thread in
        let status = thread["status"].text
        return (
          isSettled: thread["settledOverride"].text == "settled" || status == "idle",
          thread: AgentThread(
            environmentID: environmentID, threadID: try thread.needed("id"),
            title: drawn(try thread.needed("title")),
            project: titles[thread["projectId"]]?.map(drawn),
            status: isBusy(thread) ? .working : .init(status))
        )
      }
    let working = others.map(\.thread).filter { $0.status == .working }
    let ended = others.filter { !$0.isSettled && $0.thread.status != .working }.map(\.thread)
    self.others = working + ended.prefix(endedCount)
  }
}

private let endedCount = 5
private let busy: Set = ["queued", "preparing", "starting", "running", "waiting"]

/// Work in the background counts if the agent goes on when it ends. As often it is a server that
/// was left running.
private func isBusy(_ thread: JSON) -> Bool {
  let status = thread["activityRunStatus"].text ?? thread["status"].text ?? ""
  if status != "completed" { return busy.contains(status) }
  return thread["pendingBackgroundTasks"].items.contains { task in
    let kind = task["kind"].text ?? ""
    let isWatch = task["taskId"].text?.hasPrefix("pull-request-watch:") == true
    let wakes =
      kind == "monitor" && !isWatch && thread["latestRunBackgroundWake"].isTrue
      && thread["settledOverride"].text != "settled"
    return task["awaited"].isTrue || !["command", "monitor"].contains(kind) || wakes
  }
}

/// The others show in the thread that started them, which tells how they went.
private func isListed(_ thread: JSON) -> Bool {
  let lineage = thread["lineage"]
  return !isSubagent(thread) && !lineage["sideChat"].isTrue && !lineage["workflowStep"].isTrue
    && thread["delegatedFrom"].isNull
}

/// Whether the user put the thread off and nothing that came up since calls for them, by the rules
/// of `effectiveSnoozed` in packages/client-runtime. What a subagent needs is asked all the same.
/// All times are written alike, so they compare as text.
private func isSnoozed(_ thread: JSON, _ now: String) -> Bool {
  guard let until = thread["snoozedUntil"].text, until > now, !isSubagent(thread) else {
    return false
  }
  return !hasNews(thread, since: thread["snoozedAt"].text)
}

private func hasNews(_ thread: JSON, since: String?) -> Bool {
  let request = thread["pendingRuntimeRequest"]
  if !request.isNull, request["kind"].text != questionKind { return true }
  if (thread["pendingGuestMessageCount"].number ?? 0) > 0 { return true }
  let marks = marks(thread)
  let hasFailed = (thread["activityRunStatus"].text ?? thread["status"].text) == "failed"
  let isAsking = !request.isNull || !marks.isEmpty
  guard let since else { return isAsking || hasFailed }
  if isAsking {
    // One without a time may be new.
    let asked = (marks.map { $0["needsUserActionAt"].text } + [request["createdAt"].text])
      .compactMap { $0 }.max()
    if asked.map({ $0 > since }) ?? true { return true }
  }
  // Older environments do not say when it failed.
  let end = thread.fields["latestRunCompletedAt"] ?? thread["updatedAt"]
  return hasFailed && (end.text ?? "") > since
}

/// Work in the background that only the user can end.
private func marks(_ thread: JSON) -> [JSON] {
  thread["pendingBackgroundTasks"].items.filter { $0["needsUserAction"].isTrue }
}

private func isSubagent(_ thread: JSON) -> Bool {
  thread["lineage"]["relationshipToParent"].text == "subagent"
}

/// What the thread needs from the user, by the rules of the other apps: a request, or work that
/// waits.
private func need(_ thread: JSON) -> JSON? {
  // One that the provider started itself asks in the thread of its parent.
  if isSubagent(thread), thread["creationSource"].text == "provider" { return nil }
  let request = thread["pendingRuntimeRequest"]
  if !request.isNull, !otherKinds.contains(request["kind"].text ?? "") {
    let isQuestion = request["kind"].text == questionKind
    // The agent that started a subagent answers its questions, and the end of its run closes what
    // it wanted to do.
    let isForUser =
      isQuestion ? request["userOnly"].isTrue : !thread["activityRunStatus"].isNull
    if isForUser || !isSubagent(thread) { return request }
  }
  return marks(thread)
    .map { task -> (since: String, id: String) in
      let since = task["needsUserActionAt"].text ?? ""
      return (since, "\(task["taskId"].text ?? "")@\(since)")
    }
    .max { ($0.since, $0.id) < ($1.since, $1.id) }
    .map { ["id": .string($0.id), "createdAt": .string($0.since), "userOnly": true] }
}
