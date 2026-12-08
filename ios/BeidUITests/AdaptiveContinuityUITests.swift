// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import XCTest

/// UIKit trait and frame overrides exercise the view hierarchy. A separate
/// system gesture must change UIWindowScene geometry to exercise scene resize.
final class AdaptiveContinuityUITests: XCTestCase {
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
    try exerciseLayoutChanges(from: initial) {
      self.assertRecordingRoute()
    }
    XCTAssertGreaterThan(try displayedElapsedSeconds(), displayedBefore,
                         "The rendered TimelineView must advance as well as the session clock")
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
    try exerciseLayoutChanges(from: initial) {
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
    try exerciseLayoutChanges(from: initial) {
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
    try exerciseLayoutChanges(from: initial) {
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
    app.navigationBars.buttons.firstMatch.tap()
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
    // iPad windowing exposes a bottom-trailing resize affordance. Attempt a
    // system gesture, independently of our UIWindow-frame test hook above.
    window.coordinate(withNormalizedOffset: CGVector(dx: 0.995, dy: 0.995))
      .press(forDuration: 0.5, thenDragTo: window.coordinate(withNormalizedOffset: CGVector(dx: 0.65, dy: 0.75)))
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

  private func startRecording() throws -> Receipt {
    app.launchArguments = ["-beid-ui-test", "-beid-adaptive-continuity", "-beid.sensing.firstTimeHintShown", "NO"]
    launched = true
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()
    let receipt = try waitForReceipt { $0.phase == "recording" && !$0.record.isEmpty && $0.observations > 0 }
    XCTAssertNotNil(UUID(uuidString: receipt.owner))
    XCTAssertNotNil(UUID(uuidString: receipt.session))
    XCTAssertNotNil(UUID(uuidString: receipt.record))
    XCTAssertEqual(receipt.starts, 1)
    XCTAssertEqual(receipt.stops, 0)
    XCTAssertEqual(receipt.finalizations, 0)
    return receipt
  }

  private func exerciseLayoutChanges(from initial: Receipt, checkPresentation: () -> Void) throws {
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
      checkPresentation()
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
    return try XCTUnwrap(element.value as? String)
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
  private func waitForReceipt(_ condition: @escaping (Receipt) -> Bool) throws -> Receipt {
    app.staticTexts["adaptive.receipt"].assertExists()
    let match = matchingReceipt(timeout: UITestWait.timeout, condition)
    if match == nil {
      attach("adaptive-wait-failure-receipt", (try? receiptText()) ?? "No receipt read")
      attach("adaptive-wait-failure-hierarchy", app.debugDescription)
    }
    return try XCTUnwrap(match, "No matching continuity receipt within \(UITestWait.timeout) seconds")
  }

  private func matchingReceipt(timeout: TimeInterval, _ condition: @escaping (Receipt) -> Bool) -> Receipt? {
    var match: Receipt?
    let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let text = self.app.staticTexts["adaptive.receipt"].value as? String,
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
