import SwiftUI
import UIKit
import SwitchboardKit

/// Settings: pair with a laptop, see which one is paired, or unpair and go back to the sample data.
struct SettingsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let initialLink: String?
    @State private var link = ""
    @State private var pairing = false
    @State private var result: String?
    @State private var confirmUnpair = false

    var body: some View {
        NavigationStack {
            Form {
                if let laptop = model.laptop {
                    Section {
                        LabeledContent("Laptop", value: laptop.host)
                        LabeledContent("Status", value: model.status)
                        Button("Unpair this device", role: .destructive) { confirmUnpair = true }
                    } header: {
                        Text("Paired")
                    } footer: {
                        Text("The app reads the laptop while it is open. Alerts while it is closed would need Apple's push service, which this build does not use.")
                    }
                } else {
                    Section {
                        TextField("pmosinbox://pair?…", text: $link, axis: .vertical)
                            .lineLimit(1...4)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.callout.monospaced())
                        HStack {
                            Button("Paste") { link = UIPasteboard.general.string ?? link }
                                .buttonStyle(.bordered)
                            Spacer()
                            Button {
                                pair()
                            } label: {
                                if pairing { ProgressView() } else { Text("Pair") }
                            }
                            .buttonStyle(.borderedProminent)
                            .disabled(pairing || link.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                        if let result {
                            Text(result).font(.footnote).foregroundStyle(Palette.waiting)
                        }
                    } header: {
                        Text("Pair with your laptop")
                    } footer: {
                        Text("Run the pair command on the laptop, then open its link on this device or paste it here. The link holds a one-time code. Tailscale must be on, on both. Until a laptop is paired, the app shows sample data.")
                    }
                }
                Section("About") {
                    LabeledContent("Data", value: model.isLive ? "From the paired laptop" : "Sample data")
                    LabeledContent("Network", value: "Tailscale names (.ts.net) over HTTPS only")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .confirmationDialog("Unpair this device?", isPresented: $confirmUnpair, titleVisibility: .visible) {
                Button("Unpair", role: .destructive) { model.unpair() }
            } message: {
                Text("The pairing cookie is deleted from this device. To pair again, run the pair command on the laptop.")
            }
            .onAppear {
                if let initialLink, model.laptop == nil {
                    link = initialLink
                    pair()
                }
            }
        }
    }

    private func pair() {
        pairing = true
        result = nil
        let text = link
        Task {
            let why = await model.pair(text)
            pairing = false
            if let why {
                result = why
            } else {
                link = ""
                dismiss()
            }
        }
    }
}
