import SwiftUI
import SwitchboardKit

/// The CoS chat: replies, your prompts, reports as compact cards, Inbox echoes, and one quiet line for the tools a turn
/// ran.
struct CosView: View {
    @Environment(AppModel.self) private var model
    @State private var words = ""

    var body: some View {
        NavigationStack {
            ChatList(turns: model.cos, status: model.cosStatus, delivery: model.delivery,
                     hasOlder: model.cosHasOlder, onOlder: model.loadOlderCos)
                .safeAreaInset(edge: .bottom) {
                    Composer(text: $words, hint: "Message CoS") {
                        model.sendToCos(words)
                        words = ""
                    }
                }
                .navigationTitle(ChatLogic.statusLine(name: "CoS", state: model.cosStatus.state, label: model.cosStatus.label))
                .navigationBarTitleDisplayMode(.inline)
                .background(Palette.background)
        }
    }
}

/// A worker's session: the same chat view, with a composer that steers its task.
struct WorkerChat: View {
    @Environment(AppModel.self) private var model
    let worker: Worker
    @State private var words = ""
    @State private var showReport = false
    @State private var report: String?

    var body: some View {
        let status = model.sessionStatus[worker.ref] ?? ChatStatus(state: worker.state, label: worker.stateLabel,
                                activity: worker.state == "working" ? "responding" : "", typing: worker.state == "working" ? "1" : "")
        ChatList(turns: model.session(for: worker), status: status, delivery: [:], hasOlder: false, onOlder: {})
            .task { await model.followSession(worker) }
            .safeAreaInset(edge: .bottom) {
                Composer(text: $words, hint: "Steer \(worker.name)") {
                    model.steer(worker, words)
                    words = ""
                }
            }
            .navigationTitle("\(worker.emoji) \(worker.name)")
            .navigationBarTitleDisplayMode(.inline)
            .background(Palette.background)
            .toolbar {
                ToolbarItem {
                    Button("Latest report", systemImage: "doc.text") {
                        report = nil
                        showReport = true
                        Task { report = await model.latestReport(worker) }
                    }
                }
            }
            .sheet(isPresented: $showReport) {
                NavigationStack {
                    ScrollView {
                        if let report { RichText(text: report).padding() } else { ProgressView().padding() }
                    }
                        .navigationTitle("Latest report")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showReport = false } } }
                }
                .presentationDetents([.medium])
            }
    }
}

struct ChatList: View {
    let turns: [Turn]
    let status: ChatStatus
    let delivery: [String: Delivery]
    let hasOlder: Bool
    let onOlder: () -> Void

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    if hasOlder {
                        Button("Load earlier", action: onOlder)
                            .font(.footnote.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .tint(Palette.primary)
                    }
                    ForEach(turns) { turn in
                        TurnView(turn: turn, delivery: delivery[turn.id]).id(turn.id)
                    }
                    if let word = ChatLogic.typingWord(typing: status.typing, activity: status.activity) {
                        HStack(spacing: 6) {
                            ProgressView().controlSize(.small)
                            Text("\(word)…").font(.footnote).foregroundStyle(Palette.muted)
                        }
                        .id("typing")
                        .accessibilityElement(children: .combine)
                    }
                }
                .padding()
                .frame(maxWidth: 760)
                .frame(maxWidth: .infinity)
            }
            .defaultScrollAnchor(.bottom)
            .onChange(of: turns.count) { _, _ in
                if let last = turns.last { withAnimation { proxy.scrollTo(last.id, anchor: .bottom) } }
            }
        }
    }
}

struct TurnView: View {
    let turn: Turn
    let delivery: Delivery?

    var body: some View {
        switch turn.role {
        case .user:
            VStack(alignment: .trailing, spacing: 4) {
                ForEach(turn.images, id: \.self) { _ in SamplePicture() }
                RichText(text: turn.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(12)
                    .background(Palette.primaryContainer, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .foregroundStyle(Palette.onPrimaryContainer)
                if let delivery {
                    Text(delivery.rawValue).font(.caption2).foregroundStyle(Palette.muted)
                }
            }
            .frame(maxWidth: 520, alignment: .trailing)
            .frame(maxWidth: .infinity, alignment: .trailing)
        case .assistant:
            RichText(text: turn.text)
                .padding(12)
                .background(Palette.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .frame(maxWidth: 560, alignment: .leading)
        case .report:
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "checkmark.seal.fill").foregroundStyle(Palette.primary)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Report").font(.caption.bold()).foregroundStyle(Palette.muted).textCase(.uppercase)
                    RichText(text: turn.text, font: .subheadline)
                }
            }
            .padding(12)
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(Palette.outline))
            .frame(maxWidth: 560, alignment: .leading)
        case .inbox:
            VStack(alignment: .trailing, spacing: 2) {
                Text("From Inbox").font(.caption2.bold()).foregroundStyle(Palette.muted)
                Text(ChatLogic.inboxEchoText(turn.text)).font(.subheadline)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(Palette.secondaryContainer, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .foregroundStyle(Palette.onSecondaryContainer)
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        case .activity:
            Label(turn.text, systemImage: "wrench.and.screwdriver")
                .font(.caption)
                .foregroundStyle(Palette.muted)
                .frame(maxWidth: .infinity, alignment: .center)
        }
    }
}
