// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest

/// Returning from sensing details preserves the live participation.
final class ContinuousSensingIndicatorUITests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testHomeResumesContinuousSensingThroughDetails() {
    XCTFail("r1-1207-case4-smoke-red: intentional assertion in PR smoke and the merge group")
    app.launchArguments = ["-beid-ui-test", "-beid-continuous-sensing-fixture"]
    app.launchBeid()

    app.buttons["Continue"].tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    app.buttons["bluetooth.permission.continue"].tap()

    let senseEvent = app.buttons["home.demo.join"]
    XCTAssertTrue(senseEvent.waitForExistence(timeout: 5))
    senseEvent.tap()
    XCTAssertTrue(app.scrollViews["scan.sensing"].waitForExistence(timeout: 30))

    app.navigationBars.buttons.element(boundBy: 0).tap()

    let indicator = app.buttons["home.open-details"]
    XCTAssertTrue(indicator.waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["Sensing continues"].exists)
    XCTAssertFalse(app.staticTexts["SENSING"].exists)
    XCTAssertFalse(app.staticTexts["DO THIS NOW"].exists)
    XCTAssertEqual(indicator.label, "Sensing details")
    XCTAssertFalse(app.buttons["collection.stop-sensing"].exists)
    let details = app.buttons["home.open-details"]
    XCTAssertTrue(details.isHittable)
    details.tap()
    XCTAssertTrue(app.scrollViews["scan.sensing"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.navigationBars["Sensing"].staticTexts["Sensing"].exists)
    XCTAssertFalse(app.staticTexts["Stop sensing?"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
    app.navigationBars.buttons.element(boundBy: 0).tap()
    XCTAssertTrue(indicator.waitForExistence(timeout: 5))
  }
}
