import Foundation
import Observation
import SwiftUI
import SwitchboardKit

/// Where a message the device sent has got to, as the Android app shows it under the bubble.
enum Delivery: String {
    case sending = "Sending", delivered = "Delivered", inCos = "In CoS", unconfirmed = "Not confirmed", failed = "Not sent"
}

/// A worker that is starting: one started from New worker in the demo, or a launch the laptop reports.
struct NewWorker: Identifiable {
    let id: String
    let emoji: String
    let name: String
    let brief: String
    let note: String
}

enum AppTab: Hashable {
    case inbox, cos, workers, wmux
}

/// The app's whole state. With no laptop paired it runs on SwitchboardKit's sample data and nothing leaves the device.
/// Once paired it reads the laptop's feeds while the app is open (held requests, the same as the Android app) and sends
/// answers, CoS messages, steers and new workers to it. Nothing runs in the background: alerts while the app is closed
/// would need Apple's push service, which this build does not use.
@Observable
@MainActor
final class AppModel {
    var tab: AppTab = .inbox
    var inbox: InboxState
    var selectedItem: String?
    var showDismissed = false
    var showSettings = false
    /// A one-line message after an action, such as a refusal from the laptop.
    var notice: String?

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
    var launches: [Launch] = []
    var workstreams: [Workstream]
    var sessions: [String: [Turn]] = [:]
    var sessionStatus: [String: ChatStatus] = [:]

    var wmuxLines: [String]
    var wmuxTextSize: Double = 13

    /// The paired laptop, or nil for the sample-data demo.
    private(set) var laptop: Laptop?
    private var client: LaptopClient?
    /// A problem line from the feeds ("Reconnecting…"), shown in the header until the next answer.
    var problem: String?
    var lastOkAt = Date()

    private var pendingTask: Task<Void, Never>?
    private var undoTask: Task<Void, Never>?
    private var noticeTask: Task<Void, Never>?
    private var feeds: [Task<Void, Never>] = []
    /// Cards answered or swiped here, kept off the list until the laptop's feed drops them.
    private var hiddenHere: Set<String> = []
    /// The swipe Undo would reverse on the laptop.
    private var undoRemote: (key: String, version: String)?
    private var feedCos: [Turn] = []
    private var localCos: [Turn] = []

    init(usePairing: Bool = true) {
        let now = Date()
        inbox = InboxState(Sample.inbox())
        let chat = Sample.cos(now: now)
        cos = chat.turns
        cosStatus = chat.status
        cosHasOlder = chat.hasOlder
        workers = Sample.workers()
        workstreams = Sample.workstreams()
        wmuxLines = [
            "~/notes (main) $ date",
            "Sat Jun 13 2026, 9:41 AM",
            "~/notes (main) $ git log --oneline -3",
            "4f1c2ab Trip planning: fares for Saturday",
            "9e07d13 Garden watering: drip schedule",
            "1a2b3c4 Reading list: three summaries",
            "~/notes (main) $ ",
        ]
        sessions["w-Trip Planning"] = Sample.session(now: now).turns
        if usePairing, let (laptop, cookie) = Pairing.load() {
            connect(laptop, cookie: cookie)
        }
    }

    var isLive: Bool { laptop != nil }

    var status: String {
        let reach = Reach.statusText(now: millis(Date()), lastOkAt: millis(lastOkAt))
        guard isLive else { return "sample data · " + reach }
        return problem ?? reach
    }

    var needsYouCount: Int { inbox.needsYou(now: millis(Date())).count }

    /// Every card the Inbox list shows right now.
    var visibleKeys: Set<String> {
        Set((inbox.needsYou(now: millis(Date())) + inbox.done + (showDismissed ? inbox.dismissed : [])).map(\.key))
    }

    /// Workers still starting: the demo's own, or the laptop's launches.
    var starting: [NewWorker] {
        guard isLive else { return extraWorkers }
        return launches.map { NewWorker(id: $0.id, emoji: $0.emoji, name: $0.name, brief: $0.text, note: $0.state.capitalized) }
    }

    func millis(_ d: Date) -> Int64 { Int64(d.timeIntervalSince1970 * 1000) }

    func say(_ text: String) {
        withAnimation { notice = text }
        noticeTask?.cancel()
        noticeTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation { self?.notice = nil }
        }
    }

    // MARK: Pairing

    /// Pairs from a link the laptop showed. Returns nil when paired, else the reason to show.
    func pair(_ raw: String) async -> String? {
        guard let link = PairLink.parse(raw) else {
            return "That is not a pairing link. It starts with pmosinbox://pair or https:// and a .ts.net name."
        }
        switch await LaptopClient.pair(link) {
        case .success(let cookie):
            let laptop = Laptop(host: link.host, port: link.port)
            guard Pairing.save(laptop, cookie: cookie) else { return "The pairing could not be saved on this device." }
            connect(laptop, cookie: cookie)
            foreground()
            return nil
        case .failure(let f):
            return f.text
        }
    }

    func unpair() {
        background()
        Pairing.forget()
        laptop = nil
        client = nil
        problem = nil
        let now = Date()
        inbox = InboxState(Sample.inbox())
        let chat = Sample.cos(now: now)
        cos = chat.turns
        cosStatus = chat.status
        cosHasOlder = chat.hasOlder
        workers = Sample.workers()
        workstreams = Sample.workstreams()
        sessions = ["w-Trip Planning": Sample.session(now: now).turns]
        launches = []
        lastOkAt = now
    }

    private func connect(_ laptop: Laptop, cookie: String) {
        self.laptop = laptop
        client = LaptopClient(laptop: laptop, cookie: cookie)
        inbox = InboxState(Empty.inbox)
        cos = []
        feedCos = []
        localCos = []
        cosStatus = ChatStatus()
        cosHasOlder = false
        workers = []
        workstreams = []
        sessions = [:]
        sessionStatus = [:]
        hiddenHere = []
        selectedItem = nil
        problem = LaptopText.reconnecting
    }

    // MARK: Feeds (while the app is open)

    func foreground() {
        guard client != nil, feeds.isEmpty else { return }
        feeds = [
            follow("/api/inbox", Inbox.self, version: { $0.version }) { [weak self] in self?.applyInbox($0) },
            follow("/api/cos?n=50&activity=1", Chat.self, version: { $0.version }) { [weak self] in self?.applyCos($0) },
            follow("/api/workers", WorkerFeed.self, version: { $0.version }) { [weak self] feed in
                withAnimation {
                    self?.workers = feed.workers
                    self?.launches = feed.launches
                }
            },
        ]
        Task { [weak self] in
            guard let client = self?.client,
                  let list = try? await client.get("/api/workstreams", WorkstreamList.self, timeout: 20) else { return }
            self?.workstreams = list.workstreams
        }
    }

    func background() {
        feeds.forEach { $0.cancel() }
        feeds = []
    }

    /// One held request at a time: the laptop answers at once when the version changed, else after up to 25 seconds.
    private func follow<T: Decodable>(_ path: String, _ type: T.Type, version: @escaping (T) -> String,
                                      apply: @escaping (T) -> Void) -> Task<Void, Never> {
        Task { [weak self] in
            var seen = ""
            var backoff: UInt64 = 3
            var failures = 0
            while !Task.isCancelled {
                guard let client = self?.client else { return }
                do {
                    let value = try await client.get(feedPath(path, version: seen), T.self)
                    guard !Task.isCancelled else { return }
                    failures = 0
                    backoff = 3
                    self?.reached()
                    let v = version(value)
                    if v.isEmpty {
                        try? await Task.sleep(nanoseconds: backoff * 1_000_000_000)
                    } else if v != seen {
                        seen = v
                        apply(value)
                    } else {
                        try? await Task.sleep(nanoseconds: 1_500_000_000)
                    }
                } catch is CancellationError {
                    return
                } catch LaptopError.unpaired {
                    self?.problem = LaptopText.notPaired
                    try? await Task.sleep(nanoseconds: 30_000_000_000)
                } catch {
                    failures += 1
                    // A slow or dropped answer retries once quietly before the header says so.
                    self?.problem = failures > 1 ? ((error as? LaptopError)?.text ?? LaptopText.unreachable) : LaptopText.reconnecting
                    try? await Task.sleep(nanoseconds: (failures > 1 ? backoff : 2) * 1_000_000_000)
                    if failures > 1 { backoff = min(backoff * 2, 60) }
                }
            }
        }
    }

    private func reached() {
        lastOkAt = Date()
        problem = nil
    }

    private func applyInbox(_ feed: Inbox) {
        var state = InboxState(feed)
        let keys = Set((feed.asks + feed.done + feed.dismissed).map(\.key))
        hiddenHere.formIntersection(keys)
        let hide = hiddenHere.union(pending.map { [$0.key] } ?? [])
        state.asks.removeAll { hide.contains($0.key) }
        state.done.removeAll { hide.contains($0.key) }
        state.dismissed.removeAll { hide.contains($0.key) }
        state.sent = inbox.sent
        withAnimation { inbox = state }
        if let key = selectedItem, inbox.item(key) == nil { selectedItem = nil }
    }

    private func applyCos(_ chat: Chat) {
        feedCos = chat.turns
        let fresh = Set(chat.turns.filter { $0.role == .user }.suffix(20).map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) })
        localCos.removeAll { fresh.contains($0.text) && delivery[$0.id] != .failed }
        withAnimation {
            cos = feedCos + localCos
            cosStatus = chat.status
            cosHasOlder = chat.hasOlder
        }
    }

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
        let item = inbox.item(p.key)
        let line = withAnimation { inbox.answer(p.key, letter: p.letter, text: p.text) }
        guard let line else { return }
        guard let client, let item else {
            withAnimation {
                cos.append(Turn(id: "echo-\(line.id)", role: .inbox, text: "From Inbox · \(line.text.replacingOccurrences(of: "Delivered to ", with: ""))", at: Date()))
            }
            return
        }
        hiddenHere.insert(p.key)
        var body: [String: Any] = ["key": item.key, "version": item.version,
                                   "client_id": UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()]
        if let letter = p.letter { body["letter"] = letter } else { body["text"] = p.text }
        Task { [weak self] in
            // A reply that never came may still have been accepted: ask again with the same client id, which the laptop
            // answers with the first job, never a second send.
            var outcome: (Int, LaptopReply)?
            var lost = false
            for wait in [2, 5, 10, 20, 0] as [UInt64] {
                do {
                    outcome = try await client.post("/api/inbox/answer", body)
                    if let code = outcome?.0, lost, code >= 500, wait > 0 {
                        try? await Task.sleep(nanoseconds: wait * 1_000_000_000)
                        continue
                    }
                    break
                } catch LaptopError.unpaired {
                    outcome = nil
                    break
                } catch {
                    lost = true
                    if wait == 0 { break }
                    try? await Task.sleep(nanoseconds: wait * 1_000_000_000)
                }
            }
            self?.answered(item, outcome: outcome, lost: lost)
        }
    }

    private func answered(_ item: InboxItem, outcome: (Int, LaptopReply)?, lost: Bool) {
        guard let outcome else {
            say(lost ? "Not confirmed: the laptop did not answer for a minute. Check CoS before sending again." : LaptopText.notPaired)
            if !lost { hiddenHere.remove(item.key) }
            return
        }
        let (code, reply) = outcome
        switch code {
        case 200...299:
            reached()
        case 409:
            hiddenHere.remove(item.key)
            say("Answered elsewhere: nothing was sent.")
        default:
            hiddenHere.remove(item.key)
            say(reply.text.isEmpty ? "Not sent (HTTP \(code))." : reply.text)
        }
    }

    func dismiss(_ key: String) {
        swipe(key, action: "dismiss", label: "Dismissed. The worker keeps its default.") { $0.dismiss(key) }
    }

    func later(_ key: String) {
        let now = millis(Date())
        swipe(key, action: "later", label: "Back in 3 hours.") { $0.later(key, now: now) }
    }

    /// A card's own button, such as Mark read.
    func act(_ key: String, action: String) {
        guard let client, let item = inbox.item(key) else {
            if action == "mark_read" { change("Marked read.") { $0.markRead(key) } }
            return
        }
        hiddenHere.insert(key)
        withAnimation { inbox.markRead(key) }
        if selectedItem == key { selectedItem = nil }
        Task { [weak self] in
            let result = try? await client.post("/api/inbox/act", ["key": key, "version": item.version, "action": action])
            guard let self else { return }
            if let result, (200...299).contains(result.0) {
                self.say(result.1.text.isEmpty ? (action == "mark_read" ? "Marked read." : "Sent.") : result.1.text)
            } else {
                self.hiddenHere.remove(key)
                self.say(result.map { $0.1.text.isEmpty ? "Not sent (HTTP \($0.0))." : $0.1.text } ?? LaptopText.unreachable)
            }
        }
    }

    private func swipe(_ key: String, action: String, label: String, _ edit: @escaping (inout InboxState) -> Void) {
        guard let client, let item = inbox.item(key) else {
            change(label, edit)
            return
        }
        hiddenHere.insert(key)
        change(label, edit)
        undoRemote = (key, item.version)
        Task { [weak self] in
            let result = try? await client.post("/api/inbox/swipe", ["key": key, "version": item.version, "action": action])
            guard let self else { return }
            if let result, (200...299).contains(result.0) {
                if !result.1.text.isEmpty, self.undo?.label == label { self.undo = (result.1.text, self.undo?.before ?? self.inbox) }
            } else {
                self.hiddenHere.remove(key)
                self.undo = nil
                self.say(result == nil ? "Could not reach the laptop. The card is still here." : "That card changed. Look again.")
            }
        }
    }

    private func change(_ label: String, _ edit: (inout InboxState) -> Void) {
        let before = inbox
        withAnimation { edit(&inbox) }
        if let key = selectedItem, !visibleKeys.contains(key) { selectedItem = nil }
        undo = (label, before)
        undoTask?.cancel()
        undoTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation { self?.undo = nil }
            self?.undoRemote = nil
        }
    }

    func undoChange() {
        guard let u = undo else { return }
        withAnimation { inbox = u.before }
        undo = nil
        guard let client, let remote = undoRemote else { return }
        undoRemote = nil
        hiddenHere.remove(remote.key)
        Task { [weak self] in
            let code = (try? await client.post("/api/inbox/swipe", ["key": remote.key, "version": remote.version, "action": "undo"]))?.0 ?? 0
            if !(200...299).contains(code) {
                self?.say(code == 0 ? "Could not reach the laptop to undo." : "Could not undo: that card changed.")
            }
        }
    }

    // MARK: Chats

    /// Sends to CoS. The demo acts it out and says no laptop got it.
    func sendToCos(_ text: String) {
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        let id = "me-\(UUID().uuidString)"
        let turn = Turn(id: id, role: .user, text: words, at: Date())
        delivery[id] = .sending
        guard let client else {
            cos.append(turn)
            actOutDemoSend(id)
            return
        }
        localCos.append(turn)
        cos = feedCos + localCos
        Task { [weak self] in
            let outcome: LaptopText.CosSend
            do {
                let (code, reply) = try await client.post("/api/cos/send", ["text": words], timeout: 15)
                outcome = LaptopText.cosSend(code: code, state: reply.state, text: reply.text)
            } catch LaptopError.unpaired {
                outcome = .failed(LaptopText.notPaired)
            } catch {
                outcome = .failed("Not sent: cannot reach the laptop. Is Tailscale on?")
            }
            guard let self else { return }
            switch outcome {
            case .delivered: self.delivery[id] = .delivered
            case .inCos: self.delivery[id] = .inCos
            case .unconfirmed: self.delivery[id] = .unconfirmed
            case .failed(let why):
                self.delivery[id] = .failed
                self.say(why)
            }
        }
    }

    private func actOutDemoSend(_ id: String) {
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 600_000_000)
            self?.delivery[id] = .delivered
            self?.cosStatus = ChatStatus(state: "working", label: "working", activity: "thinking", typing: "1")
            try? await Task.sleep(nanoseconds: 900_000_000)
            self?.delivery[id] = .inCos
            try? await Task.sleep(nanoseconds: 1_400_000_000)
            withAnimation {
                self?.cos.append(Turn(id: "re-\(id)", role: .assistant,
                                      text: "This is the demo, so no laptop got that. Pair a laptop in Settings and it goes to **CoS** there, with the reply showing here.",
                                      at: Date()))
                self?.cosStatus = ChatStatus(state: "idle", label: "idle")
            }
        }
    }

    func loadOlderCos() {
        guard let client else {
            let older = Sample.olderCos(now: Date())
            let add = ChatLogic.olderToAdd(shownIds: cos.map(\.id), older: older.map(\.id))
            withAnimation {
                cos.insert(contentsOf: add.map { older[$0] }, at: 0)
                cosHasOlder = false
            }
            return
        }
        guard let first = feedCos.first?.id else { return }
        Task { [weak self] in
            guard let chat = try? await client.get("/api/cos/older?before=\(queryValue(first))&n=50", Chat.self, timeout: 20),
                  let self else { return }
            let add = ChatLogic.olderToAdd(shownIds: self.feedCos.map(\.id), older: chat.turns.map(\.id))
            withAnimation {
                self.feedCos.insert(contentsOf: add.map { chat.turns[$0] }, at: 0)
                self.cos = self.feedCos + self.localCos
                self.cosHasOlder = chat.hasOlder
            }
        }
    }

    func session(for worker: Worker) -> [Turn] {
        if let turns = sessions[worker.ref] { return turns }
        if isLive { return [] }
        return [
            Turn(id: "\(worker.ref)-1", role: .user, text: worker.summary, at: Date().addingTimeInterval(-40 * 60)),
            Turn(id: "\(worker.ref)-2", role: .activity, text: "Ran 2 commands · Read 3 files", at: Date().addingTimeInterval(-39 * 60)),
            Turn(id: "\(worker.ref)-3", role: .assistant,
                 text: worker.state == "blocked" ? "Waiting on your answer in the Inbox." : "Done for now. The report is in Done for you.",
                 at: Date().addingTimeInterval(-35 * 60)),
        ]
    }

    /// Follows a worker's session while its page is open. Returns when the page closes or the tab is gone.
    func followSession(_ worker: Worker) async {
        guard client != nil else { return }
        let ref = worker.ref
        var seen = ""
        while !Task.isCancelled {
            guard let client else { return }
            do {
                let chat = try await client.get(feedPath("/api/session?ref=\(queryValue(ref))&n=50&activity=1", version: seen), Chat.self)
                reached()
                if chat.version != seen || chat.version.isEmpty {
                    seen = chat.version
                    withAnimation {
                        sessions[ref] = chat.turns
                        sessionStatus[ref] = chat.status
                    }
                }
                if chat.version.isEmpty { try? await Task.sleep(nanoseconds: 3_000_000_000) }
            } catch is CancellationError {
                return
            } catch LaptopError.failed(let code, _) where code == 404 {
                say("That worker's tab closed.")
                return
            } catch {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
            }
        }
    }

    func steer(_ worker: Worker, _ text: String) {
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        var turns = session(for: worker)
        let id = "steer-\(UUID().uuidString)"
        turns.append(Turn(id: id, role: .user, text: words, at: Date()))
        guard let client else {
            turns.append(Turn(id: "re-\(id)", role: .assistant, text: "Demo: with a laptop paired, this steers the worker's task there.", at: Date()))
            withAnimation { sessions[worker.ref] = turns }
            return
        }
        withAnimation { sessions[worker.ref] = turns }
        let body: [String: Any] = ["ref": worker.ref, "text": words, "client_id": UUID().uuidString]
        Task { [weak self] in
            do {
                let (code, reply) = try await client.post("/api/session/send", body)
                if !(200...299).contains(code) { self?.say(reply.text.isEmpty ? "Not sent (HTTP \(code))." : reply.text) }
            } catch {
                self?.say((error as? LaptopError)?.text ?? "Not sent: cannot reach the laptop. Is Tailscale on?")
            }
        }
    }

    /// The worker's latest report card, on request.
    func latestReport(_ worker: Worker) async -> String {
        guard let client else { return Sample.report }
        guard let reply = try? await client.get("/api/worker?ref=\(queryValue(worker.ref))", LaptopReply.self, timeout: 20) else {
            return "The report could not be read."
        }
        return reply.report.isEmpty ? "No report yet." : reply.report
    }

    func startWorker(brief: String, workstream: Workstream?) {
        let words = brief.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        guard let client else {
            extraWorkers.insert(NewWorker(id: UUID().uuidString, emoji: workstream?.emoji ?? "✨", name: workstream?.name ?? "New worker",
                                          brief: words, note: "Demo: with a laptop paired, it starts this worker now."), at: 0)
            return
        }
        Task { [weak self] in
            do {
                let (code, reply) = try await client.post("/api/workers/new", ["brief": words, "workstream": workstream?.slug ?? ""])
                if code == 202 {
                    self?.say("Starting. It shows under Workers in a moment.")
                } else {
                    self?.say(reply.text.isEmpty ? (code == 404 ? "The laptop is still on the older server. Try again once it updates." : "Not started (HTTP \(code)).") : reply.text)
                }
            } catch {
                self?.say("Not started: cannot reach the laptop. Is Tailscale on?")
            }
        }
    }

    func typeIntoWmux(_ text: String) {
        guard !text.isEmpty else { return }
        if wmuxLines.last == "~/notes (main) $ " { wmuxLines.removeLast() }
        wmuxLines.append("~/notes (main) $ \(text)")
        wmuxLines.append("(demo: no laptop, so nothing ran)")
        wmuxLines.append("~/notes (main) $ ")
    }
}

/// Empty feeds for the moment between pairing and the laptop's first answer.
enum Empty {
    static let inbox: Inbox = try! JSONDecoder().decode(Inbox.self, from: Data("{}".utf8))
}
