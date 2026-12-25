import CryptoKit
import Foundation

/// The P-256 key that sign-ins are bound to: a copied access token is useless without it.
struct ProofKey: Sendable {
  let publicKey: P256.Signing.PublicKey
  let sign: @Sendable (Data) throws -> P256.Signing.ECDSASignature

  /// A DPoP proof (RFC 9449) for one request. The server accepts each proof once.
  func proof(_ method: String, _ url: URL, token: String?) throws -> String {
    let point = publicKey.rawRepresentation
    let header: JSON = [
      "typ": "dpop+jwt",
      "alg": "ES256",
      "jwk": [
        "kty": "EC",
        "crv": "P-256",
        "x": .string(base64URL(point.prefix(32))),
        "y": .string(base64URL(point.suffix(32))),
      ],
    ]
    var claims: [String: JSON] = [
      "jti": newID(),
      "htm": .string(method),
      "htu": .string(url.absoluteString),
      "iat": .number(Date.now.timeIntervalSince1970.rounded(.down)),
    ]
    if let token {
      claims["ath"] = .string(base64URL(Data(SHA256.hash(data: Data(token.utf8)))))
    }
    let content = try [header, .object(claims)].map { base64URL(try $0.data) }.joined(
      separator: ".")
    let signature: P256.Signing.ECDSASignature
    do {
      signature = try sign(Data(content.utf8))
    } catch {
      throw Trouble.locked
    }
    return "\(content).\(base64URL(signature.rawRepresentation))"
  }
}

private func base64URL(_ data: Data) -> String {
  data.base64EncodedString()
    .replacing("+", with: "-").replacing("/", with: "_").replacing("=", with: "")
}
