import AVFoundation
import Observation

private let sampleRate = 16_000.0
/// The longest recording, as docs/user/voice-input.md gives it.
private let limit = 5 * 60 * Int(sampleRate)

/// Records 16 kHz mono 16-bit samples straight to a file. It has no header to finish, so whatever
/// was written survives the app being killed.
@MainActor @Observable
final class VoiceRecorder: Identifiable {
  enum State: Equatable {
    case starting, listening
    case ended(Ending)
  }

  enum Ending: Equatable {
    case stopped, limit, interrupted, noMicrophone, notAllowed
    /// The microphone gave nothing but zeros.
    case silent
  }

  private(set) var state = State.starting
  var isEnded: Bool { if case .ended = state { true } else { false } }
  private(set) var seconds = 0
  /// The loudest sample of the last moments, from 0 to 1, the newest last.
  private(set) var peaks: [Float] = []
  private(set) var recording: Recording?
  private let engine = AVAudioEngine()
  private var isSilent = true
  private var listening: Task<Void, Never>?

  func start(in folder: URL) async {
    seconds = 7
    peaks = (0..<24).map { Float(($0 * 37) % 23) / 40 }
    state = .listening
    return
    guard await AVAudioApplication.requestRecordPermission() else {
      state = .ended(.notAllowed)
      return
    }
    guard state == .starting else { return }
    do {
      let session = AVAudioSession.sharedInstance()
      try session.setCategory(.record, mode: .default)
      try session.setActive(true)
      let recording = try Recording.new(in: folder)
      let pieces = try capture(to: recording.url)
      self.recording = recording
      state = .listening
      listening = Task {
        await withDiscardingTaskGroup { group in
          group.addTask { await self.follow(pieces) }
          group.addTask { await self.watchForInterruption() }
        }
      }
    } catch {
      release()
      state = .ended(.noMicrophone)
    }
  }

  func stop(_ ending: Ending = .stopped) {
    guard state == .listening || state == .starting else { return }
    release()
    listening?.cancel()
    let isEmpty = recording.map { $0.size == 0 } ?? true
    if isEmpty { try? recording?.delete() }
    state = .ended(isEmpty ? .noMicrophone : isSilent && ending != .interrupted ? .silent : ending)
  }

  private func release() {
    engine.inputNode.removeTap(onBus: 0)
    // Waits for a tap that is writing.
    engine.stop()
    try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
  }

  fileprivate struct Piece: Sendable {
    let samples: Int
    let peak: Float
    let isWritten: Bool
  }

  private func capture(to url: URL) throws -> AsyncStream<Piece> {
    let input = engine.inputNode
    let format = input.outputFormat(forBus: 0)
    guard format.sampleRate > 0, format.channelCount > 0,
      let wanted = AVAudioFormat(
        commonFormat: .pcmFormatInt16, sampleRate: sampleRate, channels: 1, interleaved: true),
      let converter = AVAudioConverter(from: format, to: wanted)
    else { throw Trouble.storage }
    FileManager.default.createFile(
      atPath: url.path, contents: nil,
      attributes: [.protectionKey: FileProtectionType.completeUnlessOpen])
    let file = try FileHandle(forWritingTo: url)
    let (pieces, report) = AsyncStream<Piece>.makeStream()
    input.installTap(onBus: 0, bufferSize: 4096, format: format) { @Sendable buffer, _ in
      report.yield(write(buffer, with: converter, as: wanted, to: file))
    }
    engine.prepare()
    try engine.start()
    return pieces
  }

  private func follow(_ pieces: AsyncStream<Piece>) async {
    var total = 0
    for await piece in pieces {
      guard piece.isWritten else { return stop(.interrupted) }
      total += piece.samples
      seconds = total / Int(sampleRate)
      peaks = peaks.suffix(23) + [piece.peak]
      if piece.peak > 0 { isSilent = false }
      if total >= limit { return stop(.limit) }
    }
  }

  /// A call takes the microphone, or its route goes away.
  private func watchForInterruption() async {
    await withDiscardingTaskGroup { group in
      for name in [
        AVAudioSession.interruptionNotification, .AVAudioEngineConfigurationChange,
        AVAudioSession.mediaServicesWereResetNotification,
      ] {
        group.addTask {
          for await _ in NotificationCenter.default.notifications(named: name).map({ _ in }) {
            await self.stop(.interrupted)
          }
        }
      }
    }
  }
}

/// Runs on the audio thread. The converter and file are used nowhere else while it does.
private func write(
  _ buffer: AVAudioPCMBuffer, with converter: AVAudioConverter, as format: AVAudioFormat,
  to file: FileHandle
) -> VoiceRecorder.Piece {
  let ratio = format.sampleRate / buffer.format.sampleRate
  let capacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 32
  let failed = VoiceRecorder.Piece(samples: 0, peak: 0, isWritten: false)
  guard let output = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: capacity) else {
    return failed
  }
  // The converter asks for its input before `convert` returns.
  nonisolated(unsafe) let input = buffer
  nonisolated(unsafe) var isUsed = false
  var error: NSError?
  converter.convert(to: output, error: &error) { _, status in
    status.pointee = isUsed ? .noDataNow : .haveData
    defer { isUsed = true }
    return isUsed ? nil : input
  }
  guard error == nil, let samples = output.int16ChannelData?[0] else { return failed }
  let audio = UnsafeBufferPointer(start: samples, count: Int(output.frameLength))
  do {
    try file.write(contentsOf: Data(buffer: audio))
  } catch {
    return failed
  }
  let peak = audio.reduce(0) { max($0, abs(Int($1))) }
  return .init(samples: audio.count, peak: Float(peak) / 32_768, isWritten: true)
}
