import Foundation

/// What the user said to a thread. Its agent gets it at once if it can take it while it works, or
/// else after that. It stays in a file until it has arrived, and the environment takes it once
/// however often it is sent.
struct Reply: Hashable, Codable, Sendable, Identifiable {
  let thread: AgentThread
  let words: String
  private(set) var id = UUID().uuidString.lowercased()
  private var messageID = UUID().uuidString.lowercased()
  /// Whether it was sent, so that it may have arrived.
  private(set) var isSent = false

  init(_ words: String, to thread: AgentThread) {
    self.words = words
    self.thread = thread
  }

  func send(_ client: EnvironmentClient) async throws {
    _ = try await client.call(
      "orchestration.dispatchCommand",
      [
        "type": "message.dispatch",
        "commandId": .string(id),
        "createdBy": "user",
        "creationSource": "mobile",
        "threadId": .string(thread.threadID),
        "messageId": .string(messageID),
        "text": .string(words),
        "attachments": [],
        "deliveryIntent": "auto",
        "dispatchMode": ["type": "start_immediately"],
      ])
  }

  func sent() -> Reply {
    var reply = self
    reply.isSent = true
    return reply
  }

  /// The environment can repeat its refusal of the same message for good, so this is another one.
  func renewed() -> Reply { Reply(words, to: thread) }

  static func all(in folder: URL) -> [Reply] {
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    return files.filter { $0.hasSuffix(".reply") }.sorted().compactMap { name in
      let data = try? Data(contentsOf: folder.appending(path: name))
      return data.flatMap { try? JSONDecoder().decode(Reply.self, from: $0) }
    }
  }

  /// As it is in its file, or nothing if it has arrived or was deleted.
  func saved(in folder: URL) throws -> Reply? {
    let file = file(in: folder)
    guard FileManager.default.fileExists(atPath: file.path) else { return nil }
    return try JSONDecoder().decode(Reply.self, from: Data(contentsOf: file))
  }

  func save(in folder: URL) throws {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try JSONEncoder().encode(self)
      .write(to: file(in: folder), options: [.atomic, .completeFileProtectionUnlessOpen])
  }

  func delete(in folder: URL) throws {
    let file = file(in: folder)
    if FileManager.default.fileExists(atPath: file.path) {
      try FileManager.default.removeItem(at: file)
    }
  }

  private func file(in folder: URL) -> URL { folder.appending(path: "\(id).reply") }
}
