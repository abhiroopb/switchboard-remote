import Foundation

/// The chat views' list logic, a port of the Android app's ChatLogic (Switchboard 1.4).
public enum ChatLogic {
    public struct Entry: Equatable, Sendable {
        public let id: String
        public let hash: Int
        public init(id: String, hash: Int) {
            self.id = id
            self.hash = hash
        }
    }

    public enum Plan: Equatable, Sendable {
        /// Nothing changed.
        case same
        /// Drop the shown turns from `dropFrom` on, then add `fresh[addFrom...]`.
        case append(dropFrom: Int, addFrom: Int)
        /// The lists do not line up: show `fresh` from scratch.
        case rebuild
    }

    /// How to turn the shown turns into the fresh window the laptop sent (its last N turns), so a refresh touches only
    /// new turns and the one still being written, and the composer keeps its focus.
    public static func plan(shown: [Entry], fresh: [Entry]) -> Plan {
        if fresh.isEmpty { return shown.isEmpty ? .same : .rebuild }
        if shown.isEmpty { return .append(dropFrom: 0, addFrom: 0) }
        guard let k = shown.firstIndex(where: { $0.id == fresh[0].id }) else { return .rebuild }
        let overlap = shown.count - k
        if overlap > fresh.count { return .rebuild }
        for i in 0..<overlap where shown[k + i].id != fresh[i].id { return .rebuild }
        if let changed = (0..<overlap).first(where: { shown[k + $0].hash != fresh[$0].hash }) {
            return .append(dropFrom: k + changed, addFrom: changed)
        }
        return overlap == fresh.count ? .same : .append(dropFrom: shown.count, addFrom: overlap)
    }

    /// Indices of `older` to put before the shown turns: the ones not already shown, in order.
    public static func olderToAdd(shownIds: [String], older: [String]) -> [Int] {
        let seen = Set(shownIds)
        return older.indices.filter { !seen.contains(older[$0]) }
    }

    /// "thinking" or "responding" while the laptop says a turn is open; nil otherwise.
    public static func typingWord(typing: String, activity: String) -> String? {
        guard typing == "1" || typing == "true" else { return nil }
        return activity == "responding" ? "responding" : "thinking"
    }

    /// An Inbox echo reads "From Inbox · <name>: <title>"; the caption already says From Inbox.
    public static func inboxEchoText(_ text: String) -> String {
        var t = Substring(text)
        while t.first?.isWhitespace == true { t = t.dropFirst() }
        for lead in ["From Inbox · ", "From Inbox: ", "From Inbox "] where t.hasPrefix(lead) {
            return String(t.dropFirst(lead.count))
        }
        return String(t)
    }

    /// The chat header: "CoS · Working"; plain "CoS" when the state is unknown, never the word "unknown".
    public static func statusLine(name: String, state: String, label: String) -> String {
        let word: String?
        switch state {
        case "working": word = "Working"
        case "idle": word = "Idle"
        case "blocked": word = "Waiting on a prompt"
        default:
            word = (!label.isEmpty && label != "unknown" && state != "none") ? label.prefix(1).uppercased() + label.dropFirst() : nil
        }
        guard let word, !word.isEmpty else { return name }
        return "\(name) · \(word)"
    }
}

/// How long the laptop has been out of reach, as the status line says it (port of the Android app's Reach, 1.5.1).
public enum Reach {
    public static let warnAfterMillis: Int64 = 10 * 60_000

    public static func statusText(now: Int64, lastOkAt: Int64) -> String {
        let mins = (now - lastOkAt) / 60_000
        if mins < 2 { return "connected" }
        if now - lastOkAt >= warnAfterMillis { return "can't reach the laptop for \(duration(mins))" }
        return "last reached \(mins) min ago"
    }

    public static func duration(_ mins: Int64) -> String {
        if mins < 120 { return "\(mins) min" }
        if mins < 48 * 60 { return "\(mins / 60) h" }
        return "\(mins / (24 * 60)) days"
    }
}

/// What happened to an answer, as the Inbox's sent line shows it.
public struct SentAnswer: Equatable, Identifiable, Sendable {
    public let id: String
    public let key: String
    public let text: String
}

/// The Inbox as the device holds it between refreshes: what is on each list, what was answered, and what is held for
/// later. Every change is a plain value change, so a view can keep the state before it for Undo.
public struct InboxState: Equatable, Sendable {
    public var asks: [InboxItem]
    public var done: [InboxItem]
    public var dismissed: [InboxItem]
    public var folded: String
    /// Key to the time (ms) a "later" card comes back.
    public var laterUntil: [String: Int64] = [:]
    public var sent: [SentAnswer] = []

    public static let laterMillis: Int64 = 3 * 60 * 60_000

    public init(_ inbox: Inbox) {
        asks = inbox.asks
        done = inbox.done
        dismissed = inbox.dismissed
        folded = inbox.folded
    }

    /// Needs you, without the cards put off until later.
    public func needsYou(now: Int64) -> [InboxItem] {
        asks.filter { (laterUntil[$0.key] ?? 0) <= now }
    }

    public func item(_ key: String) -> InboxItem? {
        (asks + done + dismissed).first { $0.key == key }
    }

    /// Sends an option, or typed words when `letter` is nil. The card leaves every list and the sent line names it.
    @discardableResult
    public mutating func answer(_ key: String, letter: String?, text: String = "") -> SentAnswer? {
        guard let item = item(key) else { return nil }
        let what: String
        if let letter, let option = item.options.first(where: { $0.letter == letter }) {
            what = "\(letter) · \(option.label)"
        } else {
            let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !words.isEmpty else { return nil }
            what = "\u{201C}\(words.count > 80 ? String(words.prefix(79)) + "…" : words)\u{201D}"
        }
        remove(key)
        let line = SentAnswer(id: "\(key)-\(sent.count)", key: key, text: "Delivered to \(item.workstreamName): \(what)")
        sent.insert(line, at: 0)
        return line
    }

    /// Swipe left: the worker keeps its default, and the question stays answerable under Dismissed.
    public mutating func dismiss(_ key: String) {
        guard let i = asks.firstIndex(where: { $0.key == key }) else { return }
        dismissed.insert(asks.remove(at: i), at: 0)
    }

    /// Swipe right: back in 3 hours.
    public mutating func later(_ key: String, now: Int64) {
        guard asks.contains(where: { $0.key == key }) else { return }
        laterUntil[key] = now + Self.laterMillis
    }

    /// "Mark read" on a finished report.
    public mutating func markRead(_ key: String) {
        done.removeAll { $0.key == key }
    }

    private mutating func remove(_ key: String) {
        asks.removeAll { $0.key == key }
        done.removeAll { $0.key == key }
        dismissed.removeAll { $0.key == key }
        laterUntil[key] = nil
    }
}

/// The block structure of a card or chat text: paragraphs, bullet and numbered lists, and quotes. Inline styling
/// (bold, code, links) is left in the text for the view to render.
public enum Block: Equatable, Sendable {
    case paragraph(String)
    case bullet(String)
    case numbered(Int, String)
    case quote(String)

    public static func parse(_ text: String) -> [Block] {
        var out: [Block] = []
        var para: [String] = []
        func flush() {
            if !para.isEmpty { out.append(.paragraph(para.joined(separator: " "))) }
            para = []
        }
        for raw in text.components(separatedBy: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty {
                flush()
            } else if line.hasPrefix("- ") || line.hasPrefix("* ") {
                flush()
                out.append(.bullet(String(line.dropFirst(2))))
            } else if line.hasPrefix(">") {
                flush()
                out.append(.quote(line.dropFirst().trimmingCharacters(in: .whitespaces)))
            } else if let dot = line.firstIndex(of: "."), let n = Int(line[..<dot]), line[line.index(after: dot)...].hasPrefix(" ") {
                flush()
                out.append(.numbered(n, String(line[line.index(dot, offsetBy: 2)...])))
            } else {
                para.append(line)
            }
        }
        flush()
        return out
    }
}
