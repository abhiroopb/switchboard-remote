import Foundation
import XCTest
@testable import SwitchboardKit

/// Ported from the Android PairLinkTest, plus the cookie, error text and feed path the iOS client shares.
final class PairingTests: XCTestCase {
    func testAppLink() throws {
        let l = try XCTUnwrap(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443&code=ABCD2345"))
        XCTAssertEqual(l.host, "laptop.tail0000.ts.net")
        XCTAssertEqual(l.port, 8443)
        XCTAssertEqual(l.base, "https://laptop.tail0000.ts.net:8443")
        XCTAssertEqual(l.shownCode, "ABCD-2345")
    }

    func testBrowserLink() throws {
        let l = try XCTUnwrap(PairLink.parse("https://laptop.tail0000.ts.net:8443/pair?code=abcd-2345"))
        XCTAssertEqual(l.code, "ABCD2345")
        XCTAssertEqual(l.port, 8443)
        XCTAssertEqual(PairLink.parse("  https://laptop.tail0000.ts.net/pair?code=ABCD2345\n")?.port, 443)
    }

    func testEncodedHostAndTrailingDot() {
        XCTAssertEqual(PairLink.parse("pmosinbox://pair?host=Laptop.tail0000.ts.net.&port=8443&code=ABCD2345")?.host,
                       "laptop.tail0000.ts.net")
        XCTAssertEqual(PairLink.parse("pmosinbox://pair?host=laptop%2Etail0000%2Ets%2Enet&port=8443&code=ABCD2345")?.host,
                       "laptop.tail0000.ts.net")
    }

    func testRefusesAnythingOffTheTailnet() {
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=evil.example.com&port=8443&code=ABCD2345"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=ts.net&port=8443&code=ABCD2345"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=a.ts.net.evil.com&port=8443&code=ABCD2345"))
        XCTAssertNil(PairLink.parse("http://laptop.tail0000.ts.net:8443/pair?code=ABCD2345"))
        XCTAssertNil(PairLink.parse("https://laptop.tail0000.ts.net:8443/other?code=ABCD2345"))
        XCTAssertNil(PairLink.parse("https://user@laptop.tail0000.ts.net:8443/pair?code=ABCD2345"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=-bad.tail0000.ts.net&port=8443&code=ABCD2345"))
    }

    func testRefusesBadPortsAndCodes() {
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=0&code=ABCD2345"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=x&code=ABCD2345"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443&code=ABC"))
        XCTAssertNil(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443"))
        XCTAssertNil(PairLink.parse(nil))
        XCTAssertNil(PairLink.parse("hello"))
    }

    func testTailnetAddressesOnly() {
        func v6(_ b: [UInt8]) -> [UInt8] { b + Array(repeating: 0, count: 16 - b.count) }
        XCTAssertTrue(tailnetOnly([[100, 66, 191, 18]]))
        XCTAssertTrue(tailnetOnly([[100, 127, 0, 1], v6([0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0, 0, 1])]))
        XCTAssertFalse(tailnetOnly([[100, 128, 0, 1]]), "outside 100.64.0.0/10")
        XCTAssertFalse(tailnetOnly([[100, 66, 191, 18], [8, 8, 8, 8]]))
        XCTAssertFalse(tailnetOnly([v6([0x20, 0x01, 0x0d, 0xb8])]))
        XCTAssertFalse(tailnetOnly([]))
    }

    func testCookieFromSetCookie() {
        XCTAssertEqual(InboxCookie.value(in: "__Host-pmos_inbox=abc123; Path=/; Secure; HttpOnly; SameSite=Strict"), "abc123")
        XCTAssertEqual(InboxCookie.value(in: "other=1; __Host-pmos_inbox=xyz"), "xyz")
        XCTAssertNil(InboxCookie.value(in: "__Host-pmos_inbox=; Max-Age=0"))
        XCTAssertNil(InboxCookie.value(in: "__Host-pmos_inbox=" + String(repeating: "a", count: 201)))
        XCTAssertNil(InboxCookie.value(in: nil))
    }

    func testRefusalsSayWhy() {
        XCTAssertEqual(LaptopText.failed(code: 403, why: "wrong host"), "This device uses an old laptop address. Pair again from Settings.")
        XCTAssertTrue(LaptopText.failed(code: 403, why: nil).contains("HTTP 403"))
        XCTAssertTrue(LaptopText.failed(code: 502, why: nil).contains("busy"))
        XCTAssertTrue(LaptopText.failed(code: 404, why: nil).contains("older Switchboard server"))
        XCTAssertEqual(LaptopText.pairFailure(page: "<p>That code expired.</p>", code: 400),
                       "That code expired. Run the pair command again on the laptop.")
        XCTAssertEqual(LaptopText.pairFailure(page: "", code: 500), "The laptop did not pair (HTTP 500).")
    }

    func testCosSendStates() {
        XCTAssertEqual(LaptopText.cosSend(code: 202, state: "accepted", text: ""), .delivered)
        XCTAssertEqual(LaptopText.cosSend(code: 200, state: "delivered", text: ""), .inCos)
        XCTAssertEqual(LaptopText.cosSend(code: 429, state: "full", text: ""),
                       .failed("Ten messages are already waiting. Try again once CoS catches up."))
        XCTAssertEqual(LaptopText.cosSend(code: 400, state: "refused", text: "Too long."), .failed("Too long."))
        XCTAssertEqual(LaptopText.cosSend(code: 500, state: "", text: ""), .failed("Not sent (HTTP 500)."))
    }

    func testFeedPath() {
        XCTAssertEqual(feedPath("/api/inbox", version: ""), "/api/inbox?v=&wait=0")
        XCTAssertEqual(feedPath("/api/cos?n=50&activity=1", version: "abc"), "/api/cos?n=50&activity=1&v=abc&wait=25")
        XCTAssertEqual(queryValue("w-Trip Planning/1"), "w-Trip%20Planning%2F1")
    }

    func testLaptopAddresses() {
        let l = Laptop(host: "laptop.tail0000.ts.net", port: 8443)
        XCTAssertEqual(l.base, "https://laptop.tail0000.ts.net:8443")
        XCTAssertEqual(l.wmuxBase, "https://laptop.tail0000.ts.net")
    }
}
