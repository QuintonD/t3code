import Foundation

/// About a minute of reading. The rest is for a bigger screen.
private let shownLength = 700

/// A thread in short.
struct Glance: Equatable, Sendable {
  /// What it waits for.
  let ask: Ask?
  /// What its agent said last. It is empty if that was only code, and missing if it said nothing.
  let words: String?
  let status: AgentThread.Status

  init(_ thread: JSON) throws {
    ask = try Requests(thread).open.first
    words =
      try thread.neededItems("messages")
      .filter { $0["role"].text == "assistant" }
      .max { ($0["createdAt"].text ?? "") < ($1["createdAt"].text ?? "") }?["text"].text
      .flatMap { $0.contains { !$0.isWhitespace } ? shortened(drawn(plain($0))) : nil }
    let runs = try thread.neededItems("runs")
    status = .init(
      runs.max { ($0["ordinal"].number ?? 0) < ($1["ordinal"].number ?? 0) }?["status"].text)
  }

  static func of(_ threadID: String, _ client: EnvironmentClient) async throws -> Glance {
    try Glance(await client.thread(threadID))
  }
}

extension EnvironmentClient {
  func thread(_ threadID: String) async throws -> JSON {
    // Whatever this leaves out, the environment always sends what a pending request asks.
    try await read(
      "threads/\(threadID)/bounded", "deferWork", "deferTurns", "compactItemBodies",
      "pruneOffWindowMessages")["projection"]
  }
}

/// The words in Markdown, one paragraph or item to a line, without code.
func plain(_ text: String) -> String {
  // An agent can write anything, and these patterns take very long for some long lines.
  String(text.prefix(4000))
    .replacingMatches(of: "(?s)```.*?(```|$)", with: "")
    .split(whereSeparator: \.isNewline)
    .map { line in
      String(line)
        // Headings, quotes and lists. The space tells them from a minus, an option or a number.
        .replacingMatches(of: #"^\s*((#{1,6}|>|[*+-])\s+){1,9}"#, with: "")
        .replacingMatches(of: #"(?<![\w*])\*\*(\S(?:.*?\S)??)\*\*(?![\w*])"#, with: "$1")
        .replacing("`", with: "")
        .replacingMatches(of: #"!?\[([^]]*)]\([^)]*\)"#, with: "$1")
        .trimmingCharacters(in: .whitespaces)
    }
    .filter { !$0.isEmpty }
    .joined(separator: "\n")
}

/// Cut between words where it can be.
private func shortened(_ text: String) -> String {
  guard text.count > shownLength else { return text }
  let cut = text.prefix(shownLength - 1)
  let words = cut[..<(cut.lastIndex(of: " ") ?? cut.endIndex)]
  let end = words.count > shownLength / 2 ? words : cut
  return end.trimmingCharacters(in: .whitespacesAndNewlines) + "…"
}

extension String {
  fileprivate func replacingMatches(of pattern: String, with template: String) -> String {
    replacingOccurrences(of: pattern, with: template, options: .regularExpression)
  }
}
