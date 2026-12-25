import CryptoKit
import SwiftUI

/// Only on the throwaway branch that takes pictures: sample data in place of a paired computer.
enum Shots {
  private static let environment = ProcessInfo.processInfo.environment
  static let name = environment["SHOT"] ?? "home"
  private static let folder = URL.temporaryDirectory.appending(path: "recordings")
  private static let id = environment["SHOT_ID"] ?? ""

  static let watch: Watch = {
    let secret = P256.Signing.PrivateKey()
    let pairing = Pairing(
      environmentID: id, address: Address("http://127.0.0.1:8099")!, token: "t", name: "Workstation")
    let data = name.hasPrefix("pair") || name == "empty" ? nil : try! JSONEncoder().encode([pairing])
    return Watch(
      pairings: Pairings(
        store: .init(
          read: { data }, write: { _ in },
          key: { ProofKey(publicKey: secret.publicKey) { try secret.signature(for: $0) } })),
      recordings: folder, defaults: UserDefaults(suiteName: "shots")!,
      keepAwake: { end in Task { await end() } })
  }()

  @MainActor static func open() async {
    try? FileManager.default.removeItem(at: folder)
    let route = Route.shared
    do {
      switch name {
      case "dictate": route.dictate()
      case "pair": route.places = [.pair]
      case "send", "send-end":
        let recording = try Recording.new(in: folder)
        try Data(repeating: 1, count: 64_000).write(to: recording.url)
        route.places = [.send(recording)]
      case "approve", "approve-end", "question":
        let all = try await waiting(watch.pairings.client(id))
        if let one = all.first(where: { $0.isQuestion == (name == "question") }) {
          route.places = [.ask(one)]
        }
      default: break
      }
    } catch { print("SHOT FAILED", error) }
  }
}
