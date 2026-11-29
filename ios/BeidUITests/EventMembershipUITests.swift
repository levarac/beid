// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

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
    app.launch()

    app.buttons["Continue"].tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 5))

    app.buttons["home.account"].tap()
    XCTAssertTrue(app.navigationBars["Account"].buttons["Done"].waitForExistence(timeout: 5))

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

    // A successful join from the Account sheet closes the code sheet and the
    // Account sheet, selects the Now tab and presents the sensing screen,
    // which carries STOP SENSING once an event is joined.
    // On a stalled host the accessibility snapshot can keep the dismissed
    // sheets after the screen already shows sensing, with the field moved
    // below the screen (beid#993). Code entry is gone once the field no
    // longer exists or its frame no longer meets the app window; a field
    // that stays on screen still fails here.
    let codeEntryLeftScreen = XCTNSPredicateExpectation(
      predicate: NSPredicate { _, _ in self.hasLeftScreen(codeField) },
      object: nil
    )
    XCTAssertEqual(
      XCTWaiter.wait(for: [codeEntryLeftScreen], timeout: 15), .completed,
      "joining from the Account sheet must dismiss code entry; field frame=" +
        "\(codeField.resolvedFrame.map { String(describing: $0) } ?? "<absent>")"
    )
    app.buttons["scan.stop-sensing"].assertHittable(
      failureContext: "\njoining from the Account sheet must start sensing and show the sensing screen"
    )
  }

  /// True when the element no longer exists or its whole frame lies outside
  /// the app window. An element whose frame cannot be read counts as still
  /// on screen.
  private func hasLeftScreen(_ element: XCUIElement) -> Bool {
    guard element.exists else { return true }
    guard let frame = element.resolvedFrame, let window = app.windows.firstMatch.resolvedFrame else { return false }
    return !frame.intersects(window)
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
    app.launch()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
  }

  private func openAccountCodeEntry() {
    app.buttons["home.account"].assertHittable()
    app.buttons["home.account"].tap()
    openAccountCodeEntryFromAccount()
  }

  private func openAccountCodeEntryFromAccount() {
    let row = app.buttons["Join event"]
    scrollUntilTappable(row, in: app.collectionViews.firstMatch)
    row.assertHittable()
    row.tap()
    app.textFields["Event code"].assertHittable()
    app.textFields["Event code"].tap()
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
