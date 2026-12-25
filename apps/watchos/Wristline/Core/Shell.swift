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

/// Reads which threads wait for the user, longest waiting first.
func waiting(_ client: EnvironmentClient) async throws -> [Waiting] {
  let shell = try await client.read("shell", "omitIdleSubagents", "omitOlderSettled")
  return try waiting(in: shell, of: client.environmentID)
}

func waiting(in shell: JSON, of environmentID: String) throws -> [Waiting] {
  let titles = Dictionary(shell["projects"].items.map { ($0["id"], $0["title"].text) }) { $1 }
  return try shell.neededItems("threads").compactMap { thread in
    guard let request = need(thread) else { return nil }
    return Waiting(
      environmentID: environmentID, threadID: try thread.needed("id"),
      requestID: try request.needed("id"), title: drawn(try thread.needed("title")),
      project: titles[thread["projectId"]]?.map(drawn),
      isQuestion: request["kind"].text == questionKind,
      isElsewhere: request["userOnly"].isTrue, since: request["createdAt"].text ?? "")
  }
  .sorted { $0.since < $1.since }
}

/// What the thread needs from the user, by the rules of the other apps: a request, or work that
/// waits.
private func need(_ thread: JSON) -> JSON? {
  let request = thread["pendingRuntimeRequest"]
  if !request.isNull, !otherKinds.contains(request["kind"].text ?? "") {
    let isSubagent = thread["lineage"]["relationshipToParent"].text == "subagent"
    // The agent that started a subagent answers its questions.
    let isForUser = request["userOnly"].isTrue || request["kind"].text != questionKind
    if isForUser || !isSubagent { return request }
  }
  return thread["pendingBackgroundTasks"].items
    .filter { $0["needsUserAction"].isTrue }
    .map { task -> (since: String, id: String) in
      let since = task["needsUserActionAt"].text ?? ""
      return (since, "\(task["taskId"].text ?? "")@\(since)")
    }
    .max { ($0.since, $0.id) < ($1.since, $1.id) }
    .map { ["id": .string($0.id), "createdAt": .string($0.since), "userOnly": true] }
}
