import XCTest

/// The main ways through Demeter, as a person takes them. Each launch starts with a folder of its own:
/// "-uitest-empty" with nothing in it, "-uitest-samples" with the example tools.
@MainActor
final class DemeterUITests: XCTestCase {
    private let app = XCUIApplication()

    func testFirstUseTypingInANumberLeadsToTheRedCard() {
        launch("-uitest-empty")
        tap("Get started")
        XCTAssertFalse(app.buttons["Continue"].isEnabled, "Nothing is chosen yet")
        tap("Claude")
        tap("Continue")
        tap("Type it in instead")

        XCTAssertFalse(app.buttons["Save"].isEnabled, "Nothing may be filled in or saved that nobody read")
        type("28", into: "Number")
        tap("Used")
        type("2 days 4 hours", into: "Date or time")
        tap("Save")

        find(containing: "Use Claude next")
        find(containing: "72%")
    }

    func testSettingAReminder() throws {
        launch("-uitest-samples")
        try turnOnReminder()
        tap("Done")
        XCTAssertEqual(find("Reminders for Claude (sample)").value as? String, "On")
    }

    func testDeletingEverythingStartsOver() {
        launch("-uitest-samples")
        tap("Settings")
        let delete = app.buttons["Delete everything"]
        for _ in 0..<5 where !(delete.exists && delete.isHittable) { app.swipeUp() }
        delete.tap()
        let confirm = app.alerts.buttons["Delete everything"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
        confirm.tap()
        find("Get started")
    }

    /// The pictures for the App Store, kept with the test result. They show made-up numbers, named "(sample)".
    func testStoreScreenshots() throws {
        launch("-uitest-empty")
        find("Get started")
        keepScreenshot("First use")

        launch("-uitest-samples")
        find(containing: "Use Claude (sample) next")
        keepScreenshot("Today")

        tap("Update my numbers")
        find("Choose screenshots")
        keepScreenshot("Update")
        app.navigationBars.buttons.firstMatch.tap() // back

        find(containing: "Use Claude (sample) next").tap()
        find("More") // the menu only this page has
        keepScreenshot("Tool page")
        app.navigationBars.buttons.firstMatch.tap()

        try turnOnReminder()
        keepScreenshot("Reminders")
    }

    // MARK: Steps

    private func launch(_ argument: String) {
        continueAfterFailure = false
        app.launchArguments = [argument]
        app.launch()
    }

    /// Finds something by its whole VoiceOver label or a field's hint, whatever kind of element iOS makes of it.
    @discardableResult
    private func find(_ label: String) -> XCUIElement {
        find(NSPredicate(format: "label == %@ OR placeholderValue == %@", label, label), label)
    }

    @discardableResult
    private func find(containing text: String) -> XCUIElement { find(NSPredicate(format: "label CONTAINS %@", text), text) }

    private func find(_ predicate: NSPredicate, _ name: String) -> XCUIElement {
        let element = app.descendants(matching: .any).matching(predicate).firstMatch
        XCTAssertTrue(element.waitForExistence(timeout: 10), "\"\(name)\" is not on screen")
        return element
    }

    private func tap(_ label: String) {
        let button = app.buttons[label].firstMatch
        // A row of a picker is not a button on every version of iOS.
        (button.waitForExistence(timeout: 5) ? button : find(label)).tap()
    }

    private func type(_ text: String, into field: String) {
        let element = find(field)
        element.tap()
        element.typeText(text)
        app.buttons["Done"].firstMatch.tap() // puts the keyboard away
    }

    /// Leaves the reminder sheet open. The switch is off without permission, so iOS asks the first time.
    private func turnOnReminder() throws {
        tap("Reminders for Claude (sample)")
        let toggle = app.switches["1 day before"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        try XCTSkipUnless(toggle.isEnabled, "Notifications were refused on this simulator. Erase it and try again.")
        // The switch itself, inside its row: a tap on the words does nothing.
        let control = toggle.switches.firstMatch
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons["Allow"]
        for _ in 1...2 where toggle.value as? String != "1" { // a slow simulator can miss a tap on a sheet that just opened
            (control.exists ? control : toggle).tap()
            if allow.waitForExistence(timeout: 10) { allow.tap() }
        }
        let isOn = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: toggle)
        XCTAssertEqual(XCTWaiter().wait(for: [isOn], timeout: 10), .completed, "The reminder did not turn on")
    }

    private func keepScreenshot(_ name: String) {
        let picture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        picture.name = name
        picture.lifetime = .keepAlways
        add(picture)
    }
}
