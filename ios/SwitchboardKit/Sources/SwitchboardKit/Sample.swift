import Foundation

/// The demo's invented data, the same made-up trip, garden, reading list and bike repair as the Android preview build.
/// It is written as the laptop's JSON and decoded like a real reply, so the demo also exercises the decoders. Every
/// name and ask here is made up.
public enum Sample {
    public static let host = "laptop.example-tailnet.ts.net"

    public static func inbox() -> Inbox { decode(inboxJSON) }
    public static func cos(now: Date = Date()) -> Chat { decode(cosJSON(now)) }
    public static func olderCos(now: Date = Date()) -> [Turn] {
        [Turn(id: "co1", role: .user, text: "Morning. What is on the list today?", at: now.addingTimeInterval(-90 * 60)),
         Turn(id: "co2", role: .assistant, text: "Three things:\n\n- Train fares for Saturday\n- Garden watering\n- The library books",
              at: now.addingTimeInterval(-89 * 60))]
    }
    public static func session(now: Date = Date()) -> Chat { decode(sessionJSON(now)) }
    public static func workers() -> [Worker] { (decode(workersJSON) as WorkerList).workers }
    public static func workstreams() -> [Workstream] { (decode(workstreamsJSON) as WorkstreamList).workstreams }

    public static let report = "**Done.** Booked the 9:40 AM train and saved the receipt in the trip folder.\n\n- Seats 14A and 14B\n- Refundable until Friday"

    struct WorkerList: Decodable { var workers: [Worker] }
    struct WorkstreamList: Decodable { var workstreams: [Workstream] }

    static func decode<T: Decodable>(_ json: String) -> T {
        do {
            return try JSONDecoder().decode(T.self, from: Data(json.utf8))
        } catch {
            fatalError("sample JSON for \(T.self) does not decode: \(error)")
        }
    }

    static func at(_ now: Date, _ minutesAgo: Int) -> String { ISO8601.string(now.addingTimeInterval(TimeInterval(-60 * minutesAgo))) }

    static func opt(_ letter: String, _ label: String, _ body: String, lean: Bool = false, reason: String = "",
                    work: Bool = true, isDefault: Bool = false) -> String {
        """
        {"letter": "\(letter)", "label": "\(label)", "sentence": "\(body)", "body": "\(body)", \
        "reply": "Go with (\(letter)): \(label)", "lean": \(lean), "default": \(isDefault), "record_only": \(!work), \
        "effect": "\(work ? "starts a worker to continue" : "records the answer only")", "reason": "\(reason)", \
        "needs_work": \(work)}
        """
    }

    static func item(_ key: String, _ kind: String, _ emoji: String, _ name: String, _ situation: String, _ age: String,
                     options: [String] = [], body: String = "", section: String = "needs_you", title: String = "",
                     links: String = "[]", actions: String = "[]", composer: Bool = true, group: String = "",
                     groupTitle: String = "", note: String = "", later: Bool = true) -> String {
        """
        {"key": "\(key)", "version": "v1", "kind": "\(kind)", "emoji": "\(emoji)", "workstream_name": "\(name)", \
        "ask": "\(situation)", "situation": "\(situation)", "body": "\(body)", "note": "\(note)", "group": "\(group)", \
        "group_title": "\(groupTitle)", "age": "\(age)", "section": "\(section)", "title": "\(title)", \
        "options": [\(options.joined(separator: ","))], "links": \(links), "actions": \(actions), \
        "composer": {"enabled": \(composer), "hint": "Answer in your own words"}, \
        "swipe": {"dismiss": true, "later": \(later)}}
        """
    }

    static let markRead = #"[{"id": "mark_read", "label": "Mark read", "body": "Moves it out of Done for you.", "style": "outlined"}]"#

    static var inboxJSON: String {
        let asks = [
            item("a1", "question", "🧳", "Trip Planning", "You pick the Saturday train. Both have two seats together.", "8 min ago",
                 options: [opt("a", "You book the 9:40 AM", "The worker books the 9:40 AM train, arriving 12:05 PM. It is **12% cheaper** and leaves time for lunch.",
                               lean: true, reason: "Cheapest fare, and the only one with a lunch stop"),
                           opt("b", "You book the 11:10 AM", "The worker books the 11:10 AM train, arriving 1:30 PM. You get a slower morning but miss the lunch booking."),
                           opt("c", "You wait", "Nothing is booked yet. The worker checks again tomorrow at 9 AM, and the held seats may go.", work: false)],
                 body: "Fares checked this morning:\\n\\n1. **9:40 AM**: arrives 12:05 PM, two seats in coach 4\\n2. **11:10 AM**: arrives 1:30 PM, two seats in coach 2\\n\\n- Both are refundable until Friday\\n- Held until **6 PM** today"),
            item("a2", "question", "🌱", "Garden Watering", "You decide on tonight's watering. Rain is forecast after midnight.", "35 min ago",
                 options: [opt("a", "You water tonight", "The timer runs the back beds for 15 minutes at 8 PM."),
                           opt("b", "You skip tonight", "The worker skips tonight and checks the rain gauge at 7 AM.", lean: true,
                               reason: "The forecast gives a 70% chance of 10 mm")],
                 body: "> The back beds were last watered two days ago."),
            item("t1", "reminder", "⏰", "Reminder", "You renew the library card today. The reminder went out at 4 PM.", "5 min ago",
                 options: [opt("a", "Done", "Marks the to-do done.", work: false),
                           opt("b", "Snooze 1 hour", "Reminds you again in an hour.", work: false)],
                 composer: false),
        ]
        let done = [
            item("d1", "report", "📚", "Reading List", "Three saved articles are summarised, one page each.", "1 h ago",
                 body: "**Done.** Three summaries saved.\\n\\n- Soil health basics\\n- A short history of rail timetables\\n- Packing light for a weekend",
                 section: "done_for_you", title: "Summaries ready",
                 links: #"[{"label": "Note: Summaries", "url": "https://example.com/summaries"}, {"label": "Reading list", "url": "https://example.com/reading"}]"#,
                 actions: markRead, composer: false),
            item("d2", "report", "🛠️", "Bike Repair", "The shop can take the bike Thursday. Your step: drop it off before noon.", "2 h ago",
                 body: "**Done.** Thursday slot held. The shop opens at 9 AM.", section: "done_for_you", title: "Bike shop booked",
                 actions: markRead, composer: false),
            item("g1", "question", "🌱", "Garden Watering", "You confirm the new drip schedule.", "3 h ago",
                 options: [opt("a", "You keep 6 AM", "The timer stays at 6 AM daily.", isDefault: true),
                           opt("b", "You move it to 8 PM", "The worker moves the timer to 8 PM daily.")],
                 section: "done_for_you", group: "defaulted", groupTitle: "Went with default",
                 note: "The worker went on with its default (a) after 2 hours. You can still change it.", later: false),
        ]
        let dismissed = [
            item("x1", "question", "🧳", "Trip Planning", "You choose a window or aisle seat for the return train.", "1 day ago",
                 options: [opt("a", "You take window seats", "The worker asks for windows when it books.", lean: true, reason: "Better views on the coast"),
                           opt("b", "You take aisle seats", "The worker asks for aisles when it books.")]),
        ]
        return """
        {"version": "p1", "protocol": 8, "asks": [\(asks.joined(separator: ","))], "steps": [], \
        "done": [\(done.joined(separator: ","))], "dismissed": [\(dismissed.joined(separator: ","))], \
        "folded": "2 follow-up steps on your to-do list, 1 CoS chat ask in the CoS tab, 4 older than 3 days"}
        """
    }

    static func turn(_ id: String, _ role: String, _ text: String, _ at: String, images: [String] = []) -> String {
        let pics = images.map { "\"\($0)\"" }.joined(separator: ",")
        return #"{"id": "\#(id)", "role": "\#(role)", "text": "\#(text)", "at": "\#(at)", "images": [\#(pics)]}"#
    }

    static func cosJSON(_ now: Date) -> String {
        let turns = [
            turn("c1", "user", "What is still open for the trip?", at(now, 14)),
            turn("c2", "activity", "Ran 3 commands · Read 4 files", at(now, 13)),
            turn("c3", "assistant", "Two things:\\n\\n1. **Train**: waiting on your pick in the Inbox.\\n2. **Hotel**: booked, receipt in the trip folder.", at(now, 13)),
            turn("c4", "report", "🧳 Trip Planning: fares checked, two trains held until 6 PM.", at(now, 9)),
            turn("c5", "activity", "Ran 1 command · Edited 1 file", at(now, 4)),
            turn("c6", "inbox", "From Inbox · Trip Planning: You book the 9:40 AM", at(now, 4)),
            turn("c7", "user", "Thanks. Start a worker to compare luggage options under 40 L.", at(now, 3)),
            turn("c8", "user", "This is the view from the trail head. Which bag fits the day pack rules?", at(now, 2), images: ["trail"]),
            turn("c9", "assistant", "Started **Trip Planning** with the luggage comparison. It reports back here.", at(now, 2)),
        ]
        return """
        {"version": "c1", "status": {"state": "working", "label": "working", "activity": "thinking", "typing": "1"}, \
        "turns": [\(turns.joined(separator: ","))], "has_older": true}
        """
    }

    static func sessionJSON(_ now: Date) -> String {
        let turns = [
            turn("s1", "user", "Compare luggage options under 40 L for a two-night trip.", at(now, 12)),
            turn("s2", "activity", "Ran 4 commands · Read 6 files", at(now, 11)),
            turn("s3", "assistant", "Comparing five bags. So far:\\n\\n1. **Daypack 35**: 1.1 kg, fits under the seat\\n2. **Roller 38**: 2.4 kg, overhead only", at(now, 6)),
            turn("s4", "activity", "Ran 2 commands · Edited 1 file", at(now, 3)),
        ]
        return """
        {"version": "s1", "title": "🧳 Trip Planning", "can_send": true, \
        "status": {"state": "working", "label": "working", "activity": "responding", "typing": "1"}, \
        "has_older": false, "turns": [\(turns.joined(separator: ","))]}
        """
    }

    static func worker(_ emoji: String, _ name: String, _ state: String, _ label: String, _ activity: String,
                       _ summary: String, _ age: String, cos: Bool = false) -> String {
        """
        {"ref": "w-\(name)", "emoji": "\(emoji)", "name": "\(name)", "state": "\(state)", "state_label": "\(label)", \
        "activity": "\(activity)", "summary": "\(summary)", "age": "\(age)", "is_cos": \(cos), "blocked_reason": ""}
        """
    }

    static var workersJSON: String {
        let list = [
            worker("🧭", "CoS", "idle", "Idle", "", "Planning and routing", "6 h", cos: true),
            worker("🧳", "Trip Planning", "working", "Running", "Comparing luggage under 40 L", "Luggage options for Saturday", "3 min"),
            worker("🌱", "Garden Watering", "blocked", "Waiting on you", "", "Tonight's watering, rain in the forecast", "35 min"),
            worker("📚", "Reading List", "idle", "Idle", "", "Summaries of three saved articles", "1 h"),
        ]
        return #"{"version": "w1", "launches": [], "workers": [\#(list.joined(separator: ","))]}"#
    }

    static let workstreamsJSON = """
    {"workstreams": [{"slug": "trip-planning", "emoji": "🧳", "name": "Trip Planning"}, \
    {"slug": "garden", "emoji": "🌱", "name": "Garden Watering"}, \
    {"slug": "reading-list", "emoji": "📚", "name": "Reading List"}, \
    {"slug": "bike-repair", "emoji": "🛠️", "name": "Bike Repair"}]}
    """
}
