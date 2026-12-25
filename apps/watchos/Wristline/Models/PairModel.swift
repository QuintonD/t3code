import Observation

@MainActor @Observable
final class PairModel {
  enum State: Equatable {
    case entering(Problem?)
    case working
    /// A computer that this watch knows answers at another address. Its ID is public, so anyone
    /// can claim it.
    case moved(from: Address, Found)
    case paired(String)
  }

  enum Problem: Equatable {
    case badAddress, noCode, notEncrypted
    case trouble(Trouble)
  }

  struct Found: Equatable {
    let address: Address
    let code: String
    let environmentID: String
  }

  private(set) var state = State.entering(nil)
  private let watch: Watch

  init(on watch: Watch) { self.watch = watch }

  func pair(link typed: String, code typedCode: String) async {
    guard case .entering = state else { return }
    guard let link = PairingLink(typed) else {
      state = .entering(.badAddress)
      return
    }
    guard link.address.isEncrypted else {
      state = .entering(.notEncrypted)
      return
    }
    let code = link.code ?? typedCode.filter { !$0.isWhitespace }
    guard !code.isEmpty else {
      state = .entering(.noCode)
      return
    }
    state = .working
    do {
      // Before the code is used up.
      let id = try await identify(link.address)
      let found = Found(address: link.address, code: code, environmentID: id)
      let known = try await watch.pairings.all().first { $0.id == id }
      if let known, known.address != link.address {
        state = .moved(from: known.address, found)
      } else {
        await finish(found)
      }
    } catch {
      state = .entering(.trouble(Trouble(error)))
    }
  }

  func useNewAddress() async {
    guard case .moved(_, let found) = state else { return }
    await finish(found)
  }

  func cancel() {
    if case .moved = state { state = .entering(nil) }
  }

  private func finish(_ found: Found) async {
    state = .working
    state = await watch.finishing {
      do {
        let pairing = try await Wristline.pair(
          found.address, code: found.code, key: self.watch.pairings.key(),
          environmentID: found.environmentID)
        try await self.watch.pairings.save(pairing)
        return .paired(found.address.shown)
      } catch {
        return .entering(.trouble(Trouble(error)))
      }
    }
  }
}
