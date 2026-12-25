import AppIntents
import SwiftUI

@main
struct WristlineApp: App {
  var body: some Scene {
    WindowGroup { HomeView(watch: Shots.watch).defaultScrollAnchor(Shots.name.hasSuffix("-end") ? .bottom : .top).task { await Shots.open() } }
      .environment(Route.shared)
  }
}

/// Where the app is. Siri and buttons can take it to Dictate.
@MainActor @Observable
final class Route {
  static let shared = Route()

  enum Place: Hashable {
    case ask(Waiting)
    case send(Recording)
    case pair
  }

  var places: [Place] = []
  /// The screen that listens lies over everything while there is one.
  var dictation: VoiceRecorder?

  /// Listens anew, unless it does already: what is being said must not be cut off.
  func dictate() {
    if dictation?.isEnded ?? true { dictation = VoiceRecorder() }
  }
}

struct DictateIntent: AppIntent {
  static let title: LocalizedStringResource = "Dictate"
  static let description = IntentDescription("Opens Wristline already listening.")
  static let openAppWhenRun = true

  @MainActor
  func perform() async throws -> some IntentResult {
    Route.shared.dictate()
    return .result()
  }
}

/// What the Shortcuts app, Siri and the Action button of a watch that has one can start.
struct WristlineShortcuts: AppShortcutsProvider {
  static var appShortcuts: [AppShortcut] {
    AppShortcut(
      intent: DictateIntent(), phrases: ["Dictate in \(.applicationName)"],
      shortTitle: "Dictate", systemImageName: "mic.fill")
  }
}
