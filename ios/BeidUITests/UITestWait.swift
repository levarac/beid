// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import UIKit

enum UITestWait {
  // Navigation and accessibility snapshots can take more than five seconds
  // on the hosted iOS runner. Conditions still finish immediately.
  static let timeout: TimeInterval = 30
}

/// Layout limits known before the app launches (beid#878). A test whose
/// coverage needs a window this device can never give the app skips before
/// `launch()`, so a skipped case never launches or terminates the app. Each
/// limit only rules out geometry the app window cannot reach, so it never
/// skips a case the post-launch guard would run; those guards stay in place.
enum UITestLayoutLimits {
  /// `ios/project.yml` declares landscape only under
  /// `UISupportedInterfaceOrientations~ipad`. The runner is built for both
  /// device families, so its idiom is the device's own.
  static var appCanBecomeWiderThanTall: Bool {
    UIDevice.current.userInterfaceIdiom == .pad
  }

  /// The widest window the app can have here, or nil when no limit is known.
  /// A portrait-only app is no wider than the screen's portrait width. The
  /// screen comes from the runner's own scene, so no other app is queried;
  /// without exactly one screen the post-launch check alone decides.
  static var maximumAppWindowWidth: CGFloat? {
    guard !appCanBecomeWiderThanTall else { return nil }
    let screens = Set(UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.screen })
    guard screens.count == 1, let bounds = screens.first?.bounds, !bounds.isEmpty else { return nil }
    return min(bounds.width, bounds.height)
  }

  /// True only when a known limit rules the width out; unknown means launch.
  static func appWindowCannotReach(width: CGFloat) -> Bool {
    guard let limit = maximumAppWindowWidth else { return false }
    return limit < width
  }
}

enum ControlledDemoPhase: String {
  case sensing, eventFound, recording
}

private final class AccessibilityReadTimings: CustomStringConvertible {
  private var entries: [String] = []

  func read<T>(_ name: String, _ value: () -> T) -> T {
    let start = Date()
    let result = value()
    entries.append("\(name) \(String(format: "%.1fs", Date().timeIntervalSince(start)))")
    return result
  }

  var description: String { entries.joined(separator: ", ") }
}

/// One evaluation of `isHittableOnceSettled`: the check that decided it, the
/// frames it saw, and how long each accessibility read took. On a stalled
/// host one read can take tens of seconds (beid#993), so a failure message
/// built from this says whether the app was still moving or the host was
/// slow to answer.
struct SettleObservation: CustomStringConvertible {
  enum Outcome: String {
    case absent, unresolved, empty, offWindow = "off-window", moving, notHittable = "not-hittable", hittable
  }

  var outcome = Outcome.absent
  var frames: [CGRect] = []
  var window: CGRect?
  var reads: [String] = []

  var description: String {
    let seen = frames.map { String(describing: $0) }.joined(separator: " then ")
    return "\(outcome.rawValue); frames=[\(seen)], window=\(window.map { String(describing: $0) } ?? "<not read>"); " +
      "reads: \(reads.joined(separator: ", "))"
  }
}

fileprivate extension UITestWait {
  typealias ScrollFrames = (visible: CGRect, scroll: CGRect)
  typealias ResumeScroll = (SettleObservation, Date?) -> Void

  static func searchForHittable(
    observe: () -> SettleObservation,
    scrollFrames: @escaping () -> ScrollFrames?,
    swipeUp: @escaping () -> Void,
    dragDown: @escaping (ScrollFrames) -> Void,
    wait: (_ resume: ResumeScroll?, _ gestureCounts: () -> String) -> Void
  ) {
    var swipes = 0
    var rechecks = 0
    var drags = 0
    var resumeAfterSettling = false

    // A swipe can leave the content decelerating. Look again before making
    // another gesture. Once the immediate rechecks are used up, let the
    // existing assertion wait resume the search from a settled position.
    while swipes < 5 {
      let observation = observe()
      if observation.outcome == .hittable { return }
      if observation.outcome == .moving {
        guard rechecks < 5 else {
          resumeAfterSettling = true
          break
        }
        rechecks += 1
        continue
      }
      swipeUp()
      swipes += 1
    }

    // A swipe can leave an existing row above the visible scroll area.
    while !resumeAfterSettling, drags < 3 {
      let observation = observe()
      if observation.outcome == .hittable { return }
      if observation.outcome == .moving {
        resumeAfterSettling = true
        break
      }
      guard let target = observation.frames.last, !target.isEmpty,
            let frames = scrollFrames(), target.maxY <= frames.visible.minY else { break }
      dragDown(frames)
      drags += 1
    }

    func resumeScroll(from observation: SettleObservation, deadline: Date?) {
      guard let deadline, Date() < deadline, observation.outcome != .moving,
            observation.outcome != .hittable, swipes < 5 || drags < 3 else { return }
      // Lazy rows can disappear from the tree. Keep searching forward while
      // no row is present, or choose the gesture from its settled frame.
      if observation.outcome == .absent {
        guard swipes < 5, Date() < deadline else { return }
        swipeUp()
        swipes += 1
        return
      }
      guard let target = observation.frames.last, !target.isEmpty, observation.window != nil,
            let frames = scrollFrames(), Date() < deadline else { return }
      if target.minY < frames.visible.minY, drags < 3 {
        dragDown(frames)
        drags += 1
      } else if target.maxY > frames.visible.maxY, swipes < 5 {
        swipeUp()
        swipes += 1
      }
    }

    wait(resumeAfterSettling ? resumeScroll : nil) {
      "swipes=\(swipes) rechecks=\(rechecks) drags=\(drags)"
    }
  }
}

extension XCUIElement {
  func assertExists(file: StaticString = #filePath, line: UInt = #line) {
    XCTAssertTrue(
      waitForExistence(timeout: UITestWait.timeout),
      "Element did not appear within \(UITestWait.timeout)s: \(exists ? identifier : "<absent>")",
      file: file, line: line
    )
  }

  /// The element's frame, or nil when its query does not resolve right now.
  /// `snapshot()` reports an unresolvable query by throwing; reading `frame`
  /// instead records a test failure.
  var resolvedFrame: CGRect? { (try? snapshot())?.frame }

  /// What the query resolves to now, for failure messages: whether the
  /// element exists, its snapshot frame or the error `snapshot()` threw, and
  /// the app window's snapshot. Each read is timed, because on a stalled
  /// host a single accessibility query can take tens of seconds (beid#993).
  var resolutionDescription: String {
    func timed(_ read: () -> String) -> String {
      let start = Date()
      let value = read()
      return "\(value) (\(String(format: "%.1f", Date().timeIntervalSince(start)))s)"
    }
    func snapshotFrame(of element: XCUIElement) -> String {
      do { return String(describing: try element.snapshot().frame) } catch { return "snapshot threw: \(error)" }
    }
    let present = timed { String(exists) }
    let element = timed { snapshotFrame(of: self) }
    let window = timed { snapshotFrame(of: XCUIApplication().windows.firstMatch) }
    return "exists=\(present), frame=\(element), window=\(window)"
  }

  /// `isHittable` for an element that may be in transition (beid#993).
  /// XCTest's `isHittable` records "Failed to determine hittability" itself,
  /// which fails the test at once, when the element has no valid activation
  /// point: its frame is empty or entirely outside the screen, as while a
  /// keyboard or sheet animation moves it. Read it only for an element whose
  /// frame is non-empty, intersects the app window and is the same in two
  /// consecutive snapshots. Anything else reads as "not hittable yet", so a
  /// wait keeps polling and fails only at its own timeout.
  var isHittableOnceSettled: Bool { observeSettling().outcome == .hittable }

  /// The reads behind `isHittableOnceSettled`, in order, stopping at the first
  /// one that decides. Each read resolves the query against the app's
  /// accessibility tree, which costs seconds on a saturated host, so a wait
  /// that already read `exists` passes `knownToExist` and skips that read;
  /// the same deadline then holds more evaluations.
  private func observeSettling(
    knownToExist: Bool = false, checkingOffWindowMotion: Bool = false
  ) -> SettleObservation {
    var observation = SettleObservation()
    func timed<T>(_ name: String, _ read: () -> T) -> T {
      let start = Date()
      let value = read()
      observation.reads.append("\(name) \(String(format: "%.1f", Date().timeIntervalSince(start)))s")
      return value
    }
    if !knownToExist {
      guard timed("exists", { exists }) else { return observation }
    }
    guard let frame = timed("frame", { resolvedFrame }) else {
      observation.outcome = .unresolved
      return observation
    }
    observation.frames.append(frame)
    guard !frame.isEmpty else {
      observation.outcome = .empty
      return observation
    }
    let window = timed("window", { XCUIApplication().windows.firstMatch.resolvedFrame })
    observation.window = window
    guard let window else {
      observation.outcome = .offWindow
      return observation
    }
    let onWindow = frame.intersects(window)
    guard onWindow || checkingOffWindowMotion else {
      observation.outcome = .offWindow
      return observation
    }
    // Two equal snapshots mean the element is at rest, so XCTest can compute
    // an activation point; a keyboard or sheet still moving it would make
    // `isHittable` record "Failed to determine hittability" and fail the test.
    let second = timed("frame", { resolvedFrame })
    if let second { observation.frames.append(second) }
    guard second == frame else {
      observation.outcome = .moving
      return observation
    }
    guard onWindow else {
      observation.outcome = .offWindow
      return observation
    }
    observation.outcome = timed("isHittable", { isHittable }) ? .hittable : .notHittable
    return observation
  }

  func assertHittable(
    file: StaticString = #filePath, line: UInt = #line, failureContext: @autoclosure () -> String = ""
  ) {
    assertHittable(file: file, line: line, failureContext: failureContext, resumeScroll: nil)
  }

  private func assertHittable(
    file: StaticString, line: UInt, failureContext: () -> String,
    resumeScroll: UITestWait.ResumeScroll?
  ) {
    let (state, passed, target) = waitForState { present, _, deadline in
      let observation = present ? self.observeSettling(
        knownToExist: true, checkingOffWindowMotion: resumeScroll != nil && deadline != nil
      ) : SettleObservation()
      let outcome = observation.outcome
      resumeScroll?(observation, deadline)
      return (outcome == .hittable, present ? observation.description : "absent")
    }
    XCTAssertTrue(
      passed,
      "Element did not become hittable within \(UITestWait.timeout)s; " +
        "exists=\(state.exists), hittable=\(state.satisfied)\(failureContext())\n\(target)",
      file: file, line: line
    )
  }

  func assertDisappears(file: StaticString = #filePath, line: UInt = #line) {
    let (state, passed, target) = waitForState { present, _, _ in (!present, present ? "present" : "absent") }
    XCTAssertTrue(
      passed,
      "Element remained present after \(UITestWait.timeout)s; exists=\(state.exists)\n\(target)",
      file: file, line: line
    )
  }

  /// Waits for this element or a transition from the source to the destination.
  /// Returns whether the successful observation saw this element.
  func assertExistsOrTransition(
    to destination: XCUIElement, from source: XCUIElement, failureContext: String,
    file: StaticString = #filePath, line: UInt = #line
  ) -> Bool {
    let (state, passed, diagnostics) = waitForState { present, timings, _ in
      if present { return (true, "primary element present") }
      guard timings.read("destination exists", { destination.exists }) else {
        return (false, "primary element and destination absent")
      }
      let sourceExists = timings.read("source exists") { source.exists }
      return (!sourceExists, "primary element absent, destination present, source exists=\(sourceExists)")
    }
    XCTAssertTrue(passed, "\(failureContext)\n\(diagnostics)", file: file, line: line)
    return state.exists
  }

  /// `condition` gets whether the element exists and can record the reads it
  /// makes before settling. The deadline is nil for the final observation.
  private func waitForState(
    _ condition: @escaping (Bool, AccessibilityReadTimings, Date?) -> (satisfied: Bool, observed: String)
  ) -> (state: (exists: Bool, satisfied: Bool), passed: Bool, target: String) {
    func seconds(_ value: TimeInterval) -> String { String(format: "%.1fs", value) }
    let started = Date()
    let deadline = started.addingTimeInterval(UITestWait.timeout)
    var evaluations = 0
    var slowest: TimeInterval = 0
    var firstSeen: TimeInterval?
    var last = "none"
    func capture(deadline: Date?) -> (exists: Bool, satisfied: Bool) {
      let start = Date()
      let timings = AccessibilityReadTimings()
      let present = timings.read("exists") { exists }
      if present, firstSeen == nil { firstSeen = Date().timeIntervalSince(started) }
      let (satisfied, observed) = condition(present, timings, deadline)
      let duration = Date().timeIntervalSince(start)
      evaluations += 1
      slowest = max(slowest, duration)
      last = "at \(seconds(start.timeIntervalSince(started))) took \(seconds(duration)): \(observed); " +
        "initial reads: \(timings)"
      return (present, satisfied)
    }

    var state = (exists: false, satisfied: false)
    let expectation = XCTNSPredicateExpectation(
      predicate: NSPredicate { _, _ in
        state = capture(deadline: deadline)
        return state.satisfied
      },
      object: nil
    )
    let outcome = XCTWaiter.wait(for: [expectation], timeout: UITestWait.timeout)
    let inDeadline = (evaluations: evaluations, last: last)
    var afterDeadline = "not run"
    if outcome == .timedOut {
      state = capture(deadline: nil)
      afterDeadline = last
    }
    let passed = state.satisfied && (outcome == .completed || outcome == .timedOut)
    // Preserve the last evaluation and read the query only for a failure.
    // Resolving identifier while views transition can fail on duplicate matches.
    // Few evaluations with a slow one mean the app stopped answering
    // accessibility queries, not that the element stayed in its old state.
    let target = passed ? "" :
      "waited \(seconds(Date().timeIntervalSince(started))), " +
      "evaluations in deadline=\(inDeadline.evaluations), slowest=\(seconds(slowest)), " +
      "first seen at \(firstSeen.map(seconds) ?? "never")\n" +
      "last evaluation in deadline \(inDeadline.last)\n" +
      "evaluation after deadline \(afterDeadline)\n" +
      "now: \(resolutionDescription)\n\(String(debugDescription.suffix(2048)))"
    return (state, passed, target)
  }

  /// Wait for the destination's scroll view before querying or scrolling its
  /// children. Existence alone does not mean a row can safely be tapped.
  func scrollToHittable(in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
    app.scrollViews.firstMatch.assertHittable(file: file, line: line)
    // On iPad, Records shows the list beside the detail and the list is the
    // first scroll view, so pick the settled pane under the target before each
    // gesture, waiting briefly while a transition is still moving. On iPhone,
    // or while the target or window cannot be read, use the first scroll view.
    var regularWidth: Bool?
    func scrollView() -> XCUIElement {
      if regularWidth == nil { regularWidth = app.regularWidthLayoutIfReadable }
      guard regularWidth == true else { return app.scrollViews.firstMatch }
      let deadline = Date().addingTimeInterval(3)
      while let x = resolvedFrame?.midX {
        if let pane = app.scrollView(spanning: x) { return pane }
        guard Date() < deadline else { break }
        Thread.sleep(forTimeInterval: 0.25)
      }
      return app.scrollViews.firstMatch
    }
    // A drag uses the frames read just before it, so it drags that same pane.
    var measuredPane: XCUIElement?
    UITestWait.searchForHittable(
      observe: { observeSettling() },
      scrollFrames: {
        let pane = scrollView()
        measuredPane = pane
        let scrollFrame = pane.frame
        let visible = app.visibleScrollFrame(for: scrollFrame)
        return visible.isEmpty ? nil : (visible, scrollFrame)
      },
      swipeUp: { scrollView().swipeUp() },
      dragDown: { frames in
        (measuredPane ?? scrollView()).drag(in: frames.visible, scrollFrame: frames.scroll, upward: false)
      }
    ) { resumeScroll, gestureCounts in
      assertHittable(
        file: file, line: line,
        failureContext: {
          "\nScroll gestures: \(gestureCounts()) lastFrame=\(exists ? String(describing: frame) : "<absent>")"
        },
        resumeScroll: resumeScroll
      )
    }
  }

  /// Scroll an existing target into a specific screen's usable content area.
  /// Check its full frame as well as the accessibility hit test.
  func scrollToHittable(
    in app: XCUIApplication, within scrollView: XCUIElement,
    ignoringBackgroundTabBar: Bool = false,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    scrollView.assertExists(file: file, line: line)
    assertExists(file: file, line: line)

    var drags = 0
    for _ in 0..<5 {
      let scrollFrame = scrollView.frame
      let visible = app.visibleScrollFrame(for: scrollFrame, ignoringBackgroundTabBar: ignoringBackgroundTabBar)
      let target = frame
      guard !visible.isEmpty, !target.isEmpty, !visible.contains(target) else { break }
      scrollView.drag(in: visible, scrollFrame: scrollFrame, upward: target.minY >= visible.minY)
      drags += 1
    }

    let (state, passed, target) = waitForState { present, timings, _ in
      guard present else { return (false, "absent") }
      guard let frame = timings.read("target frame", { self.resolvedFrame }),
            let scrollFrame = timings.read("scroll view frame", { scrollView.resolvedFrame }) else {
        return (false, "element or scroll view did not resolve")
      }
      let viewport = app.visibleScrollFrame(
        for: scrollFrame, ignoringBackgroundTabBar: ignoringBackgroundTabBar, timings: timings
      )
      guard viewport.contains(frame) else { return (false, "frame \(frame) outside viewport \(viewport)") }
      let observation = self.observeSettling(knownToExist: true)
      return (observation.outcome == .hittable, observation.description)
    }
    XCTAssertTrue(
      passed,
      "Element did not become hittable inside the scroll viewport within \(UITestWait.timeout)s; " +
        "exists=\(state.exists), drags=\(drags), lastFrame=\(exists ? String(describing: frame) : "<absent>")\n\(target)",
      file: file, line: line
    )
  }

  private func drag(in visible: CGRect, scrollFrame: CGRect, upward: Bool) {
    let center = coordinate(withNormalizedOffset: .zero).withOffset(CGVector(
      dx: visible.midX - scrollFrame.minX, dy: visible.midY - scrollFrame.minY
    ))
    let offset = visible.height * (upward ? 0.25 : -0.25)
    let start = center.withOffset(CGVector(dx: 0, dy: offset))
    let end = center.withOffset(CGVector(dx: 0, dy: -offset))
    start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.1)
  }
}

/// The narrowest window that shows two panes side by side.
private let regularWidthMinimum: CGFloat = 680

extension XCUIApplication {
  /// CoreSimulator overrides OS_ACTIVITY_DT_MODE, so the app redirects its
  /// own standard streams in UI tests and keeps unified logging enabled.
  func launchBeid() {
    let quietStreams = "-beid-ui-test-quiet-streams"
    if !launchArguments.contains(quietStreams) {
      launchArguments.append(quietStreams)
    }
    launch()
  }

  func visibleScrollFrame(for scrollFrame: CGRect, ignoringBackgroundTabBar: Bool = false) -> CGRect {
    visibleScrollFrame(for: scrollFrame, ignoringBackgroundTabBar: ignoringBackgroundTabBar, timings: nil)
  }

  /// The tallest settled, hittable scroll view whose horizontal span holds
  /// `x`, or nil while none is at rest. Reads never record a failure.
  func scrollView(spanning x: CGFloat) -> XCUIElement? {
    var best: (element: XCUIElement, height: CGFloat)?
    for candidate in scrollViews.allElementsBoundByIndex {
      guard let frame = candidate.resolvedFrame, frame.minX <= x, x <= frame.maxX,
            frame.height > (best?.height ?? 0), candidate.isHittableOnceSettled else { continue }
      best = (candidate, frame.height)
    }
    return best?.element
  }

  fileprivate func visibleScrollFrame(
    for scrollFrame: CGRect, ignoringBackgroundTabBar: Bool, timings: AccessibilityReadTimings?
  ) -> CGRect {
    func read<T>(_ name: String, _ value: () -> T) -> T {
      guard let timings else { return value() }
      return timings.read(name, value)
    }

    let window = windows.firstMatch
    let viewport = scrollFrame.intersection(read("viewport window frame") { window.frame })
    guard !viewport.isEmpty else { return .null }
    let navigationBar = window.navigationBars.firstMatch
    let tabBar = window.tabBars.firstMatch
    let navigationFrame = read("viewport navigation bar exists", { navigationBar.exists })
      ? read("viewport navigation bar frame", { navigationBar.frame }) : .null
    // The presenting screen can keep its tab bar in the accessibility tree behind a sheet.
    let tabFrame = !ignoringBackgroundTabBar && read("viewport tab bar exists", { tabBar.exists })
      ? read("viewport tab bar frame", { tabBar.frame }) : .null

    // Only bars on the corresponding edge can cover the central drag path.
    let top = navigationFrame.intersects(viewport) && navigationFrame.midY < viewport.midY &&
      navigationFrame.minX <= viewport.midX && navigationFrame.maxX >= viewport.midX
      ? max(viewport.minY, navigationFrame.maxY) : viewport.minY
    let bottom = tabFrame.intersects(viewport) && tabFrame.midY > viewport.midY &&
      tabFrame.minX <= viewport.midX && tabFrame.maxX >= viewport.midX
      ? min(viewport.maxY, tabFrame.minY) : viewport.maxY
    guard top < bottom else { return .null }
    return CGRect(x: viewport.minX, y: top, width: viewport.width, height: bottom - top)
  }

  /// Opt-in only: other UI tests keep the established timed demo behavior.
  func launchControlledDemo(extraArguments: [String] = []) {
    launchArguments = ["-beid-ui-test", "-beid-controlled-demo"] + extraArguments
    launchBeid()
  }

  /// Consume one receipt at a time, waiting for the actual interpreter to
  /// reach its next pause. The golden scenario has four pause boundaries.
  /// No target phase is assigned by the test or by the fixture control.
  func advanceDemo(
    to phase: ControlledDemoPhase, file: StaticString = #filePath, line: UInt = #line
  ) {
    for _ in 0..<4 {
      let input = buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "demo.advance.")).firstMatch
      input.assertHittable(file: file, line: line)
      if input.value as? String == phase.rawValue { return }
      let receipt = input.identifier
      input.tap()
      buttons[receipt].assertDisappears(file: file, line: line)
    }
    XCTFail("The golden demo did not hold \(phase.rawValue) at a pause boundary", file: file, line: line)
  }

  func tabButton(_ label: String) -> XCUIElement {
    // UIKit can place tabs outside a tab bar in a wide window on any device.
    let tab = tabBars.buttons[label]
    if tab.exists { return tab }
    return buttons.matching(NSPredicate(format: "label == %@", label)).firstMatch
  }

  /// UIKit delivers the regular horizontal size class to a window roughly
  /// from 680 points up (iPad full screen and large splits; not iPhone
  /// portrait). The XCUI window frame is the app's observable geometry; the
  /// runner process's own traits are not the app's.
  var hasRegularWidthLayout: Bool {
    let window = windows.firstMatch
    window.assertExists()
    return window.frame.width >= regularWidthMinimum
  }

  /// `hasRegularWidthLayout` without recording a failure: nil while the
  /// window cannot be read.
  var regularWidthLayoutIfReadable: Bool? {
    windows.firstMatch.resolvedFrame.map { $0.width >= regularWidthMinimum }
  }

  /// How many columns Now must give its nearby event cards at a text size
  /// below the accessibility sizes: `max(1, floor((U + 24) / (260 + 24)))` for
  /// the width U inside Now's margins and group (DESIGN.md, "Now and Record
  /// saved").
  /// The window's width and size class come from the layout receipt, so the
  /// app must be launched with `-beid-adaptive-continuity`.
  func nowNearbyCardColumns(file: StaticString = #filePath, line: UInt = #line) -> Int {
    var columns = 0
    let laidOut = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let value = self.staticTexts["adaptive.receipt"].value as? String,
            let fields = try? JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any],
            let width = fields["width"] as? Double, let root = fields["rootWidth"] as? Double,
            let sizeClass = fields["sizeClass"] as? String, !sizeClass.isEmpty,
            width > 0, abs(width - root) < 1 else { return false }
      // Regular width has 20-point margins and a centered group of at most
      // 600 points; compact width has 16-point margins and no cap.
      let offered = sizeClass == "regular" ? min(width - 2 * 20, 600) : width - 2 * 16
      columns = max(1, Int((offered + 24) / (260 + 24)))
      return true
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [laidOut], timeout: UITestWait.timeout), .completed,
                   "The layout receipt did not report a laid-out window", file: file, line: line)
    return columns
  }

  var recordsTitle: XCUIElement {
    let paneTitle = staticTexts["records.primary.title"]
    return paneTitle.exists ? paneTitle : navigationBars.staticTexts["Records"]
  }

  func openRecordsByEvent() {
    let recordsTab = tabButton("Records")
    recordsTab.assertHittable()
    recordsTab.tap()
    if scrollViews["records.events"].exists { return }
    selectRecordsGrouping("By event")
    scrollViews["records.events"].assertExists()
  }

  func popRecordsDetail(leaving source: XCUIElement? = nil, file: StaticString = #filePath, line: UInt = #line) {
    let back = navigationBars.buttons["BackButton"]
    back.assertHittable(file: file, line: line)
    back.tap()
    source?.assertDisappears(file: file, line: line)
  }

  func returnToRecords(file: StaticString = #filePath, line: UInt = #line) {
    let clearSelection = buttons["records.detail.back"]
    if clearSelection.exists {
      clearSelection.assertHittable(file: file, line: line)
      clearSelection.tap()
    } else {
      popRecordsDetail(file: file, line: line)
    }
  }

  func selectRecordsGrouping(_ label: String, file: StaticString = #filePath, line: UInt = #line) {
    let options = navigationBars.buttons["records.grouping"]
    options.assertHittable(file: file, line: line)
    options.tap()
    // Native Picker menu items omit identifiers, so use the English UI-test label.
    let item = buttons[label]
    item.assertHittable(file: file, line: line)
    item.tap()
    item.assertDisappears(file: file, line: line)
  }
}

final class ScrollHittabilityTests: XCTestCase {
  private enum Gesture { case swipeUp, dragDown }

  func testResumesSwipingWhenTargetSettlesBelowViewport() {
    assertRecovery(at: 110, expected: [.swipeUp, .swipeUp])
  }

  func testDragsBackWhenTargetSettlesAboveViewport() {
    assertRecovery(at: -20, expected: [.swipeUp, .dragDown])
  }

  func testDragsBackWhenTargetSettlesPartlyAboveViewport() {
    assertRecovery(at: 6, expected: [.swipeUp, .dragDown])
  }

  func testWaitsWhenTargetSettlesInsideViewportButIsNotHittable() {
    assertRecovery(at: 10, expected: [.swipeUp])
  }

  func testDoesNotScrollOnFinalObservation() {
    assertRecovery(at: 110, deadline: nil, expected: [.swipeUp])
  }

  func testHittableTargetReturnsOnFirstObservation() {
    var observations = 0
    UITestWait.searchForHittable(
      observe: {
        observations += 1
        return SettleObservation(outcome: .hittable)
      },
      scrollFrames: {
        XCTFail("A hittable target needs no viewport read")
        return nil
      },
      swipeUp: { XCTFail("A hittable target needs no swipe") },
      dragDown: { _ in XCTFail("A hittable target needs no drag") }
    ) { _, _ in
      XCTFail("A hittable target needs no further wait")
    }
    XCTAssertEqual(observations, 1)
  }

  private func assertRecovery(
    at y: CGFloat, deadline: Date? = .distantFuture, expected: [Gesture],
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let window = CGRect(x: 0, y: 0, width: 100, height: 100)
    let viewport = CGRect(x: 0, y: 10, width: 100, height: 80)
    let settledFrame = CGRect(x: 20, y: y, width: 20, height: 6)
    let outcome: SettleObservation.Outcome = settledFrame.intersects(window) ? .notHittable : .offWindow
    let settled = SettleObservation(outcome: outcome, frames: [settledFrame, settledFrame], window: window)
    let moving = SettleObservation(
      outcome: .moving, frames: [settledFrame.offsetBy(dx: 0, dy: 1), settledFrame], window: window
    )
    var gestures: [Gesture] = []
    var observations = 0
    var enteredWait = false

    UITestWait.searchForHittable(
      observe: {
        observations += 1
        return observations == 1 ? SettleObservation() : moving
      },
      scrollFrames: { (visible: viewport, scroll: viewport) },
      swipeUp: { gestures.append(.swipeUp) },
      dragDown: { _ in gestures.append(.dragDown) }
    ) { resume, _ in
      enteredWait = true
      XCTAssertEqual(observations, 7, file: file, line: line)
      guard let resume else {
        XCTFail("Expected recovery after five immediate rechecks", file: file, line: line)
        return
      }
      resume(moving, .distantFuture)
      resume(settled, .distantPast)
      XCTAssertEqual(gestures, [.swipeUp], file: file, line: line)
      resume(settled, deadline)
    }

    XCTAssertTrue(enteredWait, file: file, line: line)
    XCTAssertEqual(gestures, expected, file: file, line: line)
  }
}
