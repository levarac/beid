// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import UIKit
import XCTest

/// Manual event-code coverage for the Now and scan routes. A successful
/// post-onboarding join starts sensing and presents the sensing screen.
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

  func testHomeCodeJoinDismissesCodeEntryAndShowsSensing() {
    launchManualCodeHome(with: ["-beid-now-standby-fixture", "-firstUploadNotice.continued.v1_1", "NO"])
    openHomeCodeEntry()
    let codeField = app.textFields["Event code"]
    codeField.typeText("ETHTOKYO2026\n")

    app.buttons["firstUpload.close"].assertHittable()
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    app.buttons["firstUpload.close"].tap()
    let stop = app.buttons["scan.stop-sensing"]
    stop.assertHittable(
      failureContext: "\njoining from Now must start sensing and show the sensing screen"
    )
    app.navigationBars["Enter event code"].assertDisappears()
    XCTAssertFalse(
      codeField.isHittableOnceSettled,
      "joining from Now must dismiss code entry; \(codeField.resolutionDescription)"
    )
    stop.tap()
    assertStopAction(afterTapping: stop)
  }

  /// A code join, unlike the simulator control, puts Stop below the waiting page.
  func testWaitingOpeningFitsAboveStopAtLargestTextSize() {
    launchManualCodeHome(with: [
      "-beid-now-standby-fixture", "-firstUploadNotice.continued.v1_1", "YES",
      "-beid-sensing-arrival", "-beid-demo-scenario", "zeroPeersForever",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    openHomeCodeEntry()
    app.textFields["Event code"].typeText("ETHTOKYO2026\n")
    let stop = app.buttons["scan.stop-sensing"]
    stop.assertHittable()
    let body = app.staticTexts["scan.arrival.body"]
    body.assertExists()
    let screenshot = XCUIScreen.main.screenshot()
    let shot = XCTAttachment(screenshot: screenshot)
    shot.name = "opening-waiting-largest-text"
    shot.lifetime = .keepAlways
    add(shot)

    // The Canvas is hidden from VoiceOver. Check the actual center mark in
    // the gap between the last line and the fixed button before scrolling.
    let window = app.windows.firstMatch.frame
    let gap = stop.frame.minY - body.frame.maxY
    if window.width < window.height && gap >= 120 {
      SensingVisualOracle.assertOpeningMark(
        screenshot, window: window, below: body.frame.maxY, above: stop.frame.minY
      )
      let bottom = body.frame.maxY
      app.scrollViews["scan.arrival"].swipeUp()
      XCTAssertEqual(body.frame.maxY, bottom, accuracy: 2)
    } else {
      body.scrollToHittable(in: app)
    }
    XCTAssertLessThanOrEqual(body.frame.maxY, stop.frame.minY)
    stop.assertHittable()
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
    launchHomeCodeProgressFixture()
    openHomeCodeEntry()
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
    launchHomeCodeProgressFixture()
    openHomeCodeEntry()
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

  func testCodeLookupSuccessUsesTheExistingHomeRouteOnce() {
    launchHomeCodeProgressFixture()
    openHomeCodeEntry()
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
    advanceHomeCodeFallback()
    XCTAssertFalse(app.buttons["home.enter-code"].exists, "manual entry must stay hidden during sensing")
  }

  func testClosingPendingCodeEntryIgnoresLateSuccessAndFailure() {
    launchHomeCodeProgressFixture()
    for completion in ["fixture.code.succeed", "fixture.code.fail"] {
      openHomeCodeEntry()
      app.textFields["Event code"].typeText("ABANDONED\n")
      assertCodeLookupPending()
      app.buttons["Cancel"].tap()
      app.textFields["Event code"].assertDisappears()

      openHomeCodeEntry()
      app.buttons[completion].tap()
      assertCodeReceipt(completion == "fixture.code.succeed"
        ? "submissions=1 resumed=1" : "submissions=2 resumed=2")
      assertFreshCodeEntry()
      app.buttons["Cancel"].tap()
      app.navigationBars["Enter event code"].assertDisappears()
    }
  }

  func testHomeCodeSheetKeepsFieldAndJoinVisibleAtLargestTextSize() {
    launchHomeCodeProgressFixture(extraArguments: [
      "-beid-code-entry-layout-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
    ])
    openHomeCodeEntry(focusField: false)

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
    bar.assertDisappears()
    app.tabButton("Now").assertHittable()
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
    launchHomeCodeProgressFixture()
    openHomeCodeEntry()
    app.textFields["Event code"].typeText("ABANDONED\n")
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["Cancel"].tap()
    app.textFields["Event code"].assertDisappears()
    openHomeCodeEntry()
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
    launchHomeCodeProgressFixture()
    openHomeCodeEntry()
    app.textFields["Event code"].typeText("   \n")

    app.staticTexts["Enter an event code to continue. Ask the event organizer for it."].assertExists()
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertTrue(app.textFields["Event code"].isEnabled)
    XCTAssertTrue(app.buttons["eventCode.paste"].isEnabled)
    XCTAssertTrue(app.buttons["eventCode.join"].isEnabled)
    assertCodeReceipt("submissions=0 resumed=0")
  }

  func testSuggestedEventJoinsOnlyAfterItsTapAndOnlyOnce() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500")
    openHomeCodeEntry()
    app.buttons["eventCode.suggestion.join"].assertExists()
    app.staticTexts["eventCode.suggestion.explanation"].assertExists()
    assertFreshCodeEntry()
    assertCodeReceipt("submissions=0 resumed=0")

    let suggested = scrollToSuggestedEvent()
    suggested.doubleTap()
    assertCodeLookupPending()
    XCTAssertEqual(app.textFields["Event code"].value as? String, "sample-one")
    XCTAssertFalse(suggested.isEnabled)
    app.buttons["fixture.code.resubmit"].tap()
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.succeed"].tap()
    app.textFields["Event code"].assertDisappears()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  func testSuggestedEventAsksTheSendingQuestionBeforeItJoins() {
    setSuggestedEvents(runningEvent, clock: "1500")
    // The progress fixture answers the lookup, so no request leaves the app.
    launchManualCodeHome(with: [
      "-beid-code-entry-progress-fixture", "-beid-now-standby-fixture",
      "-firstUploadNotice.continued.v1_1", "NO",
    ])
    openHomeCodeEntry()
    scrollToSuggestedEvent().tap()

    app.buttons["firstUpload.close"].assertHittable()
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    app.buttons["firstUpload.close"].tap()
    assertCodeLookupPending()
    // One lookup in total: none was made while the question was open.
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.succeed"].tap()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  func testScanCodeEntryJoinsASuggestedEvent() {
    setSuggestedEvents(runningEvent, clock: "1500")
    launchCodeProgressFixture(extraArguments: ["-beid-clock-preflight-fixture"])
    openScanCodeEntry()
    scrollToSuggestedEvent().tap()
    assertCodeLookupPending()
    assertCodeReceipt("submissions=1 resumed=0")
    app.buttons["fixture.code.succeed"].tap()
    app.textFields["Event code"].assertDisappears()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  func testNothingIsSuggestedWithoutARunningEvent() {
    let lists = [
      ("expired", runningEvent, "2000"),
      ("empty", #"{"version": 1, "events": []}"#, "1500"),
      ("HTML page", "<!DOCTYPE html><html><body></body></html>", "1500"),
    ]
    for (name, json, clock) in lists {
      launchHomeCodeProgressFixture(suggestedEvents: json, clock: clock)
      openHomeCodeEntry()
      assertFreshCodeEntry()
      XCTAssertFalse(app.buttons["eventCode.suggestion.join"].exists, name)
      XCTAssertFalse(app.staticTexts["eventCode.suggestion.explanation"].exists, name)
      app.textFields["Event code"].typeText("TYPED-CODE\n")
      assertCodeLookupPending()
      app.terminate()
    }
  }

  func testSuggestedEventThatEndedOnScreenDoesNotJoinAndKeepsTheTypedText() {
    // The event runs when the list arrives and has ended at the tap.
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1999,2000")
    openHomeCodeEntry()
    let field = app.textFields["Event code"]
    field.typeText("TYPED-")
    let suggested = scrollToSuggestedEvent()
    suggested.tap()

    suggested.assertDisappears()
    XCTAssertFalse(app.staticTexts["eventCode.suggestion.explanation"].exists)
    XCTAssertFalse(app.staticTexts["eventCode.pending"].exists)
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    assertCodeReceipt("submissions=0 resumed=0")
    XCTAssertTrue(field.isEnabled)
    XCTAssertEqual(field.value as? String, "TYPED-")
    field.assertHittable()
    field.tap()
    field.typeText("CODE\n")
    assertCodeLookupPending()
    XCTAssertEqual(field.value as? String, "TYPED-CODE")
    assertCodeReceipt("submissions=1 resumed=0")
  }

  func testSuggestedEventThatAppearsWhileTypingKeepsTheTextAndTheField() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500", holdsList: true)
    openHomeCodeEntry()
    let field = app.textFields["Event code"]
    field.typeText("TYPED-")
    XCTAssertFalse(app.buttons["eventCode.suggestion.join"].exists)
    let fieldTop = field.frame.minY

    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.suggested-events.deliver"), 0)
    app.buttons["eventCode.suggestion.join"].assertExists()
    XCTAssertEqual(field.value as? String, "TYPED-")
    XCTAssertEqual(field.frame.minY, fieldTop, accuracy: 1)
    field.typeText("CODE\n")
    assertCodeLookupPending()
    XCTAssertEqual(field.value as? String, "TYPED-CODE")
    assertCodeReceipt("submissions=1 resumed=0")
  }

  /// The other tests scroll to the button first, so they pass even if
  /// something covers it. Run this one on the smallest supported iPhone, with
  /// the software keyboard on, or a keyboard that opens stays unnoticed.
  func testSuggestedEventIsVisibleWithoutScrollingWhenTheScreenOpens() {
    // The layout fixture leaves out the test buttons, which take up space.
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500", extraArguments: [
      "-beid-code-entry-layout-fixture", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryL",
    ])
    openHomeCodeEntry(focusField: false)
    let suggested = app.buttons["eventCode.suggestion.join"]
    let explanation = app.staticTexts["eventCode.suggestion.explanation"]
    let join = app.buttons["eventCode.join"]
    suggested.assertExists()
    explanation.assertExists()
    XCTAssertFalse(app.keyboards.firstMatch.waitForExistence(timeout: 2), "the keyboard must not open by itself")
    join.assertHittable()

    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = "event-code-suggested-event-as-opened"
    screenshot.lifetime = .keepAlways
    add(screenshot)

    XCTAssertFalse(app.keyboards.firstMatch.exists)
    XCTAssertGreaterThanOrEqual(explanation.frame.minY, app.navigationBars["Enter event code"].frame.maxY - 1)
    XCTAssertLessThanOrEqual(
      suggested.frame.maxY, join.frame.minY + 1,
      "the whole suggested-event button must be above Join event without scrolling"
    )
    suggested.assertHittable()
  }

  func testKeyboardOpensByItselfWithoutARunningEvent() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "2000")
    openHomeCodeEntry(focusField: false)
    app.keyboards.firstMatch.assertExists()
    // Typing without a tap needs the focus.
    app.textFields["Event code"].typeText("TYPED-CODE\n")
    assertCodeLookupPending()
    XCTAssertEqual(app.textFields["Event code"].value as? String, "TYPED-CODE")
  }

  func testSuggestedEventThatArrivesAfterTheWaitKeepsTheKeyboardOpen() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500", holdsList: true)
    openHomeCodeEntry(focusField: false)
    let field = app.textFields["Event code"]
    field.assertHittable()
    XCTAssertFalse(app.keyboards.firstMatch.waitForExistence(timeout: 2), "the keyboard must wait for the list")

    let waitEnded = XCTDarwinNotificationExpectation(notificationName: waitEndedNotification)
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.suggested-events.end-wait"), 0)
    wait(for: [waitEnded], timeout: UITestWait.timeout)
    app.keyboards.firstMatch.assertExists()
    XCTAssertFalse(app.buttons["eventCode.suggestion.join"].exists)
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.suggested-events.deliver"), 0)
    app.buttons["eventCode.suggestion.join"].assertExists()
    field.typeText("TYPED-")
    XCTAssertEqual(field.value as? String, "TYPED-")
    XCTAssertTrue(app.keyboards.firstMatch.exists)
  }

  func testKeyboardStaysClosedWhenTheWaitWouldEndDuringTheSendingQuestion() {
    setSuggestedEvents(runningEvent, clock: "1500", holdsList: true)
    launchManualCodeHome(with: [
      "-beid-code-entry-progress-fixture", "-beid-now-standby-fixture",
      "-firstUploadNotice.continued.v1_1", "NO",
    ])
    openHomeCodeEntry()
    app.textFields["Event code"].typeText("TYPED-CODE\n")
    app.buttons["firstUpload.close"].assertHittable()
    app.keyboards.firstMatch.assertDisappears()

    // Join event must have cancelled the wait. The check does not rely on the
    // keyboard alone, because iOS may hold it back while the question is open.
    let waitEnded = XCTDarwinNotificationExpectation(notificationName: waitEndedNotification)
    waitEnded.isInverted = true
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.suggested-events.end-wait"), 0)
    wait(for: [waitEnded], timeout: 2)
    XCTAssertFalse(app.keyboards.firstMatch.exists)

    app.buttons["firstUpload.close"].tap()
    assertCodeLookupPending()
    assertCodeReceipt("submissions=1 resumed=0")
    XCTAssertFalse(app.keyboards.firstMatch.exists)
  }

  func testTapOnTheFieldOpensTheKeyboardBeforeTheListArrives() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500", holdsList: true)
    openHomeCodeEntry(focusField: false)
    let field = app.textFields["Event code"]
    field.assertHittable()
    XCTAssertFalse(app.keyboards.firstMatch.waitForExistence(timeout: 2), "the keyboard must wait for the list")

    // Neither the list nor the end of the wait has come, so only the tap opens it.
    field.tap()
    app.keyboards.firstMatch.assertExists()
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.suggested-events.deliver"), 0)
    app.buttons["eventCode.suggestion.join"].assertExists()
    field.typeText("TYPED-")
    XCTAssertEqual(field.value as? String, "TYPED-")
    XCTAssertTrue(app.keyboards.firstMatch.exists)
  }

  func testSuggestedEventAndJoinCanBeReachedAtLargestTextSize() {
    launchHomeCodeProgressFixture(suggestedEvents: runningEvent, clock: "1500", extraArguments: [
      "-beid-code-entry-layout-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
    ])
    openHomeCodeEntry(focusField: false)
    let suggested = scrollToSuggestedEvent()
    let explanation = app.staticTexts["eventCode.suggestion.explanation"]
    let join = app.buttons["eventCode.join"]
    join.assertHittable()
    XCTAssertTrue(explanation.label.hasSuffix("Tap this button on each one."))
    XCTAssertLessThanOrEqual(explanation.frame.maxY, suggested.frame.minY)
    XCTAssertGreaterThanOrEqual(explanation.frame.minX, app.frame.minX)
    XCTAssertLessThanOrEqual(explanation.frame.maxX, app.frame.maxX)

    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = "event-code-ax5-suggested-event"
    screenshot.lifetime = .keepAlways
    add(screenshot)

    suggested.tap()
    assertCodeLookupPending()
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

  /// An event that runs from second 1000 to second 2000.
  private let runningEvent =
    #"{"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}"#

  /// The app posts this when a held wait ends, but not after it is cancelled.
  private let waitEndedNotification = "org.levarac.beid.ui-test.suggested-events.wait-ended"

  /// Without this the app has no list, and it never reads the published one.
  private func setSuggestedEvents(_ json: String, clock: String, holdsList: Bool = false) {
    app.launchEnvironment["BEID_SUGGESTED_EVENTS_JSON"] = json
    app.launchEnvironment["BEID_SUGGESTED_EVENTS_CLOCK"] = clock
    app.launchEnvironment["BEID_SUGGESTED_EVENTS_HOLD"] = holdsList ? "1" : "0"
  }

  private func launchHomeCodeProgressFixture(
    suggestedEvents json: String, clock: String, holdsList: Bool = false, extraArguments: [String] = []
  ) {
    setSuggestedEvents(json, clock: clock, holdsList: holdsList)
    launchHomeCodeProgressFixture(extraArguments: extraArguments)
  }

  /// The keyboard can cover the button when the screen opens.
  private func scrollToSuggestedEvent() -> XCUIElement {
    let suggested = app.buttons["eventCode.suggestion.join"]
    suggested.assertExists()
    let form = app.scrollViews.containing(.textField, identifier: "Event code").firstMatch
    form.assertExists()
    for _ in 0..<6 where !suggested.isHittableOnceSettled { form.swipeUp(velocity: .slow) }
    suggested.assertHittable()
    return suggested
  }

  private func launchHomeCodeProgressFixture(extraArguments: [String] = []) {
    launchCodeProgressFixture(extraArguments: ["-beid-now-standby-fixture"] + extraArguments)
  }

  private func launchCodeProgressFixture(extraArguments: [String] = []) {
    launchManualCodeHome(with: [
      "-beid-code-entry-progress-fixture", "-firstUploadNotice.continued.v1_1", "YES"
    ] + extraArguments)
  }

  private func launchManualCodeHome(with arguments: [String]) {
    app.launchArguments = ["-beid-ui-test"] + arguments
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
  }

  private func openHomeCodeEntry(focusField: Bool = true) {
    // Opening the sheet restarts the discovery interval on return to Now.
    advanceHomeCodeFallback()
    let entry = app.buttons["home.enter-code"]
    entry.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    XCTAssertTrue(entry.isEnabled)
    entry.tap()
    if focusField {
      app.textFields["Event code"].assertHittable()
      app.textFields["Event code"].tap()
    }
  }

  private func advanceHomeCodeFallback() {
    let now = app.scrollViews["home.now"]
    for step in ["fixture.now.advance29", "fixture.now.advance1"] {
      let advance = app.buttons[step]
      advance.scrollToHittable(in: app, within: now)
      advance.tap()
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

}
