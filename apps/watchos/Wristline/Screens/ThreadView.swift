import SwiftUI

struct ThreadView: View {
  let place: String?
  @State private var model: ThreadModel
  @State private var isDeleting = false
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase
  @Environment(Route.self) private var route

  init(_ thread: AgentThread, _ unsent: Reply?, place: String?, on watch: Watch) {
    self.place = place
    _model = State(initialValue: ThreadModel.of(thread, unsent, on: watch))
  }

  var body: some View {
    Group {
      switch model.state {
      case .loading: ProgressView("Loading")
      case .sending: ProgressView("Sending")
      case .failed(let trouble):
        Notice(text: trouble.words) { Button("Try again") { Task { await model.look() } } }
      case .open(let glance): open(glance)
      case .held(let reply, let ask): held(reply, ask)
      case .unsent(let reply, let trouble): unsent(reply, trouble)
      case .sent: Notice(text: "Sent") { done }
      case .gone: Notice(text: "This reply was sent or deleted before.") { done }
      }
    }
    .task(id: isLookedAt) { if isLookedAt { await model.look() } }
  }

  /// Also when the user comes back from the request that the agent waited for.
  private var isLookedAt: Bool {
    guard phase == .active, case .thread(let thread, _) = route.places.last else { return false }
    return thread == model.thread
  }

  private var done: some View { Button("Done") { dismiss() } }

  private func open(_ glance: Glance) -> some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 8) {
        Text(model.thread.title).font(.headline)
        VStack(alignment: .leading) {
          if let place { Text(place) }
          if let status = glance.status.words { Text(status) }
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
        switch glance.words {
        case nil: Text("The agent has not said anything yet.")
        case "": Text("Only code. Read it in T3 Code.")
        case let words?: Text(words)
        }
        if let ask = glance.ask {
          link(to: ask)
        } else {
          TextFieldLink {
            Text("Reply")
          } onSubmit: { words in
            Task { await model.reply(words) }
          }
          .buttonStyle(.borderedProminent)
        }
      }
      .scenePadding(.horizontal)
    }
    .withoutHastyTaps(subject: [glance.ask != nil])
  }

  private func held(_ reply: Reply, _ ask: Ask?) -> some View {
    Notice(
      text: ask == nil ? "Send this now?" : "The agent needs an answer first.",
      subject: [ask != nil, !isDeleting]
    ) {
      Text(reply.words).frame(maxWidth: .infinity, alignment: .leading)
      if let ask {
        link(to: ask)
        Text("Your reply reaches it after that.").font(.footnote).foregroundStyle(.secondary)
      }
      Button("Send") { Task { await model.send(reply, knows: ask != nil) } }
      delete(reply)
    }
  }

  private func unsent(_ reply: Reply, _ trouble: Trouble?) -> some View {
    Notice(text: trouble?.words ?? "This reply was not sent.", subject: [!isDeleting]) {
      Text(reply.words).frame(maxWidth: .infinity, alignment: .leading)
      if reply.isSent {
        Text("It may have arrived.").font(.footnote).foregroundStyle(.secondary)
      }
      Button(trouble == nil ? "Send" : "Try again") { Task { await model.send(reply) } }
        .buttonStyle(.borderedProminent)
      delete(reply)
    }
  }

  private func delete(_ reply: Reply) -> some View {
    Button("Delete", role: .destructive) { isDeleting = true }
      .confirmationDialog("Delete this reply?", isPresented: $isDeleting) {
        Button("Delete", role: .destructive) { Task { await model.delete(reply) } }
      }
  }

  private func link(to ask: Ask) -> some View {
    let waiting = Waiting(ask, in: model.thread)
    return NavigationLink(value: Route.Place.ask(waiting)) {
      Text(waiting.isQuestion ? "Has a question" : "Needs approval")
    }
    .buttonStyle(.borderedProminent)
  }
}
