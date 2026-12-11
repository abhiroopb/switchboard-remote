import Foundation

// The laptop's JSON, as the Android app reads it (`/api/inbox`, `/api/cos`, `/api/session`, `/api/workers`). Every
// field is optional on the wire and falls back to an empty value, so an older or newer server never breaks a decode.

extension KeyedDecodingContainer {
    func get<T: Decodable>(_ key: Key, _ fallback: T) -> T {
        ((try? decodeIfPresent(T.self, forKey: key)) ?? nil) ?? fallback
    }
}

struct AnyKey: CodingKey {
    var stringValue: String
    var intValue: Int? { nil }
    init(_ s: String) { stringValue = s }
    init?(stringValue: String) { self.stringValue = stringValue }
    init?(intValue: Int) { nil }
}

/// One answer on a question card: a bold label, what it does, and "Recommended" with its reason on the lean.
public struct Option: Decodable, Equatable, Identifiable, Sendable {
    public var letter: String
    public var label: String
    public var body: String
    public var reply: String
    public var lean: Bool
    public var isDefault: Bool
    public var reason: String
    public var effect: String
    public var needsWork: Bool
    public var id: String { letter }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        letter = c.get(AnyKey("letter"), "")
        label = c.get(AnyKey("label"), "")
        body = c.get(AnyKey("body"), c.get(AnyKey("sentence"), ""))
        reply = c.get(AnyKey("reply"), "")
        lean = c.get(AnyKey("lean"), false)
        isDefault = c.get(AnyKey("default"), false)
        reason = c.get(AnyKey("reason"), "")
        effect = c.get(AnyKey("effect"), "")
        needsWork = c.get(AnyKey("needs_work"), true)
    }
}

/// A button on a card that is not an answer, such as "Mark read".
public struct CardAction: Decodable, Equatable, Identifiable, Sendable {
    public var id: String
    public var label: String
    public var body: String
    public var style: String

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        id = c.get(AnyKey("id"), "")
        label = c.get(AnyKey("label"), "")
        body = c.get(AnyKey("body"), "")
        style = c.get(AnyKey("style"), "")
    }
}

public struct CardLink: Decodable, Equatable, Hashable, Sendable {
    public var label: String
    public var url: String

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        label = c.get(AnyKey("label"), "")
        url = c.get(AnyKey("url"), "")
    }
}

/// One Inbox card: a worker's question, a reminder, or a finished report.
public struct InboxItem: Decodable, Equatable, Identifiable, Sendable {
    public var key: String
    public var kind: String
    public var emoji: String
    public var workstreamName: String
    public var situation: String
    public var body: String
    public var note: String
    public var group: String
    public var groupTitle: String
    public var age: String
    public var section: String
    public var title: String
    public var options: [Option]
    public var links: [CardLink]
    public var actions: [CardAction]
    public var composerEnabled: Bool
    public var composerHint: String
    public var canDismiss: Bool
    public var canLater: Bool
    /// The card's version, sent back with every answer so a card that changed on the laptop is never answered blind.
    public var version: String
    public var id: String { key }

    /// The line a card leads with: a report's title, else the situation.
    public var headline: String { title.isEmpty ? situation : title }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        key = c.get(AnyKey("key"), "")
        kind = c.get(AnyKey("kind"), "question")
        emoji = c.get(AnyKey("emoji"), "")
        workstreamName = c.get(AnyKey("workstream_name"), "")
        situation = c.get(AnyKey("situation"), c.get(AnyKey("ask"), ""))
        body = c.get(AnyKey("body"), c.get(AnyKey("context"), ""))
        note = c.get(AnyKey("note"), "")
        group = c.get(AnyKey("group"), "")
        groupTitle = c.get(AnyKey("group_title"), "")
        age = c.get(AnyKey("age"), "")
        section = c.get(AnyKey("section"), "needs_you")
        title = c.get(AnyKey("title"), "")
        options = c.get(AnyKey("options"), [])
        links = c.get(AnyKey("links"), [])
        actions = c.get(AnyKey("actions"), [])
        let composer = (try? c.nestedContainer(keyedBy: AnyKey.self, forKey: AnyKey("composer")))
        composerEnabled = composer?.get(AnyKey("enabled"), false) ?? false
        composerHint = composer?.get(AnyKey("hint"), "") ?? ""
        let swipe = (try? c.nestedContainer(keyedBy: AnyKey.self, forKey: AnyKey("swipe")))
        canDismiss = swipe?.get(AnyKey("dismiss"), false) ?? false
        canLater = swipe?.get(AnyKey("later"), false) ?? false
        version = c.get(AnyKey("version"), "")
    }
}

/// `/api/inbox`: Needs you, Done for you and Dismissed, plus the folded line about what is counted elsewhere.
public struct Inbox: Decodable, Equatable, Sendable {
    public var version: String
    public var asks: [InboxItem]
    public var done: [InboxItem]
    public var dismissed: [InboxItem]
    public var folded: String

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        version = c.get(AnyKey("version"), "")
        asks = c.get(AnyKey("asks"), [])
        done = c.get(AnyKey("done"), [])
        dismissed = c.get(AnyKey("dismissed"), [])
        folded = c.get(AnyKey("folded"), "")
    }
}

/// One turn of a chat: the owner's prompt, the assistant's reply, a report card, an Inbox echo, or the quiet line for
/// the tools a turn ran.
public struct Turn: Decodable, Equatable, Identifiable, Sendable {
    public enum Role: String, Sendable { case user, assistant, report, inbox, activity }

    public var id: String
    public var role: Role
    public var text: String
    public var at: Date?
    public var images: [String]

    public init(id: String, role: Role, text: String, at: Date? = nil, images: [String] = []) {
        self.id = id
        self.role = role
        self.text = text
        self.at = at
        self.images = images
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        id = c.get(AnyKey("id"), UUID().uuidString)
        role = Role(rawValue: c.get(AnyKey("role"), "assistant")) ?? .assistant
        text = c.get(AnyKey("text"), "")
        at = ISO8601.parse(c.get(AnyKey("at"), ""))
        images = c.get(AnyKey("images"), [])
    }
}

public struct ChatStatus: Decodable, Equatable, Sendable {
    public var state: String
    public var label: String
    public var activity: String
    public var typing: String

    public init(state: String = "", label: String = "", activity: String = "", typing: String = "") {
        self.state = state
        self.label = label
        self.activity = activity
        self.typing = typing
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        state = c.get(AnyKey("state"), "")
        label = c.get(AnyKey("label"), "")
        activity = c.get(AnyKey("activity"), "")
        typing = c.get(AnyKey("typing"), "")
    }
}

/// `/api/cos` or `/api/session`: the last turns of a session and what it is doing now.
public struct Chat: Decodable, Equatable, Sendable {
    public var version: String
    public var title: String
    public var status: ChatStatus
    public var turns: [Turn]
    public var hasOlder: Bool
    public var canSend: Bool

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        version = c.get(AnyKey("version"), "")
        title = c.get(AnyKey("title"), "")
        status = c.get(AnyKey("status"), ChatStatus())
        turns = c.get(AnyKey("turns"), [])
        hasOlder = c.get(AnyKey("has_older"), false)
        canSend = c.get(AnyKey("can_send"), true)
    }
}

/// One agent tab on the laptop, from `/api/workers`.
public struct Worker: Decodable, Equatable, Identifiable, Sendable {
    public var ref: String
    public var emoji: String
    public var name: String
    public var state: String
    public var stateLabel: String
    public var activity: String
    public var summary: String
    public var age: String
    public var isCos: Bool
    public var id: String { ref }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        ref = c.get(AnyKey("ref"), "")
        emoji = c.get(AnyKey("emoji"), "")
        name = c.get(AnyKey("name"), "")
        state = c.get(AnyKey("state"), "")
        stateLabel = c.get(AnyKey("state_label"), "")
        activity = c.get(AnyKey("activity"), "")
        summary = c.get(AnyKey("summary"), "")
        age = c.get(AnyKey("age"), "")
        isCos = c.get(AnyKey("is_cos"), false)
    }
}

/// A worker the laptop is still starting, from `/api/workers` `launches`.
public struct Launch: Decodable, Equatable, Identifiable, Sendable {
    public var emoji: String
    public var name: String
    public var state: String
    public var text: String
    public var id: String { name + "|" + text }

    public init(emoji: String, name: String, state: String = "", text: String) {
        self.emoji = emoji
        self.name = name
        self.state = state
        self.text = text
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        emoji = c.get(AnyKey("emoji"), "")
        name = c.get(AnyKey("name"), "")
        state = c.get(AnyKey("state"), "")
        text = c.get(AnyKey("text"), "")
    }
}

/// `/api/workers`: every agent tab, plus the workers still starting.
public struct WorkerFeed: Decodable, Equatable, Sendable {
    public var version: String
    public var workers: [Worker]
    public var launches: [Launch]

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        version = c.get(AnyKey("version"), "")
        workers = c.get(AnyKey("workers"), [])
        launches = c.get(AnyKey("launches"), [])
    }
}

/// `/api/workstreams`.
public struct WorkstreamList: Decodable, Equatable, Sendable {
    public var workstreams: [Workstream]

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        workstreams = c.get(AnyKey("workstreams"), [])
    }
}

/// A short answer from the laptop: `/api/worker` (`report`) or a write's `text`, `state` and `id`.
public struct LaptopReply: Decodable, Equatable, Sendable {
    public var version: String
    public var report: String
    public var text: String
    public var state: String
    public var id: String
    public var why: String

    public init() {
        version = ""; report = ""; text = ""; state = ""; id = ""; why = ""
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        version = c.get(AnyKey("version"), "")
        report = c.get(AnyKey("report"), "")
        text = c.get(AnyKey("text"), "")
        state = c.get(AnyKey("state"), "")
        id = c.get(AnyKey("id"), "")
        why = c.get(AnyKey("why"), "")
    }
}

public struct Workstream: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public var slug: String
    public var emoji: String
    public var name: String
    public var id: String { slug }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        slug = c.get(AnyKey("slug"), "")
        emoji = c.get(AnyKey("emoji"), "")
        name = c.get(AnyKey("name"), "")
    }
}

enum ISO8601 {
    static func parse(_ s: String) -> Date? {
        guard !s.isEmpty else { return nil }
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = f.date(from: s) { return d }
        f.formatOptions = [.withInternetDateTime]
        return f.date(from: s)
    }

    static func string(_ d: Date) -> String {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f.string(from: d)
    }
}
