// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import CoreGraphics
import UIKit
import XCTest

/// Recording must remain available without a wallet presentation.
final class RecordingBindingSheetUITests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws { continueAfterFailure = false }

  func testPeriodEndExplainsTheSavedRangeAndTheEmptySession() {
    for saved in [true, false] {
      app.launchArguments = ["-beid-ui-test", "-beid-period-ended"]
        + (saved ? ["-beid-home-frame-04", "-beid-now-capture-sealed"] : ["-beid-home-frame-04b"])
      app.launchBeid()
      app.buttons["Continue"].assertHittable()
      app.buttons["Continue"].tap()
      app.buttons["bluetooth.permission.continue"].assertHittable()
      app.buttons["bluetooth.permission.continue"].tap()
      let reason = app.staticTexts["The event period has ended."]
      reason.assertExists()
      if saved {
        app.staticTexts["1:04:00"].assertExists()
        app.buttons["Done"].tap()
        app.buttons["home.saved.view-record"].assertExists()
      } else {
        app.staticTexts["home.stopped.title"].assertExists()
        XCTAssertFalse(app.buttons["home.saved.view-record"].exists)
        app.buttons["home.look-for-events"].tap()
        app.staticTexts["home.listening"].assertExists()
      }
      reason.assertDisappears()
      app.terminate()
    }
  }

  func testKeepSensingReturnsToLiveRecordingWithoutWalletSheet() {
    reachRecording()
    XCTAssertFalse(app.buttons["Cancel"].exists)
    XCTAssertFalse(app.buttons["Connect wallet"].exists)
    XCTAssertTrue(app.buttons["scan.stop-sensing"].isHittable)
    XCTAssertEqual(app.buttons["scan.stop-sensing"].label, "Stop sensing")
    XCTAssertGreaterThanOrEqual(app.buttons["scan.stop-sensing"].frame.height, 44)
    XCTAssertFalse(app.staticTexts["MUTUAL"].exists)
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(
      format: "label IN %@", ["DEVICE HEARD", "DEVICES HEARD"] as NSArray
    )).firstMatch.exists)
    XCTAssertTrue(app.staticTexts["ELAPSED"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
    app.buttons["scan.stop-sensing"].tap()
    let alert = app.alerts["Stop sensing?"]
    alert.assertExists()
    XCTAssertTrue(app.navigationBars["Sensing"].exists)
    XCTAssertTrue(alert.buttons["Stop sensing"].exists)
    XCTAssertTrue(alert.staticTexts.matching(NSPredicate(
      format: "label BEGINSWITH %@", "This ends your sensing session at this event.")).firstMatch.exists)
    alert.buttons["Cancel"].tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    XCTAssertFalse(app.staticTexts["Stop sensing?"].exists)
    XCTAssertFalse(app.buttons["Cancel"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
  }

  func testCancelStopThenGoBackKeepsSensing() {
    reachRecording()
    app.buttons["scan.stop-sensing"].tap()
    XCTAssertTrue(app.staticTexts["Stop sensing?"].waitForExistence(timeout: 5))
    app.alerts.buttons["Cancel"].tap()
    app.navigationBars.buttons.firstMatch.tap()
    let details = app.buttons["home.open-details"]
    XCTAssertTrue(details.waitForExistence(timeout: 5))
    details.tap()
    XCTAssertTrue(app.buttons["scan.stop-sensing"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.staticTexts["Stop sensing?"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
  }

  func testConfirmedStopSavesRecordAndOpensRecords() {
    reachRecording()
    app.buttons["scan.stop-sensing"].tap()
    XCTAssertTrue(app.staticTexts["Stop sensing?"].waitForExistence(timeout: 5))
    app.alerts.buttons["Stop sensing"].tap()
    XCTAssertTrue(app.staticTexts["DONE · YOU CAN CLOSE THE APP"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["Your record is saved on this device. You'll find it in Records."].exists)
    XCTAssertTrue(app.staticTexts["A Record lets you revisit what this device observed during a sensing session at an event."].exists)
    XCTAssertTrue(app.staticTexts[SensingVisualOracle.savedCaption].waitForExistence(timeout: 5))
    SensingVisualOracle.assertSavedCaption(in: app, test: self, name: "saved-live")
    app.buttons["Done"].tap()
    let stopped = app.staticTexts["home.stopped.title"]
    XCTAssertTrue(stopped.waitForExistence(timeout: 5))
    XCTAssertEqual(stopped.label.lowercased(), "sensing stopped")
    XCTAssertTrue(app.staticTexts["You're done."].exists)
    XCTAssertFalse(app.buttons["View records"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
    app.tabButton("Records").tap()
    XCTAssertTrue(app.scrollViews["records.grid"].waitForExistence(timeout: 5))
    XCTAssertEqual(recordTiles.count, 1)
    app.tabButton("Now").tap()
    XCTAssertTrue(stopped.waitForExistence(timeout: 5))
    XCTAssertEqual(stopped.label.lowercased(), "sensing stopped")
    XCTAssertTrue(app.staticTexts["You're done."].exists)
    XCTAssertTrue(app.staticTexts["RECORD SAVED"].exists)
    XCTAssertTrue(app.staticTexts["You can close the app."].exists)
    XCTAssertTrue(app.buttons["home.saved.view-record"].exists)
    XCTAssertFalse(app.staticTexts["home.listening"].exists, "Now stays quiet after an explicit stop")
    XCTAssertTrue(app.buttons["home.look-for-events"].exists)
    let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    shot.name = "N3-saved-record"
    shot.lifetime = .keepAlways
    add(shot)
  }

  func testSealedCardScrollsAndDoneIsReachableAtLargestTextSize() {
    let device = XCUIDevice.shared
    let initialOrientation = device.orientation
    defer { device.orientation = initialOrientation }
    if UITestLayoutLimits.appCanBecomeWiderThanTall { device.orientation = .landscapeLeft }
    reachRecording(extraArguments: [
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    if UITestLayoutLimits.appCanBecomeWiderThanTall {
      let viewport = app.windows.firstMatch.frame
      XCTAssertGreaterThan(viewport.width, viewport.height)
    }
    confirmStop()

    let done = app.buttons["Done"]
    done.assertHittable()
    app.staticTexts["scan.sealed.explainer"].scrollToHittable(in: app)
    app.staticTexts[SensingVisualOracle.savedCaption].assertExists()
    done.assertHittable()
    done.tap()
    app.staticTexts["home.stopped.title"].assertExists()
    XCTAssertFalse(app.buttons["View records"].exists)
    app.descendants(matching: .any)["scan.sealed"].assertDisappears()
    let now = app.scrollViews["home.now"]
    now.descendants(matching: .any)["firstRings.picture"].assertExists()
    app.buttons["home.saved.view-record"].scrollToHittable(in: app, within: now)
    app.buttons["home.look-for-events"].scrollToHittable(in: app, within: now)
  }

  // S47: a failed save needs an outcome, while a durable unsigned Record
  // and existing signing alerts must retain their established routes.
  func testConfirmedStopAfterSaveFailureExplainsNoSavedRecordAndOffersNextAction() {
    reachStopOutcomeFixture("save-failure")
    XCTAssertFalse(app.staticTexts["scan.record-created"].exists,
                   "No Record is stored, so the surface must not say one was created")
    confirmStop()
    assertNoSealedOrCollectedClaim()
    XCTAssertEqual(app.alerts.count, 0, "The save fault has no signing alert to explain STOP")

    let message = app.staticTexts["stop.outcome.message"]
    XCTAssertTrue(message.waitForExistence(timeout: UITestWait.timeout),
                  "Confirmed STOP must explain that this session has no saved Record")
    let text = message.label.lowercased()
    XCTAssertTrue(text.contains("record") && (text.contains("not saved") || text.contains("could not be saved")))
    let action = app.buttons["stop.outcome.action"]
    action.assertHittable()
    XCTAssertFalse(action.label.isEmpty)
    repeatStopConfirmation()
    XCTAssertEqual(app.staticTexts.matching(identifier: "stop.outcome.message").count, 1)
    XCTAssertEqual(message.label.lowercased(), text)
    action.tap()
    app.tabButton("Now").assertHittable()
    repeatStopConfirmation()
    XCTAssertFalse(message.exists, "An acknowledged outcome must not be recreated")
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertEqual(recordTiles.count, 0, "This injected write failure created no durable Record")
    assertNoSealedOrCollectedClaim()
  }

  func testConfirmedStopWithNilSignaturePreservesUnsignedLocalRecordWithoutNewOutcome() {
    reachStopOutcomeFixture("nil-signature")
    confirmStop()
    assertNoSealedOrCollectedClaim()
    XCTAssertEqual(app.alerts.count, 0, "A nil signature has no existing signing-error alert")

    app.tabButton("Now").assertHittable()
    repeatStopConfirmation()
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
    XCTAssertFalse(app.buttons["stop.outcome.action"].exists)
    assertUnsignedLocalRecordIsAccessible()
  }

  func testLaterSessionHasItsOwnSaveFailureOutcomeAfterAcknowledgement() {
    reachStopOutcomeFixture("save-failure")
    confirmStop()
    app.staticTexts["stop.outcome.message"].assertExists()
    app.buttons["stop.outcome.action"].tap()
    // After an explicit stop Now stays quiet until the person asks again.
    let look = app.buttons["home.look-for-events"]
    look.scrollToHittable(in: app)
    look.tap()
    let join = app.buttons["home.demo.join"]
    join.scrollToHittable(in: app)
    join.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
    confirmStop()
    app.staticTexts["stop.outcome.message"].assertExists()
    repeatStopConfirmation()
    XCTAssertEqual(app.staticTexts.matching(identifier: "stop.outcome.message").count, 1)
    XCTAssertEqual(app.alerts.count, 0)
    app.buttons["stop.outcome.action"].tap()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertEqual(recordTiles.count, 0)
  }

  func testConfirmedStopDuringDetectingRemainsNormalCancellation() {
    reachStopOutcomeFixture("detecting")
    app.staticTexts["scan.event-found"].assertExists()
    confirmStop()

    app.tabButton("Now").assertHittable()
    repeatStopConfirmation()
    XCTAssertEqual(app.alerts.count, 0)
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
    assertNoSealedOrCollectedClaim()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertEqual(recordTiles.count, 0)
    XCTAssertEqual(app.alerts.count, 0)
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
  }

  func testConfirmedStopWithSigningKeyErrorShowsExistingAlertOnlyOnce() {
    reachStopOutcomeFixture("signing-error")
    confirmStop()

    let alert = app.alerts["Recording unavailable"]
    alert.assertHittable()
    alert.staticTexts["The device signing key is unavailable. Unlock your device and try again."].assertExists()
    XCTAssertEqual(app.alerts.count, 1)
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists, "Do not duplicate the existing explanation")
    assertNoSealedOrCollectedClaim()
    alert.buttons["Close"].tap()
    alert.assertDisappears()
    repeatStopConfirmation()
    assertUnsignedLocalRecordIsAccessible()
    app.tabButton("Now").tap()
    app.tabButton("Now").assertHittable()
    XCTAssertEqual(app.alerts.count, 0, "Returning home must not repeat the acknowledged alert")
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
  }

  func testConfirmedStopAfterSaveFailureWithEndpointsUsesExistingAlertOnlyOnce() {
    reachStopOutcomeFixture("save-failure-with-endpoints")
    confirmStop()
    let alert = app.alerts["Earlier record update failed"]
    alert.assertHittable()
    XCTAssertEqual(app.alerts.count, 1)
    XCTAssertFalse(app.staticTexts["stop.outcome.message"].exists)
    assertNoSealedOrCollectedClaim()
    alert.buttons["Close"].tap()
    alert.assertDisappears()
    repeatStopConfirmation()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertEqual(recordTiles.count, 0)
    XCTAssertEqual(app.alerts.count, 0)
  }

  private var recordTiles: XCUIElementQuery {
    app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record."))
  }

  private func repeatStopConfirmation() {
    let repeatStop = app.buttons["stop.fixture.repeat-confirmation"]
    repeatStop.scrollToHittable(in: app)
    repeatStop.tap()
  }

  private func reachStopOutcomeFixture(_ mode: String) {
    app.launchArguments = ["-beid-ui-test", "-beid-stop-outcome-fixture", mode]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Now").assertHittable()
    let join = app.buttons["home.demo.join"]
    join.scrollToHittable(in: app)
    join.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    XCTAssertEqual(app.alerts.count, 0, "Fixture fault must be armed only after recording setup")
  }

  private func confirmStop() {
    app.buttons["scan.stop-sensing"].tap()
    let alert = app.alerts["Stop sensing?"]
    alert.assertExists()
    let stop = alert.buttons.matching(
      NSPredicate(format: "label == %@", "Stop sensing")
    ).firstMatch
    stop.assertHittable()
    stop.tap()
    alert.assertDisappears()
  }

  private func assertNoSealedOrCollectedClaim() {
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["scan.proof-collected"].exists)
    XCTAssertFalse(app.staticTexts["DONE · YOU CAN CLOSE THE APP"].exists)
    XCTAssertFalse(app.staticTexts["Your record is saved on this device. You'll find it in Records."].exists)
  }

  private func assertUnsignedLocalRecordIsAccessible() {
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertEqual(recordTiles.count, 1, "Keep the existing unsigned local Record")
    let record = recordTiles.firstMatch
    record.scrollToHittable(in: app)
    record.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    app.staticTexts["SIGNATURE"].assertExists()
    app.staticTexts.matching(identifier: "NOT AVAILABLE").firstMatch.assertExists()
    XCTAssertFalse(app.staticTexts["Sealed"].exists)
    XCTAssertFalse(app.staticTexts["Self-signed on device"].exists)
    XCTAssertEqual(app.alerts.count, 0)
  }

  func testRecordingMetricsAreFullyVisibleBeforeScrolling() {
    reachRecording()
    SensingVisualOracle.assertInitialMetrics(in: app, test: self, name: "recording-live")
    SensingVisualOracle.assertPostScrollGuidance(
      in: app, test: self, name: "recording-live", title: SensingVisualOracle.recordCreatedGuidanceTitle)
  }

  /// Once the first device creates the Record, Sensing details and Now both
  /// say it exists and swap the instruction to stay nearby. The mark fades in,
  /// so the test waits for it and never asserts mid-fade.
  func testRecordCreatedMarkAppearsWithFirstDevice() {
    reachRecording()
    let detailMark = app.staticTexts["scan.record-created"]
    XCTAssertTrue(detailMark.waitForExistence(timeout: UITestWait.timeout))
    XCTAssertEqual(detailMark.label, "RECORD SAVED")
    XCTAssertTrue(app.staticTexts[SensingVisualOracle.recordCreatedGuidanceTitle].exists)

    app.navigationBars.buttons.firstMatch.tap()
    let homeMark = app.descendants(matching: .any)["home.record-created"]
    XCTAssertTrue(homeMark.waitForExistence(timeout: UITestWait.timeout))
    XCTAssertEqual(homeMark.label, "Record created. Devices heard from now on are added to it.")
    XCTAssertTrue(
      app.staticTexts[SensingVisualOracle.recordCreatedGuidanceTitle].waitForExistence(timeout: UITestWait.timeout))
    XCTAssertFalse(app.staticTexts["Stay nearby. Keep the app open."].exists)
  }

  /// The opening ends on its own with the saved Record. Keep sensing returns to Now,
  /// where the same session is still sensing and can be stopped.
  func testOpeningEndsWithTheSavedRecordWhileSensingGoesOn() {
    joinOpeningFixture()

    arrivalTitle("Record created").assertExists()
    app.buttons["scan.stop-sensing"].assertHittable()
    keepScreenshot("opening-record-created")
    XCTAssertFalse(app.buttons["scan.arrival.done"].exists)
    XCTAssertFalse(app.staticTexts["ELAPSED"].exists)

    let done = app.buttons["scan.arrival.done"]
    done.assertHittable()
    XCTAssertEqual(done.label, "Keep sensing")
    arrivalTitle("Record saved").assertExists()
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    keepScreenshot("opening-record-saved")
    done.tap()

    let mark = app.descendants(matching: .any)["home.record-created"]
    mark.assertExists()
    XCTAssertEqual(mark.label, "Record saved. Still sensing. Keep beid open to keep adding nearby devices.")
    let stop = app.buttons["home.stop-sensing"]
    stop.scrollToHittable(in: app)
    keepScreenshot("now-record-saved")
    stop.tap()
    let alert = app.alerts["Stop sensing?"]
    alert.assertExists()
    alert.buttons["Cancel"].tap()
    // After Keep sensing the same screen shows the live details.
    app.staticTexts["ELAPSED"].assertExists()
    app.buttons["scan.stop-sensing"].assertHittable()
    XCTAssertFalse(app.staticTexts["scan.arrival.title"].exists)
  }

  func testFinishedOpeningPictureReturnsInDetailsAndOnNowAfterStop() {
    joinOpeningFixture()
    let done = app.buttons["scan.arrival.done"]
    done.assertHittable()
    let picture = app.descendants(matching: .any)["firstRings.picture"]
    XCTAssertEqual(done.label, "Keep sensing")
    let finishedPicture = picture.waitForExistence(timeout: 5)
    keepScreenshot("first-rings-finished")
    done.tap()

    let now = app.scrollViews["home.now"]
    let details = app.buttons["home.open-details"]
    details.scrollToHittable(in: app, within: now)
    details.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    // This fixture hears three devices. The single-device demo uses the singular.
    app.staticTexts["DEVICES HEARD"].assertExists()
    XCTAssertEqual(app.staticTexts["scan.record-created"].label, "RECORD SAVED")
    app.staticTexts["ELAPSED"].assertExists()
    XCTAssertFalse(app.staticTexts["HEARD IN THE LAST 5 MINUTES"].exists,
                   "Reopening a finished session should replace the signal bands with its opening picture")
    XCTAssertTrue(finishedPicture, "The saved opening must show its picture before Keep sensing")
    picture.assertExists()
    let size = app.windows.firstMatch.frame.size
    if UIDevice.current.userInterfaceIdiom == .phone, size.width <= 375, size.height <= 667, size.width < size.height {
      SensingVisualOracle.assertInitialMetrics(
        in: app, test: self, name: "first-rings-reopened", includeStatusAndBars: true
      )
    } else {
      keepScreenshot("first-rings-reopened")
    }

    let session = app.scrollViews["scan.sensing-session"]
    if UIDevice.current.userInterfaceIdiom == .phone, size.width < size.height {
      let bars = session.descendants(matching: .any)["sensing.window-bars"]
      bars.assertExists()
      let cover = picture.frame
      XCTAssertGreaterThan(cover.width, 0)
      XCTAssertGreaterThan(cover.height, 0)
      XCTAssertGreaterThan(bars.frame.height, 0)
      XCTAssertLessThanOrEqual(bars.frame.maxY, cover.minY, "Live readings must precede the opening picture")
      if size.height >= 812 {
        let viewport = app.visibleScrollFrame(for: session.frame)
        XCTAssertTrue(viewport.contains(cover), "The full opening picture must fit before scrolling")
        XCTAssertLessThanOrEqual(cover.maxY, app.buttons["scan.stop-sensing"].frame.minY)
      }
    }

    let caption = assertFirstMomentsCaption(above: picture)
    if UIDevice.current.userInterfaceIdiom == .phone, size.width < size.height {
      let bars = session.descendants(matching: .any)["sensing.window-bars"]
      XCTAssertLessThanOrEqual(bars.frame.maxY, caption.frame.minY)
    }

    // Only scroll after checking the initial viewport. Short phones can scroll to the picture.
    if UIDevice.current.userInterfaceIdiom == .phone,
       !app.visibleScrollFrame(for: session.frame).contains(picture.frame) {
      picture.scrollToHittable(in: app, within: session)
      keepScreenshot("first-rings-reopened-picture")
    }

    confirmStop()
    let stopped = app.staticTexts["home.stopped.title"]
    let sealed = app.staticTexts[SensingVisualOracle.savedCaption].assertExistsOrTransition(
      to: stopped, from: app.buttons["scan.stop-sensing"],
      failureContext: "Expected a sealed Record or a return to Now with an unsigned Record"
    )
    if sealed {
      app.buttons["Done"].assertHittable()
      picture.assertExists()
      assertFirstMomentsCaption(above: picture)
      keepScreenshot("first-rings-sealed")
      app.buttons["Done"].tap()
    }
    stopped.assertExists()
    now.descendants(matching: .any)["firstRings.picture"].assertExists()
    assertFirstMomentsCaption(above: picture)
    keepScreenshot("first-rings-stopped")
    if sealed, UIDevice.current.userInterfaceIdiom == .phone, size.width < size.height, size.height >= 812 {
      assertSavedActionsAboveTabBar()
    }
    checkSavedOpeningRecord(sealed: sealed)
  }

  @discardableResult
  private func assertFirstMomentsCaption(above picture: XCUIElement) -> XCUIElement {
    let caption = app.staticTexts["firstRings.caption"]
    caption.assertExists()
    XCTAssertEqual(caption.label.lowercased(), "first moments")
    XCTAssertGreaterThan(caption.frame.height, 0)
    XCTAssertLessThanOrEqual(caption.frame.maxY, picture.frame.minY)
    return caption
  }

  /// Check the resting frame before scrollToHittable can move the controls.
  private func assertSavedActionsAboveTabBar() {
    let bar = app.tabBars.firstMatch
    bar.assertExists()
    XCTAssertGreaterThan(bar.frame.height, 0)
    for id in ["home.saved.view-record", "home.look-for-events"] {
      let action = app.buttons[id]
      action.assertExists()
      XCTAssertGreaterThan(action.frame.height, 0)
      XCTAssertLessThanOrEqual(action.frame.maxY, bar.frame.minY, "\(id) must clear the tab bar before scrolling")
    }
  }

  private func checkSavedOpeningRecord(sealed: Bool) {
    let viewRecord = app.buttons["home.saved.view-record"]
    viewRecord.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    viewRecord.tap()
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    detail.descendants(matching: .any)["firstRings.picture"].assertExists()
    if !sealed {
      detail.staticTexts.matching(identifier: "NOT AVAILABLE").firstMatch.assertExists()
    }
    let record = detail.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Record ID ")).firstMatch
    record.assertExists()
    let id = String(record.label.dropFirst("Record ID ".count))
    keepScreenshot("first-rings-detail")
    app.popRecordsDetail(leaving: detail)
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    app.buttons["records.record." + id].assertHittable()
    keepScreenshot("first-rings-records")
  }

  private func joinOpeningFixture() {
    app.launchArguments = [
      "-beid-ui-test", "-beid-threshold-override", "1",
      "-beid-sensing-arrival", "-beid-sensing-finish-after", "20"
    ]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()
  }

  /// The Record stays saved while Bluetooth is off, but nothing is sensed.
  func testNowDoesNotSayStillSensingWhileBluetoothIsOff() {
    reachRecording(extraArguments: [
      "-beid-bluetooth-off-while-recording", "-beid-sensing-finish-after", "1"
    ])
    // Check the live panel before leaving it. Now has its own status.
    keepScreenshot("details-recording-bluetooth-off")
    app.staticTexts["BLUETOOTH OFF · SENSING PAUSED"].assertExists()
    XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label == %@", "SENSING")).firstMatch.exists)
    XCTAssertTrue(app.staticTexts["scan.record-created"].exists)
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(
      format: "label IN %@", ["DEVICE HEARD", "DEVICES HEARD"] as NSArray
    )).firstMatch.exists)
    app.navigationBars.buttons.firstMatch.tap()
    app.staticTexts["SENSING PAUSED"].assertExists()
    let saved = app.descendants(matching: .any).matching(NSPredicate(
      format: "identifier == %@ AND label BEGINSWITH[c] %@", "home.record-created", "Record saved")).firstMatch
    XCTAssertTrue(saved.waitForExistence(timeout: 30))
    XCTAssertEqual(saved.label, "Record saved")
    keepScreenshot("now-record-saved-bluetooth-off")
  }

  func testOpeningCanBeReadInFullAtTheLargestTextSize() {
    app.launchArguments = [
      "-beid-ui-test", "-beid-threshold-override", "1",
      "-beid-sensing-arrival", "-beid-sensing-finish-after", "40",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].scrollToHittable(in: app)
    app.buttons["bluetooth.permission.continue"].tap()
    app.buttons["home.demo.join"].scrollToHittable(in: app)
    app.buttons["home.demo.join"].tap()

    let body = app.staticTexts["scan.arrival.body"]
    arrivalTitle("Record created").assertExists()
    keepScreenshot("opening-record-created-largest-text")
    assertEnds(body, above: app.buttons["scan.stop-sensing"])

    let done = app.buttons["scan.arrival.done"]
    XCTAssertTrue(done.waitForExistence(timeout: 60))
    XCTAssertEqual(done.label, "Keep sensing")
    arrivalTitle("Record saved").assertExists()
    keepScreenshot("opening-record-saved-largest-text")
    assertEnds(body, above: done)
    keepScreenshot("opening-record-saved-largest-text-end")
    done.tap()
    app.descendants(matching: .any)["home.record-created"].assertExists()
    checkLargestTextThroughStop()
  }

  private func checkLargestTextThroughStop() {
    let now = app.scrollViews["home.now"]
    let details = app.buttons["home.open-details"]
    details.scrollToHittable(in: app, within: now)
    details.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    let picture = app.descendants(matching: .any)["firstRings.picture"]
    picture.assertExists()
    let caption = assertFirstMomentsCaption(above: picture)
    caption.scrollToHittable(in: app, within: app.scrollViews["scan.sensing-session"])
    keepScreenshot("first-rings-live-largest-text")
    confirmStop()
    let stopped = app.staticTexts["home.stopped.title"]
    let sealed = app.staticTexts[SensingVisualOracle.savedCaption].assertExistsOrTransition(
      to: stopped, from: app.buttons["scan.stop-sensing"],
      failureContext: "Expected the saved page or Now after stopping"
    )
    if sealed {
      assertFirstMomentsCaption(above: picture).scrollToHittable(in: app)
      keepScreenshot("first-rings-sealed-largest-text")
      app.buttons["Done"].tap()
    }
    stopped.assertExists()
    assertFirstMomentsCaption(above: picture).scrollToHittable(in: app, within: now)
    keepScreenshot("first-rings-stopped-largest-text")
    app.buttons["home.saved.view-record"].scrollToHittable(in: app, within: now)
  }

  /// Scrolls to the last line of a text and checks that the button below the
  /// scroll view does not cover it.
  private func assertEnds(_ text: XCUIElement, above button: XCUIElement) {
    for _ in 0..<5 where text.frame.maxY > button.frame.minY { app.swipeUp() }
    XCTAssertLessThanOrEqual(text.frame.maxY, button.frame.minY)
    button.assertHittable()
  }

  private func keepScreenshot(_ name: String) {
    let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    shot.name = name
    shot.lifetime = .keepAlways
    add(shot)
  }

  private func arrivalTitle(_ label: String) -> XCUIElement {
    app.staticTexts.matching(NSPredicate(
      format: "identifier == %@ AND label == %@", "scan.arrival.title", label)).firstMatch
  }

  private func reachRecording(extraArguments: [String] = []) {
    app.launchArguments = ["-beid-ui-test", "-beid-threshold-override", "1"] + extraArguments
    app.launchBeid()
    app.buttons["Continue"].tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 5))
    app.buttons["home.demo.join"].tap()
    XCTAssertTrue(app.buttons["Simulate Signal Lost"].waitForExistence(timeout: 30))
  }
}

/// Narrow raster/frame evidence for the sensing surfaces on the approved portrait phone.
/// Initial checks never scroll. Post-scroll checks retain their own initial evidence.
enum SensingVisualOracle {
  static let savedCaption = "DONE · YOU CAN CLOSE THE APP"
  /// The guidance title once the session's Record is stored. The sentence below
  /// it, `guidance`, is the same before and after.
  static let recordCreatedGuidanceTitle = "You can stop or keep sensing."
  private static let guidance = "Keep the app open nearby to help devices observe each other and keep signed records."

  static func assertInitialMetrics(
    in app: XCUIApplication, test: XCTestCase, name: String,
    expected: (heard: String, elapsed: String)? = nil, screenshot: XCUIScreenshot? = nil,
    includeStatusAndBars: Bool = false,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    // Capture before querying/touching the metrics; no scroll-to-hittable or element screenshot.
    let image = screenshot ?? XCUIScreen.main.screenshot()
    attach(image, named: "\(name)-initial-viewport", to: test)
    let window = app.windows.firstMatch.frame
    let singular = expected.map { $0.heard == "1" } ?? app.staticTexts["DEVICE HEARD"].exists
    let labels = [singular ? "DEVICE HEARD" : "DEVICES HEARD", "ELAPSED"]
    let scrolls = scrollViews(in: app, holding: labels[0], window: window).map(\.frame)
    let viewport = unobscuredRect(in: app, scrolls: scrolls, window: window)
    let texts = app.staticTexts.allElementsBoundByIndex
    var frames: [String: Any] = [:]
    var resolved: [CGRect] = []
    var setupErrors: [String] = []
    for (index, label) in labels.enumerated() {
      let matches = texts.filter { $0.label == label }
      frames[label] = matches.map { rect($0.frame) }
      guard matches.count == 1, let element = matches.first, usable(element.frame) else {
        setupErrors.append("Missing, empty or ambiguous label: \(label)")
        continue
      }
      let labelFrame = element.frame
      let literal = index == 0 ? expected?.heard : expected?.elapsed
      let pattern = index == 0 ? "^[0-9]+$" : "^[0-9]+:[0-5][0-9]$"
      let values = texts.filter {
        let frame = $0.frame
        return (literal == nil || $0.label == literal)
          && $0.label.range(of: pattern, options: .regularExpression) != nil
          && usable(frame) && abs(frame.minX - labelFrame.minX) <= labelFrame.height
          && frame.maxY <= labelFrame.minY + 1
          && labelFrame.minY - frame.maxY <= labelFrame.height * 2
      }
      frames["\(label) value"] = values.map { ["text": $0.label, "frame": rect($0.frame)] }
      guard values.count == 1, let value = values.first else {
        setupErrors.append("Missing or ambiguous value in \(label) column")
        continue
      }
      resolved += [value.frame, labelFrame]
    }
    if includeStatusAndBars {
      let session = app.scrollViews["scan.sensing-session"]
      let status = session.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "Sensing")).firstMatch
      // The six slots and their time labels form one accessibility element.
      let bars = session.descendants(matching: .any)["sensing.window-bars"]
      for (name, element) in [("status", status), ("window bars", bars)] {
        guard element.exists, usable(element.frame) else {
          setupErrors.append("Missing or empty \(name)")
          continue
        }
        frames[name] = rect(element.frame)
        resolved.append(element.frame)
      }
    }
    if !usable(window) || window.width >= window.height || scrolls.count != 1 || !usable(viewport) {
      setupErrors.append("Expected one nonempty portrait window/scroll viewport")
    }
    attachJSON([
      "phase": "initial-before-any-scroll", "window": rect(window), "scrolls": scrolls.map(rect),
      "unobscured": rect(viewport), "metrics": frames, "setup_errors": setupErrors,
      "obstructions": (app.navigationBars.allElementsBoundByIndex + app.tabBars.allElementsBoundByIndex
        + [app.buttons["scan.stop-sensing"], app.buttons["Simulate Signal Lost"]])
        .filter(\.exists).map { ["label": $0.label, "frame": rect($0.frame)] },
      "raster_review": "PARENT_REVIEW_REQUIRED; no automatic text recognition"
    ], named: "\(name)-initial-frames", to: test)
    guard setupErrors.isEmpty, resolved.count == (includeStatusAndBars ? 6 : 4) else {
      XCTFail("SETUP_FAILURE: \(setupErrors.joined(separator: "; "))", file: file, line: line)
      return
    }
    for (index, frame) in resolved.enumerated() {
      XCTAssertTrue(shows(frame, in: viewport, of: scrolls, margin: 1),
                    "VISUAL_LAYOUT: metric \(index) full frame \(frame) outside unobscured \(viewport)", file: file, line: line)
    }
  }

  static func assertSavedCaption(
    in app: XCUIApplication, test: XCTestCase, name: String,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    attach(XCUIScreen.main.screenshot(), named: "\(name)-initial-before-caption-scroll", to: test)
    let matches = app.staticTexts.matching(NSPredicate(format: "label == %@", savedCaption))
    guard matches.count == 1 else {
      XCTFail("SETUP_FAILURE: saved caption identity is missing/ambiguous", file: file, line: line)
      return
    }
    let caption = matches.element(boundBy: 0)
    guard let (viewport, _) = scrollFullyIntoView(caption, in: app, test: test, name: name, flush: false) else {
      XCTFail("SETUP_FAILURE: complete saved-caption crop remains occluded after bounded scroll", file: file, line: line)
      return
    }
    let image = XCUIScreen.main.screenshot()
    attach(image, named: "\(name)-post-scroll-caption", to: test)
    guard let pixels = Pixels(image, window: app.windows.firstMatch.frame),
          let sample = pixels.captionSample(frame: caption.frame, viewport: viewport) else {
      XCTFail("SETUP_FAILURE: invalid sRGB crop or no clear tile background", file: file, line: line)
      return
    }
    if let crop = image.image.cgImage?.cropping(to: sample.crop) {
      let attachment = XCTAttachment(image: UIImage(cgImage: crop))
      attachment.name = "\(name)-post-scroll-caption-crop"
      attachment.lifetime = .keepAlways
      test.add(attachment)
    }
    attachJSON([
      "phase": "caption-after-explicit-bounded-scroll", "caption": savedCaption,
      "caption_frame": rect(caption.frame), "unobscured": rect(viewport), "pixel_crop": rect(sample.crop),
      "background_luminance": sample.background, "foreground_luminance": sample.foreground,
      "contrast": sample.contrast, "bright_counts_by_six_text_bands": sample.brightCounts,
      "minimum_bright_per_band": sample.minimumBright, "raster_review": "PARENT_REVIEW_REQUIRED"
    ], named: "\(name)-caption-pixels", to: test)
    XCTAssertGreaterThanOrEqual(sample.foreground, 0.8, "VISUAL_CAPTION: glyph core is not light on ink", file: file, line: line)
    XCTAssertGreaterThan(sample.foreground, sample.background, "VISUAL_CAPTION: wrong foreground polarity", file: file, line: line)
    XCTAssertGreaterThanOrEqual(sample.contrast, 4.5, "VISUAL_CAPTION: actual glyph/tile contrast below 4.5:1", file: file, line: line)
    XCTAssertTrue(sample.brightCounts.allSatisfy { $0 >= sample.minimumBright },
                  "VISUAL_CAPTION: insufficient bright glyph cores across text bands", file: file, line: line)
  }

  static func assertPostScrollGuidance(
    in app: XCUIApplication, test: XCTestCase, name: String, title: String? = nil
  ) {
    attach(XCUIScreen.main.screenshot(), named: "\(name)-guidance-initial-before-scroll", to: test)
    let matches = app.staticTexts.matching(NSPredicate(format: "label == %@", guidance))
    guard matches.count == 1,
          let (viewport, scrolls) = scrollFullyIntoView(matches.element(boundBy: 0), in: app, test: test, name: name) else {
      XCTFail("POST_SCROLL_VISIBILITY: complete guidance not reachable with bounded scroll")
      return
    }
    let frame = matches.element(boundBy: 0).frame
    attach(XCUIScreen.main.screenshot(), named: "\(name)-post-scroll-guidance", to: test)
    attachJSON(["phase": "post-scroll-only", "guidance": rect(frame), "unobscured": rect(viewport)],
               named: "\(name)-post-scroll-guidance-frames", to: test)
    XCTAssertTrue(shows(frame, in: viewport, of: scrolls, margin: 1), "POST_SCROLL_VISIBILITY: guidance clipped")
    if let title {
      XCTAssertTrue(app.staticTexts[title].exists, "POST_SCROLL_VISIBILITY: guidance title missing")
    }
    XCTAssertTrue(app.buttons["scan.stop-sensing"].isHittable)
    XCTAssertTrue(app.navigationBars.buttons.firstMatch.isHittable)
  }

  private static func scrollFullyIntoView(
    _ element: XCUIElement, in app: XCUIApplication, test: XCTestCase, name: String, flush: Bool = true
  ) -> (viewport: CGRect, scrolls: [CGRect])? {
    for attempt in 0...5 {
      let window = app.windows.firstMatch.frame
      let owners = scrollViews(in: app, holding: element.label, window: window)
      let scrolls = owners.map(\.frame)
      let viewport = unobscuredRect(in: app, scrolls: scrolls, window: window)
      let frame = element.frame
      attachJSON(["attempt": attempt, "element": rect(frame), "unobscured": rect(viewport)],
                 named: "\(name)-explicit-scroll-\(attempt)", to: test)
      guard scrolls.count == 1, usable(viewport), usable(frame) else { return nil }
      if shows(frame, in: viewport, of: scrolls, margin: 4, flush: flush) { return (viewport, scrolls) }
      if attempt < 5 { owners[0].swipeUp() }
    }
    return nil
  }

  /// The visible scroll views, which must be exactly one on an iPhone. The wide Sensing card on an iPad has
  /// two of its own, so with more than one there, only those that hold the checked text count.
  private static func scrollViews(in app: XCUIApplication, holding label: String, window: CGRect) -> [XCUIElement] {
    let all = app.scrollViews.allElementsBoundByIndex.filter { usable($0.frame.intersection(window)) }
    guard UIDevice.current.userInterfaceIdiom == .pad, all.count > 1 else { return all }
    return app.scrollViews.containing(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex
      .filter { usable($0.frame.intersection(window)) }
  }

  /// Whether the full frame is in the viewport with a margin on every side. On an iPad the text of a pane
  /// touches the edge of the pane's own scroll view, where nothing hides it. There the margin is asked for
  /// only at the top and bottom, and only where a bar or a button covers the scroll view.
  /// `flush: false` asks for the margin everywhere, for a caller that reads the pixels around the frame.
  private static func shows(
    _ frame: CGRect, in viewport: CGRect, of scrolls: [CGRect], margin: CGFloat, flush: Bool = true
  ) -> Bool {
    if viewport.insetBy(dx: margin, dy: margin).contains(frame) { return true }
    guard flush, UIDevice.current.userInterfaceIdiom == .pad, let scroll = scrolls.first else { return false }
    let top = viewport.minY > scroll.minY ? margin : 0
    let bottom = viewport.maxY < scroll.maxY ? margin : 0
    return viewport.contains(frame) && frame.minY >= viewport.minY + top && frame.maxY <= viewport.maxY - bottom
  }

  private static func unobscuredRect(in app: XCUIApplication, scrolls: [CGRect], window: CGRect) -> CGRect {
    guard scrolls.count == 1 else { return .zero }
    var result = scrolls[0].intersection(window)
    for bar in app.navigationBars.allElementsBoundByIndex where usable(bar.frame.intersection(result)) {
      result.origin.y = max(result.minY, bar.frame.maxY)
      result.size.height = max(0, scrolls[0].intersection(window).maxY - result.minY)
    }
    let obstacles = [app.buttons["scan.stop-sensing"], app.buttons["Simulate Signal Lost"]]
      + app.tabBars.allElementsBoundByIndex
    for obstacle in obstacles where obstacle.exists && usable(obstacle.frame.intersection(result)) {
      result.size.height = max(0, obstacle.frame.minY - result.minY)
    }
    return result
  }

  private static func usable(_ frame: CGRect) -> Bool {
    !frame.isNull && !frame.isInfinite && frame.width > 0 && frame.height > 0
  }

  private static func rect(_ frame: CGRect) -> [String: CGFloat] {
    ["x": frame.origin.x, "y": frame.origin.y, "width": frame.width, "height": frame.height]
  }

  private static func attach(_ image: XCUIScreenshot, named name: String, to test: XCTestCase) {
    let attachment = XCTAttachment(screenshot: image)
    attachment.name = name
    attachment.lifetime = .keepAlways
    test.add(attachment)
  }

  private static func attachJSON(_ value: [String: Any], named name: String, to test: XCTestCase) {
    guard let data = try? JSONSerialization.data(withJSONObject: value, options: [.prettyPrinted, .sortedKeys]) else {
      XCTFail("SETUP_FAILURE: frame/pixel evidence is not valid JSON")
      return
    }
    let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
    attachment.name = name
    attachment.lifetime = .keepAlways
    test.add(attachment)
  }

  static func assertOpeningMark(
    _ screenshot: XCUIScreenshot, window: CGRect, below top: CGFloat, above bottom: CGFloat,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    guard let pixels = Pixels(screenshot, window: window) else {
      return XCTFail("Missing portrait screen pixels", file: file, line: line)
    }
    // Stay clear of both the text and the button. Even the smallest field
    // draws this device with a white disc more than 20 points across.
    XCTAssertTrue(pixels.hasCenterMark(below: top + 4, above: bottom - 4),
                  "The waiting picture must fit above Stop", file: file, line: line)
  }

  /// Same sRGB CGContext decoding technique as SingleAppearanceUITests; no appearance driver or sleeps.
  private struct Pixels {
    let width: Int
    let height: Int
    let window: CGRect
    let bytes: [UInt8]

    init?(_ screenshot: XCUIScreenshot, window: CGRect) {
      guard usable(window), window.width < window.height, let image = screenshot.image.cgImage,
            let colorSpace = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
      let pixelWidth = image.width, pixelHeight = image.height
      guard abs(CGFloat(pixelHeight) / CGFloat(pixelWidth) - window.height / window.width) < 0.01 else { return nil }
      var storage = [UInt8](repeating: 0, count: pixelWidth * pixelHeight * 4)
      let drawn = storage.withUnsafeMutableBytes { buffer -> Bool in
        guard let context = CGContext(data: buffer.baseAddress, width: pixelWidth, height: pixelHeight,
                                      bitsPerComponent: 8, bytesPerRow: pixelWidth * 4, space: colorSpace,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
        context.draw(image, in: CGRect(x: 0, y: 0, width: pixelWidth, height: pixelHeight))
        return true
      }
      guard drawn else { return nil }
      width = pixelWidth; height = pixelHeight; self.window = window; bytes = storage
    }

    struct Sample {
      let crop: CGRect
      let background: Double
      let foreground: Double
      let contrast: Double
      let brightCounts: [Int]
      let minimumBright: Int
    }

    func captionSample(frame: CGRect, viewport: CGRect) -> Sample? {
      guard viewport.insetBy(dx: 4, dy: 4).contains(frame) else { return nil }
      let scale = CGFloat(width) / window.width
      let crop = CGRect(x: (frame.minX - window.minX) * scale, y: (frame.minY - window.minY) * scale,
                        width: frame.width * scale, height: frame.height * scale).integral
      let bounds = CGRect(x: 0, y: 0, width: width, height: height)
      guard bounds.contains(crop.insetBy(dx: -4 * scale, dy: -4 * scale)), crop.width >= 6 else { return nil }
      var background: [Double] = []
      for x in Int(crop.minX)..<Int(crop.maxX) {
        for y in [Int(crop.minY - 3 * scale), Int(crop.maxY + 3 * scale)] { background.append(luminance(x, y)) }
      }
      background.sort()
      guard let low = background.first, let high = background.last, high - low < 0.05 else { return nil }
      let tile = background[background.count / 2]
      var foreground: [Double] = []
      var bands = [Int](repeating: 0, count: 6)
      for y in Int(crop.minY)..<Int(crop.maxY) {
        for x in Int(crop.minX)..<Int(crop.maxX) {
          let light = luminance(x, y)
          foreground.append(light)
          if light >= 0.8 { bands[min(5, (x - Int(crop.minX)) * 6 / Int(crop.width))] += 1 }
        }
      }
      foreground.sort()
      guard !foreground.isEmpty else { return nil }
      let core = foreground[min(foreground.count - 1, foreground.count * 95 / 100)]
      return Sample(crop: crop, background: tile, foreground: core, contrast: (core + 0.05) / (tile + 0.05),
                    brightCounts: bands, minimumBright: max(6, Int(crop.width * crop.height / 6 * 0.005)))
    }

    func hasCenterMark(below top: CGFloat, above bottom: CGFloat) -> Bool {
      let scale = CGFloat(width) / window.width
      let first = max(0, Int((top - window.minY) * scale))
      let last = min(height, Int((bottom - window.minY) * scale))
      guard last > first else { return false }
      let offset = Int(4 * scale)
      let bright = (first..<last).filter { y in
        luminance(width / 2 - offset, y) >= 0.8 && luminance(width / 2 + offset, y) >= 0.8
      }
      return bright.count >= Int(12 * scale)
    }

    private func luminance(_ x: Int, _ y: Int) -> Double {
      let offset = (y * width + x) * 4
      func linear(_ value: UInt8) -> Double {
        let component = Double(value) / 255
        return component <= 0.04045 ? component / 12.92 : pow((component + 0.055) / 1.055, 2.4)
      }
      return 0.2126 * linear(bytes[offset]) + 0.7152 * linear(bytes[offset + 1]) + 0.0722 * linear(bytes[offset + 2])
    }
  }
}
