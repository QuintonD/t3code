import Foundation

private let titleLength = 50

/// A thread to start, saved before it is first sent. Its IDs are part of it, so sending it again
/// after a lost answer or a killed app finds the same thread instead of starting a second one.
struct ThreadStart: Codable, Sendable {
  let environmentID: String
  let request: JSON

  init(words: String, environmentID: String, destination: Destination) {
    let title = words.split(whereSeparator: \.isWhitespace).joined(separator: " ")
      .prefix(titleLength).trimmingCharacters(in: .whitespaces)
    self.environmentID = environmentID
    request = [
      "commandId": newID(),
      "threadId": newID(),
      "creationSource": "mobile",
      "projectId": .string(destination.projectID),
      "title": .string(title),
      "generateTitle": true,
      "modelSelection": destination.model,
      "runtimeMode": .string(destination.runtimeMode),
      "interactionMode": "default",
      "workspaceStrategy": destination.workspace,
      "initialMessage": [
        "messageId": newID(), "text": .string(words), "attachments": [],
      ],
    ]
  }

  /// No failure proves that there is no thread: this send or an earlier one may have made it
  /// before it failed. The environment can also repeat an error for the same IDs for good, so
  /// starting over is up to the user.
  func send(_ client: EnvironmentClient) async throws {
    for pause in [1, 1, 0] {
      do {
        _ = try await client.call("orchestration.launchThread", request)
        return
      } catch let trouble as Trouble {
        let mayPass = [.noAnswer, .unexpected, .unreadable].contains(trouble)
        guard mayPass, pause > 0 else { throw trouble }
        try await Task.sleep(for: .seconds(pause))
      }
    }
  }
}

/// What was dictated and has not become a thread yet: 16 kHz mono 16-bit samples, and beside them
/// the thread that they start, once that may have been sent.
struct Recording: Hashable, Identifiable, Sendable {
  let url: URL

  var id: URL { url }
  private var startURL: URL { url.deletingPathExtension().appendingPathExtension("json") }

  static func new(in folder: URL) throws -> Recording {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // Many watches have an `Int` of 32 bits, which is too small for this.
    let name = "\(Int64(Date.now.timeIntervalSince1970 * 1000)).pcm"
    return Recording(url: folder.appendingPathComponent(name))
  }

  /// Newest first. One without a sound in it is no recording, and a start without its samples is
  /// done, see `delete`.
  static func all(in folder: URL) -> [Recording] {
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    for start in files where start.hasSuffix(".json") {
      if files.contains(String(start.dropLast(4)) + "pcm") { continue }
      try? FileManager.default.removeItem(at: folder.appendingPathComponent(start))
    }
    return files.filter { $0.hasSuffix(".pcm") }.sorted(by: >)
      .map { Recording(url: folder.appendingPathComponent($0)) }
      .filter { $0.size > 0 }
  }

  var size: Int {
    let attributes = try? FileManager.default.attributesOfItem(atPath: url.path)
    return (attributes?[.size] as? NSNumber)?.intValue ?? 0
  }

  var date: Date {
    Date(
      timeIntervalSince1970: (Double(url.deletingPathExtension().lastPathComponent) ?? 0) / 1000)
  }

  /// Fails if there is one that cannot be read, because a second thread could follow then.
  func start() throws -> ThreadStart? {
    guard FileManager.default.fileExists(atPath: startURL.path) else { return nil }
    return try JSONDecoder().decode(ThreadStart.self, from: Data(contentsOf: startURL))
  }

  func save(_ start: ThreadStart) throws {
    try JSONEncoder().encode(start)
      .write(to: startURL, options: [.atomic, .completeFileProtectionUnlessOpen])
  }

  func startOver() throws { try remove(startURL) }

  /// The samples go first: a start without them is done.
  func delete() throws {
    try remove(url)
    try? remove(startURL)
  }

  private func remove(_ url: URL) throws {
    if FileManager.default.fileExists(atPath: url.path) {
      try FileManager.default.removeItem(at: url)
    }
  }
}
