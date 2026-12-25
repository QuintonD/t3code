import SwiftUI

struct AskView: View {
  let place: String?
  @State private var model: AskModel
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase

  init(_ thread: Waiting, place: String?, on watch: Watch) {
    self.place = place
    _model = State(initialValue: AskModel(thread, on: watch))
  }

  var body: some View {
    Group {
      switch model.state {
      case .loading: ProgressView("Loading")
      case .sending: ProgressView("Sending")
      case .failed(let trouble):
        Notice(text: trouble.words) { Button("Try again") { Task { await model.look() } } }
      case .open(.approval(let approval), let refusal): approve(approval, refusal)
      case .open(.questions(let questions), let refusal):
        QuestionsView(questions: questions, heading: heading, refusal: refusal) { answers in
          Task { await model.send(.answered(answers)) }
        }
        // What was picked belongs to this request alone.
        .id(questions.requestID)
      case .unsure(_, let trouble):
        Notice(text: "No answer. Yours may have arrived.") {
          Text(trouble.words).font(.footnote).foregroundStyle(.secondary)
          Button("Try again") { Task { await model.sendAgain() } }
        }
      case .done(let verdict): Notice(text: verdict.words) { done }
      case .closed(let verdict):
        Notice(text: verdict?.wordsInstead ?? "No longer open. It was answered or closed.") { done }
      }
    }
    .task(id: phase) { if phase == .active { await model.look() } }
  }

  private var done: some View { Button("Done") { dismiss() } }

  private var heading: some View {
    VStack(alignment: .leading) {
      Text(model.subject.title).font(.caption).lineLimit(2)
      if let place { Text(place).font(.caption2) }
    }
    .foregroundStyle(.secondary)
  }

  private func approve(_ approval: Approval, _ refusal: Trouble?) -> some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 8) {
        if let refusal { Text(refusal.words) }
        heading
        Text(title(of: approval)).font(.headline)
        if let app = approval.app { Text(app).font(.caption).foregroundStyle(.secondary) }
        if let text = approval.text {
          Text(text).font(approval.kind == "command" ? .body.monospaced() : .body)
        } else {
          Text("This watch cannot show all of it. Open the thread in T3 Code to approve.")
        }
        ForEach(Array(approval.remarks.enumerated()), id: \.offset) { _, remark in
          Text(remark).font(.footnote).foregroundStyle(.secondary)
        }
        // Below all of the text, so nobody approves what they have not passed.
        if approval.canApprove && approval.canDecline {
          // Without words, because those of some languages do not fit beside each other. The cross
          // comes first, as on Wear, so that a habitual tap to dismiss does not approve.
          HStack {
            Button { Task { await model.send(.declined) } } label: { Image(systemName: "xmark") }
              .accessibilityLabel("Decline")
            Button { Task { await model.send(.approved) } } label: { Image(systemName: "checkmark") }
              .buttonStyle(.borderedProminent).accessibilityLabel("Approve")
          }
        } else if approval.canApprove {
          Button("Approve") { Task { await model.send(.approved) } }.buttonStyle(.borderedProminent)
        } else if approval.canDecline {
          // A cross alone would look like Close.
          Button("Decline") { Task { await model.send(.declined) } }
        } else {
          Text("Open the thread in T3 Code to answer.")
        }
        // Not needed to decide.
        if let cause = approval.override {
          Text(
            cause == "ask_rule"
              ? "Full access is on, but a rule in the settings of the agent makes it ask."
              : "Full access is on, but the agent still asks before a few risky steps."
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      }
      .scenePadding(.horizontal)
    }
    .withoutHastyTaps()
  }

  /// Asks only about what the watch can show.
  private func title(of approval: Approval) -> LocalizedStringKey {
    if approval.text == nil { return "Needs approval" }
    return switch approval.kind {
    case "command": "Run a command?"
    case "file-read": "Read files?"
    case "file-change": "Change files?"
    case "mcp-elicitation": "Use a tool?"
    default: "Allow this?"
    }
  }
}

private struct QuestionsView<Heading: View>: View {
  let questions: Questions
  let heading: Heading
  let refusal: Trouble?
  let send: ([String: JSON]) -> Void
  /// The answers to the first of several questions.
  @State private var answers: [String: JSON] = [:]
  @State private var place = 0
  @State private var picked: [Question.Choice] = []

  var body: some View {
    if questions.canAnswer {
      let question = questions.list[place]
      List {
        if let refusal { Text(refusal.words) }
        Section {
          ForEach(question.choices, id: \.self) { choice in
            Button {
              pick(choice, of: question)
            } label: {
              label(choice, of: question)
            }
          }
          if question.takesWords {
            // The watch's own dictation and keyboard.
            TextFieldLink("Say an answer") { words in
              let answer = words.trimmingCharacters(in: .whitespacesAndNewlines)
              if !answer.isEmpty { go(on: .string(answer), after: question) }
            }
          }
          if question.takesSeveral {
            let answer = question.answer(picked)
            Button(isLast ? "Send" : "Next") { go(on: answer, after: question) }
              .listItemTint(.accentColor)
              .disabled(answer == nil)
          } else if question.canSkip {
            Button("Skip") { go(on: nil, after: question) }
          }
        } header: {
          VStack(alignment: .leading) {
            heading
            Text(question.text).font(.body).foregroundStyle(.primary)
          }
          .textCase(nil)
        }
      }
      .withoutHastyTaps()
      // A new list for each: a second tap must not land on the next question's choices.
      .id(place)
    } else {
      Notice(text: "This one needs a bigger screen. Answer it in T3 Code.") { heading }
    }
  }

  private var isLast: Bool { place == questions.list.count - 1 }

  private func label(_ choice: Question.Choice, of question: Question) -> some View {
    HStack {
      VStack(alignment: .leading) {
        Text(choice.label)
        if let detail = choice.detail {
          Text(detail).font(.caption2).foregroundStyle(.secondary)
        }
      }
      if question.takesSeveral {
        Spacer()
        Image(systemName: picked.contains(choice) ? "checkmark.circle.fill" : "circle")
      }
    }
    .accessibilityAddTraits(picked.contains(choice) ? .isSelected : [])
  }

  private func pick(_ choice: Question.Choice, of question: Question) {
    if !question.takesSeveral {
      go(on: question.answer([choice]), after: question)
    } else if let index = picked.firstIndex(of: choice) {
      picked.remove(at: index)
    } else {
      picked.append(choice)
    }
  }

  private func go(on answer: JSON?, after question: Question) {
    guard questions.list[place].id == question.id else { return }
    answers[question.id] = answer
    picked = []
    if isLast { send(answers) } else { place += 1 }
  }
}
