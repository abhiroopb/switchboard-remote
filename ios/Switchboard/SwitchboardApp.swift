import SwiftUI
import SwitchboardKit

/// Switchboard for iPhone and iPad, as a demo on made-up sample data: nothing here talks to a laptop.
/// Launch arguments, for the README screenshots: -tab <inbox|cos|workers|wmux> and -open <card key>.
@main
struct SwitchboardApp: App {
    @State private var model: AppModel

    init() {
        let model = AppModel()
        let args = ProcessInfo.processInfo.arguments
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
    }
}
