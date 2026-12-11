import Foundation
import Observation
import SwiftUI
import SwitchboardKit

/// Where a message the device sent has got to, as the Android app shows it under the bubble.
enum Delivery: String {
    case sending = "Sending", delivered = "Delivered", inCos = "In CoS"
}

/// A worker started from New worker in this demo.
struct NewWorker: Identifiable {
    let id = UUID()
    let emoji: String
    let name: String
    let brief: String
}

enum AppTab: Hashable {
    case inbox, cos, workers, wmux
}

/// The demo's whole state. Everything comes from SwitchboardKit's sample data and nothing leaves the device: this build
/// has no laptop behind it, so sends are acted out on the device and say so.
@Observable
@MainActor
final class AppModel {
    var tab: AppTab = .inbox
    var inbox: InboxState
    var selectedItem: String?
    var showDismissed = false

    /// An option or typed answer waiting out its 4 seconds of Undo.
    var pending: (key: String, letter: String?, text: String, label: String)?
    /// A dismiss or later, with the Inbox before it for Undo.
    var undo: (label: String, before: InboxState)?

    var cos: [Turn]
    var cosStatus: ChatStatus
    var cosHasOlder: Bool
    var delivery: [String: Delivery] = [:]

    var workers: [Worker]
    var extraWorkers: [NewWorker] = []
    let workstreams: [Workstream]
    var sessions: [String: [Turn]] = [:]

    var wmuxLines: [String]
    var wmuxTextSize: Double = 13

    let lastOkAt = Date()
    private var pendingTask: Task<Void, Never>?
    private var undoTask: Task<Void, Never>?

    init() {
        let now = Date()
        inbox = InboxState(Sample.inbox())
        let chat = Sample.cos(now: now)
        cos = chat.turns
        cosStatus = chat.status
        cosHasOlder = chat.hasOlder
        workers = Sample.workers()
        workstreams = Sample.workstreams()
        sessions["w-Trip Planning"] = Sample.session(now: now).turns
        wmuxLines = [
            "~/notes (main) $ date",
            "Sat Jun 13 2026, 9:41 AM",
            "~/notes (main) $ git log --oneline -3",
            "4f1c2ab Trip planning: fares for Saturday",
            "9e07d13 Garden watering: drip schedule",
            "1a2b3c4 Reading list: three summaries",
            "~/notes (main) $ ",
        ]
    }

    var status: String { "sample data · " + Reach.statusText(now: millis(Date()), lastOkAt: millis(lastOkAt)) }
    var needsYouCount: Int { inbox.needsYou(now: millis(Date())).count }

    /// Every card the Inbox list shows right now.
    var visibleKeys: Set<String> {
        Set((inbox.needsYou(now: millis(Date())) + inbox.done + (showDismissed ? inbox.dismissed : [])).map(\.key))
    }

    func millis(_ d: Date) -> Int64 { Int64(d.timeIntervalSince1970 * 1000) }

    // MARK: Inbox

    /// Sends an option or typed words after 4 seconds, unless Undo comes first.
    func send(_ key: String, letter: String?, text: String = "") {
        commitPending()
        guard let item = inbox.item(key) else { return }
        let label = letter.flatMap { l in item.options.first { $0.letter == l }.map { "\(l) · \($0.label)" } } ?? "your answer"
        pending = (key, letter, text, label)
        if selectedItem == key { selectedItem = nil }
        pendingTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            self?.commitPending()
        }
    }

    func undoPending() {
        pendingTask?.cancel()
        pending = nil
    }

    private func commitPending() {
        pendingTask?.cancel()
        guard let p = pending else { return }
        pending = nil
        withAnimation {
            if let line = inbox.answer(p.key, letter: p.letter, text: p.text) {
                cos.append(Turn(id: "echo-\(line.id)", role: .inbox, text: "From Inbox · \(line.text.replacingOccurrences(of: "Delivered to ", with: ""))", at: Date()))
            }
        }
    }

    func dismiss(_ key: String) {
        change("Dismissed. The worker keeps its default.") { $0.dismiss(key) }
    }

    func later(_ key: String) {
        change("Back in 3 hours.") { $0.later(key, now: millis(Date())) }
    }

    func markRead(_ key: String) {
        change("Marked read.") { $0.markRead(key) }
    }

    private func change(_ label: String, _ edit: (inout InboxState) -> Void) {
        let before = inbox
        withAnimation { edit(&inbox) }
        if let key = selectedItem, !visibleKeys.contains(key) { selectedItem = nil }
        undo = (label, before)
        undoTask?.cancel()
        undoTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation { self?.undo = nil }
        }
    }

    func undoChange() {
        guard let u = undo else { return }
        withAnimation { inbox = u.before }
        undo = nil
    }

    // MARK: Chats

    /// Acts out a CoS send: Sending, Delivered, In CoS, then a reply that says no laptop is behind this demo.
    func sendToCos(_ text: String) {
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        let id = "me-\(UUID().uuidString)"
        cos.append(Turn(id: id, role: .user, text: words, at: Date()))
        delivery[id] = .sending
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 600_000_000)
            self?.delivery[id] = .delivered
            self?.cosStatus = ChatStatus(state: "working", label: "working", activity: "thinking", typing: "1")
            try? await Task.sleep(nanoseconds: 900_000_000)
            self?.delivery[id] = .inCos
            try? await Task.sleep(nanoseconds: 1_400_000_000)
            withAnimation {
                self?.cos.append(Turn(id: "re-\(id)", role: .assistant,
                                      text: "This is the demo build, so no laptop got that. In the real app it goes to **CoS** on the laptop and the reply streams in here.",
                                      at: Date()))
                self?.cosStatus = ChatStatus(state: "idle", label: "idle")
            }
        }
    }

    func loadOlderCos() {
        let older = Sample.olderCos(now: Date())
        let add = ChatLogic.olderToAdd(shownIds: cos.map(\.id), older: older.map(\.id))
        withAnimation {
            cos.insert(contentsOf: add.map { older[$0] }, at: 0)
            cosHasOlder = false
        }
    }

    func session(for worker: Worker) -> [Turn] {
        sessions[worker.ref] ?? [
            Turn(id: "\(worker.ref)-1", role: .user, text: worker.summary, at: Date().addingTimeInterval(-40 * 60)),
            Turn(id: "\(worker.ref)-2", role: .activity, text: "Ran 2 commands · Read 3 files", at: Date().addingTimeInterval(-39 * 60)),
            Turn(id: "\(worker.ref)-3", role: .assistant,
                 text: worker.state == "blocked" ? "Waiting on your answer in the Inbox." : "Done for now. The report is in Done for you.",
                 at: Date().addingTimeInterval(-35 * 60)),
        ]
    }

    func steer(_ worker: Worker, _ text: String) {
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        var turns = session(for: worker)
        let id = "steer-\(UUID().uuidString)"
        turns.append(Turn(id: id, role: .user, text: words, at: Date()))
        turns.append(Turn(id: "re-\(id)", role: .assistant, text: "Demo build: in the real app this steers the worker's task on the laptop.", at: Date()))
        withAnimation { sessions[worker.ref] = turns }
    }

    func startWorker(brief: String, workstream: Workstream?) {
        let words = brief.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        extraWorkers.insert(NewWorker(emoji: workstream?.emoji ?? "✨", name: workstream?.name ?? "New worker", brief: words), at: 0)
    }

    func typeIntoWmux(_ text: String) {
        guard !text.isEmpty else { return }
        if wmuxLines.last == "~/notes (main) $ " { wmuxLines.removeLast() }
        wmuxLines.append("~/notes (main) $ \(text)")
        wmuxLines.append("(demo build: no laptop, so nothing ran)")
        wmuxLines.append("~/notes (main) $ ")
    }
}
