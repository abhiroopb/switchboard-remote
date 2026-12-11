import Foundation
import XCTest
@testable import SwitchboardKit

final class ModelTests: XCTestCase {
    func testSampleInboxDecodes() {
        let inbox = Sample.inbox()
        XCTAssertEqual(inbox.asks.map(\.key), ["a1", "a2", "t1"])
        XCTAssertEqual(inbox.done.map(\.key), ["d1", "d2", "g1"])
        XCTAssertEqual(inbox.dismissed.map(\.key), ["x1"])
        let train = inbox.asks[0]
        XCTAssertEqual(train.workstreamName, "Trip Planning")
        XCTAssertEqual(train.options.map(\.letter), ["a", "b", "c"])
        XCTAssertEqual(train.options.filter(\.lean).map(\.letter), ["a"])
        XCTAssertFalse(train.options[2].needsWork)
        XCTAssertTrue(train.body.contains("\n\n1. **9:40 AM**"))
        XCTAssertTrue(train.composerEnabled)
        XCTAssertTrue(train.canLater)
        XCTAssertFalse(inbox.asks[2].composerEnabled, "reminders take a tap, not words")
        XCTAssertEqual(inbox.done[0].headline, "Summaries ready")
        XCTAssertEqual(inbox.done[0].links.count, 2)
        XCTAssertEqual(inbox.done[0].actions.first?.id, "mark_read")
        XCTAssertEqual(inbox.done[2].groupTitle, "Went with default")
        XCTAssertTrue(inbox.done[2].options[0].isDefault)
    }

    func testMissingFieldsFallBack() throws {
        let item = try JSONDecoder().decode(InboxItem.self, from: Data(#"{"key": "k", "ask": "Old server text", "options": [{"letter": "a", "sentence": "Does a"}]}"#.utf8))
        XCTAssertEqual(item.situation, "Old server text")
        XCTAssertEqual(item.kind, "question")
        XCTAssertEqual(item.options[0].body, "Does a")
        XCTAssertTrue(item.options[0].needsWork)
        XCTAssertFalse(item.composerEnabled)
        XCTAssertEqual(item.headline, "Old server text")
        let turn = try JSONDecoder().decode(Turn.self, from: Data(#"{"role": "something new", "text": "hi"}"#.utf8))
        XCTAssertEqual(turn.role, .assistant)
        XCTAssertNil(turn.at)
    }

    func testChatsAndWorkersDecode() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let cos = Sample.cos(now: now)
        XCTAssertEqual(cos.turns.count, 9)
        XCTAssertEqual(cos.turns[1].role, .activity)
        XCTAssertEqual(cos.turns[7].images, ["trail"])
        XCTAssertEqual(cos.turns[0].at, now.addingTimeInterval(-14 * 60))
        XCTAssertTrue(cos.hasOlder)
        XCTAssertEqual(cos.status.typing, "1")
        let session = Sample.session(now: now)
        XCTAssertEqual(session.title, "🧳 Trip Planning")
        XCTAssertEqual(session.status.activity, "responding")
        let workers = Sample.workers()
        XCTAssertEqual(workers.map(\.name), ["CoS", "Trip Planning", "Garden Watering", "Reading List"])
        XCTAssertTrue(workers[0].isCos)
        XCTAssertEqual(workers[2].stateLabel, "Waiting on you")
        XCTAssertEqual(Sample.workstreams().map(\.slug), ["trip-planning", "garden", "reading-list", "bike-repair"])
    }
}

final class ChatLogicTests: XCTestCase {
    func e(_ id: String, _ h: Int = 0) -> ChatLogic.Entry { .init(id: id, hash: h) }

    func testPlan() {
        XCTAssertEqual(ChatLogic.plan(shown: [], fresh: []), .same)
        XCTAssertEqual(ChatLogic.plan(shown: [], fresh: [e("a")]), .append(dropFrom: 0, addFrom: 0))
        XCTAssertEqual(ChatLogic.plan(shown: [e("a")], fresh: []), .rebuild)
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b")], fresh: [e("a"), e("b")]), .same)
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b")], fresh: [e("b"), e("c")]), .append(dropFrom: 2, addFrom: 1),
                       "the window moved on: only c is new")
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b", 1)], fresh: [e("a"), e("b", 2), e("c")]), .append(dropFrom: 1, addFrom: 1),
                       "the last turn grew while it was written")
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b")], fresh: [e("x")]), .rebuild)
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b"), e("c")], fresh: [e("b")]), .rebuild, "turns vanished from the end")
        XCTAssertEqual(ChatLogic.plan(shown: [e("a"), e("b")], fresh: [e("a"), e("x")]), .rebuild)
    }

    func testOlderTypingEchoAndStatus() {
        XCTAssertEqual(ChatLogic.olderToAdd(shownIds: ["c", "d"], older: ["a", "b", "c"]), [0, 1])
        XCTAssertNil(ChatLogic.typingWord(typing: "", activity: "responding"))
        XCTAssertEqual(ChatLogic.typingWord(typing: "1", activity: "responding"), "responding")
        XCTAssertEqual(ChatLogic.typingWord(typing: "true", activity: "tool"), "thinking")
        XCTAssertEqual(ChatLogic.inboxEchoText("  From Inbox · Trip Planning: You book"), "Trip Planning: You book")
        XCTAssertEqual(ChatLogic.inboxEchoText("Plain"), "Plain")
        XCTAssertEqual(ChatLogic.statusLine(name: "CoS", state: "working", label: ""), "CoS · Working")
        XCTAssertEqual(ChatLogic.statusLine(name: "CoS", state: "blocked", label: ""), "CoS · Waiting on a prompt")
        XCTAssertEqual(ChatLogic.statusLine(name: "CoS", state: "other", label: "compacting"), "CoS · Compacting")
        XCTAssertEqual(ChatLogic.statusLine(name: "CoS", state: "other", label: "unknown"), "CoS")
        XCTAssertEqual(ChatLogic.statusLine(name: "CoS", state: "none", label: "busy"), "CoS")
    }

    func testReach() {
        let m: Int64 = 60_000
        XCTAssertEqual(Reach.statusText(now: 100 * m, lastOkAt: 99 * m), "connected")
        XCTAssertEqual(Reach.statusText(now: 100 * m, lastOkAt: 95 * m), "last reached 5 min ago")
        XCTAssertEqual(Reach.statusText(now: 300 * m, lastOkAt: 100 * m), "can't reach the laptop for 3 h")
        XCTAssertEqual(Reach.duration(45), "45 min")
        XCTAssertEqual(Reach.duration(3 * 24 * 60), "3 days")
    }
}

final class InboxStateTests: XCTestCase {
    func testAnswerDismissLaterAndRead() {
        var s = InboxState(Sample.inbox())
        XCTAssertEqual(s.needsYou(now: 0).count, 3)

        let line = s.answer("a1", letter: "a")
        XCTAssertEqual(line?.text, "Delivered to Trip Planning: a · You book the 9:40 AM")
        XCTAssertNil(s.item("a1"))
        XCTAssertEqual(s.sent.first?.key, "a1")

        s.later("a2", now: 1000)
        XCTAssertEqual(s.needsYou(now: 1000).map(\.key), ["t1"])
        XCTAssertEqual(s.needsYou(now: 1000 + InboxState.laterMillis).map(\.key), ["a2", "t1"], "back after 3 hours")

        let before = s
        s.dismiss("t1")
        XCTAssertEqual(s.dismissed.map(\.key), ["t1", "x1"])
        XCTAssertNotEqual(s, before)
        s = before // Undo is the state before
        XCTAssertEqual(s.asks.map(\.key), ["a2", "t1"])

        XCTAssertNotNil(s.answer("x1", letter: "b"), "a dismissed question stays answerable")
        XCTAssertNotNil(s.answer("g1", letter: "b"), "a defaulted question can still change")
        XCTAssertEqual(s.done.map(\.key), ["d1", "d2"])
        s.markRead("d1")
        XCTAssertEqual(s.done.map(\.key), ["d2"])
    }

    func testTypedAnswers() {
        var s = InboxState(Sample.inbox())
        XCTAssertNil(s.answer("a2", letter: nil, text: "   "), "blank words send nothing")
        XCTAssertEqual(s.answer("a2", letter: nil, text: " Water only the pots ")?.text,
                       "Delivered to Garden Watering: \u{201C}Water only the pots\u{201D}")
        XCTAssertNil(s.answer("nope", letter: "a"))
        let long = String(repeating: "x", count: 100)
        XCTAssertEqual(s.answer("a1", letter: nil, text: long)?.text.count, "Delivered to Trip Planning: ".count + 82)
    }
}

final class BlockTests: XCTestCase {
    func testParse() {
        let text = "Fares checked:\n\n1. **9:40 AM**: coach 4\n2. **11:10 AM**: coach 2\n\n- Refundable\n* Held\n> A quote\nLine one\nline two"
        XCTAssertEqual(Block.parse(text), [
            .paragraph("Fares checked:"),
            .numbered(1, "**9:40 AM**: coach 4"),
            .numbered(2, "**11:10 AM**: coach 2"),
            .bullet("Refundable"),
            .bullet("Held"),
            .quote("A quote"),
            .paragraph("Line one line two"),
        ])
        XCTAssertEqual(Block.parse("It costs 2.5 kg."), [.paragraph("It costs 2.5 kg.")])
        XCTAssertEqual(Block.parse(""), [])
    }
}
