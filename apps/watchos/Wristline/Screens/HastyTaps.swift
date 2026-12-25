import SwiftUI

extension View {
  /// Lets a tap count only when the user could see for a moment what it does. The second of two
  /// quick taps on "Try again" would otherwise approve what the first one brought, and nobody has
  /// read. Each tap that comes too early starts the moment again. So does another `subject`, which
  /// is what the buttons are about, and coming back to the app.
  func withoutHastyTaps(subject: [Bool] = []) -> some View { modifier(Rest(subject: subject)) }
}

private struct Rest: ViewModifier {
  let subject: [Bool]
  /// The moment that is over.
  @State private var seen: Moment?
  @State private var hastyTaps = 0
  @Environment(\.scenePhase) private var phase

  private struct Moment: Equatable {
    let subject: [Bool]
    let isActive: Bool
    let hastyTaps: Int
  }

  func body(content: Content) -> some View {
    let now = Moment(subject: subject, isActive: phase == .active, hastyTaps: hastyTaps)
    content
      .overlay {
        // Takes the touches in place of what is below. The crown still scrolls.
        if seen != now { Color.clear.contentShape(.rect).onTapGesture { hastyTaps += 1 } }
      }
      .task(id: now) {
        seen = nil
        guard now.isActive else { return }
        // Longer than the pause between two taps of someone who does not look in between.
        try? await Task.sleep(for: .milliseconds(800))
        if !Task.isCancelled { seen = now }
      }
      .onDisappear { seen = nil }
  }
}
