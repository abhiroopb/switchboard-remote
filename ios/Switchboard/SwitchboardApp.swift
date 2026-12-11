import SwiftUI
import SwitchboardKit

/// Switchboard for iPhone and iPad. With no laptop paired it runs on made-up sample data; once paired from Settings it
/// talks to the laptop over Tailscale while the app is open.
/// Launch arguments, for tests and the README screenshots: -tab <inbox|cos|workers|wmux>, -open <card key>,
/// -settings (opens Settings) and -demo (sample data even when a laptop is paired).
@main
struct SwitchboardApp: App {
    @State private var model: AppModel

    init() {
        let args = ProcessInfo.processInfo.arguments
        let model = AppModel(usePairing: !args.contains("-demo"))
        func value(_ flag: String) -> String? {
            guard let i = args.firstIndex(of: flag), i + 1 < args.count else { return nil }
            return args[i + 1]
        }
        switch value("-tab") {
        case "cos": model.tab = .cos
        case "workers": model.tab = .workers
        case "wmux": model.tab = .wmux
        default: model.tab = .inbox
        }
        if let key = value("-open") { model.selectedItem = key }
        if args.contains("-settings") { model.showSettings = true }
        _model = State(initialValue: model)
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .tint(Palette.primary)
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var linkToPair: String?

    var body: some View {
        @Bindable var model = model
        TabView(selection: $model.tab) {
            InboxView()
                .tabItem { Label("Inbox", systemImage: "tray.full") }
                .badge(model.needsYouCount)
                .tag(AppTab.inbox)
            CosView()
                .tabItem { Label("CoS", systemImage: "bubble.left.and.bubble.right") }
                .tag(AppTab.cos)
            WorkersView()
                .tabItem { Label("Workers", systemImage: "square.grid.2x2") }
                .tag(AppTab.workers)
            WmuxView()
                .tabItem { Label("wmux", systemImage: "terminal") }
                .tag(AppTab.wmux)
        }
        .overlay(alignment: .top) {
            if let text = model.notice {
                Text(text)
                    .font(.subheadline)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .padding(.horizontal)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .onTapGesture { model.notice = nil }
                    .accessibilityAddTraits(.isStaticText)
            }
        }
        .sheet(isPresented: $model.showSettings) { SettingsSheet(initialLink: linkToPair) }
        // A pairing link opened on this device (pmosinbox://pair?...) goes straight to Settings, ready to pair.
        .onOpenURL { url in
            guard url.scheme == "pmosinbox" else { return }
            linkToPair = url.absoluteString
            model.showSettings = true
        }
        .onChange(of: scenePhase, initial: true) { _, phase in
            if phase == .active { model.foreground() } else if phase == .background { model.background() }
        }
    }
}
