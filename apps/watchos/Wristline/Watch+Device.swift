import CryptoKit
import Foundation
import Security

extension Watch {
  static let device = Watch(
    pairings: Pairings(
      store: .init(
        read: { try Keychain.read("pairings") },
        write: { try Keychain.write($0, as: "pairings") },
        key: { try ProofKey.ofThisWatch() })),
    recordings: {
      var folder = URL.applicationSupportDirectory.appending(path: "recordings")
      try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try? folder.setResourceValues(values)
      return folder
    }(),
    defaults: .standard,
    keepAwake: { isOver in
      ProcessInfo.processInfo.performExpiringActivity(withReason: "Sending") { isExpired in
        guard !isExpired else { return }
        let done = DispatchSemaphore(value: 0)
        Task {
          await isOver()
          done.signal()
        }
        done.wait()
      }
    })
}

extension ProofKey {
  /// Made on first use. The private half never leaves the Secure Enclave, and works only while the
  /// watch is unlocked, so a lost one with a passcode starts nothing.
  fileprivate static func ofThisWatch() throws -> ProofKey {
    #if targetEnvironment(simulator)
      let saved = try Keychain.read("key") ?? P256.Signing.PrivateKey().rawRepresentation
      let key = try P256.Signing.PrivateKey(rawRepresentation: saved)
    #else
      guard
        let access = SecAccessControlCreateWithFlags(
          nil, kSecAttrAccessibleWhenUnlockedThisDeviceOnly, .privateKeyUsage, nil)
      else { throw Trouble.unexpected }
      let saved =
        try Keychain.read("key")
        ?? SecureEnclave.P256.Signing.PrivateKey(accessControl: access).dataRepresentation
      let key = try SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: saved)
    #endif
    try Keychain.write(saved, as: "key")
    return ProofKey(publicKey: key.publicKey) { data in
      #if targetEnvironment(simulator)
        try P256.Signing.PrivateKey(rawRepresentation: saved).signature(for: data)
      #else
        try SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: saved).signature(for: data)
      #endif
    }
  }
}

private enum Keychain {
  /// Nothing only if it was never written: a new key in place of one that cannot be read now would
  /// end every pairing.
  static func read(_ name: String) throws -> Data? {
    var query = item(name)
    query[kSecReturnData] = true
    var result: CFTypeRef?
    switch SecItemCopyMatching(query as CFDictionary, &result) {
    case errSecSuccess: return result as? Data
    case errSecItemNotFound: return nil
    default: throw Trouble.locked
    }
  }

  static func write(_ data: Data, as name: String) throws {
    let change = [kSecValueData: data] as CFDictionary
    var status = SecItemUpdate(item(name) as CFDictionary, change)
    if status == errSecItemNotFound {
      var new = item(name)
      new[kSecValueData] = data
      new[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
      status = SecItemAdd(new as CFDictionary, nil)
    }
    guard status == errSecSuccess else { throw Trouble.locked }
  }

  private static func item(_ name: String) -> [CFString: Any] {
    [kSecClass: kSecClassGenericPassword, kSecAttrService: "Wristline", kSecAttrAccount: name]
  }
}
