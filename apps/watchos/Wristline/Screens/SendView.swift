import SwiftUI

struct SendView: View {
  @State private var model: SendModel
  @State private var choice: Choice?
  @State private var isDeleting = false
  @Environment(Route.self) private var route

  private enum Choice: String, Identifiable {
    case environment, project
    var id: String { rawValue }
  }

  init(_ recording: Recording, on watch: Watch) {
    _model = State(initialValue: SendModel.of(recording, on: watch))
  }

  var body: some View {
    Group {
      switch model.state {
      case .choosing(let trouble): choosing(trouble)
      case .transcribing: ProgressView("Turning speech into text")
      case .starting: ProgressView("Starting the thread")
      case .unsure(let trouble): unsure(trouble)
      case .started: Notice(text: "Thread started") { done }
      case .gone: Notice(text: "This recording was sent or deleted before.") { done }
      }
    }
    .navigationTitle("Send to")
    .task { await model.open() }
    .sheet(item: $choice) { choice in
      switch choice {
      case .environment: environments
      case .project: projects
      }
    }
    .confirmationDialog("Delete this recording? It was not sent.", isPresented: $isDeleting) {
      Button("Delete", role: .destructive, action: model.delete)
    }
  }

  private func choosing(_ trouble: Trouble?) -> some View {
    List {
      if let trouble { Text(trouble.words) }
      if model.environments.isEmpty {
        Text("Pair a computer first. The recording stays on this watch.")
        Button("Pair a computer") { route.places.append(.pair) }
      } else {
        Button {
          choice = .environment
        } label: {
          Field(label: "Environment", value: model.environment.map(name))
        }
        Button {
          choice = .project
        } label: {
          Field(label: "Project", value: projectName)
        }
        .disabled(model.projects.isEmpty)
        if case .failed(let trouble) = model.offer {
          Text(trouble.words)
          Button("Try again") {
            Task { if let environment = model.environment { await model.choose(environment) } }
          }
        }
        Button("Start thread") { Task { await model.start() } }
          .fontWeight(.semibold)
          .frame(maxWidth: .infinity)
          .listItemTint(.accentColor)
          .disabled(!model.canStart)
          .startsOnDoubleTap()
      }
      Section(model.recording.date.formatted(date: .abbreviated, time: .shortened)) {
        Button("Delete recording", role: .destructive) { isDeleting = true }
      }
    }
    // "Start thread" takes the place of "Try again", and lies below what is picked from.
    .withoutHastyTaps(subject: [model.canStart, choice == nil, !isDeleting])
  }

  private var projectName: String? {
    switch model.offer {
    case .loading: String(localized: "Loading")
    case .failed: nil
    case .ready: model.project?.title ?? String(localized: "No projects")
    }
  }

  private var environments: some View {
    List(model.environments) { environment in
      Button(name(environment)) {
        choice = nil
        Task {
          await model.choose(environment)
          // Another computer means another project, so that is asked at once.
          if model.environment?.id == environment.id, model.projects.count > 1 { choice = .project }
        }
      }
    }
    .withoutHastyTaps()
    .navigationTitle("Environment")
  }

  private var projects: some View {
    List(model.projects) { project in
      Button(project.title) {
        model.choose(project)
        choice = nil
      }
    }
    .withoutHastyTaps()
    .navigationTitle("Project")
  }

  private func unsure(_ trouble: Trouble) -> some View {
    List {
      if case .answered = trouble {
        Text(trouble.words)
      } else {
        Text("The computer did not confirm the thread. It may have started.")
        Text(trouble.words)
      }
      Button("Try again") { Task { await model.sendAgain() } }
      Section {
        Button("Start over") { Task { await model.startOver() } }
      } footer: {
        Text("Look in T3 Code before you start over, or you may get two threads.")
      }
    }
    .withoutHastyTaps()
  }

  private var done: some View { Button("Done") { route.places = [] } }

  private func name(_ environment: Pairing) -> String {
    environment.shownName(among: model.environments)
  }
}

private struct Field: View {
  let label: LocalizedStringKey
  let value: String?

  var body: some View {
    VStack(alignment: .leading) {
      Text(label).font(.caption2).foregroundStyle(.secondary)
      Text(value ?? "–").lineLimit(2)
    }
  }
}
