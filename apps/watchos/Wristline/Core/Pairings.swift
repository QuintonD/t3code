import Foundation

struct Pairing: Hashable, Sendable, Codable, Identifiable {
  let environmentID: String
  let address: Address
  var token: String
  /// What people call the environment, once it is known.
  var name: String?

  var id: String { environmentID }
}

/// The environments this watch is paired with.
actor Pairings {
  /// Where they are kept between starts. Reading may fail, which is not the same as none.
  struct Store: Sendable {
    var read: @Sendable () throws -> Data?
    var write: @Sendable (Data) throws -> Void
    var key: @Sendable () throws -> ProofKey
  }

  private let store: Store
  private var clients: [String: EnvironmentClient] = [:]

  init(store: Store) { self.store = store }

  func all() throws -> [Pairing] {
    guard let data = try store.read() else { return [] }
    return try JSONDecoder().decode([Pairing].self, from: data)
  }

  /// Replaces an earlier pairing with the same environment.
  func save(_ pairing: Pairing) throws {
    try put(pairing)
    clients[pairing.id] = nil
  }

  func rename(_ environmentID: String, to name: String) throws {
    guard var pairing = try find(environmentID), pairing.name != name else { return }
    pairing.name = name
    try put(pairing)
  }

  func remove(_ environmentID: String) throws {
    try store.write(JSONEncoder().encode(all().filter { $0.id != environmentID }))
    clients[environmentID] = nil
  }

  func key() throws -> ProofKey { try store.key() }

  /// One for each environment, so that two screens do not renew the same sign-in twice.
  func client(_ environmentID: String) throws -> EnvironmentClient {
    if let client = clients[environmentID] { return client }
    guard let pairing = try find(environmentID) else { throw Trouble.signedOut }
    let client = EnvironmentClient(pairing, key: try store.key()) { [weak self] token in
      try await self?.renew(environmentID, at: pairing.address, token)
    }
    clients[environmentID] = client
    return client
  }

  /// Not after the user has paired again, perhaps at another address.
  private func renew(_ environmentID: String, at address: Address, _ token: String) throws {
    guard clients[environmentID] != nil, var pairing = try find(environmentID),
      pairing.address == address
    else { return }
    pairing.token = token
    try put(pairing)
  }

  private func find(_ environmentID: String) throws -> Pairing? {
    try all().first { $0.id == environmentID }
  }

  private func put(_ pairing: Pairing) throws {
    var pairings = try all()
    if let index = pairings.firstIndex(where: { $0.id == pairing.id }) {
      pairings[index] = pairing
    } else {
      pairings.append(pairing)
    }
    try store.write(JSONEncoder().encode(pairings))
  }
}
