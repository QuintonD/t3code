import SwiftUI

struct HomeView: View {
  let watch: Watch
  @State private var model: HomeModel
  @Environment(Route.self) private var route
  @Environment(\.scenePhase) private var phase

  init(watch: Watch) {
    self.watch = watch
    _model = State(initialValue: HomeModel(on: watch))
  }

  var body: some View {
    @Bindable var route = route
    NavigationStack(path: $route.places) {
      List {
        Section {
          Button("Dictate", systemImage: "mic.fill") { route.dictate() }
            .listItemTint(.accentColor)
        } header: {
          // Whose app this is may never be in doubt (TRADEMARK.md).
          Text("Unofficial client for T3 Code").textCase(nil)
        }
        ForEach(model.unsent) { recording in
          NavigationLink(value: Route.Place.send(recording)) {
            Row(
              title: "Send recording",
              detail: recording.date.formatted(date: .abbreviated, time: .shortened))
          }
        }
        ForEach(model.replies) { reply in
          NavigationLink(value: Route.Place.thread(reply.thread, reply)) {
            Row(title: "Send reply", detail: reply.thread.title)
          }
        }
        threads
        computers
      }
      .withoutHastyTaps()
      .navigationTitle("Wristline")
      .toolbar {
        if !model.paired.isEmpty {
          ToolbarItem(placement: .topBarTrailing) {
            Button("Check again", systemImage: "arrow.clockwise") { Task { await model.look() } }
          }
        }
      }
      .navigationDestination(for: Route.Place.self) { place in
        switch place {
        case .ask(let thread):
          AskView(thread, place: model.place(thread.environmentID, thread.project), on: watch)
        case .thread(let thread, let reply):
          ThreadView(
            thread, reply, place: model.place(thread.environmentID, thread.project), on: watch)
        case .send(let recording): SendView(recording, on: watch)
        case .pair: PairView(on: watch)
        }
      }
    }
    // Before the cover, whose own buttons must work. Only the cover starts the recorder, and it can
    // have to wait for a sheet to go away.
    .environment(\.isCovered, route.dictation.map { $0.state != .starting } ?? false)
    .fullScreenCover(item: $route.dictation) {
      DictateView(recorder: $0, folder: watch.recordings).id($0.id)
    }
    .task(id: isLookedAt) { if isLookedAt { await model.look() } }
  }

  private var isLookedAt: Bool {
    phase == .active && route.places.isEmpty && route.dictation == nil
  }

  @ViewBuilder private var threads: some View {
    if let trouble = model.trouble { Text(trouble.words) }
    ForEach(model.waiting) { thread in
      if thread.isElsewhere {
        Row(
          title: "\(thread.title)", detail: model.place(thread.environmentID, thread.project),
          status: "Needs you in T3 Code")
      } else {
        NavigationLink(value: Route.Place.ask(thread)) {
          Row(
            title: "\(thread.title)", detail: model.place(thread.environmentID, thread.project),
            status: thread.isQuestion ? "Has a question" : "Needs approval")
        }
      }
    }
    ForEach(model.failed, id: \.pairing.id) { pairing, trouble in
      Row(
        title: "No answer from \(model.name(of: pairing))", detail: String(localized: trouble.words)
      )
    }
    if model.isAsking {
      Text("Loading").foregroundStyle(.secondary)
    } else if !model.paired.isEmpty && model.waiting.isEmpty && model.failed.isEmpty {
      Text("Nothing waits for you").foregroundStyle(.secondary)
    }
    ForEach(model.others) { thread in
      NavigationLink(value: Route.Place.thread(thread, nil)) {
        Row(
          title: "\(thread.title)", detail: model.place(thread.environmentID, thread.project),
          status: thread.status.words, needsUser: false)
      }
    }
  }

  private var computers: some View {
    Section("Computers") {
      ForEach(model.paired) { pairing in
        Text(model.name(of: pairing))
          .swipeActions {
            Button("Forget", systemImage: "trash", role: .destructive) {
              Task { await model.forget(pairing) }
            }
          }
      }
      NavigationLink("Pair a computer", value: Route.Place.pair)
    }
  }
}

private struct Row: View {
  let title: LocalizedStringKey
  var detail: String?
  var status: LocalizedStringKey?
  var needsUser = true

  var body: some View {
    VStack(alignment: .leading) {
      if let status {
        Text(status).font(.caption2).foregroundStyle(needsUser ? Color.orange : Color.secondary)
      }
      Text(title).lineLimit(3)
      if let detail { Text(detail).font(.caption2).foregroundStyle(.secondary) }
    }
  }
}
