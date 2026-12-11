import SwiftUI
import SwitchboardKit

/// Every agent tab on the laptop: Running, Idle or Waiting on you, what it is doing and how long it has run.
struct WorkersView: View {
    @Environment(AppModel.self) private var model
    @State private var selected: String?
    @State private var newWorker = false

    var body: some View {
        NavigationSplitView {
            List(selection: $selected) {
                Header(title: "Workers")
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                if !model.starting.isEmpty {
                    Section("Starting") {
                        ForEach(model.starting) { w in
                            VStack(alignment: .leading, spacing: 4) {
                                Text("\(w.emoji) \(w.name)").font(.headline)
                                Text(w.brief).font(.subheadline).foregroundStyle(Palette.muted).lineLimit(2)
                                if !w.note.isEmpty { Text(w.note).font(.caption).foregroundStyle(Palette.muted) }
                            }
                        }
                    }
                }
                if model.isLive && model.workers.isEmpty {
                    Text("No agent tabs yet.").foregroundStyle(Palette.muted)
                }
                Section {
                    ForEach(model.workers) { w in
                        WorkerRow(worker: w).tag(w.ref)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Palette.background)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button("New worker", systemImage: "plus") { newWorker = true }
                }
            }
            // The Header row already says Workers, so the bar shows only the New worker button.
            .navigationTitle("")
            .navigationBarTitleDisplayMode(.inline)
        } detail: {
            if let ref = selected, let w = model.workers.first(where: { $0.ref == ref }) {
                if w.isCos {
                    ContentUnavailableView {
                        Label("CoS has its own tab", systemImage: "bubble.left.and.bubble.right")
                    } actions: {
                        Button("Open CoS") { model.tab = .cos }.buttonStyle(.borderedProminent).tint(Palette.primary)
                    }
                } else {
                    NavigationStack { WorkerChat(worker: w).id(w.ref) }
                }
            } else {
                ContentUnavailableView("Pick a worker", systemImage: "person.2", description: Text("Its session shows here."))
            }
        }
        .sheet(isPresented: $newWorker) { NewWorkerSheet() }
    }
}

struct WorkerRow: View {
    let worker: Worker

    var color: Color {
        switch worker.state {
        case "working": Palette.running
        case "blocked": Palette.waiting
        default: Palette.muted
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Text(worker.emoji).font(.title2).frame(width: 36)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(worker.name).font(.headline)
                    Spacer()
                    Text(worker.age).font(.caption).foregroundStyle(Palette.muted)
                }
                HStack(spacing: 6) {
                    Circle().fill(color).frame(width: 8, height: 8)
                    Text(worker.stateLabel).font(.caption.weight(.semibold)).foregroundStyle(color)
                }
                Text(worker.activity.isEmpty ? worker.summary : worker.activity)
                    .font(.subheadline).foregroundStyle(Palette.muted).lineLimit(2)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

/// New worker: a brief, an optional workstream, then a confirm step.
struct NewWorkerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var brief = ""
    @State private var workstream: Workstream?
    @State private var confirming = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Brief") {
                    TextField("What should the worker do?", text: $brief, axis: .vertical).lineLimit(3...8)
                }
                Section("Workstream") {
                    Picker("Workstream", selection: $workstream) {
                        Text("Let CoS pick").tag(Workstream?.none)
                        ForEach(model.workstreams) { w in Text("\(w.emoji) \(w.name)").tag(Workstream?.some(w)) }
                    }
                }
            }
            .navigationTitle("New worker")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Start") { confirming = true }
                        .disabled(brief.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .confirmationDialog("Start this worker?", isPresented: $confirming, titleVisibility: .visible) {
                Button("Start worker") {
                    model.startWorker(brief: brief, workstream: workstream)
                    dismiss()
                }
            } message: {
                Text(workstream.map { "It runs in \($0.name)." } ?? "CoS picks the workstream.")
            }
        }
    }
}

/// The wmux tab. With a laptop paired it opens the laptop's wmux Remote Console, which has its own sign-in; the demo
/// shows a made-up pane with the same text-size control and compose bar.
struct WmuxView: View {
    @Environment(AppModel.self) private var model
    @State private var line = ""

    var body: some View {
        if let laptop = model.laptop, let url = URL(string: laptop.wmuxBase) {
            NavigationStack {
                ContentUnavailableView {
                    Label("wmux Remote Console", systemImage: "terminal")
                } description: {
                    Text("The console runs on the laptop at \(laptop.host). It opens in Safari and pairs on its own the first time.")
                } actions: {
                    Link("Open the console", destination: url).buttonStyle(.borderedProminent).tint(Palette.primary)
                }
                .navigationTitle("wmux")
                .navigationBarTitleDisplayMode(.inline)
            }
        } else {
            demoPane
        }
    }

    private var demoPane: some View {
        @Bindable var model = model
        return NavigationStack {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 2) {
                        ForEach(Array(model.wmuxLines.enumerated()), id: \.offset) { _, l in
                            Text(l).font(.system(size: model.wmuxTextSize, design: .monospaced))
                                .foregroundStyle(l.hasPrefix("~/") ? Color(red: 0.5, green: 0.84, blue: 0.83) : Color(white: 0.9))
                                .textSelection(.enabled)
                        }
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .background(Color(red: 0.05, green: 0.08, blue: 0.08))
                .defaultScrollAnchor(.bottom)
                HStack {
                    Image(systemName: "textformat.size")
                    Slider(value: $model.wmuxTextSize, in: 10...20, step: 1).tint(Palette.primary)
                        .accessibilityLabel("Text size")
                }
                .padding(.horizontal).padding(.top, 8)
                .background(.bar)
                Composer(text: $line, hint: "Type into the focused pane") {
                    model.typeIntoWmux(line)
                    line = ""
                }
            }
            .navigationTitle("wmux · demo pane")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}
