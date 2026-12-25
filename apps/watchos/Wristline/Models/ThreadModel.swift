import Foundation
import Observation

/// Shows one thread in short, and sends what the user says to it.
@MainActor @Observable
final class ThreadModel {
  enum State: Equatable {
    case loading
    case failed(Trouble)
    case open(Glance)
    /// The agent stands still for the request, if it still does, and would get the reply only
    /// after that.
    case held(Reply, Ask?)
    case sending
    /// The trouble is why, if that is known.
    case unsent(Reply, Trouble?)
    case sent
    /// The reply was sent or deleted before.
    case gone
  }

  let thread: AgentThread
  private(set) var state: State
  private let watch: Watch

  /// So that a reply that is opened again from home shows the sending under way.
  private static var working: [String: ThreadModel] = [:]

  static func of(_ thread: AgentThread, _ unsent: Reply?, on watch: Watch) -> ThreadModel {
    unsent.flatMap { working[$0.id] } ?? ThreadModel(thread, unsent, on: watch)
  }

  private init(_ thread: AgentThread, _ unsent: Reply?, on watch: Watch) {
    self.thread = thread
    self.watch = watch
    state = unsent.map { .unsent($0, nil) } ?? .loading
  }

  /// Shows what is known already until the new is there.
  func look() async {
    let before = state
    switch before {
    case .loading, .failed: state = .loading
    case .open, .held: break
    case .unsent(let reply, nil): return await open(reply)
    case .unsent, .sending, .sent, .gone: return
    }
    let start = state
    let next: State
    do {
      let glance = try await glance()
      if case .held(let reply, _) = before {
        next = .held(reply, glance.ask)
      } else {
        next = .open(glance)
      }
    } catch {
      // A look that was given up says nothing.
      if Task.isCancelled { return }
      next = start == .loading ? .failed(Trouble(error)) : start
    }
    if state == start { state = next }
  }

  /// Home can show a reply as it was before its last sending came to an end.
  private func open(_ reply: Reply) async {
    do {
      guard let reply = try reply.saved(in: watch.recordings) else {
        state = .gone
        return
      }
      state = .unsent(reply, nil)
      // One that may have arrived is only confirmed by sending it again.
      if reply.isSent { await send(reply) }
    } catch {
      state = .unsent(reply, .storage)
    }
  }

  func reply(_ words: String) async {
    guard case .open = state else { return }
    let words = words.trimmingCharacters(in: .whitespacesAndNewlines)
    if !words.isEmpty { await send(Reply(words, to: thread)) }
  }

  /// Asks first if the agent waits for something else, unless the user `knows`.
  func send(_ reply: Reply, knows: Bool = false) async {
    guard state != .sending, state != .sent, Self.working[reply.id] == nil else { return }
    state = .sending
    Self.working[reply.id] = self
    await Task {
      state = await watch.finishing { await self.deliver(reply, knows: knows) }
      Self.working[reply.id] = nil
    }.value
  }

  func delete(_ reply: Reply) async {
    do {
      try reply.delete(in: watch.recordings)
      state = .loading
      await look()
    } catch {
      state = .unsent(reply, .storage)
    }
  }

  private func deliver(_ reply: Reply, knows: Bool) async -> State {
    var reply = reply
    do {
      try reply.save(in: watch.recordings)
      if !reply.isSent, !knows, let ask = try await glance().ask { return .held(reply, ask) }
      let client = try await watch.pairings.client(thread.environmentID)
      let sent = reply.sent()
      try sent.save(in: watch.recordings)
      reply = sent
      try await reply.send(client)
    } catch {
      let trouble = Trouble(error)
      guard case .answered = trouble else { return .unsent(reply, trouble) }
      let next = reply.renewed()
      // The new one first, so that the words are never nowhere.
      guard (try? next.save(in: watch.recordings)) != nil else { return .unsent(reply, trouble) }
      try? reply.delete(in: watch.recordings)
      return .unsent(next, trouble)
    }
    // It has arrived. What cannot be deleted is only confirmed again.
    try? reply.delete(in: watch.recordings)
    return .sent
  }

  private func glance() async throws -> Glance {
    try await Glance.of(thread.threadID, watch.pairings.client(thread.environmentID))
  }
}
