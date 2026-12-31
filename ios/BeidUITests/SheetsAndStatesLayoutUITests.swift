// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import XCTest
import UIKit
import Vision

/// Account, event-code entry, scanner and system state screens fit the
/// window they are given (beid#894, DESIGN.md §7 and §11). Coverage is chosen
/// from the measured window and size class, never from the device family.
final class SheetsAndStatesLayoutUITests: XCTestCase {
  private let app = XCUIApplication()
  private let largestText = UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue

  override func setUpWithError() throws {
    continueAfterFailure = false
    XCUIDevice.shared.orientation = .portrait
  }

  override func tearDownWithError() throws {
    _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
    XCUIDevice.shared.orientation = .portrait
  }

  // MARK: - Event-code entry

  /// Typing, rotating and resizing with the keyboard up keeps the typed code,
  /// a shown error, the form sheet and Join, at default and largest text.
  func testEventCodeSheetKeepsTextErrorAndJoinAcrossRotationAndResize() throws {
    for textSize in [nil, largestText] {
      try XCTContext.runActivity(named: "Text size \(textSize ?? "default")") { _ in
        try exerciseEventCodeSheet(textSize: textSize)
      }
    }
  }

  private func exerciseEventCodeSheet(textSize: String?) throws {
    let tag = textSize == nil ? "default" : "ax5"
    launchToNow([
      "-beid-adaptive-continuity", "-beid-now-standby-fixture",
      "-beid-code-entry-progress-fixture", "-beid-code-entry-layout-fixture",
      "-firstUploadNotice.continued.v1_1", "YES",
    ], textSize: textSize)
    let account = openAccount()
    let accountSheet = sheetFrame(of: account)
    account.buttons["Close"].tap()
    account.assertDisappears()
    openHomeCodeEntry()
    let bar = app.navigationBars["Enter event code"]
    let field = app.textFields["Event code"]
    let join = app.buttons["eventCode.join"]
    let codeSheet = sheetFrame(of: bar)
    assertFormSheet(codeSheet, context: "event code")
    if isRegularWidth {
      XCTAssertEqual(codeSheet.width, accountSheet.width, accuracy: 1,
                     "Event-code entry uses the same form size as Account")
    }

    revealKeyboard(for: field)
    field.typeText("ETH-TOKYO")
    assertCodeForm(value: "ETH-TOKYO", bar: bar, field: field, join: join, step: "\(tag)-typed")

    inLandscapeWhereSupported {
      self.assertCodeForm(value: "ETH-TOKYO", bar: bar, field: field, join: join, step: "\(tag)-landscape")
    }
    for command in ["narrow", "short", "restore"] {
      changeLayout(command)
      assertCodeForm(value: "ETH-TOKYO", bar: bar, field: field, join: join, step: "\(tag)-\(command)")
    }

    field.typeText("\n")
    app.staticTexts["eventCode.pending"].assertExists()
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.event-code.fail"), 0)
    let error = app.staticTexts["beid couldn't join that event. Check the code and try again."]
    error.assertExists()
    inLandscapeWhereSupported {
      error.assertExists()
      self.assertCodeForm(value: "ETH-TOKYO", bar: bar, field: field, join: join, step: "\(tag)-error-landscape")
    }
    changeLayout("short")
    error.assertExists()
    assertCodeForm(value: "ETH-TOKYO", bar: bar, field: field, join: join, step: "\(tag)-error-short")
    changeLayout("restore")

    bar.buttons["Cancel"].tap()
    bar.assertDisappears()
    app.buttons["home.account"].assertHittable()
    app.terminate()
  }

  private func assertCodeForm(
    value: String, bar: XCUIElement, field: XCUIElement, join: XCUIElement, step: String,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    capture("code-\(step)")
    let window = layoutWindow()
    bar.staticTexts["Enter event code"].assertExists(file: file, line: line)
    XCTAssertEqual(field.value as? String, value, "The typed code survives \(step)", file: file, line: line)
    join.assertHittable(file: file, line: line)
    let joinFrame = join.frame
    XCTAssertTrue(window.contains(joinFrame), "Join stays inside the window at \(step): \(joinFrame) in \(window)",
                  file: file, line: line)
    XCTAssertGreaterThanOrEqual(joinFrame.minY, bar.frame.maxY - 1, file: file, line: line)
    let keyboard = app.keyboards.firstMatch
    if keyboard.exists, !keyboard.frame.isEmpty, keyboard.frame.intersects(window) {
      XCTAssertLessThanOrEqual(joinFrame.maxY, keyboard.frame.minY + 1,
                               "Join stays above the keyboard at \(step)", file: file, line: line)
    }
    // The field may scroll, but the scroll view must still reach it.
    let form = app.scrollViews.containing(.textField, identifier: "Event code").firstMatch
    field.scrollToHittable(in: app, within: form, file: file, line: line)
    XCTAssertLessThanOrEqual(field.frame.maxY, joinFrame.minY + 1, file: file, line: line)
    join.assertHittable(file: file, line: line)
  }

  private func revealKeyboard(for field: XCUIElement) {
    field.assertExists()
    if !app.keyboards.firstMatch.waitForExistence(timeout: 3) { field.tap() }
    // The first software keyboard can show a one-time tip.
    let tip = app.buttons["Continue"]
    if tip.exists, tip.isHittable { tip.tap() }
    app.keyboards.firstMatch.assertExists()
  }

  // MARK: - Account sheet

  /// Account is a form sheet whose rows stay readable; its nested routes and
  /// Close survive rotation and window changes.
  func testAccountFormSheetKeepsNestedRouteAcrossRotationAndResize() throws {
    launchToNow(["-beid-adaptive-continuity"], textSize: nil)
    let bar = openAccount()
    let sheet = sheetFrame(of: bar)
    assertFormSheet(sheet, context: "Account")
    capture("account-root")
    let organizer = scrollToOrganizerTools()
    XCTAssertLessThanOrEqual(organizer.frame.width, 600 + 1, "Account rows stay within the readable width")

    organizer.tap()
    let organizerBar = app.navigationBars["Organizer tools"]
    organizerBar.assertExists()
    app.buttons["organizer.venueBroadcast"].assertHittable()
    inLandscapeWhereSupported {
      organizerBar.assertExists()
      self.app.buttons["organizer.venueBroadcast"].assertHittable()
      self.capture("account-organizer-landscape")
    }
    for command in ["narrow", "short", "restore"] {
      changeLayout(command)
      organizerBar.assertExists()
      let venue = app.buttons["organizer.venueBroadcast"]
      venue.scrollToHittable(in: app, within: app.scrollViews.containing(.button, identifier: "organizer.venueBroadcast").firstMatch)
      capture("account-organizer-\(command)")
    }
    organizerBar.buttons.firstMatch.tap()
    bar.buttons["Close"].assertHittable()
    // The system may re-fit the form after rotation; it stays a form sheet.
    assertFormSheet(sheetFrame(of: bar), context: "Account after returning")
    bar.buttons["Close"].tap()
    bar.assertDisappears()
    app.buttons["home.account"].assertHittable()
  }

  // MARK: - Scanner

  /// The scanner keeps its sheet, caption and dismissal across rotation and
  /// resizing. Stacked on the Account form sheet, iPadOS 27.0 keeps it at the
  /// form size even when page sizing is requested, so a regular window checks
  /// that it is centered and no narrower than the form that presents it.
  func testVenueScannerFitsWindowAndKeepsDismissal() throws {
    launchToNow(["-beid-adaptive-continuity", "-beid-account-connected-fixture", "-beid-venue-frame", "14d"],
                textSize: nil)
    let account = openAccount()
    let accountSheet = sheetFrame(of: account)
    scrollToOrganizerTools().tap()
    app.buttons["organizer.venueBroadcast"].assertHittable()
    app.buttons["organizer.venueBroadcast"].tap()
    let scan = app.buttons["Scan QR code"]
    scan.assertHittable()
    scan.tap()
    let scannerBar = app.navigationBars.containing(.staticText, identifier: "Scan QR code").firstMatch
    scannerBar.assertExists()
    let assertScanner = { (step: String) in
      self.capture("scanner-\(step)")
      let window = self.layoutWindow()
      let scanner = self.sheetFrame(of: scannerBar)
      XCTAssertTrue(window.insetBy(dx: -1, dy: -1).contains(scanner), "The scanner fits the window at \(step)")
      let cancel = scannerBar.buttons["Cancel scan"]
      cancel.assertHittable()
      XCTAssertTrue(window.contains(cancel.frame))
      let caption = self.app.staticTexts["venue.scanner.caption"]
      caption.assertExists()
      XCTAssertTrue(window.contains(caption.frame), "The scanner caption stays visible at \(step)")
      if self.isRegularWidth {
        XCTAssertGreaterThanOrEqual(scanner.width, accountSheet.width - 1,
                                    "The scanner is no narrower than the Account form at \(step)")
        XCTAssertEqual(scanner.midX, window.midX, accuracy: 1)
      } else {
        XCTAssertEqual(scanner.width, window.width, accuracy: 1, "A compact scanner fills the width at \(step)")
      }
    }
    assertScanner("open")
    inLandscapeWhereSupported { assertScanner("landscape") }
    changeLayout("narrow")
    assertScanner("narrow")
    changeLayout("restore")
    scannerBar.buttons["Cancel scan"].tap()
    scannerBar.assertDisappears()
    scan.assertHittable()
  }

  // MARK: - System states

  /// Welcome and Bluetooth denied keep their action outside the scrolling
  /// text: pinned at the bottom edge in compact width and whenever the content
  /// does not fit, and directly under the text as one centered group in a
  /// regular-width window with room for both (DESIGN.md §7, #1161; the group
  /// and the pinned button are measured in BeidIPadLayoutTests). Bluetooth
  /// permission and off pin it in compact width and,
  /// in regular width, keep it with the instructions (DESIGN.md §10, #864),
  /// where it scrolls with them. Every action stays reachable inside the
  /// window in short windows and at the largest text size.
  func testStateScreensKeepActionReachableInShortWindowsAndLargeText() throws {
    let states: [(name: String, fixture: String?, title: String, action: String, inlineWhenRegular: Bool)] = [
      ("permission", nil, "Allow Bluetooth access", "bluetooth.permission.continue", true),
      ("off", "-beid-bluetooth-off-fixture", "Bluetooth is off", "bluetooth.off.check-again", true),
      ("denied", "-beid-bluetooth-denied-fixture", "beid needs Bluetooth", "Open Settings", false),
    ]
    for state in states {
      for textSize in [nil, largestText] {
        try XCTContext.runActivity(named: "\(state.name) at \(textSize ?? "default")") { _ in
          let tag = "\(state.name)-\(textSize == nil ? "default" : "ax5")"
          app.launchArguments = ["-beid-ui-test", "-beid-adaptive-continuity"] + (state.fixture.map { [$0] } ?? [])
            + (textSize.map { ["-UIPreferredContentSizeCategoryName", $0] } ?? [])
          app.launchBeid()
          let welcome = app.buttons["Continue"]
          welcome.assertHittable()
          if state.name == "permission" {
            assertStateScreen(title: "Record you were there.", action: welcome, inlineWhenRegular: false,
                              step: "welcome-\(tag)")
          }
          welcome.tap()
          let allow = app.buttons["bluetooth.permission.continue"]
          allow.assertExists()
          if state.fixture != nil {
            allow.scrollToHittable(in: app)
            allow.tap()
          }
          let action = app.buttons[state.action]
          action.assertExists()
          let check = { (step: String) in
            self.assertStateScreen(title: state.title, action: action, inlineWhenRegular: state.inlineWhenRegular,
                                   step: step)
          }
          check(tag)
          if state.name == "denied" {
            try assertHeadingKeepsWholeWords(state.title, step: tag)
          }
          inLandscapeWhereSupported { check("\(tag)-landscape") }
          for command in ["short", "narrow", "restore"] {
            changeLayout(command)
            check("\(tag)-\(command)")
          }
          app.terminate()
        }
      }
    }
  }

  private func assertStateScreen(
    title: String, action: XCUIElement, inlineWhenRegular: Bool, step: String,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let window = layoutWindow()
    let regular = isRegularWidth
    let body = app.scrollViews.containing(NSPredicate(format: "label == %@", title)).firstMatch
    let heading = app.staticTexts[title]
    heading.assertExists(file: file, line: line)
    let inline = regular && inlineWhenRegular
    if inline {
      // The action follows its explanation inside the scroll view.
      XCTAssertTrue(body.buttons[action.identifier].exists, "The regular-width action stays with its text at \(step)",
                    file: file, line: line)
      action.scrollToHittable(in: app, within: body, file: file, line: line)
    } else {
      action.assertHittable(file: file, line: line)
    }
    capture("state-\(step)")
    let actionFrame = action.frame
    XCTAssertTrue(window.contains(actionFrame), "The action is inside the window at \(step): \(actionFrame)",
                  file: file, line: line)
    XCTAssertGreaterThanOrEqual(actionFrame.height, 44, file: file, line: line)
    if regular {
      XCTAssertLessThanOrEqual(actionFrame.width, 600 - 2 * 24 + 1,
                               "The action stays in the readable state column at \(step)", file: file, line: line)
      XCTAssertEqual(actionFrame.midX, window.midX, accuracy: 1, "The state column is centered at \(step)",
                     file: file, line: line)
    }
    // The heading scrolls back into view above the action. At the largest
    // text size in a short iPhone window the heading alone can be taller than
    // the scroll viewport, so the check is that its top edge comes back into
    // the viewport, not that the whole heading fits.
    for _ in 0..<6 where heading.frame.minY < body.frame.minY - 1 {
      body.swipeDown()
    }
    XCTAssertGreaterThanOrEqual(heading.frame.minY, body.frame.minY - 1,
                                "The heading scrolls back into view at \(step)", file: file, line: line)
    XCTAssertTrue(body.frame.intersects(heading.frame), file: file, line: line)
    if !inline {
      XCTAssertLessThan(heading.frame.minY, action.frame.minY, "The heading starts above the pinned action at \(step)", file: file, line: line)
      action.assertHittable(file: file, line: line)
      XCTAssertEqual(action.frame.minY, actionFrame.minY, accuracy: 1,
                     "The action stays pinned while the text scrolls at \(step)", file: file, line: line)
    }
  }

  /// The denied hero heading shrinks instead of breaking inside a word.
  // MARK: - Labels beside a control or in a narrow pane (beid#1280)

  private let largeTextSizes = [
    UIContentSizeCategory.extraExtraExtraLarge.rawValue, UIContentSizeCategory.accessibilityMedium.rawValue,
    UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue,
  ]

  func testClockNoticeAndItsControlStayApartAtEveryTextSize() throws {
    for (arguments, title) in [
      (["-beid-clock-preflight-fixture"], "CLOCK CHECK UNAVAILABLE"),
      (["-beid-home-frame-04c"], "CLOCK OUT OF SYNC"),
    ] {
      for textSize in [nil] + largeTextSizes {
        let step = "\(title) \(textSize ?? "default")"
        launchToNow(arguments, textSize: textSize)
        let heading = app.staticTexts[title]
        let fix = app.buttons["Clock help"]
        heading.assertExists()
        capture("clock-notice-\(step)")
        let lines = try recognizedLines(in: heading.screenshot().image)
        for word in title.components(separatedBy: " ") {
          XCTAssertTrue(lines.contains { $0.contains(word) }, "\"\(word)\" stays whole at \(step); recognized \(lines)")
        }
        fix.scrollToHittable(in: app, within: app.scrollViews["home.now"])
        XCTAssertFalse(heading.frame.intersects(fix.frame), "\(step): \(heading.frame) and \(fix.frame)")
        XCTAssertGreaterThanOrEqual(fix.frame.width, 44, step)
        XCTAssertGreaterThanOrEqual(fix.frame.height, 44, step)
        if textSize == nil {
          XCTAssertEqual(fix.frame.midY, heading.frame.midY, accuracy: 12, "Both share the first line at the standard size")
        }
      }
    }
  }

  func testRecordsTitleStaysOneWordAtEveryTextSize() throws {
    for textSize in [nil] + largeTextSizes {
      launchToNow(["-beid-adaptive-continuity"], textSize: textSize)
      app.tabButton("Records").tap()
      // A regular width shows the title above the list, where the column is narrow.
      let title = isRegularWidth
        ? app.staticTexts["records.primary.title"] : app.navigationBars.staticTexts["Records"]
      title.assertExists()
      capture("records-title-\(textSize ?? "default")")
      // Recognition can misread a letter of the display face, so this checks
      // one line from the first letter to the last.
      let lines = try recognizedLines(in: title.screenshot().image)
      XCTAssertTrue(lines.count == 1 && lines[0].hasPrefix("R") && lines[0].hasSuffix("s"),
                    "The title stays whole at \(textSize ?? "default"); recognized \(lines)")
    }
  }

  func testOrganizerStatusKeepsWholeWordsAtEveryTextSize() throws {
    for textSize in [nil] + largeTextSizes {
      launchToNow([], textSize: textSize)
      openAccount()
      scrollToOrganizerTools().tap()
      let venue = app.buttons["organizer.venueBroadcast"]
      venue.scrollToHittable(in: app)
      capture("organizer-status-\(textSize ?? "default")")
      let step = textSize ?? "default"
      var lines = try recognizedLines(in: venue.screenshot().image)
      let page = app.scrollViews.containing(.button, identifier: "organizer.venueBroadcast").firstMatch
      if venue.frame.maxY > page.frame.maxY {
        // Large text can push the status below the visible part of the page.
        app.swipeUp(velocity: .slow)
        capture("organizer-status-\(step)-end")
        lines += try recognizedLines(in: venue.screenshot().image)
      }
      XCTAssertTrue(lines.contains("Venue broadcast") || lines.contains("Venue") && lines.contains("broadcast"),
                    "The title keeps whole words at \(step); recognized \(lines)")
      XCTAssertTrue(lines.contains { $0.hasSuffix("broadcast.") },
                    "The detail keeps whole words at \(step); recognized \(lines)")
      for word in ["NOT", "BROADCASTING"] {
        XCTAssertTrue(lines.contains { $0.contains(word) }, "\"\(word)\" stays whole at \(step); recognized \(lines)")
      }
    }
  }

  /// At the largest text size a mid-word break ("Bluetoot" over "h") is
  /// invisible to the accessibility label and to the frame (the line limit
  /// caps the height either way), so the check reads the rendered pixels: text
  /// recognition has to find the longest word of the title on one line.
  private func assertHeadingKeepsWholeWords(
    _ title: String, step: String, file: StaticString = #filePath, line: UInt = #line
  ) throws {
    let heading = app.staticTexts[title]
    heading.assertExists(file: file, line: line)
    XCTAssertEqual(heading.label, title, file: file, line: line)
    let screenshot = heading.screenshot()
    let attachment = XCTAttachment(screenshot: screenshot)
    attachment.name = "heading-\(step)"
    attachment.lifetime = .keepAlways
    add(attachment)
    let word = try XCTUnwrap(title.components(separatedBy: " ").max { $0.count < $1.count })
    let lines = try recognizedLines(in: screenshot.image)
    XCTAssertTrue(lines.contains { $0.localizedCaseInsensitiveContains(word) },
                  "\"\(word)\" stays on one line at \(step); recognized \(lines)", file: file, line: line)
  }

  private func recognizedLines(in image: UIImage) throws -> [String] {
    let cgImage = try XCTUnwrap(image.cgImage)
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.usesLanguageCorrection = false
    try VNImageRequestHandler(cgImage: cgImage).perform([request])
    return (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
  }

  // MARK: - Helpers

  private func launchToNow(_ arguments: [String], textSize: String?) {
    app.launchArguments = ["-beid-ui-test"] + arguments
      + (textSize.map { ["-UIPreferredContentSizeCategoryName", $0] } ?? [])
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Now").assertExists()
  }

  @discardableResult
  private func openAccount() -> XCUIElement {
    let account = app.buttons["home.account"]
    account.assertHittable()
    account.tap()
    let bar = app.navigationBars["Account"]
    bar.buttons["Close"].assertHittable()
    return bar
  }

  private func scrollToOrganizerTools() -> XCUIElement {
    let organizer = app.buttons["Organizer tools"]
    let list = app.collectionViews.firstMatch
    for _ in 0..<8 where !organizer.isHittable { list.swipeUp() }
    organizer.assertHittable()
    return organizer
  }

  private func openHomeCodeEntry() {
    let now = app.scrollViews["home.now"]
    for step in ["fixture.now.advance29", "fixture.now.advance1"] {
      let advance = app.buttons[step]
      advance.scrollToHittable(in: app, within: now)
      advance.tap()
    }
    let entry = app.buttons["home.enter-code"]
    entry.scrollToHittable(in: app, within: now)
    entry.tap()
    app.navigationBars["Enter event code"].buttons["Cancel"].assertHittable()
  }

  /// A sheet's navigation bar spans the sheet's width from its top. The
  /// grabber is optional, so the bar is the common witness for every sheet.
  private func sheetFrame(of bar: XCUIElement) -> CGRect {
    bar.assertExists()
    return bar.frame
  }

  private func assertFormSheet(
    _ sheet: CGRect, context: String, file: StaticString = #filePath, line: UInt = #line
  ) {
    let window = layoutWindow()
    if isRegularWidth {
      XCTAssertLessThan(sheet.width, window.width - 1, "\(context) is an inset form sheet", file: file, line: line)
      XCTAssertEqual(sheet.midX, window.midX, accuracy: 1, "\(context) is centered", file: file, line: line)
    } else {
      XCTAssertEqual(sheet.width, window.width, accuracy: 1, "\(context) fills a compact width",
                     file: file, line: line)
    }
  }

  /// The laid-out app window in screen coordinates, from the layout receipt
  /// rather than the XCTest window list, which also holds the receipt window.
  private func layoutWindow() -> CGRect {
    var frame = CGRect.zero
    let laidOut = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), let width = fields["width"] as? Double,
            let height = fields["height"] as? Double, let root = fields["rootWidth"] as? Double,
            width > 0, abs(width - root) < 1 else { return false }
      frame = CGRect(x: 0, y: 0, width: width, height: height)
      return true
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [laidOut], timeout: UITestWait.timeout), .completed)
    return frame
  }

  private var isRegularWidth: Bool {
    _ = layoutWindow()
    return receiptFields()?["sizeClass"] as? String == "regular"
  }

  private func changeLayout(_ command: String) {
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.adaptive.\(command)"), 0)
    let updated = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), fields["command"] as? String == command,
            let width = fields["width"] as? Double, let root = fields["rootWidth"] as? Double else { return false }
      return abs(width - root) < 1
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: UITestWait.timeout), .completed)
  }

  /// Rotates where the app can become wider than tall, runs the check, then
  /// returns to portrait before the caller's next layout command.
  private func inLandscapeWhereSupported(_ check: () -> Void) {
    guard UITestLayoutLimits.appCanBecomeWiderThanTall else { return }
    let portrait = layoutWindow()
    XCUIDevice.shared.orientation = .landscapeLeft
    defer {
      XCUIDevice.shared.orientation = .portrait
      waitForWindow { abs($0.width - portrait.width) < 1 }
    }
    guard waitForWindow({ $0.width > portrait.width + 10 }) else {
      XCTFail("The window did not become wider after rotating to landscape")
      return
    }
    check()
  }

  @discardableResult
  private func waitForWindow(_ condition: @escaping (CGRect) -> Bool) -> Bool {
    let changed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), let width = fields["width"] as? Double,
            let height = fields["height"] as? Double, let root = fields["rootWidth"] as? Double,
            abs(width - root) < 1 else { return false }
      return condition(CGRect(x: 0, y: 0, width: width, height: height))
    }, object: nil)
    return XCTWaiter.wait(for: [changed], timeout: UITestWait.timeout) == .completed
  }

  private func receiptFields() -> [String: Any]? {
    guard let value = app.staticTexts["adaptive.receipt"].value as? String else { return nil }
    return try? JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any]
  }

  private func capture(_ name: String) {
    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = name
    screenshot.lifetime = .keepAlways
    add(screenshot)
  }
}
