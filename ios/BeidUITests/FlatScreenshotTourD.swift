// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest

/// Account states for the Flat 2b Figma comparison. Each attachment includes
/// the full device screenshot so the PM can compare it with its named frame.
final class FlatScreenshotTourD: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testAccountAtBothSizes() {
    for largest in [false, true] {
      openAccount(extraArguments: ["-beid-diagnostics-receiver-fixture"] + (largest
        ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        : []))
      app.navigationBars["Account"].staticTexts["Account"].assertExists()
      app.staticTexts["account.version.value"].assertExists()
      let diagnostics = app.buttons["diagnostics.details"]
      let accountList = app.collectionViews.firstMatch
      for _ in 0..<10 where !diagnostics.isHittable { accountList.swipeUp() }
      diagnostics.assertHittable()
      XCTAssertTrue(diagnostics.label.contains("Share diagnostics"))
      XCTAssertTrue(diagnostics.label.contains("Off"))
      attachScreenshot(largest ? "account-AX5" : "account-standard")
      app.terminate()
    }
  }

  func testAccountDiagnosticsDisclosureAndSwitchAtBothSizes() {
    for largest in [false, true] {
      openAccount(extraArguments: ["-beid-diagnostics-receiver-fixture"] + (largest
        ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        : []))
      let details = app.buttons["diagnostics.details"]
      let accountList = app.collectionViews.firstMatch
      for _ in 0..<10 where !details.isHittable { accountList.swipeUp() }
      details.assertHittable()
      details.tap()

      let diagnosticsList = app.collectionViews.firstMatch
      app.navigationBars["Share diagnostics"].assertExists()
      let disclosure = app.staticTexts["account.diagnostics.disclosure"]
      // At AX5 the first paragraph alone can fill the sheet.
      for _ in 0..<3 where !disclosure.exists { diagnosticsList.swipeUp(velocity: .slow) }
      disclosure.assertExists()
      XCTAssertEqual(
        disclosure.label,
        "Reports include an ID that changes hourly, your device model and software versions, Bluetooth activity, and actions such as joining an event or tapping Stop. They also include nearby beid devices, even Android devices and devices with sharing off."
      )
      attachScreenshot(largest ? "account-diagnostics-AX5" : "account-diagnostics-standard")

      // The list creates the switch row as it approaches the viewport.
      let toggle = app.switches["account.diagnostics.toggle"]
      // At AX5 ten full swipes on a phone still leave two paragraphs to read.
      let swipeLimit = largest ? 32 : 10
      for _ in 0..<swipeLimit where !toggle.exists || !toggle.isHittable {
        diagnosticsList.swipeUp(velocity: .fast)
      }
      toggle.assertHittable()
      XCTAssertEqual(toggle.label, "Share diagnostics")
      XCTAssertEqual(toggle.value as? String, "0")
      attachScreenshot(largest ? "account-diagnostics-toggle-AX5" : "account-diagnostics-toggle-standard")
      app.terminate()
    }
  }

  func testAccountNavigationBarShowsTitleAndCloseDismisses() {
    openAccount()
    let bar = app.navigationBars["Account"]
    XCTAssertTrue(bar.waitForExistence(timeout: 5))
    XCTAssertTrue(bar.staticTexts["Account"].exists)
    let close = bar.buttons["Close"]
    close.assertHittable()
    assertCloseHitTarget()
    attachScreenshot("account-navigation-bar")
    close.tap()
    XCTAssertTrue(bar.waitForNonExistence(timeout: 5))
    app.buttons["home.account"].assertHittable()
  }

  func testAccountHidesTrialEnrollmentWhenUploadIsUnavailable() {
    openAccount()
    XCTAssertFalse(app.buttons["diagnostics.details"].exists)
    XCTAssertFalse(app.staticTexts["account.diagnostics.disclosure"].exists)
    XCTAssertFalse(app.switches["account.diagnostics.toggle"].exists)
    XCTAssertFalse(app.descendants(matching: .any)["account.diagnostics.trial-code"].exists)
    XCTAssertFalse(app.buttons["account.diagnostics.enable"].exists)
    XCTAssertFalse(app.buttons["account.diagnostics.revoke"].exists)
  }

  private func assertNativeBackToAccount(accountBar: XCUIElement, originalFrame: CGRect) {
    let bar = app.navigationBars["Organizer tools"]
    XCTAssertTrue(bar.staticTexts["Organizer tools"].exists)
    XCTAssertFalse(app.staticTexts["Organizer"].exists, "The navigation title is the page title")
    XCTAssertEqual(bar.frame.minY, originalFrame.minY, accuracy: 1)
    XCTAssertEqual(bar.frame.width, originalFrame.width, accuracy: 1)
    XCTAssertFalse(bar.buttons["Done"].exists)
    let back = bar.buttons.firstMatch
    back.assertHittable()
    attachScreenshot("account-organizer-native-back")
    back.tap()
    accountBar.buttons["Close"].assertHittable()
    XCTAssertTrue(accountBar.staticTexts["Account"].exists)
    app.buttons["Organizer tools"].assertHittable()
  }

  func testAccountKeepsAboutSensingAndMovesOrganizerToolsLast() {
    openAccount()
    let list = app.collectionViews.firstMatch
    XCTAssertFalse(app.buttons["Past events"].exists)
    XCTAssertFalse(app.buttons["Join event"].exists)
    let about = app.buttons["account.aboutSensing"]
    for _ in 0..<5 where !about.isHittable { list.swipeUp() }
    about.assertHittable()
    about.tap()
    let aboutBar = app.navigationBars["About sensing"]
    XCTAssertTrue(aboutBar.waitForExistence(timeout: 5))
    XCTAssertFalse(aboutBar.buttons["Close"].exists)
    aboutBar.buttons.firstMatch.tap()
    let organizer = app.buttons["Organizer tools"]
    revealOrganizer()
    XCTAssertFalse(app.buttons["Past events"].exists)
    XCTAssertFalse(app.buttons["Join event"].exists)
    XCTAssertGreaterThanOrEqual(organizer.frame.minY, app.buttons["account.support.share"].frame.maxY)
    app.navigationBars["Account"].buttons["Close"].assertHittable()
  }

  func testAccountSheetKeepsItsHeightWhenOpeningOrganizerTools() throws {
    openAccount()
    let accountBar = app.navigationBars["Account"]
    XCTAssertTrue(accountBar.waitForExistence(timeout: 5))
    accountBar.buttons["Close"].assertHittable()
    let originalFrame = accountBar.frame
    let window = app.windows.firstMatch
    let viewport = window.frame
    let accountSheet = try accountSheetFrame(in: window)
    let geometryTolerance: CGFloat = 1

    if app.hasRegularWidthLayout {
      XCTAssertTrue(viewport.contains(accountSheet), "The form sheet must fit the app window")
      XCTAssertLessThan(accountSheet.width, viewport.width, "The form sheet must be inset horizontally")
      XCTAssertLessThan(accountSheet.height, viewport.height, "The form sheet must be inset vertically")
      XCTAssertEqual(accountSheet.midX, viewport.midX, accuracy: geometryTolerance)
      XCTAssertEqual(accountSheet.midY, viewport.midY, accuracy: geometryTolerance)
    } else {
      XCTAssertLessThan(accountBar.frame.minY, viewport.minY + viewport.height / 4,
                        "Account should open at full height in a compact window")
    }

    let organizer = app.buttons["Organizer tools"]
    revealOrganizer()
    organizer.tap()
    app.buttons["organizer.venueBroadcast"].assertHittable()
    app.navigationBars["Organizer tools"].assertExists()
    let organizerSheet = try accountSheetFrame(in: window)
    XCTAssertEqual(organizerSheet.minY, accountSheet.minY, accuracy: geometryTolerance,
                   "Pushing Organizer tools must preserve the sheet top")
    XCTAssertEqual(organizerSheet.height, accountSheet.height, accuracy: geometryTolerance,
                   "Pushing Organizer tools must preserve the sheet height")

    let geometry = XCTAttachment(string: """
      Window: \(viewport)
      Account: \(accountSheet)
      Organizer tools: \(organizerSheet)
      """)
    geometry.name = "Account sheet frames"
    geometry.lifetime = .keepAlways
    add(geometry)

    assertNativeBackToAccount(accountBar: accountBar, originalFrame: originalFrame)
  }

  func testAccountRemovesWalletRowsEvenWithLegacyConnectedFixture() {
    openAccount()
    attachScreenshot("10")
    assertCloseHitTarget()

    XCTAssertTrue(app.descendants(matching: .any)["account.bluetooth.status"].exists)
    let list = app.collectionViews.firstMatch
    let privacy = app.descendants(matching: .any)["account.privacy-policy"]
    var sawPrivacy = false
    for _ in 0..<5 {
      for label in ["Copy address", "Copied address", "Disconnect wallet", "Disconnect", "Keep connected"] {
        XCTAssertFalse(app.buttons[label].exists, label)
      }
      XCTAssertFalse(app.staticTexts["Disconnect wallet?"].exists)
      XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "0x7aF3")).firstMatch.exists)
      sawPrivacy = sawPrivacy || privacy.isHittable
      if app.buttons["account.support.share"].isHittable { break }
      list.swipeUp()
    }
    XCTAssertTrue(sawPrivacy)
    app.buttons["account.support.share"].assertHittable()
    revealOrganizer()
    assertMinimumHitTarget(app.buttons["Organizer tools"])
    app.navigationBars["Account"].buttons["Close"].assertHittable()
  }

  func testShot_12_ReportDetail() {
    app.launchArguments = ["-beid-ui-test", "-beid-event-detail-frame-08"]
    app.launchBeid()
    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 5))
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 5))
    allowBluetooth.tap()

    app.openRecordsByEvent()
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    XCTAssertTrue(event.waitForExistence(timeout: 5))
    event.tap()
    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(in: app)
    session.tap()
    app.staticTexts["observation-detail.title"].assertExists()
    let report = app.buttons["observation-detail.unassigned-report.00000000-0000-4000-8000-000000000639"]
    for _ in 0..<5 where !report.isHittable { app.swipeUp() }
    XCTAssertTrue(report.waitForExistence(timeout: 5))
    XCTAssertTrue(report.isHittable)
    report.tap()

    let heading = app.staticTexts["report-detail.heading"]
    _ = heading.waitForExistence(timeout: 5)
    attachScreenshot("12")
    XCTAssertEqual(heading.label, "Report #1")
    XCTAssertTrue(app.staticTexts["report-detail.status"].label.contains("PREPARED ON THIS DEVICE"))
    XCTAssertTrue(app.descendants(matching: .any)["report-detail.delivery"].label.contains("NOT SENT"))
    XCTAssertFalse(app.staticTexts.matching(
      NSPredicate(format: "label CONTAINS[c] %@", "verified")
    ).firstMatch.exists)
  }

  func testShot_10c_BluetoothOff() {
    openAccount(extraArguments: ["-beid-account-bluetooth-off-fixture"])
    let bluetoothStatus = app.buttons["account.bluetooth.status"]
    bluetoothStatus.assertHittable()
    attachScreenshot("10c")
    XCTAssertEqual(bluetoothStatus.label, "Open Bluetooth Settings")
    assertCloseHitTarget()
    assertMinimumHitTarget(bluetoothStatus)
  }

  /// The launch uses its own empty pack file (`OrganizerToolsObjects.storeURL`),
  /// so a pack an earlier test or run stored is not read here: this frame does
  /// not depend on an erased Simulator or on test order.
  func testShot_14_OrganizerTools() {
    openOrganizer()
    let route = app.buttons["organizer.venueBroadcast"]
    _ = route.waitForExistence(timeout: 5)
    attachScreenshot("14")
    assertMinimumHitTarget(route)
    XCTAssertEqual(route.value as? String, "Not broadcasting")

    // beid#702: the Saved pack area, and no trace of a key screen (14c).
    let heading = app.staticTexts["organizer.savedPack.heading"]
    XCTAssertTrue(heading.exists, "the Saved pack heading must be on 14")
    XCTAssertEqual(heading.label.uppercased(), "SAVED PACK")
    let status = app.staticTexts["organizer.savedPack.status"]
    XCTAssertTrue(status.exists)
    XCTAssertEqual(status.label.uppercased(), "NO SAVED PACK")
    XCTAssertFalse(app.staticTexts["organizer.savedPack.source"].exists, "a row with no value is not drawn")
    XCTAssertFalse(app.staticTexts["organizer.savedPack.storedAt"].exists, "a row with no value is not drawn")
    XCTAssertFalse(app.staticTexts["organizer.savedPack.note"].exists)
    assertNoKeyScreen()
  }

  func testShot_14_OrganizerTools_SavedPack() {
    openOrganizer(extraArguments: ["-beid-organizer-frame", "14-saved"])
    let status = app.staticTexts["organizer.savedPack.status"]
    _ = status.waitForExistence(timeout: 5)
    attachScreenshot("14-saved")
    XCTAssertTrue(status.exists, "the STATUS value must be on 14")
    XCTAssertEqual(status.label.uppercased(), "SAVED ON THIS DEVICE")
    XCTAssertEqual(app.staticTexts["organizer.savedPack.source"].label, "link, bundle from organizer.eth")
    XCTAssertTrue(app.staticTexts["organizer.savedPack.storedAt"].exists)
    XCTAssertEqual(
      app.staticTexts["organizer.savedPack.note"].label,
      "A saved pack is checked again every time it is loaded."
    )
    XCTAssertEqual(app.buttons["organizer.venueBroadcast"].value as? String, "Not broadcasting")
    assertNoKeyScreen()
  }

  func testShot_14_OrganizerTools_NotSaved() {
    openOrganizer(extraArguments: ["-beid-organizer-frame", "14-not-saved"])
    let status = app.staticTexts["organizer.savedPack.status"]
    _ = status.waitForExistence(timeout: 5)
    attachScreenshot("14-not-saved")
    XCTAssertTrue(status.exists, "the STATUS value must be on 14")
    XCTAssertEqual(status.label.uppercased(), "NOT SAVED")
    XCTAssertEqual(app.staticTexts["organizer.savedPack.source"].label, "link, bundle from organizer.eth")
    XCTAssertFalse(app.staticTexts["organizer.savedPack.storedAt"].exists, "an unsaved pack has no saved time")
    XCTAssertEqual(
      app.staticTexts["organizer.savedPack.note"].label,
      "This pack could not be saved. It stays on this device only until the app closes."
    )
    assertNoKeyScreen()
  }

  /// 14c is not built (beid#702): 14 has no text field, no key wording and no
  /// control inside the Saved pack area.
  private func assertNoKeyScreen() {
    XCTAssertEqual(app.textFields.count, 0)
    XCTAssertEqual(app.textViews.count, 0)
    for wording in ["Venue key", "Save key", "Remove key", "vk_"] {
      let match = app.descendants(matching: .any)
        .matching(NSPredicate(format: "label CONTAINS[c] %@", wording)).firstMatch
      XCTAssertFalse(match.exists, "14 must not show \"\(wording)\"")
    }
    for identifier in ["organizer.savedPack", "organizer.savedPack.status", "organizer.savedPack.source"] {
      XCTAssertFalse(app.buttons[identifier].exists, "\(identifier) must not be a control")
    }
  }

  func testVenueBroadcastQRFirstShowsRegistrarAndTwoTimingRows() {
    openVenue(frame: "14b")
    let bar = app.navigationBars["Venue broadcast"]
    bar.staticTexts["Venue broadcast"].assertExists()
    XCTAssertFalse(app.staticTexts["Venue\nbroadcast"].exists, "The navigation title is the page title")
    let back = bar.buttons.firstMatch
    back.assertHittable()
    attachScreenshot("venue-broadcast-navigation-bar")
    let scan = app.buttons["Scan QR code"]
    let paste = app.buttons["venue.showLink"]
    XCTAssertFalse(app.descendants(matching: .any)["Venue link"].exists)
    XCTAssertTrue(app.staticTexts["venue.registrar"].exists)
    let until = app.staticTexts["venue.until"]
    let remaining = app.staticTexts["venue.remaining"]
    XCTAssertTrue(until.exists)
    XCTAssertTrue(remaining.exists)
    XCTAssertLessThan(until.frame.maxY, remaining.frame.minY)
    XCTAssertLessThan(remaining.frame.maxY, scan.frame.minY, "The current permit comes before replacement controls")
    XCTAssertEqual(until.value as? String, "THU 10/15 18:00 JST")
    XCTAssertLessThan(scan.frame.maxY, paste.frame.minY)
    scan.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
    paste.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
    paste.tap()
    XCTAssertTrue(app.descendants(matching: .any)["Venue link"].exists)
    back.tap()
    app.navigationBars["Organizer tools"].assertExists()
  }

  func testOrganizerAndVenueTitlesAtLargestTextSize() {
    openAccount(extraArguments: [
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
    ])
    openOrganizerAtLargestTextSize()
    let organizerBar = app.navigationBars["Organizer tools"]
    organizerBar.staticTexts["Organizer tools"].assertExists()
    attachScreenshot("organizer-ax5")

    let venue = app.buttons["organizer.venueBroadcast"]
    venue.scrollToHittable(in: app)
    venue.tap()
    let venueBar = app.navigationBars["Venue broadcast"]
    venueBar.staticTexts["Venue broadcast"].assertExists()
    attachVenueHierarchy("venue-broadcast-ax5")
    venueBar.buttons.firstMatch.tap()
    organizerBar.staticTexts["Organizer tools"].assertExists()
  }

  private func openOrganizerAtLargestTextSize() {
    let organizerRow = app.buttons["Organizer tools"]
    let list = app.collectionViews.firstMatch
    let accountBar = app.navigationBars["Account"]
    let footer = app.staticTexts["account.version.value"]
    for _ in 0..<8 where !organizerRow.isHittable { list.swipeUp() }
    organizerRow.assertExists()
    footer.assertExists()
    let listFrame = list.frame
    let top = accountBar.frame.maxY
    let viewport = CGRect(x: listFrame.minX, y: top, width: listFrame.width, height: footer.frame.minY - top)
    let listOrigin = list.coordinate(withNormalizedOffset: .zero)
    var visibleRow = organizerRow.frame.intersection(viewport)
    for _ in 0..<4 {
      if visibleRow.height >= 44 { break }
      let drag = listOrigin.withOffset(CGVector(dx: viewport.width / 2, dy: viewport.midY - listFrame.minY))
      let direction: CGFloat = organizerRow.frame.midY > viewport.midY ? -1 : 1
      let end = drag.withOffset(CGVector(dx: 0, dy: direction * min(100, viewport.height / 4)))
      drag.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.2)
      guard organizerRow.exists else {
        XCTFail("A short drag moved Organizer tools out of the Account list")
        return
      }
      visibleRow = organizerRow.frame.intersection(viewport)
    }
    guard visibleRow.height >= 44 else {
      XCTFail("Organizer tools must expose a tappable portion between the Account bar and footer")
      return
    }
    listOrigin.withOffset(CGVector(
      dx: visibleRow.midX - listFrame.minX,
      dy: visibleRow.midY - listFrame.minY
    )).tap()
  }

  func testSavedVenuePackChecksBeforeExplicitStartAndReturnsToSavedOnStop() throws {
    openOrganizer(extraArguments: ["-beid-venue-saved-flow"])
    app.buttons["organizer.venueBroadcast"].tap()

    let check = app.buttons["venue.checkSavedPack"]
    let start = app.buttons["Start broadcasting"]
    let stop = app.buttons["Stop broadcasting"]
    let event = app.staticTexts["Simulator Venue Event"]
    check.assertHittable()
    XCTAssertTrue(app.staticTexts["venue.savedPack.status"].exists)
    XCTAssertTrue(app.staticTexts["venue.savedPack.source"].exists)
    XCTAssertTrue(app.staticTexts["venue.savedPack.storedAt"].exists)
    XCTAssertFalse(event.exists)
    XCTAssertFalse(start.exists)
    XCTAssertFalse(stop.exists)

    check.tap()
    start.assertHittable()
    XCTAssertTrue(event.exists)
    XCTAssertFalse(stop.exists)
    try assertCheckedVenueOrder(event: event)
    assertVenueActionOnScreen(start, named: "Start broadcasting")
    attachVenueHierarchy("venue-ready-portrait")

    start.tap()
    // A wide window shows the broadcast on the whole screen (beid#1162).
    let fillsWindow = app.hasRegularWidthLayout
    if fillsWindow { app.staticTexts["venue.fullScreen.event"].assertHittable() }
    stop.assertHittable()
    XCTAssertFalse(start.exists)
    XCTAssertTrue(app.staticTexts["venue.broadcast.interruptionWarning"].exists)
    assertVenueBluetoothLabel("Asked to broadcast. Reception is unconfirmed.", inFullScreen: fillsWindow)
    assertVenueActionOnScreen(stop, named: "Stop broadcasting")
    attachVenueHierarchy("venue-requested-portrait")
    try assertStopAfterRotationIfSupported(stop: stop, event: event)
    stop.assertHittable()
    stop.tap()
    check.assertHittable()
    XCTAssertFalse(event.exists)
    XCTAssertFalse(stop.exists)

    app.navigationBars["Venue broadcast"].buttons.firstMatch.tap()
    app.navigationBars["Organizer tools"].assertExists()
    let shortcut = app.buttons["organizer.checkSavedPack"]
    shortcut.assertHittable()
    shortcut.tap()
    start.assertHittable()
    XCTAssertFalse(stop.exists)
  }

  func testVenuePrimaryActionAndReadingOrderAtLargestTextSize() throws {
    openAccount(extraArguments: [
      "-beid-venue-saved-flow",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
    ])
    openOrganizerAtLargestTextSize()
    let venue = app.buttons["organizer.venueBroadcast"]
    venue.scrollToHittable(in: app)
    venue.tap()
    let check = app.buttons["venue.checkSavedPack"]
    assertVenueActionOnScreen(check, named: "Check saved pack")
    check.tap()

    let start = app.buttons["Start broadcasting"]
    assertVenueActionOnScreen(start, named: "Start broadcasting")
    let event = app.staticTexts["Simulator Venue Event"]
    try assertCheckedVenueOrder(event: event)
    XCTAssertGreaterThan(event.frame.height, 30, "The fixture must use accessibility-size text")
    for identifier in ["venue.until", "venue.remaining"] {
      XCTAssertEqual(app.staticTexts[identifier].frame.minX, event.frame.minX, accuracy: 1,
                     "The value of \(identifier) uses the full column at accessibility sizes")
    }
    attachVenueHierarchy("venue-ready-ax5")
    start.tap()
    let stop = app.buttons["Stop broadcasting"]
    assertVenueActionOnScreen(stop, named: "Stop broadcasting")
    if app.hasRegularWidthLayout {
      // The technical details stay in the sheet (beid#1162).
      app.staticTexts["venue.fullScreen.event"].assertHittable()
      assertVenueActionOnScreen(stop, named: "Stop broadcasting")
      attachVenueHierarchy("venue-requested-ax5")
    } else {
      attachVenueHierarchy("venue-requested-ax5")
      let digest = app.staticTexts["venue.digest"]
      scrollVenueDetailsTo(digest, above: stop)
      XCTAssertEqual(digest.label, String(repeating: "b", count: 64))
      assertVenueActionOnScreen(stop, named: "Stop broadcasting")
      attachVenueHierarchy("venue-details-ax5")
    }
    stop.tap()
    assertVenueActionOnScreen(check, named: "Check saved pack")
  }

  func testVenueReportsWaitingAndFailedBluetoothStates() {
    for (argument, expectedLabel) in [
      ("-beid-venue-radio-waiting", "Waiting for Bluetooth."),
      ("-beid-venue-radio-failed", "Bluetooth failed."),
    ] {
      openOrganizer(extraArguments: ["-beid-venue-saved-flow", argument])
      app.buttons["organizer.venueBroadcast"].tap()
      app.buttons["venue.checkSavedPack"].tap()
      let start = app.buttons["Start broadcasting"]
      start.assertHittable()
      start.tap()
      // A start that fails stays in the sheet at every width.
      let fillsWindow = argument == "-beid-venue-radio-waiting" && app.hasRegularWidthLayout
      assertVenueBluetoothLabel(expectedLabel, inFullScreen: fillsWindow)
      let stop = app.buttons["Stop broadcasting"]
      if argument == "-beid-venue-radio-waiting" {
        assertVenueActionOnScreen(stop, named: "Stop broadcasting")
        attachVenueHierarchy("venue-bluetooth-waiting")
        stop.tap()
      } else {
        XCTAssertFalse(stop.exists)
        XCTAssertTrue(app.staticTexts["Broadcasting could not start."].exists)
        assertVenueActionOnScreen(app.buttons["venue.checkSavedPack"], named: "Check saved pack")
        attachVenueHierarchy("venue-bluetooth-failed")
      }
      app.terminate()
    }
  }

  private func scrollVenueDetailsTo(_ detail: XCUIElement, above action: XCUIElement) {
    detail.assertExists()
    let scrollFrame = venueContent.frame
    let visible = app.visibleScrollFrame(for: scrollFrame, ignoringBackgroundTabBar: true)
    // The ScrollView frame extends beneath the pinned action. Start each
    // gesture in the exposed content and check the detail fits there too.
    let bottom = min(visible.maxY, action.frame.minY)
    let height = bottom - visible.minY
    guard !visible.isEmpty, height > detail.frame.height else {
      XCTFail("Venue detail \(detail.frame) must fit in the \(height)-point area above the primary action")
      return
    }
    let viewport = CGRect(x: visible.minX, y: visible.minY, width: visible.width, height: height)
    let distance = max(0, detail.frame.maxY - viewport.maxY)
    let dragBudget = Int(ceil(distance / (viewport.height * 0.5))) + 1
    let origin = venueContent.coordinate(withNormalizedOffset: .zero)
    let start = origin.withOffset(CGVector(
      dx: viewport.midX - scrollFrame.minX,
      dy: viewport.minY + viewport.height * 0.85 - scrollFrame.minY
    ))
    for _ in 0..<dragBudget {
      let frame = detail.frame
      if viewport.contains(frame) { break }
      let distanceToReveal = frame.maxY - viewport.maxY
      let travel = min(viewport.height * 0.7, max(viewport.height * 0.2, distanceToReveal + viewport.height * 0.1))
      let end = start.withOffset(CGVector(dx: 0, dy: -travel))
      start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.1)
      XCTAssertLessThan(detail.frame.minY, frame.minY - 1, "Scrolling must move venue content above the pinned action")
    }
    XCTAssertTrue(viewport.contains(detail.frame), "Venue detail frame \(detail.frame) must fit in \(viewport)")
    detail.assertHittable()
  }

  private func assertVenueBluetoothLabel(
    _ expected: String, inFullScreen: Bool = false, file: StaticString = #filePath, line: UInt = #line
  ) {
    let radio = app.staticTexts[inFullScreen ? "venue.fullScreen.bluetooth" : "venue.bluetooth"]
    radio.assertExists(file: file, line: line)
    XCTAssertEqual(radio.label, expected, file: file, line: line)
  }

  private func assertCheckedVenueOrder(event: XCUIElement) throws {
    venueContent.assertExists()
    let until = app.staticTexts["venue.until"]
    let remaining = app.staticTexts["venue.remaining"]
    let bluetooth = app.staticTexts["venue.bluetooth"]
    let scan = app.buttons["Scan QR code"]
    let paste = app.buttons["venue.showLink"]
    let eventID = app.buttons["Copy event ID"]
    let registrar = app.staticTexts["venue.registrar"]
    let digest = app.staticTexts["venue.digest"]
    let ordered = [event, until, remaining, bluetooth, scan, paste, eventID, registrar, digest]
    func readingOrder(in node: any XCUIElementSnapshot) -> [String] {
      let name = node.identifier.isEmpty ? node.label : node.identifier
      return [name] + node.children.flatMap { readingOrder(in: $0) }
    }
    let names = try readingOrder(in: venueContent.snapshot())
    let indexes = try ordered.map { element in
      element.assertExists()
      let name = element.identifier.isEmpty ? element.label : element.identifier
      return try XCTUnwrap(names.firstIndex(of: name), "\(name) must be in the scroll view's accessibility tree")
    }
    XCTAssertEqual(indexes, indexes.sorted(), "Accessibility order must follow the single column")
    for (above, below) in zip(ordered, ordered.dropFirst()) {
      XCTAssertLessThanOrEqual(above.frame.maxY, below.frame.minY + 1, "\(above.label) must be above \(below.label)")
    }
    XCTAssertEqual(until.label, "Current broadcast permit ends")
    XCTAssertFalse((until.value as? String ?? "").isEmpty)
    XCTAssertEqual(remaining.label, "Time remaining")
    XCTAssertFalse((remaining.value as? String ?? "").isEmpty)
    XCTAssertEqual(scan.label, "Scan QR code")
    XCTAssertEqual(paste.label, "Or paste a link")
    XCTAssertEqual(eventID.label, "Copy event ID")
    XCTAssertEqual(eventID.value as? String, String(repeating: "a", count: 64))
  }

  private func assertStopAfterRotationIfSupported(stop: XCUIElement, event: XCUIElement) throws {
    guard UITestLayoutLimits.appCanBecomeWiderThanTall else { return }
    let window = app.windows.firstMatch
    guard window.frame.width >= 600 else { return }
    let initialOrientation = XCUIDevice.shared.orientation
    defer { XCUIDevice.shared.orientation = initialOrientation }
    XCUIDevice.shared.orientation = .landscapeLeft
    let landscape = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      window.frame.width > window.frame.height
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [landscape], timeout: 5), .completed)
    assertVenueActionOnScreen(stop, named: "Stop broadcasting")
    if app.hasRegularWidthLayout {
      app.staticTexts["venue.fullScreen.event"].assertHittable()
      app.staticTexts["venue.fullScreen.remaining"].assertHittable()
    } else {
      try assertCheckedVenueOrder(event: event)
    }
    attachVenueHierarchy("venue-requested-landscape")
  }

  private func assertVenueActionOnScreen(_ action: XCUIElement, named name: String) {
    action.assertHittable()
    XCTAssertTrue(action.isEnabled, name)
    XCTAssertEqual(action.label, name)
    XCTAssertTrue(app.windows.firstMatch.frame.contains(action.frame), "\(name) must be wholly on screen")
    assertMinimumHitTarget(action)
  }

  private func attachVenueHierarchy(_ name: String) {
    attachScreenshot(name)
    let hierarchy = XCTAttachment(string: app.debugDescription)
    hierarchy.name = "\(name)-accessibility-tree"
    hierarchy.lifetime = .keepAlways
    add(hierarchy)
  }

  private var venueContent: XCUIElement {
    app.scrollViews["venue.content"]
  }

  func testVenuePackRequiresStartBeforeBroadcasting() {
    openVenue(frame: "14b-ready")
    XCTAssertTrue(app.staticTexts["READY TO BROADCAST"].exists)
    XCTAssertTrue(app.staticTexts["ETH Tokyo 2026"].exists)
    XCTAssertTrue(app.staticTexts["venue.registrar"].exists)
    XCTAssertTrue(app.staticTexts["venue.digest"].exists)
    XCTAssertTrue(app.staticTexts["venue.until"].exists)
    let start = app.buttons["Start broadcasting"]
    XCTAssertTrue(start.isHittable)
    XCTAssertFalse(app.buttons["Stop broadcasting"].exists)
    start.tap()
    XCTAssertTrue(app.buttons["Stop broadcasting"].exists)
    XCTAssertFalse(app.buttons["Start broadcasting"].exists)
  }

  func testVenueOrganizerStatusRowsShowOnlyAvailableDeviceFacts() {
    openVenue(frame: "14b")
    for identifier in ["venue.digest", "venue.delivery", "venue.until", "venue.battery", "venue.bluetooth"] {
      XCTAssertTrue(app.staticTexts[identifier].exists, identifier)
    }
    // Label/Mono uppercases the visual text, while accessibility keeps the
    // localized sentence and the checked permit's actual hop count.
    XCTAssertEqual(app.staticTexts["venue.delivery"].label, "Direct · hop 0")
    XCTAssertTrue(app.staticTexts["venue.bluetooth"].label.uppercased().contains("ASKED TO BROADCAST"))
    attachScreenshot("14b")
    assertVenueControls()
    XCTAssertTrue(app.staticTexts["ETH Tokyo 2026"].exists)
  }

  func testVenueTimingRowsScrollFullyAboveStopAndRemainHittable() {
    openVenue(frame: "14b")
    let stop = app.buttons["Stop broadcasting"]
    let until = app.staticTexts["venue.until"]
    let remaining = app.staticTexts["venue.remaining"]

    stop.assertHittable()
    scrollVenueDetailsTo(remaining, above: stop)

    for row in [until, remaining] {
      XCTAssertTrue(row.isHittable, "\(row.identifier) must be hittable after scrolling")
      XCTAssertLessThanOrEqual(row.frame.maxY, stop.frame.minY,
                               "the full \(row.identifier) row must be above Stop")
    }
    XCTAssertLessThanOrEqual(until.frame.maxY, remaining.frame.minY,
                             "UNTIL must remain before REMAINING")
    attachScreenshot("14b-scrolled-until-remaining-above-stop")
  }

  func testVenueInvalidSignatureAnotherEventAndExpiredPackCannotStart() {
    for (frame, reason) in [
      ("14e-signature", "This pack's signature or event details did not check out."),
      ("14e-event", "The pack is not for the event this link named."),
      ("14e-expired", "The pack has expired. Scan a current QR code or paste a current link."),
      ("14e-empty", "This pack has no announcement valid now. Scan a current QR code or paste a current link.")
    ] {
      openVenue(frame: frame)
      XCTAssertTrue(app.staticTexts[reason].exists, frame)
      XCTAssertFalse(app.buttons["Start broadcasting"].exists, frame)
      XCTAssertFalse(app.buttons["Stop broadcasting"].exists, frame)
      assertVenueBluetoothLabel("Bluetooth stopped.")
      app.terminate()
    }
  }

  func testVenueUnreachableRegistryKeepsCheckingAndOffersBothActions() {
    openVenue(frame: "14e-recheck")
    // Longer than the 128 characters that a query by identifier accepts.
    let waiting = "The event record could not be reached. Broadcasting stopped. beid checks again every 30 seconds and continues when a check passes. Keep this screen open."
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label == %@", waiting)).firstMatch.exists)
    let check = app.buttons["venue.checkSavedPack"]
    let stop = app.buttons["Stop broadcasting"]
    check.assertHittable()
    stop.assertHittable()
    XCTAssertGreaterThanOrEqual(stop.frame.minY, check.frame.maxY, "Stop broadcasting must stand below Check again")
    assertVenueBluetoothLabel("Bluetooth stopped.")
    attachScreenshot("14e-recheck")
  }

  func testVenueFetchOfANewerPackOffersStopAndPromisesNoNewLink() {
    openVenue(frame: "14e-fetching")
    app.buttons["Stop broadcasting"].assertHittable()
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "Getting pack")).firstMatch.exists)
    XCTAssertFalse(app.buttons["venue.checkSavedPack"].exists)
    XCTAssertFalse(app.staticTexts["The pack has expired. Scan a current QR code or paste a current link."].exists)
    attachScreenshot("14e-fetching")
  }

  func testVenueRefreshFailureShowsValidEndOrExplicitStoppedState() {
    openVenue(frame: "14b-refresh-failed")
    XCTAssertTrue(app.staticTexts["PACK REFRESH FAILED"].exists)
    XCTAssertTrue(app.staticTexts["venue.until"].exists)
    XCTAssertTrue(app.staticTexts["The pack could not be refreshed. Broadcasting can continue only until the time shown."].exists)
    app.terminate()
    openVenue(frame: "14e-refresh-ended")
    XCTAssertTrue(app.staticTexts["The lease ended and the pack could not be refreshed. Broadcasting stopped. Load a current pack."].exists)
    XCTAssertFalse(app.buttons["Start broadcasting"].exists)
    assertVenueBluetoothLabel("Bluetooth stopped.")
  }

  func testShot_14d_ScanQR() {
    openVenue(frame: "14d")
    let scan = app.buttons["Scan QR code"]
    scan.assertHittable()
    scan.tap()
    // A native navigation title (#856): the bar exposes it as its static text.
    let title = app.navigationBars.staticTexts["Scan QR code"]
    XCTAssertTrue(title.waitForExistence(timeout: 5))
    attachScreenshot("14d")
    // The OS's close item (DESIGN.md §12, #732): its size is the OS's, so this
    // pins that it sits in the real navigation bar and can be tapped.
    let cancel = app.navigationBars.buttons["Cancel scan"]
    XCTAssertTrue(cancel.exists)
    XCTAssertTrue(cancel.isHittable)
    XCTAssertEqual(cancel.label, "Cancel scan")
    XCTAssertTrue(app.staticTexts["venue.scanner.caption"].exists)
  }

  func testShot_14e_InvalidLink() {
    app.launchArguments = ["-beid-ui-test", "-beid-account-connected-fixture", "-beid-venue-frame", "14e"]
    app.launchBeid()
    let getStarted = app.buttons["Continue"]
    getStarted.assertExists()
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    allowBluetooth.assertExists()
    allowBluetooth.tap()
    app.tabButton("Now").assertHittable()
    let account = app.buttons["home.account"]
    account.assertExists()
    account.tap()
    let organizer = app.buttons["Organizer tools"]
    organizer.assertExists()
    revealOrganizer()
    organizer.tap()
    let venue = app.buttons["organizer.venueBroadcast"]
    venue.assertExists()
    venue.tap()
    attachScreenshot("14e")
    app.buttons["Scan QR code"].scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
    assertVenueControls()
    XCTAssertTrue(app.staticTexts["NOT A VENUE LINK"].exists)
    XCTAssertTrue(
      app.staticTexts["That is not a venue link. Paste the whole link, including everything after the #."].exists
    )
  }

  func testInvalidVenueLinkRemainsVisibleWithPasteControlsClosed() {
    openVenue(frame: "14e")
    let toggle = app.buttons["venue.showLink"]
    toggle.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
    XCTAssertTrue(app.buttons["Use this link"].exists)
    toggle.tap()
    XCTAssertTrue(app.buttons["Use this link"].waitForNonExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["NOT A VENUE LINK"].exists)
    XCTAssertTrue(
      app.staticTexts["That is not a venue link. Paste the whole link, including everything after the #."].exists
    )
  }

  func testShot_14e2_NoSource() {
    assertVenueFrame("14e2", outcome: "Link names no source")
    XCTAssertTrue(app.staticTexts["This link names an event but does not say where to get its pack."].exists)
  }

  func testShot_14e3_UnsupportedSource() {
    assertVenueFrame("14e3", outcome: "Source not supported")
  }

  func testShot_14f_NoCameraAccess() {
    openVenue(frame: "14f")
    attachScreenshot("14f")
    assertVenueControls()
    XCTAssertTrue(app.staticTexts["NO CAMERA ACCESS"].exists)
    let openSettings = openSettingsControl
    XCTAssertTrue(openSettings.exists)
    XCTAssertTrue(openSettings.elementType == .button || openSettings.elementType == .link)
    openSettings.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
    XCTAssertTrue(openSettings.isHittable)
    assertMinimumHitTarget(openSettings)
  }

  func testShot_14f2_ScanningUnavailable() {
    assertVenueFrame("14f2", outcome: "Scanning unavailable")
    XCTAssertFalse(openSettingsControl.exists)
  }

  func testShot_14f3_CameraCouldNotStart() {
    openVenue(frame: "14f3")
    attachScreenshot("14f3")
    assertVenueControls()
    XCTAssertTrue(app.staticTexts["The camera could not start. Paste the link instead."].exists)
    XCTAssertFalse(app.staticTexts["CAMERA COULD NOT START"].exists)
    XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'AVCaptureSession'")).firstMatch.exists)
    XCTContext.runActivity(named: "Check that the camera startup error offers no Settings link") { _ in
      XCTAssertFalse(openSettingsControl.exists)
    }
  }

  func testShot_14g_NotSaved() {
    openVenue(frame: "14g")
    attachScreenshot("14g")
    let warningTitle = app.staticTexts["NOT SAVED"]
    let warningCopy = app.staticTexts["This pack could not be saved. It stays on this device only until the app closes."]
    let stop = app.buttons["Stop broadcasting"]
    XCTAssertTrue(warningTitle.isHittable)
    XCTAssertTrue(warningCopy.isHittable)
    XCTAssertLessThan(warningTitle.frame.maxY, warningCopy.frame.minY)
    XCTAssertLessThan(warningCopy.frame.maxY, stop.frame.minY)
    assertVenueControls()
  }

  private func assertVenueFrame(_ code: String, outcome: String) {
    openVenue(frame: code)
    XCTContext.runActivity(named: "Capture the venue frame") { _ in
      attachScreenshot(code)
    }
    XCTContext.runActivity(named: "Check venue control hit targets") { _ in
      assertVenueControls()
    }
    XCTContext.runActivity(named: "Check the venue outcome title") { _ in
      XCTAssertTrue(app.staticTexts[outcome.uppercased()].exists)
    }
  }

  private func assertVenueControls() {
    let link = app.descendants(matching: .any)["Venue link"]
    let opened = !link.exists
    let showLink = app.buttons["venue.showLink"]
    if opened {
      showLink.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
      showLink.tap()
    }
    assertMinimumHitTarget(app.buttons["Paste venue link"])
    assertMinimumHitTarget(app.buttons["Use this link"])
    assertMinimumHitTarget(app.buttons["Scan QR code"])
    assertMinimumHitTarget(app.buttons["Copy event ID"])
    assertMinimumHitTarget(app.buttons["Stop broadcasting"])
    XCTAssertTrue(app.descendants(matching: .any)["Venue link"].exists)
    if opened {
      showLink.scrollToHittable(in: app, within: venueContent, ignoringBackgroundTabBar: true)
      showLink.tap()
    }
  }

  private var openSettingsControl: XCUIElement {
    app.descendants(matching: .any).matching(identifier: "Open Settings").firstMatch
  }

  private func revealOrganizer() {
    let list = app.collectionViews.firstMatch
    let organizer = app.buttons["Organizer tools"]
    for _ in 0..<8 where !organizer.isHittable { list.swipeUp() }
    organizer.assertHittable()
  }

  private func openOrganizer(extraArguments: [String] = []) {
    openAccount(extraArguments: extraArguments)
    XCTContext.runActivity(named: "Open Organizer tools from Account") { _ in
      let organizer = app.buttons["Organizer tools"]
      XCTAssertTrue(organizer.waitForExistence(timeout: 5))
      revealOrganizer()
      organizer.tap()
      XCTAssertTrue(app.buttons["organizer.venueBroadcast"].waitForExistence(timeout: 5))
    }
  }

  private func openVenue(frame: String) {
    openOrganizer(extraArguments: ["-beid-venue-frame", frame])
    XCTContext.runActivity(named: "Open Venue broadcast and wait for Scan QR code") { _ in
      app.buttons["organizer.venueBroadcast"].tap()
      let scan = app.buttons["Scan QR code"]
      XCTAssertTrue(scan.waitForExistence(timeout: 5))
    }
  }

  private func accountSheetFrame(in window: XCUIElement) throws -> CGRect {
    // UIKit exposes the grabber as a direct child of the sheet container.
    // Read that container's AX frame so the navigation bar inset is excluded.
    func sheetFrames(in node: any XCUIElementSnapshot) -> [CGRect] {
      let children = node.children
      if node.elementType == .other,
         children.contains(where: { $0.elementType == .button && $0.label == "Sheet Grabber" }) {
        return [node.frame]
      }
      return children.flatMap { sheetFrames(in: $0) }
    }

    let frames = try sheetFrames(in: window.snapshot())
    XCTAssertEqual(frames.count, 1, "Expected one Account sheet container")
    let frame = try XCTUnwrap(frames.first)
    XCTAssertFalse(frame.isEmpty, "The Account sheet must have a visible frame")
    return frame
  }

  private func openAccount(extraArguments: [String] = []) {
    app.launchArguments = ["-beid-ui-test", "-beid-account-connected-fixture"] + extraArguments
    XCTContext.runActivity(named: "Launch Account fixture") { _ in
      app.launchBeid()
    }

    XCTContext.runActivity(named: "Complete onboarding and reach Now") { _ in
      app.buttons["Continue"].tap()
      XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
      app.buttons["bluetooth.permission.continue"].tap()
      app.tabButton("Now").assertHittable()
    }
    XCTContext.runActivity(named: "Open Account from Now") { _ in
      let account = app.buttons["home.account"]
      XCTAssertTrue(account.waitForExistence(timeout: 5))
      account.tap()
    }
  }

  private func attachScreenshot(_ name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  /// Close is the system bar button: its frame is the 36pt glass capsule, while the
  /// tappable region spans the 44pt navigation bar. Check both.
  private func assertCloseHitTarget() {
    let bar = app.navigationBars["Account"]
    let close = bar.buttons["Close"]
    XCTAssertTrue(close.exists)
    XCTAssertLessThan(close.frame.midX, bar.frame.midX)
    XCTAssertFalse(bar.buttons["Done"].exists)
    XCTAssertTrue(close.isHittable)
    // The system close button can be drawn smaller than its touch area (a 36pt circle on a
    // fresh iOS 27.0 simulator), so check the 44pt square centered on Close instead of its drawn
    // frame: that square must sit inside the bar in both directions.
    XCTAssertGreaterThanOrEqual(close.frame.midX - 22 + 0.01, bar.frame.minX)
    XCTAssertLessThanOrEqual(close.frame.midX + 22 - 0.01, bar.frame.maxX)
    XCTAssertGreaterThanOrEqual(close.frame.midY - 22 + 0.01, bar.frame.minY)
    XCTAssertLessThanOrEqual(close.frame.midY + 22 - 0.01, bar.frame.maxY)
  }

  private func assertMinimumHitTarget(_ control: XCUIElement) {
    XCTAssertTrue(control.exists)
    // CoreGraphics can represent an exact 44pt frame as 43.99999999999994.
    XCTAssertGreaterThanOrEqual(control.frame.width + 0.01, 44)
    XCTAssertGreaterThanOrEqual(control.frame.height + 0.01, 44)
  }
}
