// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import UIKit
import XCTest

/// Coverage for Account's Join event row (gh#101). Joining from the Account
/// sheet starts sensing and presents the sensing screen (v1.1).
final class EventMembershipUITests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  override func record(_ issue: XCTIssue) {
    if issue.type == .assertionFailure {
      // Capture the failing screen before continueAfterFailure stops the test.
      let hierarchy = XCTAttachment(string: app.debugDescription)
      hierarchy.name = "Code-entry failure accessibility tree"
      hierarchy.lifetime = .keepAlways
      add(hierarchy)

      let screenshot = XCTAttachment(screenshot: app.screenshot())
      screenshot.name = "Code-entry failure screenshot"
      screenshot.lifetime = .keepAlways
      add(screenshot)
    }
    super.record(issue)
  }

  func testAccountSheetJoinDismissesCodeEntryAndShowsSensing() {
    app.launchArguments = ["-beid-ui-test"]
    app.launchBeid()

    app.buttons["Continue"].tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 5))

    app.buttons["home.account"].tap()
    let accountDone = app.navigationBars["Account"].buttons["Done"]
    XCTAssertTrue(accountDone.waitForExistence(timeout: 5))

    // Lower rows can exist in the accessibility tree while sitting behind
    // the footer. Scroll until the whole tappable row is unobstructed.
    let list = app.collectionViews.firstMatch
    scrollUntilTappable(app.buttons["Join event"], in: list)

    // Only one "Join event" element exists in the tree here — the nested
    // event-code sheet is not presented yet, so there's no collision with
    // EventCodeEntryView's own "Join event" submit button.
    let joinEventRow = app.buttons["Join event"]
    XCTAssertTrue(isUnobstructed(joinEventRow, in: list))
    XCTAssertTrue(joinEventRow.isEnabled)
    joinEventRow.tap()

    let codeField = app.textFields["Event code"]
    XCTAssertTrue(codeField.waitForExistence(timeout: 5))
    codeField.tap()
    // Submit via the keyboard's Join return-key action (onSubmit) rather
    // than tapping a button labeled "Join event" — this avoids the label
    // collision with the Account-sheet row while both could be in the tree.
    codeField.typeText("ETHTOKYO2026\n")

    let stop = app.buttons["scan.stop-sensing"]
    stop.assertHittable(
      failureContext: "\njoining from the Account sheet must start sensing and show the sensing screen"
    )
    XCTAssertFalse(accountDone.isHittableOnceSettled, "joining must dismiss the Account sheet")
    XCTAssertFalse(
      codeField.isHittableOnceSettled,
      "joining from the Account sheet must dismiss code entry; \(codeField.resolutionDescription)"
    )
    stop.tap()
    assertStopAction(afterTapping: stop)
  }

  private func assertStopAction(afterTapping stop: XCUIElement) {
    // Stop while waiting returns to Now. If the demo has detected a peer,
    // the same tap opens the confirmation instead. Cancel preserves sensing.
    let confirmation = app.alerts["Stop sensing?"]
    let lookForEvents = app.buttons["home.look-for-events"]
    let showedConfirmation = confirmation.assertExistsOrTransition(
      to: lookForEvents, from: stop,
      failureContext: "Stop must open the confirmation or return to Now with Look for events visible and Stop gone"
    )
    if showedConfirmation {
      let cancel = confirmation.buttons["Cancel"]
      cancel.assertHittable()
      cancel.tap()
      confirmation.assertDisappears()
      stop.assertHittable()
    } else {
      lookForEvents.assertHittable()
    }
  }

  func testCodeLookupPendingLocksInputAndDuplicateButtonSubmits() {
    launchCodeProgressFixture()
    openAccountCodeEntry()
    let field = app.textFields["Event code"]
    field.typeText("ETHTOKYO2026")
    let join = app.buttons["eventCode.join"]
    join.doubleTap()

    assertCodeLookupPending()
    // A coordinate tap still reaches the disabled control's location.
    join.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    app.buttons["eventCode.paste"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    app.buttons["fixture.code.resubmit"].tap()
    XCTAssertEqual(field.value as? String, "ETHTOKYO2026")
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.fail"].tap()
    assertCodeReceipt("submissions=1 resumed=1")
  }

  func testCodeLookupKeyboardSubmitFailureRestoresEditingAndRetry() {
    launchCodeProgressFixture()
    openAccountCodeEntry()
    let field = app.textFields["Event code"]
    field.typeText("FIRST-CODE\n")
    assertCodeLookupPending()
    app.buttons["eventCode.join"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    // Exercise the same handler as a queued second keyboard action. A
    // disabled field cannot receive another physical Return key event.
    app.buttons["fixture.code.resubmit"].tap()
    assertCodeReceipt("submissions=1 resumed=0")

    app.buttons["fixture.code.fail"].tap()
    app.staticTexts["eventCode.pending"].assertDisappears()
    XCTAssertTrue(field.isEnabled)
    XCTAssertTrue(app.buttons["eventCode.paste"].isEnabled)
    XCTAssertTrue(app.buttons["eventCode.join"].isEnabled)
    app.staticTexts["beid couldn't join that event. Check the code and try again."].assertExists()
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)

    field.tap()
    field.typeText("-RETRY\n")
    assertCodeLookupPending()
    XCTAssertEqual(field.value as? String, "FIRST-CODE-RETRY")
    XCTAssertFalse(app.staticTexts["beid couldn't join that event. Check the code and try again."].exists)
    assertCodeReceipt("submissions=2 resumed=1")
    app.buttons["fixture.code.fail"].tap()
    assertCodeReceipt("submissions=2 resumed=2")
  }

  func testCodeLookupSuccessUsesTheExistingAccountRouteOnce() {
    launchCodeProgressFixture()
    openAccountCodeEntry()
    app.textFields["Event code"].typeText("ETHTOKYO2026\n")
    assertCodeLookupPending()
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.succeed"].tap()

    app.textFields["Event code"].assertDisappears()
    app.buttons["scan.stop-sensing"].assertHittable()
    // One lookup fed the existing success method; one native Back returns
    // to the root, rather than exposing a second pushed sensing screen.
    app.navigationBars.buttons.firstMatch.tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
  }

  func testClosingPendingCodeEntryIgnoresLateSuccessAndFailure() {
    launchCodeProgressFixture()
    for completion in ["fixture.code.succeed", "fixture.code.fail"] {
      openAccountCodeEntry()
      app.textFields["Event code"].typeText("ABANDONED\n")
      assertCodeLookupPending()
      app.buttons["Cancel"].tap()
      app.textFields["Event code"].assertDisappears()

      openAccountCodeEntryFromAccount()
      app.buttons[completion].tap()
      assertCodeReceipt(completion == "fixture.code.succeed"
        ? "submissions=1 resumed=1" : "submissions=2 resumed=2")
      assertFreshCodeEntry()
      app.buttons["Cancel"].tap()
      app.navigationBars["Account"].buttons["Done"].tap()
    }
  }

  func testAccountCodeSheetKeepsFieldAndJoinVisibleAtLargestTextSize() {
    launchCodeProgressFixture(extraArguments: [
      "-beid-code-entry-layout-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
    ])
    openAccountCodeEntry(focusField: false)

    let bar = app.navigationBars["Enter event code"]
    bar.staticTexts["Enter event code"].assertExists()
    let field = app.textFields["Event code"]
    let join = app.buttons["eventCode.join"]
    let keyboardCoach = app.buttons["Continue"]
    if keyboardCoach.isHittable { keyboardCoach.tap() }
    let keyboard = app.keyboards.firstMatch
    keyboard.keys.firstMatch.assertExists()
    field.assertHittable()
    join.assertHittable()
    XCTAssertLessThanOrEqual(join.frame.maxY, keyboard.frame.minY + 1)
    captureAccessibleCodeForm("event-code-ax5-entry", between: bar, and: join)

    field.typeText("LOCAL-HEADER-AUDIT\n")
    assertCodeLookupPending()
    captureAccessibleCodeForm("event-code-ax5-pending", between: bar, and: join)

    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.event-code.fail"), 0)
    app.staticTexts["beid couldn't join that event. Check the code and try again."].assertExists()
    field.assertHittable()
    join.assertHittable()
    if UIDevice.current.userInterfaceIdiom == .phone {
      if !keyboard.keys.firstMatch.waitForExistence(timeout: 2) {
        field.tap()
      }
      keyboard.keys.firstMatch.assertExists()
      let error = app.staticTexts["COULD NOT JOIN EVENT"]
      error.assertExists()
      let obscuredHeight = error.frame.maxY - join.frame.minY
      if obscuredHeight > 0 {
        let form = app.scrollViews.containing(.textField, identifier: "Event code").firstMatch
        form.assertExists()
        let start = form.coordinate(withNormalizedOffset: CGVector(dx: 0.60, dy: 0.78))
        let travel = min(obscuredHeight + 28, form.frame.height / 2)
        let end = start.withOffset(CGVector(dx: 0, dy: -travel))
        start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.2)
      }
      keyboard.keys.firstMatch.assertExists()
      XCTAssertGreaterThanOrEqual(error.frame.minY, bar.frame.maxY - 1)
      XCTAssertLessThanOrEqual(error.frame.maxY, join.frame.minY + 1)
      XCTAssertLessThanOrEqual(join.frame.maxY, keyboard.frame.minY + 1)
    }
    captureAccessibleCodeForm("event-code-ax5-error", between: bar, and: join)
    bar.buttons["Cancel"].tap()
    app.navigationBars["Account"].buttons["Done"].assertHittable()
  }

  private func captureAccessibleCodeForm(_ name: String, between bar: XCUIElement, and join: XCUIElement) {
    let field = app.textFields["Event code"]
    field.assertExists()
    join.assertExists()
    XCTAssertTrue(app.frame.contains(field.frame))
    XCTAssertTrue(app.frame.contains(join.frame))
    XCTAssertGreaterThanOrEqual(field.frame.minY, bar.frame.maxY - 1)
    XCTAssertGreaterThanOrEqual(field.frame.height, 52)
    XCTAssertLessThanOrEqual(field.frame.maxY, join.frame.minY + 1)

    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = name
    screenshot.lifetime = .keepAlways
    add(screenshot)

    let hierarchy = XCTAttachment(string: app.debugDescription)
    hierarchy.name = "\(name)-accessibility-tree"
    hierarchy.lifetime = .keepAlways
    add(hierarchy)
  }

  func testAbandonedCodeLookupCannotUnlockOrWriteErrorsIntoANewAttempt() {
    launchCodeProgressFixture()
    openAccountCodeEntry()
    app.textFields["Event code"].typeText("ABANDONED\n")
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["Cancel"].tap()
    app.textFields["Event code"].assertDisappears()
    openAccountCodeEntryFromAccount()
    app.textFields["Event code"].typeText("CURRENT\n")
    assertCodeReceipt("submissions=2 resumed=0")

    app.buttons["fixture.code.fail"].tap()
    assertCodeReceipt("submissions=2 resumed=1")
    assertCodeLookupPending()
    XCTAssertEqual(app.textFields["Event code"].value as? String, "CURRENT")
    XCTAssertFalse(app.staticTexts["beid couldn't join that event. Check the code and try again."].exists)

    app.buttons["fixture.code.fail"].tap()
    assertCodeReceipt("submissions=2 resumed=2")
    app.staticTexts["eventCode.pending"].assertDisappears()
    XCTAssertTrue(app.textFields["Event code"].isEnabled)
    app.staticTexts["beid couldn't join that event. Check the code and try again."].assertExists()
  }

  func testEmptyCodeValidationDoesNotStartPendingLookup() {
    launchCodeProgressFixture()
    openAccountCodeEntry()
    app.textFields["Event code"].typeText("   \n")

    app.staticTexts["Enter an event code to continue. Ask the event organizer for it."].assertExists()
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertTrue(app.textFields["Event code"].isEnabled)
    XCTAssertTrue(app.buttons["eventCode.paste"].isEnabled)
    XCTAssertTrue(app.buttons["eventCode.join"].isEnabled)
    assertCodeReceipt("submissions=0 resumed=0")
  }

  // Removed testNativeBackDuringPendingCodeEntryIgnoresLateCompletion (beid#993).
  // testNativeBackLeavesBothScanCodeEntryRoutesUsable below delivers a late
  // success after native Back on the discovery route and a late failure on
  // the join-refusal route; EventCodeLookupJoinIntegrationTests
  // .testScanCodeEntryPopIntentInvalidatesLookupBeforeDisappearance covers
  // the binding that native Back writes through.
  // Removed flaky hosted gesture tests. Forwarding address: beid#828.
  // testLeadingEdgeSwipeLeavesBothScanCodeEntryRoutesUsable
  // testLeadingEdgeSwipePopsProofDetailBackToCollection
  // testLeadingEdgeSwipeOnTheRootScreenIsHarmless
  func testNativeBackLeavesBothScanCodeEntryRoutesUsable() {
    assertScanCodeEntryCanPopAndReopen()
  }

  func testCodeLookupSuccessUsesTheExistingScanFlowRouteOnce() {
    launchCodeProgressFixture(extraArguments: ["-beid-clock-preflight-fixture"])
    openScanCodeEntry()
    app.textFields["Event code"].typeText("ETHTOKYO2026\n")
    assertCodeLookupPending()
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.succeed"].tap()

    app.textFields["Event code"].assertDisappears()
    app.buttons["scan.stop-sensing"].assertHittable()
    app.navigationBars.buttons.firstMatch.tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
  }

  private enum ScanCodeEntrySource: String {
    case discovery = "scan.sensing"
    case joinRefusal = "scan.cant-join"
  }

  private func assertScanCodeEntryCanPopAndReopen() {
    // A late success after Back must not join; a late failure must not
    // write an error into the new route. Each route takes one of the two.
    let routes: [(String, ScanCodeEntrySource, String)] = [
      ("-beid-clock-preflight-fixture", .discovery, "fixture.code.succeed"),
      ("-beid-join-refusal-fixture", .joinRefusal, "fixture.code.fail"),
    ]
    for (fixture, source, lateCompletion) in routes {
      launchCodeProgressFixture(extraArguments: [fixture])
      openScanCodeEntry(from: source)
      app.textFields["Event code"].typeText("ABANDONED\n")
      assertCodeLookupPending()
      app.navigationBars.buttons.firstMatch.tap()
      app.textFields["Event code"].assertDisappears()

      // Each code entry route must return to its own source.
      openScanCodeEntryFromScan(source)
      app.buttons[lateCompletion].tap()
      assertCodeReceipt("submissions=1 resumed=1")
      // assertFreshCodeEntry also requires that Stop sensing does not exist.
      assertFreshCodeEntry()
      // A new route is editable and can submit after the old route's pop.
      app.textFields["Event code"].tap()
      app.textFields["Event code"].typeText("RETRY\n")
      assertCodeLookupPending()
      assertCodeReceipt("submissions=2 resumed=1")
      app.buttons["fixture.code.fail"].tap()
      assertCodeReceipt("submissions=2 resumed=2")
      app.staticTexts["eventCode.pending"].assertDisappears()
      XCTAssertTrue(app.textFields["Event code"].isEnabled)
      // Checked again after the retry, so a join that the late completion
      // started slowly would still be caught: code entry stays and no
      // sensing screen was presented.
      XCTAssertFalse(app.buttons["scan.stop-sensing"].exists, "a late \(lateCompletion) after Back started sensing")
      app.terminate()
    }
  }

  private func openScanCodeEntry(from source: ScanCodeEntrySource = .discovery) {
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()
    openScanCodeEntryFromScan(source)
  }

  private func openScanCodeEntryFromScan(_ source: ScanCodeEntrySource = .discovery) {
    let entry = app.buttons["scan.manual-entry"]
    let scrollView = app.scrollViews[source.rawValue]
    switch source {
    case .discovery:
      // The pre-join action is in the fixed bottom inset.
      scrollView.assertExists()
      entry.assertHittable()
    case .joinRefusal:
      entry.scrollToHittable(in: app, within: scrollView)
    }
    entry.tap()
    app.textFields["Event code"].assertHittable()
    app.textFields["Event code"].tap()
  }

  private func launchCodeProgressFixture(extraArguments: [String] = []) {
    app.launchArguments = ["-beid-ui-test", "-beid-code-entry-progress-fixture"] + extraArguments
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
  }

  private func openAccountCodeEntry(focusField: Bool = true) {
    app.buttons["home.account"].assertHittable()
    app.buttons["home.account"].tap()
    openAccountCodeEntryFromAccount(focusField: focusField)
  }

  private func openAccountCodeEntryFromAccount(focusField: Bool = true) {
    let row = app.buttons["Join event"]
    scrollUntilTappable(row, in: app.collectionViews.firstMatch)
    row.assertHittable()
    row.tap()
    if focusField {
      app.textFields["Event code"].assertHittable()
      app.textFields["Event code"].tap()
    }
  }

  private func assertCodeLookupPending() {
    let pending = app.staticTexts["eventCode.pending"]
    pending.assertHittable()
    XCTAssertEqual(pending.label, "Looking up event code…")
    XCTAssertFalse(app.textFields["Event code"].isEnabled)
    XCTAssertFalse(app.buttons["eventCode.paste"].isEnabled)
    XCTAssertFalse(app.buttons["eventCode.join"].isEnabled)
  }

  private func assertCodeReceipt(_ value: String) {
    let receipt = app.staticTexts["fixture.code.receipt"]
    let updated = expectation(for: NSPredicate(format: "label == %@", value), evaluatedWith: receipt)
    wait(for: [updated], timeout: UITestWait.timeout)
  }

  private func assertFreshCodeEntry() {
    app.textFields["Event code"].assertHittable()
    XCTAssertTrue(app.textFields["Event code"].isEnabled)
    XCTAssertEqual(app.textFields["Event code"].value as? String, "Paste event code")
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertFalse(app.staticTexts["beid couldn't join that event. Check the code and try again."].exists)
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
  }

  /// An offscreen List row may already `exist`, so require its full frame to
  /// sit between the root Done control and the fixed Account footer.
  private func scrollUntilTappable(_ element: XCUIElement, in container: XCUIElement, maxAttempts: Int = 6) {
    var attempts = 0
    while !isUnobstructed(element, in: container), attempts < maxAttempts {
      if element.exists, element.frame.minY < container.frame.minY + 56 {
        container.swipeDown()
      } else {
        container.swipeUp()
      }
      attempts += 1
    }
  }

  private func isUnobstructed(_ element: XCUIElement, in container: XCUIElement) -> Bool {
    guard element.exists, container.exists else { return false }
    let visibleTop = container.frame.minY + 56
    let footer = app.staticTexts["account.version.value"]
    let visibleBottom = min(
      container.frame.maxY - 60,
      footer.exists ? footer.frame.minY - 8 : container.frame.maxY
    )
    let frame = element.frame
    return element.isHittable && frame.minY >= visibleTop && frame.maxY <= visibleBottom
  }
}
