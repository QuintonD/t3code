import Foundation

/// What the screens share on this watch.
struct Watch: Sendable {
  let pairings: Pairings
  /// Left out of backups.
  let recordings: URL
  nonisolated(unsafe) let defaults: UserDefaults
  /// Asks watchOS to let work that has begun finish when the wrist goes down.
  let keepAwake: @Sendable (_ isOver: @escaping @Sendable () async -> Void) -> Void

  @MainActor
  func finishing<Outcome: Sendable>(_ work: @MainActor () async -> Outcome) async -> Outcome {
    let (over, end) = AsyncStream<Never>.makeStream()
    keepAwake { for await _ in over {} }
    defer { end.finish() }
    return await work()
  }
}

extension Trouble {
  init(_ error: any Error) {
    switch error {
    case let trouble as Trouble: self = trouble
    case is CancellationError: self = .noAnswer
    default: self = .storage
    }
  }
}
