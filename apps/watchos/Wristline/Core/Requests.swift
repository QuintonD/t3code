import Foundation

/// More than this is not read on a watch before it is approved.
private let readableLength = 2000

let questionKind = "user_input"

/// Kinds that no T3 Code app shows as something to answer.
let otherKinds: Set = ["auth_refresh", "dynamic_tool_call"]

/// Something an agent waits for.
enum Ask: Equatable, Sendable {
  case approval(Approval)
  case questions(Questions)

  var requestID: String {
    switch self {
    case .approval(let approval): approval.requestID
    case .questions(let questions): questions.requestID
    }
  }
}

/// What an agent asks to do: a pending request of a thread, and the item that describes it.
struct Approval: Equatable, Sendable {
  let requestID: String
  let kind: String
  let app: String?
  /// All of it, or nothing if this watch cannot show all.
  let text: String?
  let remarks: [String]
  let canApprove: Bool
  let canDecline: Bool

  init(_ request: JSON, item: JSON?) throws {
    requestID = try request.needed("id")
    kind = try request.needed("kind")
    app = item?["appName"].text.map(drawn)
    let prompt = item?["prompt"].text.map(drawn)
    let isReadable = prompt.map {
      $0.contains { !$0.isWhitespace } && $0.utf16.count <= readableLength
    }
    text = isReadable == true ? prompt : nil
    var offered: [String: JSON] = ["accept": .null, "decline": .null]
    if case .array(let options)? = item?["options"] {
      offered = Dictionary(options.map { ($0["decision"].text ?? "", $0["warning"]) }) { $1 }
    }
    remarks = [item?["reason"], offered["accept"], offered["decline"]]
      .compactMap { $0?.text }.map(drawn)
    // Nobody may approve here what they cannot read here.
    canApprove = text != nil && offered["accept"] != nil
    canDecline = offered["decline"] != nil
  }
}

/// Questions that an agent asked together. They are answered in one go.
struct Questions: Equatable, Sendable {
  let requestID: String
  let list: [Question]
  var canAnswer: Bool { !list.isEmpty && list.allSatisfy(\.canAnswer) }

  init(_ request: JSON, item: JSON) throws {
    requestID = try request.needed("id")
    list = try item.neededItems("questions").map(Question.init)
  }
}

/// Follows the same rules as `resolvePendingUserInputAnswer` in packages/client-runtime.
struct Question: Equatable, Sendable, Identifiable {
  struct Choice: Hashable, Sendable {
    let label: String
    let detail: String?
    /// What the agent gets.
    let value: String
    /// A sketch or code that tells the choices apart. It needs a wider screen.
    let hasPreview: Bool

    init(_ saved: JSON) throws {
      let name = try saved.needed("label")
      label = drawn(name)
      detail = saved["description"].text.flatMap { $0 == name ? nil : drawn($0) }
      value =
        saved["value"].text ?? name.trimmingCharacters(in: .whitespacesAndNewlines)
      hasPreview = saved["preview"].text?.contains { !$0.isWhitespace } == true
    }
  }

  let id: String
  let text: String
  let choices: [Choice]
  let takesSeveral: Bool
  private let isRequired: Bool?
  private let atLeast: Double
  /// It can be left without an answer. Leaving one with several choices is an answer: none.
  let canSkip: Bool
  /// Words cannot stand in for choices that have to be made, and would replace a proposed text
  /// that this watch does not show.
  let takesWords: Bool
  var canAnswer: Bool {
    (!choices.isEmpty || canSkip || takesWords) && !choices.contains(where: \.hasPreview)
  }

  init(_ saved: JSON) throws {
    id = try saved.needed("id")
    text = drawn(try saved.needed("question"))
    choices = try saved.neededItems("options").map(Choice.init)
    takesSeveral = saved["multiSelect"].isTrue
    isRequired = saved["required"].isNull ? nil : saved["required"].isTrue
    atLeast = saved["minSelections"].number ?? 1
    canSkip = !takesSeveral && isRequired == false
    let mustChoose = takesSeveral && isRequired == true && !saved["minSelections"].isNull
    takesWords =
      (saved["allowCustomAnswer"].isNull || saved["allowCustomAnswer"].isTrue) && !mustChoose
      && saved["initialAnswer"].isNull
  }

  /// Returns nothing while more has to be picked.
  func answer(_ picked: [Choice]) -> JSON? {
    if !takesSeveral { return picked.first.map { .string($0.value) } }
    if picked.isEmpty { return isRequired == true ? nil : [] }
    return Double(picked.count) < atLeast ? nil : .array(picked.map { .string($0.value) })
  }
}

/// What was answered to a request. The environment keeps it with the request.
enum Verdict: Equatable, Sendable {
  case approved
  case declined
  case answered([String: JSON])

  /// Of a request, or of the command that answers one.
  init?(_ saved: JSON) {
    switch saved["decision"].text {
    case "accept", "acceptForSession", "acceptAlways": self = .approved
    case "decline", "cancel": self = .declined
    default:
      guard case .object(let answers) = saved["answers"] else { return nil }
      self = .answered(answers)
    }
  }
}

/// An answer to one request. The environment applies it once however often it is sent, and refuses
/// it when the request was closed in the meantime.
struct Answer: Equatable, Sendable {
  let requestID: String
  let verdict: Verdict
  private let command: JSON

  init(_ verdict: Verdict, to requestID: String, in threadID: String) {
    self.requestID = requestID
    self.verdict = verdict
    var command: [String: JSON] = [
      "type": "runtime-request.respond",
      "commandId": newID(),
      "threadId": .string(threadID),
      "requestId": .string(requestID),
      "creationSource": "mobile",
    ]
    switch verdict {
    case .approved: command["decision"] = "accept"
    case .declined: command["decision"] = "decline"
    case .answered(let answers): command["answers"] = .object(answers)
    }
    self.command = .object(command)
  }

  func send(_ client: EnvironmentClient) async throws {
    _ = try await client.call("orchestration.dispatchCommand", command)
  }
}

/// The requests of one thread.
struct Requests: Sendable {
  /// What it waits for. Approvals come first, as the list of threads names them, and of each kind
  /// what this watch can take.
  let open: [Ask]
  private let requests: [JSON]

  init(_ thread: JSON) throws {
    let requests = try thread.neededItems("runtimeRequests")
    let items = try thread.neededItems("turnItems")
    self.requests = requests
    let open: [Ask] =
      try requests
      .filter { $0["status"].text == "pending" && !otherKinds.contains($0["kind"].text ?? "") }
      // Without its agent process a request can no longer be answered.
      .filter { $0["responseCapability"]["type"].text != "not_resumable" }
      .compactMap { request in
        let isQuestion = request["kind"].text == questionKind
        let type = isQuestion ? "user_input_request" : "approval_request"
        let item = items.last {
          $0["type"].text == type && $0["requestId"] == request["id"]
        }
        if !isQuestion { return .approval(try Approval(request, item: item)) }
        return try item.map { .questions(try Questions(request, item: $0)) }
      }
    self.open = (0...3).flatMap { rank in open.filter { Self.rank($0) == rank } }
  }

  private static func rank(_ ask: Ask) -> Int {
    switch ask {
    case .approval(let approval): approval.canApprove ? 0 : 1
    case .questions(let questions): questions.canAnswer ? 2 : 3
    }
  }

  static func of(_ threadID: String, _ client: EnvironmentClient) async throws -> Requests {
    // Whatever this leaves out, the environment always sends what a pending request asks.
    let thread = try await client.read(
      "threads/\(threadID)/bounded", "deferWork", "deferTurns", "compactItemBodies",
      "pruneOffWindowMessages")
    return try Requests(thread["projection"])
  }

  /// Nothing if it was closed without an answer, or is not known any more.
  func verdict(of requestID: String) -> Verdict? {
    guard let request = requests.first(where: { $0["id"].text == requestID }) else { return nil }
    // A question that somebody dismissed holds a decision too: "cancel".
    if request["kind"].text == questionKind && request["answers"].isNull { return nil }
    return Verdict(request)
  }
}
