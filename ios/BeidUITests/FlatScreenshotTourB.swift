// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import UIKit

/// Deterministic Home frames for PM's Figma side-by-side review. Each launch
/// passes -beid-ui-test before its frame fixture so the production app never
/// seeds sample records or sensing state.
final class FlatScreenshotTourB: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  /// Run under both simctl appearances while recording the display. The
  /// checkpoints keep each transition identifiable in the external video.
  func testBackgroundTransitionTour() {
    launchHome(arguments: ["-beid-home-frame-04"])
    capture("background-01-now")
    app.buttons["home.open-details"].scrollToHittable(in: app)
    app.buttons["home.open-details"].tap()
    app.buttons["scan.stop-sensing"].assertExists()
    capture("background-02-sensing")
    app.navigationBars.buttons.firstMatch.tap()
    app.tabButton("Now").assertExists()
    capture("background-03-now-return")
    app.buttons["home.account"].tap()
    let account = app.navigationBars["Account"]
    let close = account.buttons["Close"]
    close.assertHittable()
    capture("background-04-account")
    close.tap()
    XCTAssertTrue(account.waitForNonExistence(timeout: 5))
    capture("background-05-account-dismissed")
    app.tabButton("Records").tap()
    let record = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record.")).firstMatch
    record.assertHittable()
    capture("background-06-records")
    record.tap()
    let recordDetail = app.scrollViews["proof.detail.content"]
    recordDetail.assertExists()
    capture("background-07-record-detail")
    app.returnToRecords()
    recordDetail.assertDisappears()
    app.selectRecordsGrouping("By event")
    let event = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "home.past-event.")).firstMatch
    event.assertHittable()
    event.tap()
    let eventDetail = app.staticTexts["event-detail.heading"]
    eventDetail.assertExists()
    capture("background-08-event-detail")
    app.returnToRecords()
    eventDetail.assertDisappears()
    let now = app.tabButton("Now")
    now.assertHittable()
    now.tap()
    capture("background-09-now-return")
  }

  func testShot_04_Events() {
    launchHome(arguments: ["-beid-home-frame-04"])
    XCTAssertTrue(app.otherElements["home.active-event"].waitForExistence(timeout: 5))
    let title = app.staticTexts["Sensing."]
    XCTAssertTrue(title.isHittable)
    XCTAssertFalse(app.navigationBars.staticTexts["Now"].exists)
    XCTAssertFalse(
      app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "ETH Tokyo 2026")).firstMatch.exists,
      "The active Proof must not also appear as a PAST row"
    )
    XCTAssertFalse(app.buttons["collection.stop-sensing"].exists)
    XCTAssertFalse(app.staticTexts["DO THIS NOW"].exists)
    let details = app.buttons["home.open-details"]
    XCTAssertTrue(details.isHittable)
    XCTAssertEqual(details.label, "Sensing details")
    XCTAssertGreaterThanOrEqual(details.frame.height, 44)
    capture("04")
  }

  func testActiveNowKeepsNavigationIdentityAndAccountVisibleAfterScrolling() {
    launchHome(arguments: [
      "-beid-home-frame-04", "-beid-long-japanese-event-name-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    let activeContent = app.otherElements["home.active-event"]
    activeContent.assertExists()
    XCTAssertTrue(app.staticTexts["Sensing."].isHittable)
    XCTAssertFalse(app.navigationBars.staticTexts["Now"].exists)
    let now = app.scrollViews["home.now"]
    now.swipeUp()
    let account = app.navigationBars.buttons["home.account"]
    account.assertHittable()
    let nowTab = app.tabButton("Now")
    XCTAssertTrue(nowTab.isSelected)
    if UIDevice.current.userInterfaceIdiom == .pad {
      XCTAssertTrue(app.windows.firstMatch.frame.contains(nowTab.frame))
      XCTAssertFalse(nowTab.frame.intersects(account.frame))
      assertNavigationForegroundDrawn(nowTab, name: "Selected Now tab")
    }
    XCTAssertTrue(activeContent.exists)
    assertNavigationForegroundDrawn(account, name: "Account", insetFraction: 0.2)
    let hierarchy = XCTAttachment(string: app.debugDescription)
    hierarchy.name = "04-collapsed-hierarchy"
    hierarchy.lifetime = .keepAlways
    add(hierarchy)
    capture("04-collapsed")
  }

  func testLongEventNameWrapsInSensingAndStopConfirmation() {
    let eventName = "International Community Gathering and Technology Festival Tokyo 2026"
    launchHome(arguments: ["-beid-home-frame-04", "-beid-long-event-name-fixture"])
    app.buttons["home.open-details"].scrollToHittable(in: app)
    app.buttons["home.open-details"].tap()

    let heading = app.staticTexts[eventName]
    XCTAssertTrue(heading.waitForExistence(timeout: 5))
    XCTAssertGreaterThan(heading.frame.height, 40, "The event name should wrap without truncation")
    XCTAssertLessThan(heading.frame.height, 180, "A long event name should not dominate the sensing screen")
    XCTAssertLessThanOrEqual(heading.frame.maxX, app.windows.firstMatch.frame.maxX)
    SensingVisualOracle.assertInitialMetrics(in: app, test: self, name: "long-event-name")
    capture("sensing-long-event-name")

    app.buttons["scan.stop-sensing"].tap()
    XCTAssertTrue(app.alerts.firstMatch.waitForExistence(timeout: 5))
    capture("stop-confirm-long-event-name")
    XCTAssertTrue(app.alerts.firstMatch.buttons["Stop sensing"].isHittable)
  }

  func testLongJapaneseEventNameWithAccessibilityTextSize() {
    let eventName = "国際コミュニティ交流とテクノロジーフェスティバル東京二千二十六"
    launchHome(arguments: [
      "-beid-home-frame-04", "-beid-long-japanese-event-name-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    app.buttons["home.open-details"].scrollToHittable(in: app)
    app.buttons["home.open-details"].tap()
    let heading = app.staticTexts[eventName]
    XCTAssertTrue(heading.waitForExistence(timeout: 5))
    XCTAssertLessThanOrEqual(heading.frame.maxX, app.windows.firstMatch.frame.maxX)
    XCTAssertTrue(app.buttons["scan.stop-sensing"].isHittable)
    capture("sensing-japanese-accessibility")
    app.buttons["scan.stop-sensing"].tap()
    let alert = app.alerts["Stop sensing?"]
    XCTAssertTrue(alert.waitForExistence(timeout: 5))
    XCTAssertTrue(alert.buttons["Cancel"].isHittable)
    XCTAssertTrue(alert.buttons["Stop sensing"].isHittable)
    capture("sensing-japanese-accessibility-alert")
    alert.buttons["Cancel"].tap()
    let heard = app.staticTexts["DEVICES HEARD"]
    let elapsed = app.staticTexts["ELAPSED"]
    heard.scrollToHittable(in: app)
    capture("sensing-japanese-accessibility-metrics")
    XCTAssertGreaterThanOrEqual(elapsed.frame.minY, heard.frame.maxY, "Metrics should stack at accessibility text sizes")
  }

  func testHomeMetricsStackAtAccessibilityTextSize() {
    launchHome(arguments: [
      "-beid-home-frame-04", "-beid-long-japanese-event-name-fixture",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    let heard = app.staticTexts["TOTAL DEVICES HEARD"]
    let elapsed = app.staticTexts["ELAPSED"]
    heard.scrollToHittable(in: app)
    XCTAssertGreaterThanOrEqual(elapsed.frame.minY, heard.frame.maxY, "Home metrics should stack at accessibility text sizes")
  }

  func testShot_04b_Empty() {
    launchHome(arguments: ["-beid-now-standby-fixture"])
    XCTAssertTrue(app.staticTexts["home.listening"].waitForExistence(timeout: 5))
    let entry = app.buttons["home.enter-code"]
    for step in ["fixture.now.advance29", "fixture.now.advance1"] {
      let advance = app.buttons[step]
      advance.scrollToHittable(in: app, within: app.scrollViews["home.now"])
      advance.tap()
      entry.assertExists()
    }
    app.staticTexts["Not found yet."].assertExists()
    entry.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    capture("04b")
    entry.tap()
    let bar = app.navigationBars["Enter event code"]
    bar.staticTexts["Enter event code"].assertExists()
    XCTAssertFalse(app.staticTexts["eventCode.title"].exists)
    capture("home-enter-event-code-inline")
    bar.buttons["Cancel"].tap()
    bar.assertDisappears()
    app.buttons["home.account"].assertHittable()
  }

  func testShot_04c_ClockWarning() {
    launchHome(arguments: ["-beid-home-frame-04c"])
    XCTAssertTrue(
      app.staticTexts["CLOCK OUT OF SYNC"].waitForExistence(timeout: 10)
    )
    XCTAssertFalse(app.staticTexts["CLOCK CHECK UNAVAILABLE"].exists)
    capture("04c")
  }

  func testNowBluetoothWarningInListeningAndSensingAtAccessibilitySizes() {
    for extra in [[], ["-beid-home-frame-04", "-beid-now-capture-recent"]] as [[String]] {
      for off in [false, true] {
        for size in [[], ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]] {
          let fixture = off ? ["-beid-now-bluetooth-off-fixture"] : []
          launchHome(arguments: fixture + extra + size)
          let heading = app.staticTexts[
            extra.isEmpty
              ? (off ? "Listening paused." : "Listening.")
              : (off ? "Sensing paused." : "Sensing.")
          ]
          XCTAssertTrue(heading.waitForExistence(timeout: 5))
          let warning = app.staticTexts["home.bluetooth.warning"]
          XCTAssertEqual(warning.exists, off)
          if off {
            XCTAssertGreaterThanOrEqual(warning.frame.minY, heading.frame.maxY)
            XCTAssertLessThanOrEqual(warning.frame.maxX, app.windows.firstMatch.frame.maxX)
            XCTAssertTrue(warning.label.contains("Bluetooth is off"))
            XCTAssertTrue(warning.label.contains("Turn it on in Settings > Bluetooth."))
            XCTAssertFalse(app.staticTexts["Bluetooth is off."].exists)
          }
          if extra.isEmpty { XCTAssertEqual(app.staticTexts["home.listening"].exists, !off) }
          if !extra.isEmpty {
            XCTAssertTrue(app.otherElements["home.live-panel"].exists)
            XCTAssertEqual(app.staticTexts["SENSING PAUSED"].exists, off)
            XCTAssertEqual(app.staticTexts["LAST 5 MINUTES"].exists, !off)
            XCTAssertTrue(app.staticTexts["TOTAL DEVICES HEARD"].exists)
            XCTAssertTrue(app.staticTexts["ELAPSED"].exists)
            XCTAssertEqual(app.staticTexts["Stay nearby. Keep the app open."].exists, !off)
          }
          let account = app.buttons["home.account"]
          XCTAssertTrue(account.isHittable)
          XCTAssertFalse(account.frame.intersects(heading.frame))
          app.terminate()
        }
      }
    }
  }

  func testHomeTabsUseNavigationTitles() {
    launchHome(arguments: ["-beid-home-frame-04b"])
    XCTAssertTrue(app.scrollViews["home.now"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.navigationBars.staticTexts["Now"].exists)
    XCTAssertTrue(app.buttons["home.account"].isHittable)
    let listening = app.staticTexts["Listening."]
    XCTAssertTrue(listening.waitForExistence(timeout: 5))
    let listeningFrame = listening.frame
    capture("now-navigation")
    app.tabButton("Records").tap()
    assertNavigationForegroundDrawn(app.recordsTitle, name: "Records title")
    XCTAssertTrue(app.navigationBars.buttons["records.grouping"].isHittable)
    XCTAssertTrue(app.buttons["home.account"].isHittable)
    capture("records-navigation")
    app.terminate()
    launchHome(arguments: ["-beid-home-frame-04"])
    let sensing = app.staticTexts["Sensing."]
    XCTAssertTrue(sensing.waitForExistence(timeout: 5))
    if app.hasRegularWidthLayout {
      // Each state's group is centered as a whole, so a taller one starts
      // higher; the headlines share the group's leading edge (beid#1159).
      XCTAssertEqual(sensing.frame.minX, listeningFrame.minX, accuracy: 1, "State headlines must keep the same leading edge")
    } else {
      XCTAssertEqual(sensing.frame.minY, listeningFrame.minY, accuracy: 1, "State headlines must keep the same top position")
    }
  }

  func testShot_08_EventDetail() {
    launchHome(arguments: ["-beid-event-detail-frame-08"])
    app.openRecordsByEvent()
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    XCTAssertTrue(event.waitForExistence(timeout: 5))
    event.tap()
    XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.navigationBars["Event"].exists)
    XCTAssertFalse(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "event-detail.report.")).firstMatch.exists)
    XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "receipt stored")).firstMatch.exists)
    capture("08")

    let proof = app.buttons["event-detail.proof.1"]
    if !proof.isHittable { app.swipeUp() }
    XCTAssertTrue(proof.waitForExistence(timeout: 5))
    proof.tap()
    XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
  }

  func testRecordsByEventSeparatesRecordsFromSessionsAndReturnsToGrid() {
    launchHome(arguments: ["-beid-home-frame-04"])
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    let tiles = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record."))
    let gridRecordIDs = Set(tiles.allElementsBoundByIndex.map(\.identifier))
    XCTAssertEqual(gridRecordIDs.count, 4)

    app.openRecordsByEvent()
    XCTAssertTrue(app.recordsTitle.exists, "By event should keep the Records title")
    app.navigationBars.buttons["records.grouping"].assertHittable()
    let multiSession = app.buttons["home.past-event.DEVCON-BANGKOK"]
    multiSession.assertExists()
    let multiDate = Date(timeIntervalSince1970: 1_763_467_200)
      .formatted(.dateTime.month(.abbreviated).day()).uppercased()
    XCTAssertTrue(multiSession.label.uppercased().contains("\(multiDate) · 2 SESSIONS"), multiSession.label)
    XCTAssertFalse(multiSession.label.localizedCaseInsensitiveContains("record"), multiSession.label)
    XCTAssertFalse(multiSession.label.contains("→"), multiSession.label)

    let singleSession = app.buttons["home.past-event.ACTIVE-EVENT"]
    singleSession.assertExists()
    let singleDate = Date(timeIntervalSince1970: 1_774_526_400)
      .formatted(.dateTime.month(.abbreviated).day()).uppercased()
    XCTAssertTrue(singleSession.label.uppercased().contains("\(singleDate) · 1 SESSION"), singleSession.label)
    XCTAssertFalse(singleSession.label.localizedCaseInsensitiveContains("record"), singleSession.label)
    XCTAssertFalse(singleSession.label.contains("→"), singleSession.label)
    capture("records-by-event")

    multiSession.assertHittable()
    multiSession.tap()
    app.staticTexts["event-detail.heading"].assertExists()
    app.returnToRecords()
    app.staticTexts["event-detail.heading"].assertDisappears()
    app.scrollViews["records.events"].assertExists()
    XCTAssertTrue(app.recordsTitle.exists)
    app.selectRecordsGrouping("All records")
    app.scrollViews["records.grid"].assertExists()
    XCTAssertTrue(app.recordsTitle.exists)
    XCTAssertEqual(Set(tiles.allElementsBoundByIndex.map(\.identifier)), gridRecordIDs)
  }

  func testShot_08c_NoReports() {
    launchHome(arguments: ["-beid-event-detail-frame-08c"])
    app.openRecordsByEvent()
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    XCTAssertTrue(event.waitForExistence(timeout: 5))
    event.tap()
    XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.staticTexts["NO REPORTS YET"].exists)
    XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "prepared")).firstMatch.exists)
    XCTAssertTrue(app.staticTexts["Measurements unavailable"].exists)
    XCTAssertTrue(app.buttons["event-detail.proof.1"].exists)
    capture("08c")
  }

  private func launchHome(arguments: [String]) {
    app.launchArguments = ["-beid-ui-test"] + arguments
    app.launchBeid()
    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 5))
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 5))
    allowBluetooth.tap()
    XCTAssertTrue(app.tabButton("Now").waitForExistence(timeout: 5))
  }

  private func capture(_ name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  private func assertNavigationForegroundDrawn(
    _ element: XCUIElement, name: String, insetFraction: CGFloat = 0, file: StaticString = #filePath, line: UInt = #line
  ) {
    XCTAssertTrue(element.waitForExistence(timeout: 5), file: file, line: line)
    let window = app.windows.firstMatch
    guard let image = window.screenshot().image.cgImage else {
      return XCTFail("Cannot inspect \(name) in the window screenshot", file: file, line: line)
    }
    let scale = CGFloat(image.width) / window.frame.width
    let bounds = element.frame
    let frame = bounds.insetBy(dx: bounds.width * insetFraction, dy: bounds.height * insetFraction)
      .offsetBy(dx: -window.frame.minX, dy: -window.frame.minY)
      .applying(CGAffineTransform(scaleX: scale, y: scale)).integral
    guard let crop = image.cropping(to: frame), crop.width > 0, crop.height > 0 else {
      return XCTFail("\(name) has no screenshot area", file: file, line: line)
    }
    var pixels = [UInt8](repeating: 0, count: crop.width * crop.height)
    let rendered = pixels.withUnsafeMutableBytes { buffer -> Bool in
      guard let context = CGContext(data: buffer.baseAddress, width: crop.width, height: crop.height,
                                    bitsPerComponent: 8, bytesPerRow: crop.width,
                                    space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
      context.draw(crop, in: CGRect(x: 0, y: 0, width: crop.width, height: crop.height))
      return true
    }
    XCTAssertTrue(rendered, file: file, line: line)
    let foregroundPixels = pixels.filter { $0 < 160 }.count
    XCTAssertLessThan(foregroundPixels, pixels.count / 2, "The background behind \(name) must be light", file: file, line: line)
    XCTAssertGreaterThan(foregroundPixels, 10, "\(name) must be visible against its background", file: file, line: line)
  }
}
