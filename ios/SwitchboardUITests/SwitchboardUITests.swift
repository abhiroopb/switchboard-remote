import XCTest

/// With no laptop paired the app runs on made-up sample data and talks to no laptop.
final class SwitchboardUITests: XCTestCase {

    /// Any element whose label starts with the text; list rows can join their texts into one label.
    static func find(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }

    override func setUp() {
        continueAfterFailure = false
    }

    func testInboxShowsTheSampleAsks() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(Self.find(app, "a · You book the 9:40 AM").waitForExistence(timeout: 20))
        XCTAssertTrue(Self.find(app, "Needs you").exists)
    }

    func testAnOptionSendsAfterItsUndoWindow() {
        let app = XCUIApplication()
        app.launch()
        let option = Self.find(app, "b · You skip tonight")
        XCTAssertTrue(option.waitForExistence(timeout: 20))
        option.tap()
        XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 5))
        let gone = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: option)
        wait(for: [gone], timeout: 10)
    }

    func testCosChatAndWorkers() {
        let app = XCUIApplication()
        app.launchArguments = ["-tab", "cos"]
        app.launch()
        XCTAssertTrue(Self.find(app, "Started").waitForExistence(timeout: 20))
        app.buttons["Workers"].firstMatch.tap()
        XCTAssertTrue(Self.find(app, "Trip Planning").waitForExistence(timeout: 10))
    }

    func testPairingRefusesALinkOffTheTailnet() {
        let app = XCUIApplication()
        app.launch()
        let gear = app.buttons["Settings"].firstMatch
        XCTAssertTrue(gear.waitForExistence(timeout: 20))
        gear.tap()
        XCTAssertTrue(app.buttons["Pair"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Pair"].isEnabled, "nothing to pair yet")
        let field = app.textFields.firstMatch.exists ? app.textFields.firstMatch : app.textViews.firstMatch
        field.tap()
        field.typeText("pmosinbox://pair?host=evil.example.com&port=8443&code=ABCD2345")
        app.buttons["Pair"].tap()
        XCTAssertTrue(Self.find(app, "That is not a pairing link").waitForExistence(timeout: 10))
        XCTAssertTrue(Self.find(app, "Sample data").exists || Self.find(app, "Data").exists)
    }
}

/// Saves README screenshots from the sample data. It runs only when CI sets TEST_RUNNER_SHOTS_DIR and
/// TEST_RUNNER_SHOTS_PREFIX (xcodebuild passes them on without the prefix), so a normal test run skips it.
final class ScreenshotTests: XCTestCase {

    func testScreenshots() throws {
        let env = ProcessInfo.processInfo.environment
        guard let dir = env["SHOTS_DIR"], let prefix = env["SHOTS_PREFIX"], !dir.isEmpty else {
            throw XCTSkip("Screenshots are taken only when SHOTS_DIR and SHOTS_PREFIX are set.")
        }
        let screens: [(name: String, args: [String], wait: String)] = prefix == "ipad"
            ? [("inbox", ["-open", "a1"], "Fares checked"), ("cos", ["-tab", "cos"], "Started")]
            : [("inbox", [], "a · You book the 9:40 AM"), ("ask", ["-open", "a1"], "Fares checked"),
               ("cos", ["-tab", "cos"], "Started"), ("workers", ["-tab", "workers"], "Trip Planning"),
               ("pairing", ["-settings"], "Paste")]
        for screen in screens {
            let app = XCUIApplication()
            app.launchArguments = screen.args
            app.launch()
            _ = SwitchboardUITests.find(app, screen.wait).waitForExistence(timeout: 20)
            Thread.sleep(forTimeInterval: 1.5)
            let png = XCUIScreen.main.screenshot().pngRepresentation
            try png.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(prefix)-\(screen.name).png"))
            app.terminate()
        }
    }
}
