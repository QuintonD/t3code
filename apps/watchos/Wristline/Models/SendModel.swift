import Foundation
import Observation

/// Turns a recording into a thread. The words are saved beside it with the IDs of the thread
/// before they are first sent, and both files stay until the environment has confirmed the thread.
@MainActor @Observable
final class SendModel {
  enum State: Equatable {
    /// The trouble is why the last try failed before a thread could have started.
    case choosing(Trouble?)
    case transcribing
    case starting
    /// The thread may have started. Sending it again is safe, starting over can make a second one.
    case unsure(Trouble)
    case started
    /// The recording was sent or deleted before.
    case gone
  }

  enum Offer {
    case loading
    case failed(Trouble)
    case ready(Projects)
  }

  let recording: Recording
  private(set) var state = State.choosing(nil)
  private(set) var environments: [Pairing] = []
  private(set) var environment: Pairing?
  private(set) var offer = Offer.loading
  private(set) var project: Project?
  private let watch: Watch

  /// So that a screen that is opened again shows the work under way and does not start it twice.
  private static var working: [Recording: SendModel] = [:]

  static func of(_ recording: Recording, on watch: Watch) -> SendModel {
    working[recording] ?? SendModel(recording, on: watch)
  }

  private init(_ recording: Recording, on watch: Watch) {
    self.recording = recording
    self.watch = watch
  }

  var projects: [Project] {
    if case .ready(let projects) = offer { projects.list } else { [] }
  }

  var isWorking: Bool { state == .transcribing || state == .starting }

  var canStart: Bool {
    guard case .choosing = state, case .ready = offer else { return false }
    return project != nil
  }

  /// Also after a computer was paired from here.
  func open() async {
    guard !isWorking, state != .started else { return }
    guard recording.size > 0 else {
      state = .gone
      return
    }
    do {
      environments = try await watch.pairings.all()
      if try recording.start() != nil {
        if case .unsure = state { return }
        await sendAgain()
        return
      }
    } catch {
      state = .choosing(Trouble(error))
      return
    }
    if environment == nil { await chooseLast() }
  }

  private func chooseLast() async {
    let last = watch.defaults.string(forKey: "environment")
    if let pairing = environments.first(where: { $0.id == last }) ?? environments.first {
      await choose(pairing)
    }
  }

  func choose(_ pairing: Pairing) async {
    environment = pairing
    project = nil
    offer = .loading
    let answer: Offer
    do {
      answer = .ready(try await Projects.of(watch.pairings.client(pairing.id)))
    } catch {
      answer = .failed(Trouble(error))
    }
    guard environment?.id == pairing.id, case .loading = offer else { return }
    offer = answer
    guard case .ready(let projects) = answer else { return }
    if let name = projects.name, name != pairing.name {
      try? await watch.pairings.rename(pairing.id, to: name)
      environments = (try? await watch.pairings.all()) ?? environments
      if environment?.id == pairing.id { environment?.name = name }
    }
    let last = watch.defaults.string(forKey: "project \(pairing.id)")
    if project == nil, environment?.id == pairing.id {
      project = projects.list.first { $0.id == last } ?? projects.list.first
    }
  }

  func choose(_ project: Project) {
    self.project = project
  }

  func start() async {
    guard canStart, case .ready(let projects) = offer, let project, let environment else { return }
    watch.defaults.set(environment.id, forKey: "environment")
    watch.defaults.set(project.id, forKey: "project \(environment.id)")
    await work(.transcribing) {
      do {
        let client = try await self.watch.pairings.client(environment.id)
        // First, because it takes a moment and the recording can take minutes.
        let destination = try await projects.destination(project, on: client)
        let words = try await client.transcribe(Data(contentsOf: self.recording.url))
        try self.recording.save(
          ThreadStart(words: words, environmentID: environment.id, destination: destination))
      } catch {
        return .choosing(Trouble(error))
      }
      self.state = .starting
      return await self.deliver()
    }
  }

  func sendAgain() async {
    await work(.starting) { await self.deliver() }
  }

  func startOver() async {
    guard case .unsure = state else { return }
    do {
      try recording.startOver()
      state = .choosing(nil)
      if environment == nil { await chooseLast() }
    } catch {
      state = .unsure(.storage)
    }
  }

  func delete() {
    guard !isWorking else { return }
    do {
      try recording.delete()
      state = .gone
    } catch {
      state = .choosing(.storage)
    }
  }

  private func deliver() async -> State {
    do {
      guard let start = try recording.start() else { return .gone }
      try await start.send(watch.pairings.client(start.environmentID))
    } catch {
      return .unsure(Trouble(error))
    }
    // The thread is there. What cannot be deleted only finds it again.
    try? recording.delete()
    return .started
  }

  /// Goes on when the screen is left, for as long as watchOS lets the app run.
  private func work(_ step: State, _ action: @escaping @MainActor () async -> State) async {
    guard !isWorking, Self.working[recording] == nil else { return }
    state = step
    Self.working[recording] = self
    await Task {
      state = await watch.finishing(action)
      Self.working[recording] = nil
    }.value
  }
}
