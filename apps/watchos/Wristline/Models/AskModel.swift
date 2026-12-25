import Observation

/// Shows what a thread waits for and sends the answer, never later than the user asked for.
@MainActor @Observable
final class AskModel {
  enum State: Equatable {
    case loading
    case failed(Trouble)
    /// The refusal is why the environment did not take the last answer.
    case open(Ask, refusal: Trouble?)
    case sending
    /// The answer may have arrived. The same one is safe to send again.
    case unsure(Answer, Trouble)
    case done(Verdict)
    /// Answered or ended, but not by what the user has just answered. Nothing if it is not known
    /// how.
    case closed(Verdict?)
  }

  let subject: Waiting
  private(set) var state = State.loading
  private let watch: Watch
  private var requestID: String { subject.requestID }

  init(_ subject: Waiting, on watch: Watch) {
    self.subject = subject
    self.watch = watch
  }

  /// Someone else can have answered while the screen was covered. Another request never takes the
  /// place of this one: it could get a tap that was meant for this.
  func look() async {
    let before = state
    switch before {
    case .loading, .failed:
      state = .loading
      let now = await read(answered: nil, refusal: nil)
      // A look that was given up says nothing. The next one follows when the screen is back, and
      // the user may have answered already what that one found.
      if !Task.isCancelled, state == .loading { state = now }
    case .open(_, let refusal):
      let now = await read(answered: nil, refusal: refusal)
      if state == before, case .closed = now { state = now }
    default: break
    }
  }

  func send(_ verdict: Verdict) async {
    guard case .open(let ask, _) = state else { return }
    await send(Answer(verdict, to: ask.requestID, in: subject.threadID))
  }

  func sendAgain() async {
    guard case .unsure(let answer, _) = state else { return }
    await send(answer)
  }

  private func send(_ answer: Answer) async {
    state = .sending
    state = await watch.finishing {
      do {
        try await answer.send(self.watch.pairings.client(self.subject.environmentID))
        return .done(answer.verdict)
      } catch {
        let trouble = Trouble(error)
        // An error that the environment answered with is final. After it, only what it holds counts:
        // the confirmation of an earlier try can have been lost.
        guard case .answered = trouble else { return .unsure(answer, trouble) }
        let now = await self.read(answered: answer.verdict, refusal: trouble)
        if case .failed(let reason) = now { return .unsure(answer, reason) }
        return now
      }
    }
  }

  private func read(answered: Verdict?, refusal: Trouble?) async -> State {
    do {
      let client = try await watch.pairings.client(subject.environmentID)
      let requests = try await Requests.of(subject.threadID, client)
      if let ask = requests.open.first(where: { $0.requestID == requestID }) {
        return .open(ask, refusal: refusal)
      }
      let known = requests.verdict(of: requestID)
      if let known, known == answered { return .done(known) }
      return .closed(answered == nil ? nil : known)
    } catch {
      let trouble = Trouble(error)
      return trouble == .threadGone ? .closed(nil) : .failed(trouble)
    }
  }
}
