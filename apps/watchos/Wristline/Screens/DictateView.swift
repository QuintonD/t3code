import SwiftUI

/// Listens from the moment it opens, and keeps what was said however it ends.
struct DictateView: View {
  let folder: URL
  @State private var recorder = VoiceRecorder()
  @Environment(Route.self) private var route
  @Environment(\.scenePhase) private var phase
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    Group {
      switch recorder.state {
      case .starting: listening("Starting")
      case .listening: listening("Listening")
      case .ended(.stopped): Color.clear.onAppear(perform: send)
      case .ended(.limit): kept("A recording can last 5 minutes. It is saved.")
      case .ended(.interrupted): kept("The microphone stopped. What you said until then is saved.")
      case .ended(.silent): kept("The microphone picked up no sound.")
      case .ended(.noMicrophone): Notice(text: "The microphone did not start.") { done }
      case .ended(.notAllowed):
        Notice(text: "Allow the microphone for Wristline in the settings of this watch.") { done }
      }
    }
    .toolbar(.hidden, for: .navigationBar)
    .task { await recorder.start(in: folder) }
    // The crown closes the app. Lowering the wrist does not, so a sentence is not cut short.
    .onChange(of: phase) { if phase == .background { recorder.stop() } }
    .onDisappear { recorder.stop() }
  }

  private func listening(_ status: LocalizedStringKey) -> some View {
    VStack(spacing: 10) {
      Text(status).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
      Spacer(minLength: 0)
      Text(Duration.seconds(recorder.seconds), format: .time(pattern: .minuteSecond))
        .font(.title2.monospacedDigit())
      Waveform(peaks: recorder.peaks)
      Spacer(minLength: 0)
      Button("Stop", systemImage: "stop.fill") { recorder.stop() }
        .labelStyle(.iconOnly)
        .font(.title2)
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.circle)
        // Double tap on the watches that have it.
        .handGestureShortcut(.primaryAction)
    }
    .scenePadding(.horizontal)
  }

  private func kept(_ text: LocalizedStringResource) -> some View {
    Notice(text: text) {
      Button("Send recording", action: send).buttonStyle(.borderedProminent)
      done
    }
  }

  private var done: some View { Button("Done") { dismiss() } }

  private func send() {
    if let recording = recorder.recording { route.places = [.send(recording)] }
    dismiss()
  }
}

private struct Waveform: View {
  let peaks: [Float]

  var body: some View {
    HStack(spacing: 3) {
      ForEach(0..<24, id: \.self) { place in
        let index = place - (24 - peaks.count)
        Capsule().fill(.tint)
          .frame(height: 4 + 28 * CGFloat(index >= 0 ? peaks[index].squareRoot() : 0))
      }
    }
    .frame(height: 32)
    .accessibilityHidden(true)
  }
}
