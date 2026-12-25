import Foundation

/// Where an environment answers. Only the origin is kept: a pasted link can carry its code in the rest.
struct Address: Hashable, Sendable, Codable {
  private let origin: URL

  init?(_ typed: String) {
    let text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    self.init(link: URLComponents(string: text.contains("://") ? text : "https://\(text)"))
  }

  fileprivate init?(link: URLComponents?) {
    guard let link, let scheme = link.scheme?.lowercased(), ["http", "https"].contains(scheme),
      let host = link.percentEncodedHost?.lowercased(), !host.isEmpty
    else { return nil }
    var parts = URLComponents()
    parts.scheme = scheme
    parts.percentEncodedHost = host
    if link.port != (scheme == "https" ? 443 : 80) { parts.port = link.port }
    guard let origin = parts.url else { return nil }
    self.origin = origin
  }

  var isEncrypted: Bool { origin.scheme == "https" }

  /// As people know it. Only one that is not encrypted shows its scheme.
  var shown: String {
    isEncrypted ? String(origin.absoluteString.dropFirst("https://".count)) : origin.absoluteString
  }

  func at(_ path: String, _ query: [String: String] = [:]) -> URL {
    let url = origin.appending(path: path)
    if query.isEmpty { return url }
    return url.appending(queryItems: query.sorted { $0.key < $1.key }.map(URLQueryItem.init))
  }
}

/// Where to pair, and the one-time code if the link carries it. Reads what `readPairingAppLink` and
/// `resolveRemotePairingTarget` in packages/shared/src/remote.ts read.
struct PairingLink: Equatable {
  let address: Address
  let code: String?

  init?(_ typed: String) {
    let text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    // The link that opens the T3 Code apps has the pairing link inside.
    if text.contains(/^t3code(-[a-z]+)?:\/\/pair\/?\?/) {
      guard let inner = URLComponents(string: text)?.filled("pairingUrl") else { return nil }
      self.init(link: inner)
    } else {
      self.init(link: text)
    }
  }

  private init?(link text: String) {
    guard let link = URLComponents(string: text.contains("://") ? text : "https://\(text)") else {
      return nil
    }
    var hash = URLComponents()
    hash.percentEncodedQuery = link.percentEncodedFragment
    code = hash.filled("token") ?? link.filled("token")
    // A link to the T3 Code website names the computer in its query.
    let host = code == nil ? nil : link.filled("host")
    guard let address = host.map(Address.init) ?? Address(link: link) else { return nil }
    self.address = address
  }
}

extension URLComponents {
  fileprivate func filled(_ name: String) -> String? {
    // As in a form, where a plus is a space.
    let value = percentEncodedQueryItems?.first { $0.name == name }?.value?
      .replacing("+", with: "%20").removingPercentEncoding?
      .trimmingCharacters(in: .whitespacesAndNewlines)
    return value?.isEmpty == false ? value : nil
  }
}
