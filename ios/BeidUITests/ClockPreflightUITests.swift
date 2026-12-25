// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest

/// Runtime proof for beid#464: when the device clock cannot be checked, the
/// pre-join Scan screen says so. The fixture removes only the operator origin,
/// so the real `ClockPreflightController` and the shared decision produce
/// "undeterminable" — nothing is injected past that point.
final class ClockPreflightUITests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testUndeterminableClockRendersItsNoticeOnTheScanScreen() {
    app.launchArguments = ["-beid-ui-test", "-beid-clock-preflight-fixture"]
    app.launchBeid()

    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 10))
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 10))
    allowBluetooth.tap()

    let senseEvent = app.buttons["home.demo.join"]
    XCTAssertTrue(senseEvent.waitForExistence(timeout: 10))
    senseEvent.tap()

    let title = app.staticTexts["Couldn't check this device's clock"]
    XCTAssertTrue(title.waitForExistence(timeout: 10))
    // The clock explanation is checked in ClockPreflightTests. The retry action
    // can be below the visible area of the pre-join screen.
    let retry = app.buttons["scan.clock-preflight.retry"]
    retry.scrollToHittable(in: app)
    XCTAssertEqual(retry.label, "Check again")
    XCTAssertFalse(app.staticTexts["This device's clock is off"].exists)
    // An unchecked clock must not replace the scan screen with a join refusal.
    XCTAssertFalse(app.descendants(matching: .any)["scan.cant-join"].exists)

    // Preserve the pre-join notice frame before leaving this screen.
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = "05-clock-unchecked-notice"
    attachment.lifetime = .keepAlways
    add(attachment)
  }
}
