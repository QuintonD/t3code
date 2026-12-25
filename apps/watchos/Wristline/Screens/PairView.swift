import SwiftUI

struct PairView: View {
  @State private var model: PairModel
  @State private var link = ""
  @State private var code = ""
  @Environment(\.dismiss) private var dismiss

  init(on watch: Watch) {
    _model = State(initialValue: PairModel(on: watch))
  }

  var body: some View {
    Group {
      switch model.state {
      case .entering(let problem): form(problem)
      case .working: ProgressView("Pairing")
      case .moved(let known, let found):
        Notice(
          text: "\(found.address.shown) instead of \(known.shown), only if both are yours."
        ) {
          Button("Use new address") { Task { await model.useNewAddress() } }
          Button("Cancel", role: .cancel) { model.cancel() }
        }
      case .paired(let name):
        Notice(text: "Paired with \(name)") { Button("Done") { dismiss() } }
      }
    }
    .navigationTitle("Pair")
  }

  private func form(_ problem: PairModel.Problem?) -> some View {
    List {
      if let problem { Text(problem.words) }
      TextField("Link or address", text: $link)
        .textContentType(.URL)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
      if PairingLink(link)?.code == nil {
        TextField("Code", text: $code)
          .textInputAutocapitalization(.characters)
          .autocorrectionDisabled()
      }
      Section {
        Button("Pair") { Task { await model.pair(link: link, code: code) } }
          .listItemTint(.accentColor)
          .disabled(link.isEmpty)
      } footer: {
        Text("Anyone holding this watch unlocked can start work on that computer.")
      }
    }
  }
}
