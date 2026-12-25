import Foundation

/// Names the wire format of the requests below; a server that speaks another one answers 426.
private let protocolVersion = "2"
private let tokenType = "urn:ietf:params:oauth:token-type:access_token"
private let pairingCodeType = "urn:t3:params:oauth:token-type:environment-bootstrap"
private let scopes = ["orchestration:read", "orchestration:operate"]

/// Talks to one environment, over HTTP alone: watchOS lets ordinary apps open no sockets.
actor EnvironmentClient {
  nonisolated let environmentID: String
  private let address: Address
  private let key: ProofKey
  private var token: String
  /// Gets the token to keep from then on, because one lasts an hour.
  private let onRenewed: @Sendable (String) async throws -> Void
  private var renewal: Task<Void, any Error>?

  init(
    _ pairing: Pairing, key: ProofKey, onRenewed: @escaping @Sendable (String) async throws -> Void
  ) {
    environmentID = pairing.environmentID
    address = pairing.address
    token = pairing.token
    self.key = key
    self.onRenewed = onRenewed
  }

  /// Calls one method of the environment's RPC and returns the value of its answer.
  func call(_ method: String, _ payload: JSON) async throws -> JSON {
    let message: JSON = [
      "_tag": "Request", "id": "1", "tag": .string(method), "payload": payload, "headers": [],
    ]
    let answer = try await signedIn { _ in
      var request = try self.signed("POST", "api/rpc", ["orchestrationProtocol": protocolVersion])
      request.setValue("application/json", forHTTPHeaderField: "Content-Type")
      request.httpBody = try message.data
      return try await self.json(request)
    }
    let frames = answer.items.isEmpty ? [answer] : answer.items
    guard let exit = frames.first(where: { $0["_tag"].text == "Exit" })?["exit"] else {
      throw Trouble.unreadable
    }
    return try value(of: exit)
  }

  /// The projects as the environment encodes them, archived ones included.
  func projects() async throws -> [JSON] {
    try await signedIn { _ in try await self.json(self.signed("GET", "api/projects")) }
      .neededItems("projects")
  }

  /// Reads what the environment knows of its threads, at `path` below that route. Each of
  /// `options` is switched on.
  func read(_ path: String, _ options: String...) async throws -> JSON {
    let query = Dictionary(uniqueKeysWithValues: options.map { ($0, "1") })
    return try await signedIn { _ in
      var request = try self.signed("GET", "api/orchestration/\(path)", query)
      request.setValue(protocolVersion, forHTTPHeaderField: "x-t3-orchestration-protocol")
      return try await self.json(request)
    }
  }

  /// The words in a recording of `VoiceRecorder`. The environment keeps neither, so the same one
  /// can be sent again. It ends an upload after about five minutes.
  func transcribe(_ recording: Data) async throws -> String {
    let answer = try await signedIn { environment in
      guard environment["capabilities"]["voicePcm16"].isTrue else { throw Trouble.version }
      // Sending can take minutes, so an expired sign-in or a missing model is found out first.
      let status = try await self.json(self.signed("GET", "api/voice/status"))
      guard status["supported"].isTrue, status["state"].text != "missing-model" else {
        throw Trouble.noSpeech
      }
      var request = try self.signed("POST", "api/voice/transcribe")
      request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
      // Counts from the last piece that was sent: a computer that needs more is too slow.
      request.timeoutInterval = 300
      return try await self.json(request, upload: speechUpload(recording))
    }
    let words = try answer.needed("text").trimmingCharacters(in: .whitespacesAndNewlines)
    guard !words.isEmpty else { throw Trouble.noWords }
    return words
  }

  private func signedIn(_ send: (_ environment: JSON) async throws -> JSON) async throws -> JSON {
    // Another machine can have taken over the address, and what is sent is what the user said.
    let environment = try await describe(address)
    guard environment["environmentId"].text == environmentID else { throw Trouble.unexpected }
    let used = token
    do {
      return try await send(environment)
    } catch SignInExpired.expired {
      if token == used { try await renew() }
      do {
        return try await send(environment)
      } catch SignInExpired.expired {
        throw Trouble.signedOut
      }
    }
  }

  private func renew() async throws {
    let task =
      renewal
      ?? Task {
        defer { renewal = nil }
        token = try await exchange(address, key, token, tokenType).needed("access_token")
        try await onRenewed(token)
      }
    renewal = task
    try await task.value
  }

  private func signed(
    _ method: String, _ path: String, _ query: [String: String] = [:]
  ) throws -> URLRequest {
    var request = URLRequest(url: address.at(path, query))
    request.httpMethod = method
    request.setValue("DPoP \(token)", forHTTPHeaderField: "Authorization")
    let proof = try key.proof(method, address.at(path), token: token)
    request.setValue(proof, forHTTPHeaderField: "DPoP")
    return request
  }

  private func json(_ request: URLRequest, upload: Data? = nil) async throws -> JSON {
    let (data, status) = try await exchangeBytes(request, upload: upload)
    let reason = (try? JSON(parsing: data))?["reason"].text
    switch status {
    case 200..<300: return try JSON(parsing: data)
    // Also what a repeated proof gets, so only a refused renewal means that the pairing has ended.
    case 401: throw SignInExpired.expired
    case 400 where reason == "speech_unavailable" || reason == "invalid_command":
      throw Trouble.noSpeech
    // Another recording or a model download is going on, which passes.
    case 400 where reason == "speech_busy": throw Trouble.noAnswer
    case 400, 403, 413: throw Trouble.refused
    case 404 where reason == "thread_not_found": throw Trouble.threadGone
    case 426: throw Trouble.version
    default: throw Trouble.unexpected
    }
  }
}

/// Finds out who answers at `address`, if this app can work with it.
func identify(_ address: Address) async throws -> String {
  let environment = try await describe(address)
  let capabilities = environment["capabilities"]
  guard environment["orchestrationProtocolVersion"].number == Double(protocolVersion),
    capabilities["accessTokenRenewal"].isTrue, capabilities["httpRpc"].isTrue
  else { throw Trouble.version }
  return try environment.needed("environmentId")
}

/// Uses up the one-time `code`, also when it is refused because it cannot start work or lasts an
/// hour. The sign-in can read and start work, nothing else.
func pair(
  _ address: Address, code: String, key: ProofKey, environmentID: String
) async throws -> Pairing {
  let granted = try await exchange(
    address, key, code, pairingCodeType,
    [
      "scope": scopes.joined(separator: " "), "client_label": "Wristline",
      "client_device_type": "mobile", "client_os": "watchOS",
    ])
  // The environment leaves out what the code does not allow, without an error.
  let allowed = (granted["scope"].text ?? "").split(separator: " ").map(String.init)
  guard Set(scopes).isSubset(of: allowed) else { throw Trouble.refused }
  let token = try granted.needed("access_token")
  // Only renewing tells a sign-in that lasts from the kind that a server prints as it starts.
  do {
    let lasting = try await exchange(address, key, token, tokenType).needed("access_token")
    return Pairing(environmentID: environmentID, address: address, token: lasting)
  } catch Trouble.signedOut {
    throw Trouble.oneHour
  } catch Trouble.noAnswer, Trouble.unexpected, Trouble.unreadable {
    // The first token still works, if only for an hour in the worst case.
    return Pairing(environmentID: environmentID, address: address, token: token)
  }
}

private enum SignInExpired: Error { case expired }

private func describe(_ address: Address) async throws -> JSON {
  let request = URLRequest(url: address.at(".well-known/t3/environment"))
  let (data, status) = try await exchangeBytes(request)
  guard status == 200, let environment = try? JSON(parsing: data),
    environment["environmentId"].text != nil
  else { throw Trouble.unexpected }
  return environment
}

private func exchange(
  _ address: Address, _ key: ProofKey, _ credential: String, _ type: String,
  _ details: [String: String] = [:]
) async throws -> JSON {
  let route = address.at("oauth/token")
  let fields = details.merging([
    "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange", "subject_token": credential,
    "subject_token_type": type, "requested_token_type": tokenType,
  ]) { $1 }
  var request = URLRequest(url: route)
  request.httpMethod = "POST"
  request.setValue(try key.proof("POST", route, token: nil), forHTTPHeaderField: "DPoP")
  request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
  request.httpBody = Data(
    fields.map { "\($0)=\(formEncoded($1))" }.joined(separator: "&").utf8)
  let (data, status) = try await exchangeBytes(request)
  let answer = try? JSON(parsing: data)
  switch (status, answer?["dpopFailureReason"].text) {
  case (200..<300, _):
    guard let answer else { throw Trouble.unreadable }
    return answer
  case (401, "time_window"): throw Trouble.clock
  // These are about the proof of this one request, not about the sign-in.
  case (401, "replay"), (401, "request_mismatch"), (401, "invalid_proof"): throw Trouble.noAnswer
  case (401, _): throw Trouble.signedOut
  case (400, _), (403, _): throw Trouble.refused
  default: throw Trouble.unexpected
  }
}

private func formEncoded(_ text: String) -> String {
  let plain = CharacterSet(
    charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
  return text.addingPercentEncoding(withAllowedCharacters: plain) ?? ""
}

/// The frame that `decodeSpeechUpload` in packages/shared/src/speech.ts reads.
private func speechUpload(_ recording: Data) throws -> Data {
  // What T3 Code itself uses until the user changes it (`DEFAULT_SPEECH_TRANSCRIPTION_OPTIONS`).
  let options = try JSON.object([
    "speechLanguage": "auto", "speechTranslateToEnglish": false, "speechCustomWords": [],
    "speechRemoveFillerWords": true, "speechSilenceFiltering": true,
  ]).data
  // The highest bit says that the samples are 16-bit.
  let head = UInt32(options.count) | 0x8000_0000
  var frame = withUnsafeBytes(of: head.littleEndian) { Data($0) }
  frame.append(options)
  // A kill can leave half a sample at the end.
  frame.append(recording.prefix(recording.count / 2 * 2))
  return frame
}

private let session: URLSession = {
  // Keeps no cookies, answers or credentials on the watch.
  let configuration = URLSessionConfiguration.ephemeral
  configuration.timeoutIntervalForRequest = 30
  configuration.httpCookieStorage = nil
  configuration.urlCache = nil
  return URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
}()

/// A redirect could lead away from the paired address, or from HTTPS to HTTP.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
  func urlSession(
    _ session: URLSession, task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
    completionHandler: @escaping (URLRequest?) -> Void
  ) {
    completionHandler(nil)
  }
}

private func exchangeBytes(
  _ request: URLRequest, upload: Data? = nil
) async throws -> (Data, status: Int) {
  do {
    let (data, response) =
      if let upload {
        try await session.upload(for: request, from: upload)
      } else {
        try await session.data(for: request)
      }
    guard let status = (response as? HTTPURLResponse)?.statusCode else { throw Trouble.unexpected }
    return (data, status)
  } catch let error as URLError {
    switch error.code {
    case .cannotFindHost, .dnsLookupFailed: throw Trouble.noSuchName
    case .serverCertificateUntrusted, .serverCertificateHasBadDate, .serverCertificateNotYetValid,
      .serverCertificateHasUnknownRoot, .secureConnectionFailed:
      throw Trouble.badCertificate
    default: throw Trouble.noAnswer
    }
  }
}

/// Names of things in the database, which tell people nothing: "Thread 284094a2-... is archived."
/// One can hold others, with their colons as %3A, and those yet others, as %253A.
nonisolated(unsafe) private let ids =
  /\s["'`(]?([\w:%.\-]*(:|%(25)*3A))?[\da-f]{8}-[\da-f\-]{27}([:%][\w:%\-]*)?["'`)]?(?![\w\/\-])/

private func value(of exit: JSON) throws -> JSON {
  if exit["_tag"].text == "Success" { return exit["value"] }
  guard let error = exit["cause"].items.lazy.map({ $0["error"] }).first(where: { !$0.isNull })
  else {
    throw Trouble.noAnswer
  }
  let tag = error["_tag"].text ?? ""
  if tag == "EnvironmentAuthorizationError" { throw Trouble.refused }
  throw Trouble.answered((error["message"].text ?? tag).replacing(ids, with: ""))
}
