import Observation

/// What home shows: the threads of every computer, and what was not sent.
@MainActor @Observable
final class HomeModel {
  private(set) var paired: [Pairing] = []
  private(set) var unsent: [Recording] = []
  private(set) var replies: [Reply] = []
  private(set) var trouble: Trouble?
  private var answers: [String: Result<Shell, Trouble>] = [:]
  private var looks = 0
  private let watch: Watch

  init(on watch: Watch) { self.watch = watch }

  var waiting: [Waiting] {
    let all = shells.flatMap(\.waiting)
    return all.filter { !$0.isElsewhere } + all.filter(\.isElsewhere)
  }

  /// The ones at work first.
  var others: [AgentThread] {
    let all = shells.flatMap(\.others)
    return all.filter { $0.status == .working } + all.filter { $0.status != .working }
  }

  private var shells: [Shell] { paired.compactMap { try? answers[$0.id]?.get() } }

  /// These two are said, because silence would read as "nothing waits for you".
  var isAsking: Bool { paired.contains { answers[$0.id] == nil } }
  var failed: [(pairing: Pairing, trouble: Trouble)] {
    paired.compactMap { pairing in
      guard case .failure(let trouble) = answers[pairing.id] else { return nil }
      return (pairing, trouble)
    }
  }

  /// Which computer and project a thread is in. One computer alone goes without saying.
  func place(_ environmentID: String, _ project: String?) -> String? {
    let computer = paired.count > 1 ? paired.first { $0.id == environmentID } : nil
    let parts = [computer.map(name), project].compactMap { $0 }
    return parts.isEmpty ? nil : parts.joined(separator: ", ")
  }

  func name(of pairing: Pairing) -> String { pairing.shownName(among: paired) }

  func look() async {
    looks += 1
    let look = looks
    unsent = Recording.all(in: watch.recordings)
    replies = Reply.all(in: watch.recordings)
    do {
      paired = try await watch.pairings.all()
      trouble = nil
    } catch {
      trouble = Trouble(error)
      return
    }
    await withTaskGroup(of: (String, Result<Shell, Trouble>)?.self) { group in
      for pairing in paired {
        group.addTask { [pairings = watch.pairings] in
          let answer: Result<Shell, Trouble>
          do {
            answer = .success(try await Shell.of(pairings.client(pairing.id)))
          } catch {
            // Nobody waits for it any more, so it says nothing about that computer.
            if Task.isCancelled { return nil }
            answer = .failure(Trouble(error))
          }
          return (pairing.id, answer)
        }
      }
      // A slow answer to an earlier look would bring back what was just answered.
      for await case (let id, let answer)? in group where look == looks { answers[id] = answer }
    }
  }

  func forget(_ pairing: Pairing) async {
    do {
      try await watch.pairings.remove(pairing.id)
      answers[pairing.id] = nil
    } catch {
      trouble = Trouble(error)
    }
    await look()
  }
}

extension Pairing {
  /// Its address, until its name is known or if another one has the same.
  func shownName(among all: [Pairing]) -> String {
    guard let name, all.count(where: { $0.name == name }) < 2 else { return address.shown }
    return name
  }
}
