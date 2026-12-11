// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest

/// Runtime proof for beid#430. The fixture drives the actual scan flow with
/// one typed refusal; the existing coordinator tests cover the other cases.
///
/// The original version of this comment said the View renders every refusal at
/// "one Android-parity sentence granularity". **That premise was already
/// stale when it was written:** Android has distinguished six reasons since
/// beid#463, and iOS collapsing them into one sentence was the defect
/// beid#472 fixed — the single sentence told a participant with no network to
/// check a code that was correct. The View now renders the reason's own
/// sentence, and this test asserts that sentence rather than the generic one.
final class JoinRefusalUITests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testStorageRefusalShowsItsOwnReasonAndRetryAction() {
    addTeardownBlock { [weak self, app = self.app] in
      guard let self, let run = self.testRun, run.totalFailureCount > 0 else { return }
      let hierarchy = XCTAttachment(string: app.debugDescription)
      hierarchy.name = "Storage refusal failure accessibility tree"
      hierarchy.lifetime = .keepAlways
      self.add(hierarchy)
    }

    app.launchArguments = ["-beid-ui-test", "-beid-join-refusal-fixture", "-beid-storage-refusal-fixture"]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()
    let panel = app.scrollViews["scan.cant-join"]
    panel.assertExists()
    let title = app.staticTexts["scan.join-refusal"]
    title.assertHittable()
    XCTAssertEqual(title.label, "Saved records unavailable")
    panel.staticTexts["beid couldn't access saved records. Try again before joining another event."]
      .scrollToHittable(in: app, within: panel)
    XCTAssertFalse(app.buttons["scan.manual-entry"].exists)
    let retry = panel.buttons["scan.storage-retry"]
    retry.scrollToHittable(in: app, within: panel)
    retry.tap()
    title.assertDisappears()
    app.scrollViews["scan.sensing"].assertExists()
    app.staticTexts["Nearby events appear here. Tap your event’s card to join."].assertExists()
    app.buttons["scan.manual-entry"].assertHittable()
  }

  func testDeviceKeyFailureDismissesOnceAcrossHomeAndScanFlow() {
    app.launchArguments = [
      "-beid-ui-test", "-beid-nearby-join-fixture", "-beid-device-key-unavailable-fixture"
    ]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    // Home standby reads the locked key on both idioms. Wait for that same
    // failure before tapping the nearby card.
    let alert = app.alerts["Recording unavailable"]
    let message = "The device signing key is unavailable. Unlock your device and try again."
    XCTAssertTrue(alert.waitForExistence(timeout: UITestWait.timeout))
    alert.assertHittable()
    alert.staticTexts[message].assertHittable()
    XCTAssertEqual(app.alerts.count, 1)
    alert.buttons["Close"].tap()
    alert.assertDisappears()

    let home = app.scrollViews["home.now"]
    home.assertExists()
    let homeReceipt = home.staticTexts["fixture.nearby-join.receipt"]
    // This diagnostic text is below the fold on iPhone. Read its value;
    // prove Home is interactive by tapping the nearby card.
    homeReceipt.assertExists()
    XCTAssertEqual(homeReceipt.label, "joins=0 event=none")
    XCTAssertEqual(app.alerts.count, 0)
    let card = home.buttons["home.nearby.join.9adc61d60dda843e"]
    card.scrollToHittable(in: app, within: home)
    card.tap()

    let panel = app.scrollViews["scan.cant-join"]
    panel.assertExists()
    XCTAssertEqual(app.alerts.count, 0, "Tapping the card must not repeat the acknowledged device-key failure")
    let receipt = app.staticTexts["fixture.nearby-join.receipt"]
    receipt.assertHittable()
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    let title = panel.staticTexts["scan.join-refusal"]
    title.scrollToHittable(in: app, within: panel)
    XCTAssertEqual(title.label, "Recording unavailable")
    panel.staticTexts[message].scrollToHittable(in: app, within: panel)
    XCTAssertFalse(app.staticTexts["beid couldn't join that event. Check the code and try again."].exists)
    app.navigationBars.buttons.firstMatch.assertHittable()
    app.navigationBars.buttons.firstMatch.tap()
    panel.assertDisappears()
    // Leaving Home stops standby discovery and clears its transient cards.
    // Scroll to the receipt before checking visibility on either idiom.
    homeReceipt.scrollToHittable(in: app, within: home)
    XCTAssertEqual(homeReceipt.label, "joins=0 event=none")
    XCTAssertEqual(app.alerts.count, 0, "Back must not repeat the acknowledged device-key failure")

    // Re-entering Now retries Home discovery with the same locked key.
    // Real navigation and scrolling must remain usable after the one Close.
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    home.assertDisappears()
    app.tabButton("Now").assertHittable()
    app.tabButton("Now").tap()
    homeReceipt.scrollToHittable(in: app, within: home)
    XCTAssertEqual(homeReceipt.label, "joins=0 event=none")
    XCTAssertEqual(app.alerts.count, 0, "Home discovery must not repeat the acknowledged device-key failure")
  }

  func testJoinRefusalPanelIsVisibleAndClearsWhenScanCloses() {
    app.launchArguments = ["-beid-ui-test", "-beid-join-refusal-fixture"]
    app.launchBeid()

    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()

    let senseEvent = app.buttons["home.demo.join"]
    senseEvent.assertHittable()
    senseEvent.tap()

    // The fixture's refusal is classified from a transport error code, so this
    // is the network sentence, not the generic one. Asserting the specific
    // sentence is what makes this a runtime proof of the classification and
    // not just of a panel being present.
    let refusalTitle = app.staticTexts[
      "beid needs a connection to verify this event, and couldn't reach the network. Check your connection and try again."
    ]
    // A refusal replaces the sensing screen; it is not a panel inside it.
    let refusalPanel = app.scrollViews["scan.cant-join"]
    refusalTitle.scrollToHittable(in: app, within: refusalPanel)

    app.navigationBars.buttons.element(boundBy: 0).assertHittable()
    app.navigationBars.buttons.element(boundBy: 0).tap()
    refusalPanel.assertDisappears()
    refusalTitle.assertDisappears()

    // A fresh scan starts after finishScan() reset the coordinator session, so
    // this proves the user-visible refusal was cleared rather than left stale.
    senseEvent.assertHittable()
    senseEvent.tap()
    refusalTitle.scrollToHittable(in: app, within: refusalPanel)
  }

  // "Event not open" is the refusal for an event whose join mode is not open.
  // A development build cannot create such an event, so the DEBUG fixture in
  // `SensingCoordinator.injectJoinRefusalForUITesting()` sets the same refusal
  // state the join gate sets, and the screen below is the production one.
  func testEventNotOpenRefusalShowsItsReasonAndOffersCodeEntry() {
    addTeardownBlock { [weak self, app = self.app] in
      guard let self, let run = self.testRun, run.totalFailureCount > 0 else { return }
      let hierarchy = XCTAttachment(string: app.debugDescription)
      hierarchy.name = "Event not open refusal failure accessibility tree"
      hierarchy.lifetime = .keepAlways
      self.add(hierarchy)
    }

    app.launchArguments = [
      "-beid-ui-test", "-beid-join-refusal-fixture", "-beid-join-refusal-not-open-fixture"
    ]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()

    let panel = app.scrollViews["scan.cant-join"]
    panel.assertExists()
    let title = app.staticTexts["scan.join-refusal"]
    title.assertHittable()
    XCTAssertEqual(title.label, "Event not open")
    panel.staticTexts["That event isn't open to join right now."]
      .scrollToHittable(in: app, within: panel)
    // Not a storage refusal: no retry. The one action is code entry.
    XCTAssertFalse(panel.buttons["scan.storage-retry"].exists)
    panel.buttons["scan.manual-entry"].scrollToHittable(in: app, within: panel)
  }

  // The two owner-key alerts below are raised only by the startup check, so a
  // simulator or a development build cannot reach them without the DEBUG
  // fixtures in `SensingCoordinator.applyOwnerKeyFixturesForUITesting()`. The
  // alerts themselves are the production views in `RootView`; each test
  // launches onto Welcome, where the alert is the only thing on screen.

  private static let ownerKeyFailureTitle = "Signing key is unavailable"
  private static let ownerKeyFailureMessage =
    "beid could not access the key used to sign records. " +
    "Operations that need this key are paused. Try again when your device is available."

  func testOwnerKeyRestorationNoticeShowsEachNoticeAndClosesWithItsButton() {
    // The first entry is the fixture's default; the other two are chosen by
    // the optional value after the launch argument.
    let notices: [(value: String?, title: String, message: String)] = [
      (
        nil, "Signing identity was reset",
        "beid could not restore the identity this device used to sign records, " +
        "so it created a new one. This device can no longer use the previous identity."
      ),
      (
        "savedRecordsUsePreviousIdentity", "Some records use a previous signing identity",
        "Some saved records were created with a different signing identity. " +
        "They still exist, but this device can no longer sign as that identity."
      ),
      (
        "identityWasResetWithSavedRecords", "Signing identity could not be restored",
        "beid created a new signing identity because the saved one could not be restored. " +
        "Some saved records still refer to the previous identity; they still exist, " +
        "but this device can no longer sign as that identity."
      ),
    ]
    for (index, notice) in notices.enumerated() {
      if index > 0 { app.terminate() }
      app.launchArguments = ["-beid-ui-test", "-beid-owner-key-restored-fixture"] +
        (notice.value.map { [$0] } ?? [])
      app.launchBeid()

      let alert = app.alerts[notice.title]
      alert.assertExists()
      alert.assertMessage(notice.message)
      XCTAssertEqual(app.alerts.count, 1, "Notice \(notice.value ?? "default") must be the only alert")
      XCTAssertFalse(alert.buttons["Try again"].exists, "The restoration notice has no retry action")
      let close = alert.buttons["Close warning"]
      close.assertExists()
      close.tap()
      alert.assertDisappears()
      XCTAssertEqual(app.alerts.count, 0, "Closing the notice must not present another alert")
      app.buttons["Continue"].assertHittable()
    }
  }

  func testOwnerKeyFailureAlertOffersTryAgainAndClosesWithClose() {
    app.launchArguments = ["-beid-ui-test", "-beid-owner-key-failure-fixture"]
    app.launchBeid()

    let alert = app.alerts[Self.ownerKeyFailureTitle]
    alert.assertExists()
    alert.assertMessage(Self.ownerKeyFailureMessage)
    XCTAssertEqual(app.alerts.count, 1)
    alert.buttons["Try again"].assertExists()
    let close = alert.buttons["Close"]
    close.assertExists()
    close.tap()
    alert.assertDisappears()
    XCTAssertEqual(app.alerts.count, 0, "Close must not present the failure alert again")
    app.buttons["Continue"].assertHittable()
  }

  func testOwnerKeyFailureAlertTryAgainClearsItWhenTheKeyIsReadable() {
    app.launchArguments = ["-beid-ui-test", "-beid-owner-key-failure-fixture"]
    app.launchBeid()

    let alert = app.alerts[Self.ownerKeyFailureTitle]
    alert.assertExists()
    let retry = alert.buttons["Try again"]
    retry.assertExists()
    retry.tap()
    // The fixture seeds the failure once. Try again runs the production
    // retry, and the simulator's owner key is readable, so the alert clears.
    alert.assertDisappears()
    XCTAssertEqual(app.alerts.count, 0)
    app.buttons["Continue"].assertHittable()
  }
}

private extension XCUIElement {
  /// Waits for a static text with exactly this label. A subscript query
  /// (`staticTexts["..."]`) is rejected once the text is longer than 128
  /// characters, which the owner-key alert messages are.
  func assertMessage(_ message: String, file: StaticString = #filePath, line: UInt = #line) {
    staticTexts.matching(NSPredicate(format: "label == %@", message)).firstMatch
      .assertExists(file: file, line: line)
  }
}
