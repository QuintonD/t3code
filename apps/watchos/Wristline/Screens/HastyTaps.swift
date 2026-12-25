import SwiftUI

extension EnvironmentValues {
  /// Whether the user could see for a moment what the buttons around do.
  @Entry var isAtRest = true
  /// Whether Dictate lies over it.
  @Entry var isCovered = false
}

extension View {
  /// Lets a tap count only when the user could see for a moment what it does. The second of two
  /// quick taps on "Try again" would otherwise approve what the first one brought, and nobody has
  /// read. Each tap that comes too early starts the moment again. So does another `subject`, which
  /// is what the buttons are about, and coming back to the app or from Dictate. A finger cannot
  /// scroll either until then, but the crown can.
  func withoutHastyTaps(subject: [Bool] = []) -> some View { modifier(Rest(subject: subject)) }
}

private struct Rest: ViewModifier {
  let subject: [Bool]
  /// The moment that is over.
  @State private var seen: Moment?
  @State private var hastyTaps = 0
  @Environment(\.scenePhase) private var phase
  @Environment(\.isCovered) private var isCovered

  private struct Moment: Equatable {
    let subject: [Bool]
    let isOnTop: Bool
    let hastyTaps: Int
  }

  func body(content: Content) -> some View {
    let isOnTop = phase == .active && !isCovered
    let now = Moment(subject: subject, isOnTop: isOnTop, hastyTaps: hastyTaps)
    content
      .environment(\.isAtRest, seen == now)
      .overlay {
        // Takes the touches in place of what is below, also at the edges, where lists go on.
        if seen != now {
          Color.clear.contentShape(.rect).onTapGesture { hastyTaps += 1 }.ignoresSafeArea()
        }
      }
      // A tap that does nothing would otherwise read as a watch that hangs.
      .sensoryFeedback(.failure, trigger: hastyTaps)
      .task(id: now) {
        seen = nil
        guard now.isOnTop else { return }
        // Longer than the pause between two taps of someone who does not look in between.
        try? await Task.sleep(for: .milliseconds(800))
        if !Task.isCancelled { seen = now }
      }
      .onDisappear { seen = nil }
  }
}
