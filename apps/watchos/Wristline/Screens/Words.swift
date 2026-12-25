import SwiftUI

extension Trouble {
  var words: LocalizedStringResource {
    switch self {
    case .noAnswer: "No answer. Check that computer, and the connection of this watch."
    case .noSuchName:
      "This watch cannot find that name. Check its spelling, and the connection of this watch."
    case .badCertificate:
      "The certificate of that address is not trusted. Check the address, and the date of this watch."
    case .unexpected, .unreadable:
      "That address did not answer as T3 Code does. Check it, and that T3 Code is running."
    case .answered(let message): "The computer reports a problem: \(message)"
    case .threadGone: "That computer no longer has this thread."
    case .signedOut: "That computer no longer knows this watch. Pair it again."
    case .clock:
      "The clocks of this watch and that computer differ. Correct them, then try again."
    case .version: "This app does not fit the T3 Code on that computer. Update both."
    case .refused: "The computer refused this. Pair it again, or update T3 Code there."
    case .noSpeech:
      "That computer cannot turn speech into text yet. Install a speech model there in T3 Code."
    case .noWords: "No words were found in this recording."
    case .noModel:
      "No agent on that computer is ready to work. Check its providers in T3 Code."
    case .oneHour:
      "That code signs in for one hour only. Make one under Sharing & access in T3 Code."
    case .locked: "This watch cannot use its key now. Unlock it, then try again."
    case .storage: "This watch could not read or save a file. Free some space, then try again."
    }
  }
}

extension AgentThread.Status {
  var words: LocalizedStringKey? {
    switch self {
    case .working: "Working"
    case .failed: "Failed"
    case .idle: nil
    }
  }
}

extension PairModel.Problem {
  var words: LocalizedStringResource {
    switch self {
    case .badAddress: "That is not an address. Paste the pairing link from T3 Code."
    case .noCode: "Enter the pairing code from T3 Code too."
    case .notEncrypted: "That address is not encrypted. Use one that starts with https."
    case .trouble(.signedOut): "That code is wrong, used or too old. Make a new one in T3 Code."
    case .trouble(.refused):
      "That code cannot start work. Make another under Sharing & access in T3 Code."
    case .trouble(.noAnswer), .trouble(.noSuchName):
      """
      T3 Code did not answer at that address. This watch must reach the computer itself. For one \
      in a private network, such as Tailscale, use its T3 Connect address.
      """
    case .trouble(let trouble): trouble.words
    }
  }
}

extension Verdict {
  var words: LocalizedStringResource {
    switch self {
    case .approved: "Approved"
    case .declined: "Declined"
    case .answered: "Answered"
    }
  }

  /// For someone who has just answered something else.
  var wordsInstead: LocalizedStringResource {
    switch self {
    case .approved: "Already approved. Declining came too late."
    case .declined: "Already declined. Approving came too late."
    case .answered: "Already answered. This answer came too late."
    }
  }
}

/// A message that takes the screen, with what can be done about it.
struct Notice<Actions: View>: View {
  let text: LocalizedStringResource
  /// What the actions are about, for `withoutHastyTaps`.
  var subject: [Bool] = []
  @ViewBuilder let actions: Actions

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        Text(text).frame(maxWidth: .infinity, alignment: .leading)
        actions
      }
      .scenePadding(.horizontal)
    }
    .withoutHastyTaps(subject: subject)
  }
}

extension View {
  /// Double tap of thumb and finger, on the watches that have it.
  func startsOnDoubleTap() -> some View { modifier(DoubleTap()) }
}

/// It reaches a button below anything that lies over it, so it asks for itself.
private struct DoubleTap: ViewModifier {
  @Environment(\.isAtRest) private var isAtRest

  func body(content: Content) -> some View {
    if #available(watchOS 11, *) {
      content.handGestureShortcut(.primaryAction, isEnabled: isAtRest)
    } else {
      content
    }
  }
}
