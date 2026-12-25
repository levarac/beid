// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import UIKit

/// Captures Flat 2b onboarding and event-code states through production navigation.
final class FlatScreenshotTourA: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testShot_01_Welcome() {
    launch()
    assertExactText("Record you were there.", message: "Welcome must use the approved Record headline")
    assertExactText(
      "Nearby devices say hello to each other, and keep a note anyone can verify.",
      message: "Welcome must use the approved keep-a-note explanation"
    )
    XCTAssertTrue(
      app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "beid")).firstMatch
        .waitForExistence(timeout: 5),
      "Welcome must retain its brand label"
    )
    XCTAssertTrue(app.buttons["Continue"].exists)
    XCTAssertFalse(app.buttons["Connect Wallet"].exists)
    XCTAssertFalse(app.buttons["Connect wallet instead"].exists)
    capture("01 Welcome")
  }

  func testShot_02_EnableBluetooth() {
    launch()
    showBluetoothPermission()
    let title = app.staticTexts["Allow Bluetooth access"]
    XCTAssertTrue(title.exists && title.isHittable, "The Bluetooth permission request must be visible")
    assertVisibleDarkText(title)
    XCTAssertFalse(app.navigationBars["Bluetooth"].exists)
    assertExactText("Allow Bluetooth access")
    assertExactText("Your device may ask for permission.")
    assertExactText(
      "beid needs Bluetooth to find your event and exchange signals with nearby devices. These observations help create your Record.",
      message: "Bluetooth permission must describe device observation"
    )
    XCTAssertTrue(app.staticTexts["bluetooth.permission.purpose"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.staticTexts["Setup · 1 / 1"].exists)
    XCTAssertFalse(app.buttons["Connect Wallet"].exists)
    let continueButton = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(continueButton.exists)
    XCTAssertEqual(continueButton.label, "Continue")
    assertBluetoothPrimaryAction(continueButton)
    capture("02 Bluetooth")
    continueButton.tap()
    XCTAssertTrue(app.buttons["home.account"].waitForExistence(timeout: 5))
  }

  func testShot_03_BluetoothOff() {
    launch(bluetoothOff: true)
    showBluetoothPermission()
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.staticTexts["Bluetooth is off"].waitForExistence(timeout: 5))
    let checkAgain = app.buttons["bluetooth.off.check-again"]
    XCTAssertTrue(checkAgain.isHittable)
    XCTAssertEqual(checkAgain.label, "Check again")
    assertBluetoothPrimaryAction(checkAgain)
    assertExactText("Turn on Bluetooth in Settings > Bluetooth, then return to beid.")
    assertExactText("beid can’t find nearby events or record observations while Bluetooth is off.")
    capture("03 Bluetooth Off")
  }

  func testShot_13_EnterEventCode() {
    openHomeEventCodeEntry(frame: "-beid-shot-13")
    keepScreenshot(named: "13 Enter Event Code")
    let accessibilityTree = XCTAttachment(string: app.debugDescription)
    accessibilityTree.name = "13 accessibility tree"
    accessibilityTree.lifetime = .keepAlways
    add(accessibilityTree)

    let field = app.textFields["Event code"]
    XCTAssertTrue(field.waitForExistence(timeout: 5))
    XCTAssertEqual(field.value as? String, "ETH-TOKYO-26")
    XCTAssertFalse(app.keyboards.firstMatch.exists)
    XCTAssertTrue(app.buttons["Cancel"].exists)
    let paste = app.buttons["eventCode.paste"]
    XCTAssertTrue(paste.exists)
    XCTAssertEqual(paste.label, "Paste event code")
    XCTAssertTrue(app.buttons["Join event"].exists)

    app.navigationBars["Enter event code"].buttons["Cancel"].tap()
    app.navigationBars["Enter event code"].assertDisappears()
    app.buttons["home.account"].assertHittable()
  }

  func testShot_13b_Error() {
    openHomeEventCodeEntry(frame: "-beid-shot-13b")
    keepScreenshot(named: "13b Enter Event Code Error")

    let field = app.textFields["Event code"]
    XCTAssertTrue(field.waitForExistence(timeout: 5))
    XCTAssertEqual(field.value as? String, "ETH-TOKY0-26")
    let errorLabel = app.staticTexts.matching(
      NSPredicate(format: "label == %@", "COULD NOT JOIN EVENT")
    ).firstMatch
    XCTAssertTrue(errorLabel.exists)
    XCTAssertTrue(
      app.staticTexts["beid couldn't join that event. Check the code and try again."].exists
    )
    XCTAssertFalse(app.keyboards.firstMatch.exists)
    XCTAssertTrue(app.buttons["Cancel"].exists)
  }

  /// Capture the event-code sheet and its Cancel toolbar item as opened from Now.
  private func openHomeEventCodeEntry(frame: String? = nil) {
    app.launchArguments = ["-beid-ui-test", "-beid-now-standby-fixture"]
    if let frame { app.launchArguments.append(frame) }
    XCTContext.runActivity(named: "Launch event-code fixture") { _ in
      app.launchBeid()
    }

    XCTContext.runActivity(named: "Open Bluetooth permission and reach Now") { _ in
      app.buttons["Continue"].tap()
      let allowBluetooth = app.buttons["bluetooth.permission.continue"]
      XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 5))
      allowBluetooth.tap()
    }

    XCTContext.runActivity(named: "Open Enter event code from Now") { _ in
      let now = app.scrollViews["home.now"]
      for step in ["fixture.now.advance29", "fixture.now.advance1"] {
        let advance = app.buttons[step]
        advance.scrollToHittable(in: app, within: now)
        advance.tap()
      }
      let entry = app.buttons["home.enter-code"]
      entry.scrollToHittable(in: app, within: now)
      entry.tap()
      let bar = app.navigationBars["Enter event code"]
      bar.staticTexts["Enter event code"].assertExists()
      bar.buttons["Cancel"].assertHittable()
      XCTAssertFalse(app.staticTexts["eventCode.title"].exists)
    }
  }

  private func keepScreenshot(named name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  private func launch(bluetoothOff: Bool = false) {
    app.launchArguments = ["-beid-ui-test"]
    if bluetoothOff {
      app.launchArguments.append("-beid-bluetooth-off-fixture")
    }
    app.launchBeid()
  }

  private func showBluetoothPermission() {
    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(
      getStarted.waitForExistence(timeout: 5),
      "Welcome must offer its primary action before Bluetooth permission"
    )
    getStarted.tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
  }

  private func capture(_ frameCode: String) {
    keepScreenshot(named: frameCode)
  }

  private func assertVisibleDarkText(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
    let windowElement = app.windows.firstMatch
    let screenshot = windowElement.screenshot().image
    guard let image = screenshot.cgImage else {
      return XCTFail("Cannot inspect the navigation title screenshot", file: file, line: line)
    }
    let window = windowElement.frame
    let scale = CGFloat(image.width) / window.width
    let frame = element.frame.offsetBy(dx: -window.minX, dy: -window.minY)
      .applying(CGAffineTransform(scaleX: scale, y: scale)).integral
    guard let crop = image.cropping(to: frame), crop.width > 0, crop.height > 0 else {
      return XCTFail("Navigation title has no visible screenshot area", file: file, line: line)
    }
    var pixels = [UInt8](repeating: 255, count: crop.width * crop.height)
    let rendered = pixels.withUnsafeMutableBytes { buffer -> Bool in
      guard let context = CGContext(
        data: buffer.baseAddress, width: crop.width, height: crop.height,
        bitsPerComponent: 8, bytesPerRow: crop.width,
        space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue
      ) else { return false }
      context.draw(crop, in: CGRect(x: 0, y: 0, width: crop.width, height: crop.height))
      return true
    }
    XCTAssertTrue(rendered, "Cannot render the navigation title screenshot", file: file, line: line)
    XCTAssertGreaterThan(pixels.filter { $0 < 160 }.count, 10, "Navigation title must be drawn", file: file, line: line)
  }

  func testWelcomeVersionMatchesTheAppMetadataInAccount() {
    launch()
    let version = app.staticTexts["welcome.version"]
    XCTAssertTrue(
      version.waitForExistence(timeout: 5),
      "Welcome must expose the actual app short version"
    )
    let welcomeVersion = version.label
    showBluetoothPermission()
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.buttons["home.account"].waitForExistence(timeout: 5))
    app.buttons["home.account"].tap()
    let accountVersion = app.staticTexts["account.version.value"]
    XCTAssertTrue(accountVersion.waitForExistence(timeout: 5))
    XCTAssertTrue(accountVersion.label.hasPrefix("beid "))
    let metadata = String(accountVersion.label.dropFirst("beid ".count))
    let shortVersion = metadata.components(separatedBy: " (").first ?? ""
    XCTAssertFalse(shortVersion.isEmpty)
    XCTAssertEqual(welcomeVersion, "V \(shortVersion)")
  }

  func testEventCodeGuidanceSupportsPasteWithoutAShortCodeExample() {
    openHomeEventCodeEntry()
    XCTContext.runActivity(named: "Check event-code guidance and paste controls") { _ in
      assertExactText(
        "If your event is not listed, ask the organizer for its event code and paste it here.",
        message: "Event code entry must describe organizer-supplied paste input"
      )
      let field = app.textFields["Event code"]
      XCTAssertTrue(field.waitForExistence(timeout: 5))
      XCTAssertEqual(field.placeholderValue, "Paste event code")
      XCTAssertTrue(app.buttons["eventCode.paste"].exists)
      XCTAssertFalse(app.buttons["Connect wallet instead"].exists)
      XCTAssertTrue(app.buttons["Cancel"].exists)
    }
    XCTContext.runActivity(named: "Cancel event-code entry and return to Now") { _ in
      app.buttons["Cancel"].tap()
      app.navigationBars["Enter event code"].assertDisappears()
      app.buttons["home.account"].assertHittable()
    }
  }

  func testWelcomeExplanationReportsUnavailableSendingDetails() {
    // An earlier test may have saved the choice on this simulator.
    app.launchArguments = ["-beid-ui-test", "-firstUploadNotice.continued.v1_1", "NO"]
    app.launchBeid()
    app.buttons["welcome.howItWorks"].tap()
    let scroll = app.scrollViews["aboutSensing.scroll"]
    XCTAssertTrue(scroll.waitForExistence(timeout: 5))
    let capability = app.staticTexts.matching(
      NSPredicate(format: "label CONTAINS %@", "Sending is off. You can turn it on in Account.")
    ).firstMatch
    for _ in 0..<5 where !capability.isHittable { scroll.swipeUp() }
    XCTAssertTrue(capability.isHittable, "About must say that sending is off before the person allows it")
    assertContainsText(
      "Sending details are not available here.",
      message: "About must make unavailable sending details explicit"
    )
    assertExactText("SENDING STATUS")
    XCTAssertFalse(app.staticTexts["SENDING STATUS · ALL SAVED OBSERVATIONS"].exists)
    XCTAssertFalse(app.staticTexts["Up to date"].exists)
  }

  func testAboutEnabledCapabilityKeepsSendingDetailsUnavailable() {
    assertSendingCapability(setting: "on", expected: "Sending is on.")
  }

  func testAboutSaysThatSendingIsOffWithoutPermission() {
    assertSendingCapability(setting: "not-allowed", expected: "Sending is off. You can turn it on in Account.")
  }

  func testAboutDisabledCapabilityKeepsSendingDetailsUnavailable() {
    assertSendingCapability(setting: "off", expected: "Sending is off in this version.")
  }

  private func assertSendingCapability(setting: String, expected: String) {
    app.launchArguments = ["-beid-ui-test", "-beid-about-sending", setting]
    app.launchBeid()
    app.buttons["welcome.howItWorks"].tap()
    let scroll = app.scrollViews["aboutSensing.scroll"]
    XCTAssertTrue(scroll.waitForExistence(timeout: 5))
    let capability = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", expected)).firstMatch
    for _ in 0..<5 where !capability.isHittable { scroll.swipeUp() }
    XCTAssertTrue(capability.isHittable)
    assertContainsText("Sending details are not available here.")
    assertExactText("SENDING STATUS")
    XCTAssertFalse(app.staticTexts["SENDING STATUS · ALL SAVED OBSERVATIONS"].exists)
    XCTAssertFalse(app.staticTexts["Up to date"].exists)
    let otherStates = [
      "Sending is on.", "Sending is off. You can turn it on in Account.", "Sending is off in this version."
    ].filter { $0 != expected }
    for other in otherStates {
      XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", other)).firstMatch.exists)
    }
  }

  private func assertExplainerCopy() {
    assertContainsText("Choose your event", message: "The explanation must require explicit event selection")
    assertContainsText("beid looks for nearby events. Tap Join for your event.")
    assertContainsText("IDs made for each event")
    assertContainsText("Devices exchange IDs made for this event, not names or wallet addresses. One changes every five minutes; one stays the same for the whole event.")
    assertContainsText("Keep beid open")
    assertContainsText("Keep the app open while sensing. Tap Stop sensing when you want to finish.")
  }

  private func assertExactText(_ text: String, message: String = "Expected complete screen copy") {
    let element = app.staticTexts.matching(NSPredicate(format: "label == %@", text)).firstMatch
    XCTAssertTrue(element.waitForExistence(timeout: 5), message)
    XCTAssertEqual(element.label, text, message)
  }

  private func assertContainsText(_ text: String, message: String = "Expected complete explanation copy") {
    let element = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    XCTAssertTrue(element.waitForExistence(timeout: 5), message)
    XCTAssertTrue(element.label.contains(text), message)
  }

  // MARK: - #646 About sensing / What we send

  /// 01's HOW IT WORKS reaches 15, and 15 reaches 16 (#646 entry wiring).
  func testWelcomeHowItWorksOpensAboutSensingAndWhatWeSend() {
    launch()
    let howItWorks = app.buttons["welcome.howItWorks"]
    XCTAssertTrue(howItWorks.waitForExistence(timeout: 5))
    assertMinimumHitTarget(howItWorks)
    howItWorks.tap()
    XCTAssertTrue(app.navigationBars["About sensing"].waitForExistence(timeout: 5))
    let whatWeSend = app.buttons["aboutSensing.whatWeSend"]
    XCTAssertTrue(whatWeSend.waitForExistence(timeout: 5))
    assertExplainerCopy()
    whatWeSend.tap()
    XCTAssertTrue(app.descendants(matching: .any)["whatWeSend.firstRow"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.navigationBars["What we send"].waitForExistence(timeout: 5))
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(whatWeSend.waitForExistence(timeout: 5))
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(howItWorks.waitForExistence(timeout: 5))
  }

  func testShot_16_WhatWeSend() {
    openAboutSensing()
    let aboutTitle = app.navigationBars.staticTexts["About sensing"]
    XCTAssertTrue(aboutTitle.waitForExistence(timeout: 5) && aboutTitle.isHittable)
    assertVisibleDarkText(aboutTitle)
    let aboutSection = app.staticTexts["HOW IT WORKS"]
    XCTAssertEqual(aboutSection.frame.minX, aboutTitle.frame.minX, accuracy: 1.0,
                   "The first section should align with the navigation title")
    let trust = app.staticTexts[Self.trustSentence]
    XCTAssertTrue(trust.isHittable)
    XCTAssertLessThan(trust.frame.maxY, aboutSection.frame.minY, "The sentence stands above the first section")
    keepScreenshot(named: "15")
    assertMinimumHitTarget(app.buttons["aboutSensing.whatWeSend"])
    assertMinimumHitTarget(app.navigationBars.buttons.firstMatch)
    let whatWeSend = app.buttons["aboutSensing.whatWeSend"]
    assertMinimumHitTarget(whatWeSend)
    whatWeSend.tap()

    let scroll = app.scrollViews["whatWeSend.scroll"]
    XCTAssertTrue(scroll.waitForExistence(timeout: 5))
    let title = app.navigationBars.staticTexts["What we send"]
    XCTAssertTrue(title.waitForExistence(timeout: 5) && title.isHittable)
    assertVisibleDarkText(title)
    let firstSection = app.staticTexts["WHAT WE SEND"]
    XCTAssertEqual(firstSection.frame.minX, title.frame.minX, accuracy: 1.0,
                   "The first section should align with the navigation title")
    let firstRow = app.descendants(matching: .any)["whatWeSend.firstRow"]
    XCTAssertTrue(firstRow.isHittable)
    keepScreenshot(named: "16")

    let finalRow = app.descendants(matching: .any)["whatWeSend.finalRow"]
    var attempts = 0
    while !finalRow.isHittable, attempts < 6 {
      scroll.swipeUp()
      attempts += 1
    }
    XCTAssertTrue(finalRow.isHittable)
    scroll.swipeUp()
    let inlineTitle = app.navigationBars.staticTexts["What we send"]
    XCTAssertTrue(inlineTitle.exists && inlineTitle.isHittable)
    assertVisibleDarkText(inlineTitle)
    keepScreenshot(named: "16-bottom")
    assertMinimumHitTarget(app.navigationBars.buttons.firstMatch)
  }

  func testAboutSensingShowsWhatASignatureProvesAtTheLargestTextSize() {
    openAboutSensing(arguments: [
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    let trust = app.staticTexts[Self.trustSentence]
    XCTAssertTrue(trust.waitForExistence(timeout: 5))
    let window = app.windows.firstMatch.frame
    XCTAssertGreaterThanOrEqual(trust.frame.minX, window.minX)
    XCTAssertLessThanOrEqual(trust.frame.maxX, window.maxX)
    keepScreenshot(named: "15-largest-text")
    let section = app.staticTexts["HOW IT WORKS"]
    let scroll = app.scrollViews["aboutSensing.scroll"]
    for _ in 0..<6 where !section.isHittable { scroll.swipeUp() }
    XCTAssertTrue(section.isHittable, "The page scrolls past the whole sentence")
    XCTAssertLessThan(trust.frame.maxY, section.frame.minY)
    keepScreenshot(named: "15-largest-text-scrolled")
  }

  private static let trustSentence =
    "A signature lets a reader check whether a record was changed, but it doesn't prove who was there."

  private func openAboutSensing(arguments: [String] = []) {
    app.launchArguments = ["-beid-ui-test"] + arguments
    app.launchBeid()

    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 5))
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 5))
    allowBluetooth.tap()
    let account = app.buttons["home.account"]
    XCTAssertTrue(account.waitForExistence(timeout: 5))
    account.tap()

    let aboutSensing = app.buttons["account.aboutSensing"]
    let accountList = app.collectionViews.firstMatch
    // The version stays at the bottom, above the list. With large text it can
    // cover the middle of the row, where a tap lands. Its background reaches
    // 8 points above the text.
    let versionPadding: CGFloat = 8
    let version = app.staticTexts["account.version.value"]
    XCTAssertTrue(version.waitForExistence(timeout: 5))
    var attempts = 0
    while !aboutSensing.isHittable || aboutSensing.frame.maxY > version.frame.minY - versionPadding,
      attempts < 12 {
      // A swipe passes the row in the short sheet on iPad, so move a quarter of the list at a time.
      let start = accountList.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
      let end = accountList.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35))
      start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.1)
      attempts += 1
    }
    XCTAssertTrue(aboutSensing.isHittable)
    XCTAssertLessThanOrEqual(aboutSensing.frame.maxY, version.frame.minY - versionPadding)
    assertMinimumHitTarget(aboutSensing)
    aboutSensing.tap()
    XCTAssertTrue(app.buttons["aboutSensing.whatWeSend"].waitForExistence(timeout: 5))
  }

  private func assertMinimumHitTarget(_ control: XCUIElement) {
    XCTAssertTrue(control.exists)
    XCTAssertGreaterThanOrEqual(control.frame.width, 44)
    XCTAssertGreaterThanOrEqual(control.frame.height, 44)
  }

  private func assertBluetoothPrimaryAction(_ control: XCUIElement) {
    control.assertHittable()
    assertMinimumHitTarget(control)
    let window = app.windows.firstMatch.frame
    XCTAssertTrue(window.contains(control.frame))
    let actionInScrollView = app.scrollViews.firstMatch.buttons[control.identifier]
    if !app.hasRegularWidthLayout {
      XCTAssertFalse(actionInScrollView.exists, "The compact-width action belongs in the footer.")
      XCTAssertLessThan(window.maxY - control.frame.maxY, 72, "The action must sit near the bottom safe area.")
    } else {
      XCTAssertTrue(actionInScrollView.exists, "The regular-width action belongs with its explanation.")
    }
  }
}
