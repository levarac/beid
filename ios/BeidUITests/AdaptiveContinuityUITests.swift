// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import UIKit
import XCTest

/// UIKit trait and frame overrides exercise the view hierarchy. A separate
/// system gesture must change UIWindowScene geometry to exercise scene resize.
final class AdaptiveContinuityUITests: XCTestCase {
  private static let wideSensingWindow: CGFloat = 600
  private let app = XCUIApplication()
  private var launched = false

  private struct Receipt: Decodable {
    let command: String
    let sizeClass: String
    let width: Double
    let height: Double
    let rootWidth: Double
    let sceneWidth: Double
    let sceneHeight: Double
    let owner: String
    let session: String
    let record: String
    let phase: String
    let elapsed: Double
    let observations: Int
    let starts: Int
    let stops: Int
    let finalizations: Int
    let savedRecord: String

    var hasLaidOutRoot: Bool { width > 0 && abs(rootWidth - width) < 1 }

    func sceneSizeDiffers(from previous: Receipt, by threshold: Double) -> Bool {
      abs(sceneWidth - previous.sceneWidth) > threshold || abs(sceneHeight - previous.sceneHeight) > threshold
    }

    func hasSameLayout(as layout: Receipt) -> Bool {
      command == layout.command && sizeClass == layout.sizeClass && hasLaidOutRoot &&
        abs(width - layout.width) < 1 && abs(height - layout.height) < 1 &&
        !sceneSizeDiffers(from: layout, by: 1)
    }

    func hasNewObservation(since layout: Receipt) -> Bool {
      hasSameLayout(as: layout) && elapsed > layout.elapsed && observations > layout.observations
    }
  }

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  override func tearDownWithError() throws {
    _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
    // A case that skipped before launching has no app to terminate (beid#878).
    if launched { app.terminate() }
  }

  func testRecordingSurvivesTraitAndWindowChanges() throws {
    let initial = try startRecording()
    let displayedBefore = try displayedElapsedSeconds()
    try exerciseLayoutChanges(from: initial) { _ in
      self.assertRecordingRoute()
    }
    XCTAssertGreaterThan(try displayedElapsedSeconds(), displayedBefore,
                         "The rendered TimelineView must advance as well as the session clock")
    try stopExactlyOnce(initial)
  }

  func testSensingPanelArrangesRadarAndFactsWhileRecording() throws {
    try requireWideSensingWindow()
    let initial = try startRecording()
    try requireWideSensingWindow(initial)
    assertSensingPanel(sideBySide: true, capture: "sensing-wide-before-resize")

    try exerciseLayoutChanges(from: initial) { layout in
      let wide = layout.sizeClass == "regular" && layout.width >= Self.wideSensingWindow
      self.assertSensingPanel(sideBySide: wide, capture: "sensing-\(layout.command)")
      if layout.command == "narrow" {
        self.revealSensingText()
        self.app.buttons["scan.stop-sensing"].tap()
        self.app.alerts["Stop sensing?"].assertExists()
        self.app.alerts.buttons["Cancel"].assertHittable()
        self.app.alerts.buttons["Cancel"].tap()
        try self.assertContinuing(initial, after: self.readReceipt())
        self.assertRecordingRoute()
      }
    }
    try stopExactlyOnce(initial)
  }

  func testSensingPanelStacksAtAccessibilityTextSize() throws {
    let initial = try startRecording(atLargestTextSize: true)
    assertSensingPanel(sideBySide: false, capture: "sensing-accessibility-initial")
    revealSensingText()
    captureSensing("sensing-accessibility-guidance-and-stop")
    try assertContinuing(initial, after: readReceipt())
    try stopExactlyOnce(initial)
  }

  func testSensingPanelSurvivesSystemRotationWhereSupported() throws {
    try requireWideSensingWindow()
    let originalOrientation = XCUIDevice.shared.orientation
    defer {
      if launched {
        app.terminate()
        launched = false
      }
      XCUIDevice.shared.orientation = originalOrientation
    }
    XCUIDevice.shared.orientation = .portrait
    let initial = try startRecording()
    try requireWideSensingWindow(initial)
    let before = try readReceipt()
    XCUIDevice.shared.orientation = .landscapeLeft
    guard matchingReceipt(timeout: 8, {
      $0.sceneWidth > $0.sceneHeight && $0.sceneSizeDiffers(from: before, by: 10)
    }) != nil else {
      attach("sensing-system-rotation-unavailable", "Before: \(before)\nLatest: \(try receiptText())")
      try stopExactlyOnce(initial)
      throw XCTSkip("System rotation did not produce a landscape UIWindowScene on this simulator")
    }
    let layout = try waitForSettledSceneResize(from: before)
    XCTAssertGreaterThan(layout.sceneWidth, layout.sceneHeight)
    let observation = try assertContinuing(initial, after: layout)
    attach("sensing-system-rotation", "Layout: \(layout)\nLater observation: \(observation)")
    let wide = layout.sizeClass == "regular" && layout.width >= Self.wideSensingWindow
    assertSensingPanel(sideBySide: wide, capture: "sensing-system-landscape")
    try stopExactlyOnce(initial)
  }

  func testSignalLossReturnsThroughNowAndResumesSameSession() throws {
    let initial = try startRecording()
    let loseSignal = app.buttons["Simulate Signal Lost"]
    loseSignal.scrollToHittable(in: app)
    loseSignal.tap()
    try waitForReceipt { $0.phase == "signalLost" }
    app.navigationBars.buttons.firstMatch.tap()
    app.staticTexts["Signal lost."].assertExists()
    let details = app.buttons["home.open-details"]
    details.scrollToHittable(in: app)
    details.tap()
    let retry = app.buttons["Try again"]
    retry.scrollToHittable(in: app)
    retry.tap()
    let resumed = try waitForReceipt { $0.phase == "recording" }
    XCTAssertEqual(resumed.owner, initial.owner)
    XCTAssertEqual(resumed.session, initial.session)
    XCTAssertEqual(resumed.record, initial.record)
    XCTAssertEqual(resumed.starts, initial.starts)
    XCTAssertEqual(resumed.stops, initial.stops)
  }

  func testStopConfirmationSurvivesTraitAndWindowChanges() throws {
    let initial = try startRecording()
    let displayedBefore = try displayedElapsedSeconds()
    app.buttons["scan.stop-sensing"].tap()
    app.alerts["Stop sensing?"].assertExists()
    try exerciseLayoutChanges(from: initial) { _ in
      self.app.alerts["Stop sensing?"].assertExists()
      self.app.alerts.buttons["Stop sensing"].assertHittable()
    }
    app.alerts.buttons["Cancel"].tap()
    let afterCancel = try readReceipt()
    try assertContinuing(initial, after: afterCancel)
    assertRecordingRoute()
    XCTAssertGreaterThan(try displayedElapsedSeconds(), displayedBefore)
    try stopExactlyOnce(initial)
  }

  func testSheetPathAndRecordDetailSurviveTraitAndWindowChanges() throws {
    let initial = try startRecording()
    app.navigationBars.buttons.firstMatch.tap()
    app.buttons["home.account"].assertHittable()
    app.buttons["home.account"].tap()
    app.buttons["account.aboutSensing"].assertHittable()
    app.buttons["account.aboutSensing"].tap()
    try exerciseLayoutChanges(from: initial) { _ in
      self.app.navigationBars["About sensing"].assertExists()
    }
    app.navigationBars["About sensing"].buttons.firstMatch.tap()
    app.buttons["Done"].assertHittable()
    app.buttons["Done"].tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    let card = app.buttons["records.record.\(initial.record)"]
    card.assertHittable()
    card.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    try exerciseLayoutChanges(from: initial) { _ in
      self.app.scrollViews["proof.detail.content"].assertExists()
      self.app.staticTexts["Record ID \(initial.record)"].assertExists()
    }
    let recordID = app.staticTexts["Record ID \(initial.record)"]
    for _ in 0..<8 {
      if recordID.exists && recordID.isHittable { break }
      app.scrollViews["proof.detail.content"].swipeUp()
    }
    recordID.assertHittable()
    XCTAssertEqual(recordID.label, "Record ID \(initial.record)")
    app.returnToRecords()
    app.tabButton("Now").tap()
    app.buttons["home.open-details"].assertHittable()
    app.buttons["home.open-details"].tap()
    try stopExactlyOnce(initial)
  }

  func testSystemWindowResizeKeepsRecordingWhereSupported() throws {
    // Skip before launch when the device cannot supply the starting geometry.
    if UITestLayoutLimits.appWindowCannotReach(width: 600) {
      throw XCTSkip("System window resizing requires a wide starting window")
    }
    let initial = try startRecording()
    guard initial.width >= 600 else {
      try stopExactlyOnce(initial)
      throw XCTSkip("System window resizing requires a wide starting window")
    }
    assertRecordingRoute()
    let displayedBefore = try displayedElapsedSeconds()
    // The diagnostics window has no Stop button. Select the recording window
    // through its content because XCTest does not expose the UIKit window ID.
    let window = app.windows.containing(.button, identifier: "scan.stop-sensing").firstMatch
    window.assertExists()
    let before = try readReceipt()
    let resizeHandle = CGVector(dx: 0.995, dy: 0.995)
    let corner = window.coordinate(withNormalizedOffset: resizeHandle)
    addTeardownBlock { [weak self] in
      guard let self else { return }
      if self.app.state != .runningForeground { self.app.activate() }
      let laidOutReceipt = self.matchingReceipt(timeout: UITestWait.timeout) { $0.hasLaidOutRoot }
      guard let current = laidOutReceipt else {
        let receipt = self.app.staticTexts["adaptive.receipt"]
        let latest = receipt.exists ? receipt.value as? String : nil
        self.attach("system-window-restore-receipt", latest ?? "No receipt read")
        XCTFail("The scene size could not be read, so the iPad window was not restored")
        return
      }
      guard current.sceneSizeDiffers(from: before, by: 10) else { return }

      // The Stop button may already be gone. The diagnostics window is only 1 pt wide.
      let resizedWindow = try XCTUnwrap(self.app.windows.allElementsBoundByIndex.first { $0.frame.width > 1 })
      let resizedCorner = resizedWindow.coordinate(withNormalizedOffset: resizeHandle)
      let destination = resizedCorner.withOffset(CGVector(
        dx: before.sceneWidth - current.sceneWidth,
        dy: before.sceneHeight - current.sceneHeight
      ))
      resizedCorner.press(forDuration: 0.5, thenDragTo: destination)
      try self.waitForReceipt(failureMessage: "iPad window did not return within 10 pt of its original scene size") {
        $0.hasLaidOutRoot && !$0.sceneSizeDiffers(from: before, by: 10)
      }
    }
    // iPad windowing exposes a bottom-trailing resize affordance. Attempt a
    // system gesture, independently of our UIWindow-frame test hook above.
    corner.press(forDuration: 0.5, thenDragTo: window.coordinate(withNormalizedOffset: CGVector(dx: 0.65, dy: 0.75)))
    if app.state != .runningForeground { app.activate() }
    guard let changed = matchingReceipt(timeout: 8, {
      $0.sceneSizeDiffers(from: before, by: 10)
    }) else {
      attach("system-window-resize-attempt", app.debugDescription)
      attach("system-window-resize-geometry", "Before: \(before)\nLatest: \(try receiptText())")
      try stopExactlyOnce(initial)
      throw XCTSkip("The system resize gesture did not change UIWindowScene geometry on this simulator")
    }
    attach("system-window-resize-geometry", "Before: \(before)\nResized: \(changed)")
    let layout = try waitForSettledSceneResize(from: before)
    let observation = try assertContinuing(initial, after: layout)
    attach("system-window-resize-post-layout-observation", "Layout: \(layout)\nLater observation: \(observation)")
    assertRecordingRoute()
    XCTAssertGreaterThan(try displayedElapsedSeconds(), displayedBefore)
    try stopExactlyOnce(initial)
  }

  private func waitForSettledSceneResize(from before: Receipt) throws -> Receipt {
    var previous: Receipt?
    return try waitForReceipt { current in
      guard current.sceneSizeDiffers(from: before, by: 10), current.hasLaidOutRoot else {
        previous = nil
        return false
      }
      defer { previous = current }
      guard let previous else { return false }
      // Two distinct receipts at the same size bracket the layout settling.
      return current.hasSameLayout(as: previous) && current.elapsed > previous.elapsed
    }
  }

  private func startRecording(atLargestTextSize: Bool = false) throws -> Receipt {
    app.launchArguments = ["-beid-ui-test", "-beid-adaptive-continuity", "-beid.sensing.firstTimeHintShown", "NO"]
    if atLargestTextSize {
      app.launchArguments += [
        "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
      ]
    }
    launched = true
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    let join = app.buttons["home.demo.join"]
    if atLargestTextSize {
      join.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    } else {
      join.assertHittable()
    }
    join.tap()
    let receipt = try waitForReceipt { $0.phase == "recording" && !$0.record.isEmpty && $0.observations > 0 }
    XCTAssertNotNil(UUID(uuidString: receipt.owner))
    XCTAssertNotNil(UUID(uuidString: receipt.session))
    XCTAssertNotNil(UUID(uuidString: receipt.record))
    XCTAssertEqual(receipt.starts, 1)
    XCTAssertEqual(receipt.stops, 0)
    XCTAssertEqual(receipt.finalizations, 0)
    return receipt
  }

  private func exerciseLayoutChanges(from initial: Receipt, checkPresentation: (Receipt) throws -> Void) throws {
    for command in ["compact", "regular", "narrow", "full", "compact", "restore"] {
      let before = try readReceipt()
      XCTAssertEqual(notify_post("org.levarac.beid.ui-test.adaptive.\(command)"), 0)
      let layout = try waitForReceipt {
        guard $0.command == command, $0.hasLaidOutRoot else { return false }
        switch command {
        case "compact", "regular": return $0.sizeClass == command && abs($0.width - before.width) < 1
        case "narrow": return $0.width < before.width - 10
        case "full": return $0.width > before.width + 10 && abs($0.width - initial.width) < 1
        case "restore": return $0.sizeClass == initial.sizeClass && abs($0.width - initial.width) < 1
        default: return false
        }
      }
      XCTAssertFalse(layout.sceneSizeDiffers(from: before, by: 1), "The UIKit hook must leave scene size unchanged")
      let observation = try assertContinuing(initial, after: layout)
      try checkPresentation(layout)
      attach("adaptive-\(command)", "Layout: \(layout)\nLater observation: \(observation)")
    }
  }

  @discardableResult
  private func assertContinuing(_ initial: Receipt, after layout: Receipt) throws -> Receipt {
    assertSameRecording(layout, as: initial)
    // The matching layout receipt is the starting point for progress. It can
    // already contain observations that arrived while the layout was changing.
    let current = try waitForReceipt { $0.hasNewObservation(since: layout) }
    assertSameRecording(current, as: initial)
    return current
  }

  private func assertSameRecording(_ current: Receipt, as initial: Receipt) {
    XCTAssertEqual(current.owner, initial.owner, "Resizing must retain the session's coordinator")
    XCTAssertEqual(current.session, initial.session)
    XCTAssertEqual(current.record, initial.record)
    XCTAssertEqual(current.phase, "recording")
    XCTAssertEqual(current.starts, initial.starts)
    XCTAssertEqual(current.stops, initial.stops)
    XCTAssertEqual(current.finalizations, initial.finalizations)
  }

  private func assertRecordingRoute() {
    app.navigationBars["Sensing"].assertExists()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  private func requireWideSensingWindow() throws {
    if UITestLayoutLimits.appWindowCannotReach(width: Self.wideSensingWindow) {
      throw XCTSkip("This simulator cannot host a wide Sensing window")
    }
  }

  private func requireWideSensingWindow(_ initial: Receipt) throws {
    guard initial.sizeClass == "regular", initial.width >= Self.wideSensingWindow else {
      try stopExactlyOnce(initial)
      throw XCTSkip("A regular-width Sensing window was unavailable")
    }
  }

  private func assertSensingPanel(sideBySide: Bool, capture name: String) {
    assertRecordingRoute()
    let radar = app.descendants(matching: .any).matching(identifier: "sensing.radar").firstMatch
    let caption = app.staticTexts["HEARD IN THE LAST 5 MINUTES"]
    let heard = app.staticTexts["DEVICES HEARD"]
    let elapsed = app.staticTexts["ELAPSED"]
    let stop = app.buttons["scan.stop-sensing"]
    let window = app.windows.containing(.button, identifier: "scan.stop-sensing").firstMatch
    for element in [radar, caption, heard, elapsed, window] { element.assertExists() }
    let radarFrame = radar.frame
    let captionFrame = caption.frame
    let heardFrame = heard.frame
    let elapsedFrame = elapsed.frame
    let stopFrame = stop.frame
    attach("\(name)-frames", "Radar: \(radarFrame)\nCaption: \(captionFrame)\nHeard: \(heardFrame)\n"
      + "Elapsed: \(elapsedFrame)\nStop: \(stopFrame)\nWindow: \(window.frame)")
    captureSensing(name)
    XCTAssertFalse([radarFrame, captionFrame, heardFrame, elapsedFrame, stopFrame].contains(where: \.isEmpty))
    XCTAssertTrue(window.frame.contains(stopFrame), "Stop must stay wholly inside the recording window")
    if sideBySide {
      XCTAssertLessThan(max(radarFrame.minY, heardFrame.minY), min(radarFrame.maxY, heardFrame.maxY),
                        "Wide Sensing must put the radar and live facts on the same row")
      XCTAssertLessThanOrEqual(max(radarFrame.maxX, captionFrame.maxX), min(heardFrame.minX, elapsedFrame.minX) + 1,
                               "Radar and live facts must occupy separate columns")
      for frame in [radarFrame, captionFrame, heardFrame, elapsedFrame] {
        XCTAssertTrue(window.frame.contains(frame))
        XCTAssertLessThanOrEqual(frame.maxY, stopFrame.minY, "Stop must not obscure the panel")
      }
    } else {
      XCTAssertLessThanOrEqual(captionFrame.maxY, heardFrame.minY + 1,
                               "Narrow or accessibility Sensing must stack the radar above its facts")
      XCTAssertLessThan(radarFrame.midY, heardFrame.midY)
    }
  }

  private func revealSensingText() {
    let guidance = "Keep the app open nearby to help devices observe each other and keep signed records."
    let scroll = app.scrollViews.containing(.staticText, identifier: guidance).firstMatch
    let stop = app.buttons["scan.stop-sensing"]
    let pinned = stop.frame
    for text in ["HEARD IN THE LAST 5 MINUTES", "DEVICES HEARD", "ELAPSED", guidance] {
      let label = app.staticTexts[text]
      label.scrollToHittable(in: app, within: scroll, ignoringBackgroundTabBar: true)
      XCTAssertEqual(label.label, text)
      XCTAssertLessThanOrEqual(label.frame.maxY, stop.frame.minY)
      stop.assertHittable()
      XCTAssertEqual(stop.frame, pinned, "Scrolling Sensing must not move Stop")
    }
    scroll.swipeDown()
    scroll.swipeDown()
  }

  private func captureSensing(_ name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  private func stopExactlyOnce(_ initial: Receipt) throws {
    app.buttons["scan.stop-sensing"].assertHittable()
    app.buttons["scan.stop-sensing"].tap()
    app.alerts.buttons["Stop sensing"].assertHittable()
    app.alerts.buttons["Stop sensing"].tap()
    let stopped = try waitForReceipt { $0.finalizations == 1 && $0.stops == 1 }
    XCTAssertEqual(stopped.owner, initial.owner)
    XCTAssertEqual(stopped.starts, 1)
    XCTAssertEqual(stopped.savedRecord, initial.record)
    app.buttons["Done"].assertHittable()
    app.buttons["Done"].tap()
    app.staticTexts["home.stopped.title"].assertExists()
    app.buttons["home.saved.view-record"].assertExists()
    let now = app.tabButton("Now")
    now.assertExists()
    XCTAssertTrue(now.isSelected)
    let saved = try readReceipt()
    XCTAssertEqual(saved.owner, initial.owner)
    XCTAssertEqual(saved.starts, 1)
    XCTAssertEqual(saved.stops, 1)
    XCTAssertEqual(saved.finalizations, 1)
    XCTAssertEqual(saved.savedRecord, initial.record)
  }

  private func receiptText() throws -> String {
    let element = app.staticTexts["adaptive.receipt"]
    // Reading value from a missing element records a second, unrelated failure.
    return try XCTUnwrap(element.exists ? element.value as? String : nil, "adaptive.receipt is missing")
  }

  private func displayedElapsedSeconds() throws -> Int {
    let clock = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "^[0-9]+:[0-9]{2}$")).firstMatch
    clock.assertExists()
    let parts = clock.label.split(separator: ":")
    XCTAssertEqual(parts.count, 2)
    let minutes = try XCTUnwrap(parts.first.flatMap { Int($0) })
    let seconds = try XCTUnwrap(parts.last.flatMap { Int($0) })
    return minutes * 60 + seconds
  }

  private func readReceipt() throws -> Receipt {
    try JSONDecoder().decode(Receipt.self, from: Data(receiptText().utf8))
  }

  @discardableResult
  private func waitForReceipt(
    failureMessage: String = "No matching continuity receipt", _ condition: @escaping (Receipt) -> Bool
  ) throws -> Receipt {
    app.staticTexts["adaptive.receipt"].assertExists()
    let match = matchingReceipt(timeout: UITestWait.timeout, condition)
    if match == nil {
      attach("adaptive-wait-failure-receipt", (try? receiptText()) ?? "No receipt read")
      attach("adaptive-wait-failure-hierarchy", app.debugDescription)
    }
    return try XCTUnwrap(match, "\(failureMessage) within \(UITestWait.timeout) seconds")
  }

  private func matchingReceipt(timeout: TimeInterval, _ condition: @escaping (Receipt) -> Bool) -> Receipt? {
    var match: Receipt?
    let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      let receipt = self.app.staticTexts["adaptive.receipt"]
      guard receipt.exists, let text = receipt.value as? String,
            let current = try? JSONDecoder().decode(Receipt.self, from: Data(text.utf8)), condition(current) else {
        return false
      }
      match = current
      return true
    }, object: nil)
    return XCTWaiter.wait(for: [expectation], timeout: timeout) == .completed ? match : nil
  }

  private func attach(_ name: String, _ text: String) {
    let attachment = XCTAttachment(string: text)
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }
}
