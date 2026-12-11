import SwiftUI
import SwitchboardKit

/// Needs you and Done for you, with Dismissed behind a filter. On iPad the selected card's full page sits on the right.
struct InboxView: View {
    @Environment(AppModel.self) private var model
    @State private var column: NavigationSplitViewColumn = .sidebar

    var body: some View {
        @Bindable var model = model
        NavigationSplitView(preferredCompactColumn: $column) {
            InboxList()
                .navigationTitle("Inbox")
                .toolbar(.hidden, for: .navigationBar)
        } detail: {
            if let key = model.selectedItem, let item = model.inbox.item(key) {
                ItemPage(item: item)
            } else {
                ContentUnavailableView("Pick a card", systemImage: "tray",
                                       description: Text("Its whole question and every option show here."))
            }
        }
        .navigationSplitViewStyle(.balanced)
        .onAppear { if model.selectedItem != nil { column = .detail } }
        .onChange(of: model.selectedItem) { _, key in column = key == nil ? .sidebar : .detail }
        .overlay(alignment: .bottom) {
            if let p = model.pending {
                UndoBar(text: "Sending \(p.label)") { model.undoPending() }
            } else if let u = model.undo {
                UndoBar(text: u.label) { model.undoChange() }
            }
        }
        .animation(.snappy, value: model.pending?.key)
        .animation(.snappy, value: model.undo?.label)
    }
}

struct InboxList: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        let now = model.millis(Date())
        let needs = model.inbox.needsYou(now: now)
        let defaulted = model.inbox.done.filter { $0.group == "defaulted" }
        let reports = model.inbox.done.filter { $0.group != "defaulted" }
        List(selection: $model.selectedItem) {
            Header(title: "Switchboard")
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
            Section {
                if needs.isEmpty {
                    Text("Nothing waits on you.").foregroundStyle(Palette.muted)
                }
                ForEach(needs) { item in
                    Card(item: item).tag(item.key)
                        .swipeActions(edge: .trailing) {
                            if item.canDismiss {
                                Button("Dismiss", systemImage: "xmark") { model.dismiss(item.key) }.tint(.gray)
                            }
                        }
                        .swipeActions(edge: .leading) {
                            if item.canLater {
                                Button("Later", systemImage: "clock") { model.later(item.key) }.tint(Palette.primary)
                            }
                        }
                }
            } header: {
                SectionTitle(text: "Needs you", count: needs.count)
            } footer: {
                if !model.inbox.folded.isEmpty { Text("Elsewhere: \(model.inbox.folded).") }
            }
            Section {
                ForEach(reports) { item in Card(item: item).tag(item.key) }
                if !defaulted.isEmpty {
                    Text(defaulted[0].groupTitle).font(.footnote.weight(.semibold)).foregroundStyle(Palette.muted)
                        .listRowBackground(Color.clear)
                    ForEach(defaulted) { item in Card(item: item).tag(item.key) }
                }
            } header: {
                SectionTitle(text: "Done for you", count: model.inbox.done.count)
            }
            Section {
                Toggle("Show dismissed (\(model.inbox.dismissed.count))", isOn: $model.showDismissed.animation())
                    .tint(Palette.primary)
                if model.showDismissed {
                    ForEach(model.inbox.dismissed) { item in Card(item: item).tag(item.key) }
                }
            }
            if !model.inbox.sent.isEmpty {
                Section("Sent") {
                    ForEach(model.inbox.sent.prefix(5)) { line in
                        Label(line.text, systemImage: "checkmark.circle").font(.footnote).foregroundStyle(Palette.muted)
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(Palette.background)
    }
}

struct SectionTitle: View {
    let text: String
    let count: Int

    var body: some View {
        HStack(spacing: 8) {
            Text(text).font(.headline).foregroundStyle(.primary).textCase(nil)
            Text("\(count)").font(.caption.bold()).monospacedDigit()
                .padding(.horizontal, 8).padding(.vertical, 2)
                .background(Palette.primaryContainer, in: Capsule())
                .foregroundStyle(Palette.onPrimaryContainer)
        }
        .accessibilityElement(children: .combine)
    }
}

/// One card: the workstream, the situation in a sentence or two, and its options or report.
struct Card: View {
    @Environment(AppModel.self) private var model
    let item: InboxItem

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("\(item.emoji) \(item.workstreamName)").font(.subheadline.weight(.semibold))
                Spacer()
                Text(item.age).font(.caption).foregroundStyle(Palette.muted)
            }
            if !item.title.isEmpty {
                Text(item.title).font(.headline)
            }
            RichText(text: item.situation)
            if !item.note.isEmpty {
                Text(item.note).font(.footnote).foregroundStyle(Palette.muted)
            }
            if !item.options.isEmpty {
                VStack(spacing: 8) {
                    ForEach(item.options) { o in OptionRow(item: item, option: o) }
                }
            }
            if !item.links.isEmpty || !item.actions.isEmpty {
                HStack(spacing: 8) {
                    ForEach(item.links, id: \.self) { link in
                        Label(link.label, systemImage: "link").font(.footnote).lineLimit(1)
                            .padding(.horizontal, 10).padding(.vertical, 6)
                            .background(Palette.cardLow, in: Capsule())
                    }
                    Spacer(minLength: 0)
                    ForEach(item.actions) { a in
                        Button(a.label) { model.act(item.key, action: a.id) }
                            .buttonStyle(.bordered).tint(Palette.primary).controlSize(.small)
                    }
                }
            }
        }
        .padding(.vertical, 6)
        .contentShape(Rectangle())
    }
}

/// A full-width option: a bold label, what it does, and "Recommended" with its reason on the lean.
struct OptionRow: View {
    @Environment(AppModel.self) private var model
    let item: InboxItem
    let option: Option

    var body: some View {
        Button {
            model.send(item.key, letter: option.letter)
        } label: {
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text("\(option.letter) · \(option.label)").font(.subheadline.bold())
                    Spacer()
                    if option.lean {
                        Text("Recommended").font(.caption2.bold()).textCase(.uppercase)
                    } else if option.isDefault {
                        Text("Default").font(.caption2.bold()).textCase(.uppercase)
                    }
                }
                RichText(text: option.body, font: .footnote)
                if option.lean && !option.reason.isEmpty {
                    Text(option.reason).font(.caption).italic()
                }
            }
            .multilineTextAlignment(.leading)
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(option.lean ? Palette.primaryContainer : Palette.secondaryContainer,
                        in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .foregroundStyle(option.lean ? Palette.onPrimaryContainer : Palette.onSecondaryContainer)
        }
        .buttonStyle(.borderless)
        .accessibilityHint(option.lean ? "Recommended. \(option.reason)" : "")
    }
}

/// A card's full page: the whole question, every option, and a composer for an answer in your own words.
struct ItemPage: View {
    @Environment(AppModel.self) private var model
    let item: InboxItem
    @State private var words = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("\(item.emoji) \(item.workstreamName) · \(item.age)").font(.subheadline.weight(.semibold))
                    .foregroundStyle(Palette.muted)
                Text(item.headline).font(.title2.bold())
                if !item.body.isEmpty { RichText(text: item.body) }
                if !item.note.isEmpty { Text(item.note).font(.footnote).foregroundStyle(Palette.muted) }
                if !item.options.isEmpty {
                    VStack(spacing: 10) {
                        ForEach(item.options) { o in OptionRow(item: item, option: o) }
                    }
                }
                if !item.links.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        ForEach(item.links, id: \.self) { link in
                            Label(link.label, systemImage: "link").foregroundStyle(Palette.primary)
                        }
                    }
                }
            }
            .padding()
            .frame(maxWidth: 720, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(Palette.background)
        .safeAreaInset(edge: .bottom) {
            if item.composerEnabled {
                Composer(text: $words, hint: item.composerHint.isEmpty ? "Answer in your own words" : item.composerHint) {
                    model.send(item.key, letter: nil, text: words)
                    words = ""
                }
            }
        }
        .navigationTitle(item.workstreamName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if item.canLater && model.inbox.asks.contains(where: { $0.key == item.key }) {
                ToolbarItem { Button("Later", systemImage: "clock") { model.later(item.key) } }
            }
            if item.canDismiss && model.inbox.asks.contains(where: { $0.key == item.key }) {
                ToolbarItem { Button("Dismiss", systemImage: "xmark") { model.dismiss(item.key) } }
            }
        }
    }
}

/// The message box at the bottom of a chat or a card's page.
struct Composer: View {
    @Binding var text: String
    let hint: String
    let onSend: () -> Void

    var body: some View {
        HStack(alignment: .bottom, spacing: 10) {
            TextField(hint, text: $text, axis: .vertical)
                .lineLimit(1...5)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .background(Palette.card, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .accessibilityIdentifier("composer")
            Button(action: onSend) {
                Image(systemName: "arrow.up").font(.body.bold())
                    .frame(width: 40, height: 40)
                    .background(Palette.primary, in: Circle())
                    .foregroundStyle(Palette.onPrimary)
            }
            .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .accessibilityLabel("Send")
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(.bar)
    }
}
