import Foundation
import Testing

@testable import Wristline

/// Nobody may approve on a watch what the watch did not show them.
struct ApprovalTests {
  private func approval(_ prompt: String, options: JSON = .null) throws -> Approval {
    let thread: JSON = [
      "runtimeRequests": [
        [
          "id": "r", "kind": "command", "status": "pending",
          "responseCapability": ["type": "live"],
        ]
      ],
      "turnItems": [
        [
          "type": "approval_request", "requestId": "r", "prompt": .string(prompt),
          "options": options,
        ]
      ],
    ]
    let requests = try Requests(thread)
    guard case .approval(let approval)? = requests.open.first else { throw Trouble.unreadable }
    return approval
  }

  @Test func `a command that is too long to read can only be declined`() throws {
    let approval = try approval(String(repeating: "x", count: 2001))
    #expect(approval.text == nil)
    #expect(!approval.canApprove)
    #expect(approval.canDecline)
  }

  @Test func `characters that hide or reorder a command are named`() throws {
    #expect(try approval("rm\u{202E} -rf\u{200B} /").text == "rmU+202E -rfU+200B /")
    #expect(try approval("echo 👩🏽‍💻").text == "echo 👩🏽‍💻")
  }

  @Test func `an agent that offers no approval gets none`() throws {
    let approval = try approval("ls", options: [["decision": "decline"]])
    #expect(!approval.canApprove)
  }
}

/// A second thread, or a lost recording, is worse than sending late.
struct RecordingTests {
  @Test func `a recording keeps the thread it may have started`() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let recording = try Recording.new(in: folder)
    try Data([1, 0]).write(to: recording.url)
    let destination = Destination(
      projectID: "p", model: [:], runtimeMode: "approval-required", workspace: ["type": "root"])
    let start = ThreadStart(words: "Hello", environmentID: "e", destination: destination)
    try recording.save(start)

    let found = try #require(Recording.all(in: folder).first)
    #expect(try found.start()?.request == start.request)
    try found.delete()
    #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path).isEmpty)
  }
}
