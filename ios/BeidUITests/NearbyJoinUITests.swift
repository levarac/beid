import UIKit
import XCTest

/// Witnesses the production Button action, not a direct call to its helper.
final class NearbyJoinUITests: XCTestCase {
  func testExplicitStopStaysQuietUntilLookForEvents() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-nearby-join-fixture"]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    let join = app.buttons["home.nearby.join.9adc61d60dda843e"]
    join.assertHittable()
    join.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    app.buttons["scan.stop-sensing"].tap()
    let stopped = app.staticTexts["home.stopped.title"]
    stopped.assertExists()
    XCTAssertEqual(stopped.label, "Sensing stopped")
    XCTAssertTrue(app.staticTexts["No Record was created for this session."].exists)
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    XCTAssertFalse(join.exists)
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
    XCUIDevice.shared.press(.home)
    app.activate()
    stopped.assertExists()
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    XCTAssertFalse(join.exists)
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = "now-after-stop-no-record"
    attachment.lifetime = .keepAlways
    add(attachment)
    let look = app.buttons["home.look-for-events"]
    look.assertHittable()
    XCTAssertEqual(look.label, "Look for events")
    look.tap()
    app.staticTexts["home.listening"].assertExists()
    XCTAssertFalse(stopped.exists)
  }

  func testVerifiedNearbyCardContainsRegistrationPeriodWithoutAnOrganizerTile() throws {
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-nearby-join-fixture"]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()

    let card = app.buttons["home.nearby.join.9adc61d60dda843e"]
    card.assertHittable()
    XCTAssertFalse(app.staticTexts["FROM THE ORGANIZER"].exists)
    let period = try XCTUnwrap(card.value as? String)
    XCTAssertFalse(period.isEmpty, "The verified registration period belongs to the nearby event card")
    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = "now-verified-registration-period"
    screenshot.lifetime = .keepAlways
    add(screenshot)
  }

  func testOnlyJoinButtonJoinsItsVerifiedEventExactlyOnce() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-nearby-join-fixture", "-beid-nearby-sending-choice"]
    app.launchBeid()

    app.buttons["Continue"].tap()
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    app.buttons["bluetooth.permission.continue"].tap()
    let receipt = app.staticTexts["fixture.nearby-join.receipt"]
    XCTAssertTrue(receipt.waitForExistence(timeout: 5))
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    let card = app.buttons["home.nearby.join.9adc61d60dda843e"]
    XCTAssertTrue(card.waitForExistence(timeout: 5))
    XCTAssertTrue(card.isEnabled)
    XCTAssertTrue(card.isHittable)
    XCTAssertGreaterThan(card.frame.width, 180, "The button must span the card, including the trailing padding")
    XCTAssertEqual(card.label, "Join Sample gathering")
    XCTAssertFalse(app.staticTexts["FOUND NEARBY"].exists)
    XCTAssertFalse(app.staticTexts["NAME ANNOUNCED NEARBY"].exists)
    XCTAssertFalse(app.staticTexts["EVENT REGISTRATION CHECKED"].exists)
    app.staticTexts["Sample gathering"].tap()
    XCTAssertEqual(receipt.label, "joins=0 event=none", "The card body must not join")
    card.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.30)).tap()

    let notice = app.scrollViews["firstUpload.notice"]
    notice.assertExists()
    app.buttons["firstUpload.continue"].assertHittable()
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    let top = notice.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.01))
    let bottom = notice.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85))
    top.press(forDuration: 0.1, thenDragTo: bottom)
    notice.assertDisappears()

    // This value changes only when the native engine seam receives a capability.
    // Entering .sensing before permissions complete is not a successful join.
    let expected = "joins=1 event=5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195"
    let joined = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "label == %@", expected), object: receipt
    )
    XCTAssertEqual(XCTWaiter.wait(for: [joined], timeout: 5), .completed)
    XCTAssertFalse(card.exists, "the production pre-join cards disappear after admission")
  }

  func testUnverifiedNearbyCardIsVisibleButCannotJoin() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-nearby-join-fixture", "-beid-nearby-unverified-fixture"]
    app.launchBeid()

    app.buttons["Continue"].tap()
    let permission = app.buttons["bluetooth.permission.continue"]
    permission.assertHittable()
    permission.tap()

    let card = app.buttons["home.nearby.join.9adc61d60dda843e"]
    card.assertHittable()
    XCTAssertTrue(card.label.contains("Sample gathering"))
    XCTAssertFalse(card.isEnabled)
    XCTAssertEqual(card.label, "Join Sample gathering")
    XCTAssertTrue(app.staticTexts["Checking event availability…"].exists)

    let receipt = app.staticTexts["fixture.nearby-join.receipt"]
    receipt.assertExists()
    let originalReceipt = receipt.label
    XCTAssertEqual(originalReceipt, "joins=0 event=none")
    // Send an actual touch even though SwiftUI exposes the Button as disabled.
    card.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    XCTAssertTrue(card.exists)
    XCTAssertEqual(receipt.label, originalReceipt)
  }
}

/// Exercises the home actions through their visible controls.
final class NowNavigationUITests: XCTestCase {
  private let app = XCUIApplication()

  private struct NowAuditFinding {
    let type: XCUIAccessibilityAuditType
    let elementIsMissing: Bool
    var fields: [String: String]

    var matchesAnonymousTabDiagnostic: Bool {
      type == .dynamicType
        && elementIsMissing
        && fields["description"] == "Dynamic Type font sizes are partially unsupported"
        && fields["detail"] == "User will not be able to change the font size of this UILabel"
    }
  }

  @MainActor
  func testNowAccessibilityAuditAcrossStatesAndTextSizes() throws {
    var failures = try runNowAccessibilityAudit(contentOnly: false)
    if UIDevice.current.userInterfaceIdiom == .pad {
      failures += try runNowAccessibilityAudit(contentOnly: true)
    }
    XCTAssertTrue(failures.isEmpty, failures.joined(separator: "\n"))
  }

  @MainActor
  private func runNowAccessibilityAudit(contentOnly: Bool) throws -> [String] {
    let states: [(name: String, args: [String], heading: String, marker: XCUIElement)] = [
      (
        "candidate", ["-beid-home-frame-04b", "-beid-nearby-join-fixture"], "Event found.",
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "home.nearby.join.")).firstMatch
      ),
      (
        "code-entry", ["-beid-now-standby-fixture", "-beid-now-capture-not-found"], "Not found yet.",
        app.buttons["home.enter-code"]
      ),
      ("listening", ["-beid-home-frame-04b"], "Listening.", app.buttons["home.enter-code"]),
      (
        "paused", ["-beid-home-frame-04", "-beid-now-capture-recent", "-beid-now-bluetooth-off-fixture"],
        "Sensing paused.", app.otherElements["home.live-panel"]
      ),
      (
        "bluetooth-off", ["-beid-home-frame-04b", "-beid-now-bluetooth-off-fixture"], "Listening paused.",
        app.staticTexts["home.bluetooth.warning"]
      )
    ]
    let sizes = [
      ("default", "UICTContentSizeCategoryL"),
      ("accessibility-xxxl", "UICTContentSizeCategoryAccessibilityXXXL")
    ]
    let auditTypes: [(XCUIAccessibilityAuditType, String)] = [
      (.contrast, "contrast"),
      (.elementDetection, "element detection"),
      (.hitRegion, "hit region"),
      (.sufficientElementDescription, "element description"),
      (.textClipped, "clipped text"),
      (.trait, "trait"),
      (.dynamicType, "Dynamic Type")
    ]

    var failures: [String] = []
    var defaultCodeLabel: CGRect?
    for (size, category) in sizes {
      for state in states {
        let mode = contentOnly ? "now-audit-content-only" : "now-audit"
        let name = "\(mode)-\(state.name)-\(size)"
        try XCTContext.runActivity(named: name) { activity in
          app.launchArguments = ["-beid-ui-test", "-beid-now-capture"] + state.args + [
            "-UIPreferredContentSizeCategoryName", category
          ]
          if contentOnly {
            app.launchArguments.append("-beid-now-audit-without-tabs")
          }
          app.launchBeid()
          defer { app.terminate() }

          let heading = app.staticTexts[state.heading]
          guard heading.waitForExistence(timeout: 8), state.marker.exists else {
            failures.append("Could not establish \(name)")
            return
          }

          if contentOnly, app.tabButton("Now").exists || app.tabButton("Records").exists {
            failures.append("\(name) — the content-only fixture must omit the tab controls")
          }

          let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
          screenshot.name = "\(name)-screen"
          screenshot.lifetime = .keepAlways
          activity.add(screenshot)

          let isWideIPad = UIDevice.current.userInterfaceIdiom == .pad && app.hasRegularWidthLayout
          var findings: [NowAuditFinding] = []
          var auditError: String?
          do {
            try app.performAccessibilityAudit(for: .all) { issue in
              let element = issue.element
              findings.append(NowAuditFinding(type: issue.auditType, elementIsMissing: element == nil, fields: [
                "type": auditTypes.first { $0.0 == issue.auditType }?.1 ?? "raw \(issue.auditType.rawValue)",
                "identifier": element?.identifier ?? "",
                "label": element?.label ?? "",
                "elementType": element.map { String(describing: $0.elementType) } ?? "",
                "elementIsMissing": String(element == nil),
                "description": issue.compactDescription,
                "detail": issue.detailedDescription
              ]))
              // Collect the entire condition before evaluating each finding.
              return true
            }
          } catch {
            auditError = String(describing: error)
            failures.append("Audit did not run for \(name): \(error)")
          }

          let tabLabels = isWideIPad && !contentOnly ? nowNativeTabLabels() : []
          let tabCandidates = findings.indices.filter { findings[$0].matchesAnonymousTabDiagnostic }
          let allowsTabPair = isWideIPad && !contentOnly && tabCandidates.count == 2
            && tabLabels.sorted() == ["Now", "Records"]
          let missingElementCount = findings.filter(\.elementIsMissing).count
          if contentOnly, missingElementCount != 0 {
            failures.append("\(name) — the paired content-only audit requires zero element-less findings")
          } else if !contentOnly, !tabCandidates.isEmpty, !allowsTabPair {
            failures.append(
              "\(name) — the anonymous UIKit Dynamic Type exception requires a regular-width iPad with "
                + "exactly the Now and Records tab buttons and a pair of matching findings (0 also valid). "
                + "Observed regular-width iPad=\(isWideIPad), tabs=\(tabLabels), findings=\(tabCandidates.count)."
            )
          }

          for index in findings.indices {
            let finding = findings[index]
            let identifier = finding.fields["identifier"] ?? ""
            let label = finding.fields["label"] ?? ""
            var reason = Self.nowAuditException(
              finding.type, state: state.name, size: size,
              identifier: identifier, label: label, elementIsMissing: finding.elementIsMissing
            )
            if isWideIPad, !finding.elementIsMissing, reason == nil {
              reason = Self.nowWideIPadAuditException(
                finding.type, state: state.name, size: size, identifier: identifier, label: label
              )
            }
            if allowsTabPair, tabCandidates.contains(index) {
              reason = "Measured on iPadOS 27.0 (iPad Pro 13-inch M5 simulator): top tab titles stay near the default "
                + "size at Accessibility XXXL, and long press shows no Large Content Viewer. "
                + "The paired content-only audit requires zero element-less findings."
            }
            findings[index].fields["allowlistReason"] = reason
          }

          var report: [String: Any] = [
            "state": state.name,
            "size": size,
            "category": category,
            "contentOnly": contentOnly,
            "tabLabels": tabLabels,
            "missingElementCount": missingElementCount,
            "anonymousTabCandidates": tabCandidates.count,
            "anonymousTabPairExempted": allowsTabPair,
            "findings": findings.map(\.fields)
          ]
          report["error"] = auditError
          if state.name == "listening" || state.name == "code-entry" {
            let status = app.staticTexts["home.listening"]
            let now = app.scrollViews["home.now"]
            let timer = now.staticTexts.matching(
              NSPredicate(format: "label MATCHES %@", "[0-9]+:[0-5][0-9]")
            ).firstMatch
            if status.exists, timer.exists {
              let statusFrame = status.frame
              let timerFrame = timer.frame
              let viewport = now.frame
              report["statusFrame"] = NSCoder.string(for: statusFrame)
              report["timerFrame"] = NSCoder.string(for: timerFrame)
              report["viewportFrame"] = NSCoder.string(for: viewport)

              // Keep the row contract on phone-width viewports. Wider viewports can fit either layout.
              if viewport.width < 600 {
                let hasSeparateRows = statusFrame.maxY <= timerFrame.minY
                if size == "accessibility-xxxl", !hasSeparateRows {
                  failures.append("\(name) — the timer crowds the status text instead of appearing below it")
                } else if size == "default", hasSeparateRows {
                  failures.append("\(name) — the status and timer no longer fit on the same row")
                }
              } else {
                if !statusFrame.intersection(timerFrame).isEmpty {
                  failures.append("\(name) — the status and timer overlap")
                }
                if statusFrame.isEmpty || timerFrame.isEmpty
                    || !viewport.contains(statusFrame) || !viewport.contains(timerFrame) {
                  failures.append("\(name) — the status or timer is clipped by the Now viewport")
                }
              }
            } else {
              failures.append("\(name) — could not locate the status and timer")
            }
          }
          // Keep the audit and the initial screenshot at the top of Now. At
          // large sizes scroll only after checking the status and timer.
          if state.name == "listening" || state.name == "code-entry" {
            let button = state.marker
            let scroll = app.scrollViews["home.now"]
            if size == "accessibility-xxxl" {
              button.scrollToHittable(in: app, within: scroll)
              let visibleAction = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
              visibleAction.name = "\(name)-action-screen"
              visibleAction.lifetime = .keepAlways
              activity.add(visibleAction)
            }
            button.assertHittable()
            XCTAssertEqual(button.label, "Enter event code")
            XCTAssertGreaterThanOrEqual(button.frame.width, 44)
            XCTAssertGreaterThanOrEqual(button.frame.height, 44)
            report["codeButtonFrame"] = NSCoder.string(for: button.frame)
            if state.name == "listening" {
              let label = app.staticTexts["ENTER EVENT CODE"]
              label.assertExists()
              let frame = label.frame
              let visible = app.visibleScrollFrame(for: scroll.frame)
              report["codeLabelFrame"] = NSCoder.string(for: frame)
              report["codeViewport"] = NSCoder.string(for: visible)
              XCTAssertFalse(frame.isEmpty)
              XCTAssertTrue(visible.contains(frame), "Code label \(frame) outside \(visible)")
              if size == "default" {
                defaultCodeLabel = frame
              } else {
                let original = try XCTUnwrap(defaultCodeLabel)
                XCTAssertGreaterThan(frame.height, original.height)
                XCTAssertGreaterThan(frame.width, original.width)
              }
            }
            button.tap()
            app.navigationBars["Enter event code"].buttons["Cancel"].assertHittable()
          }
          let attachment = XCTAttachment(
            data: try JSONSerialization.data(withJSONObject: report, options: [.sortedKeys]),
            uniformTypeIdentifier: "public.json"
          )
          attachment.name = "\(name)-findings"
          attachment.lifetime = .keepAlways
          activity.add(attachment)
          for finding in findings.map(\.fields) where finding["allowlistReason"] == nil {
            let target = [finding["identifier"], finding["label"]].compactMap { $0 }
              .filter { !$0.isEmpty }.joined(separator: " / ")
            failures.append("\(name) — \(finding["type"] ?? "unknown") — \(target): \(finding["detail"] ?? "")")
          }
        }
      }
    }
    return failures
  }

  @MainActor
  private func nowNativeTabLabels() -> [String] {
    // The native wide iPad tab strip is an Other with a nested copy of each Button.
    // Count its direct buttons once so extra tabs make the pair ineligible.
    let now = "antenna.radiowaves.left.and.right"
    let records = "square.grid.2x2"
    let containers = app.otherElements
      .containing(.button, identifier: now)
      .containing(.button, identifier: records)
      .allElementsBoundByIndex
    let candidates = containers.compactMap { container -> [String]? in
      let buttons = container.children(matching: .button)
      guard buttons[now].exists, buttons[records].exists else { return nil }
      return buttons.allElementsBoundByIndex.map(\.label)
    }
    guard candidates.count == 1, let labels = candidates.first else { return [] }
    return labels
  }

  private static func nowAuditException(
    _ type: XCUIAccessibilityAuditType, state: String, size: String,
    identifier: String, label: String, elementIsMissing: Bool
  ) -> String? {
    guard !elementIsMissing else { return nil }
    if type == .dynamicType, size == "default", identifier == "home.listening",
       (state == "listening" && label == "LISTENING FOR EVENTS NEARBY"
         || state == "code-entry" && label == "STILL LISTENING") {
      return "Label/Mono 10 visibly grows, and the status and timer positions are checked at both sizes."
    }
    guard identifier.isEmpty else { return nil }

    if type == .dynamicType, ["code-entry", "listening"].contains(state),
       label.range(of: #"^[0-9]+:[0-5][0-9]$"#, options: .regularExpression) != nil {
      return "The elapsed timer uses Label/Mono 10 and grows at the largest size; its digits change during auditing."
    }

    switch (type, state, size, label) {
    case (.textClipped, "candidate", _, "Event found."),
         (.textClipped, "code-entry", _, "Not found yet."),
         (.textClipped, "paused", _, "Sensing paused."):
      return "The Display/46 headline wraps vertically and displays every word and punctuation at both sizes."
    case (.sufficientElementDescription, "listening", _, "Listening."):
      return "Listening. is the plain-language listening state heading; it is exposed as text with the header trait."
    case (.sufficientElementDescription, "bluetooth-off", _, "Listening paused."):
      return "Listening paused. names the standby state while Bluetooth is off; it is exposed as text with the header trait."
    case (.textClipped, "bluetooth-off", "default", "Listening paused."),
         (.textClipped, "bluetooth-off", "accessibility-xxxl", "Listening paused."):
      return "The Display/46 headline wraps vertically and displays every word and punctuation at both sizes."
    case (.textClipped, "listening", "default", "HOW SENSING WORKS"),
         (.textClipped, "listening", "default", "ENTER EVENT CODE"),
         (.textClipped, "bluetooth-off", "default", "HOW SENSING WORKS"):
      return "Both text controls fit in full. The code label is measured before and after scaling, and both sizes open the sheet."
    case (.dynamicType, "listening", "default", "HOW SENSING WORKS"),
         (.dynamicType, "listening", "default", "ENTER EVENT CODE"),
         (.dynamicType, "bluetooth-off", "default", "HOW SENSING WORKS"):
      return "The shared control uses Label/Mono 11 with a relative text style; its title grows and wraps at the largest size."
    case (.dynamicType, "listening", "default", "→"),
         (.dynamicType, "bluetooth-off", "default", "→"):
      return "The arrow scales with the control's Label/Mono 11 and its child label is replaced by the spoken button label."
    case (.dynamicType, "paused", _, "SENSING PAUSED"),
         (.dynamicType, "paused", "default", "TOTAL DEVICES HEARD"),
         (.dynamicType, "paused", "default", "ELAPSED"):
      return "The panel labels use the relative Label/Mono 10 or 11 style and scale with the content-size category."
    case (.textClipped, "paused", _, "SENSING PAUSED"):
      return "Both words are visible; the status wraps onto two complete lines at the largest size."
    case (.contrast, "listening", "accessibility-xxxl",
          "beid listens for nearby events over Bluetooth. Tap Join when your event appears."):
      return "The offscreen text scrolls under the translucent tab bar; sub on bg measures 5.04:1 in DESIGN.md."
    case (.contrast, "paused", "accessibility-xxxl", "ETH Tokyo 2026"):
      return "The fixture name scrolls under the translucent tab bar; bg on the ink panel measures 19.64:1."
    case (.contrast, "bluetooth-off", "accessibility-xxxl", "HOW SENSING WORKS"):
      return "The help control scrolls under the translucent tab bar; its ink on bg measures 19.64:1."
    default:
      return nil
    }
  }

  private static func nowWideIPadAuditException(
    _ type: XCUIAccessibilityAuditType, state: String, size: String, identifier: String, label: String
  ) -> String? {
    switch (type, state, size, identifier, label) {
    case (.dynamicType, "listening", "accessibility-xxxl", "home.listening", "LISTENING FOR EVENTS NEARBY"),
         (.dynamicType, "code-entry", "accessibility-xxxl", "home.listening", "STILL LISTENING"):
      return "In both states the status glyph height grows from 14 to 53 px in the 2x iPad screenshots. "
        + "The status stays inside the viewport and clears the timer."
    case (.dynamicType, "listening", "accessibility-xxxl", "", "ENTER EVENT CODE"):
      return "The label grows from 120 × 44 to 445.5 × 53.5 points and stays fully inside the viewport. "
        + "This test checks the growth and position at both sizes."
    case (.dynamicType, "listening", "accessibility-xxxl", "", "HOW SENSING WORKS"),
         (.dynamicType, "bluetooth-off", "accessibility-xxxl", "", "HOW SENSING WORKS"):
      return "The help title grows from 15 to 59 pixels in the 2x iPad screenshots and remains fully visible."
    case (.dynamicType, "listening", "accessibility-xxxl", "", "→"),
         (.dynamicType, "bluetooth-off", "accessibility-xxxl", "", "→"):
      return "The arrow grows from 6 to 25 pixels in the 2x screenshots and shares the button's spoken label."
    case (.dynamicType, "paused", "accessibility-xxxl", "", "TOTAL DEVICES HEARD"),
         (.dynamicType, "paused", "accessibility-xxxl", "", "ELAPSED"):
      return "Both labels grow from 14 to 54 pixels in the 2x iPad screenshots and remain fully visible."
    case (.contrast, "listening", "default", "", "→"),
         (.contrast, "bluetooth-off", "default", "", "→"):
      return "The rendered arrow measures 16.04:1 against the white background in the default-size iPad screenshots."
    case (.contrast, "paused", "default", "", "Sensing details"):
      return "The rendered white label against the ink panel measures 19.64:1 in the default-size iPad screenshot."
    default:
      return nil
    }
  }

  func testNowShowsPendingRecordsUntilSubmissionSucceeds() {
    launchHome(["-beid-home-frame-04b", "-beid-pending-record-fixture"])
    let notice = app.otherElements["home.unsent-notice"]
    XCTAssertFalse(notice.exists, "A normal send must not display the notice")
    app.buttons["home.pending-fixture.advance60"].tap()
    XCTAssertFalse(notice.exists, "Exactly 60 seconds is still inside the grace period")
    app.buttons["home.pending-fixture.advance1"].tap()
    XCTAssertTrue(notice.waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["NOT SENT YET"].exists)
    let message = "Part of your Record is saved on this device but not sent yet. With your permission, beid tries to send it when the app is open and online."
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label == %@", message)).firstMatch.exists)
    capture("Now-unsent-records")
    let accept = app.buttons["home.pending-fixture.accept"]
    accept.assertHittable()
    accept.tap()
    let disappeared = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "exists == false"), object: notice
    )
    XCTAssertEqual(XCTWaiter.wait(for: [disappeared], timeout: 5), .completed)
  }

  func testNowHidesWaitingNoticeDuringActiveSession() {
    launchHome(["-beid-home-frame-04", "-beid-pending-record-fixture"])
    app.buttons["home.pending-fixture.advance60"].tap()
    app.buttons["home.pending-fixture.advance1"].tap()
    app.otherElements["home.active-event"].assertExists()
    XCTAssertFalse(app.otherElements["home.unsent-notice"].exists)
  }

  func testNowHasNoWaitingNoticeWithoutPendingRecords() {
    launchHome(["-beid-home-frame-04b"])
    XCTAssertFalse(app.otherElements["home.unsent-notice"].exists)
  }

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  @MainActor
  func testRecordsAndAccountControlSizesAndSpokenNames() throws {
    let checks: XCUIAccessibilityAuditType = [.hitRegion, .sufficientElementDescription]
    launchHome(["-beid-observation-frame-11"])
    app.buttons["home.account"].tap()
    let close = app.navigationBars["Account"].buttons["Close"]
    close.assertHittable()
    try app.performAccessibilityAudit(for: checks)
    close.tap()

    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    try app.performAccessibilityAudit(for: checks)
    app.selectRecordsGrouping("By event")
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    event.assertHittable()
    try app.performAccessibilityAudit(for: checks)
    event.tap()

    app.staticTexts["event-detail.heading"].assertExists()
    try app.performAccessibilityAudit(for: checks)
    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(in: app)
    session.tap()

    let observation = app.scrollViews.containing(.staticText, identifier: "observation-detail.title").firstMatch
    observation.assertExists()
    let record = app.buttons["View this session's record"]
    record.scrollToHittable(in: app, within: observation)
    try app.performAccessibilityAudit(for: checks)
    record.tap()

    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    let disclosure = app.buttons["record.detail.what-we-send"]
    disclosure.scrollToHittable(in: app, within: detail)
    XCTAssertEqual(disclosure.label, "What we send")
    try app.performAccessibilityAudit(for: checks)
  }

  func testRecordsTabOwnsSavedRecordsAndEventList() {
    launchHome(["-beid-home-frame-04"])
    XCTAssertTrue(app.otherElements["home.active-event"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["collection.stop-sensing"].exists)
    XCTAssertFalse(app.staticTexts["PAST"].exists)
    XCTAssertFalse(app.buttons["home.scan"].exists)
    XCTAssertTrue(app.buttons["home.account"].exists)
    app.tabButton("Records").tap()
    XCTAssertTrue(app.scrollViews["records.grid"].waitForExistence(timeout: 5))
    app.selectRecordsGrouping("By event")
    app.scrollViews["records.events"].assertExists()
    XCTAssertTrue(app.recordsTitle.exists)
    XCTAssertTrue(app.buttons["home.account"].isHittable)
    XCTAssertTrue(app.buttons["home.past-event.ACTIVE-EVENT"].exists)
    app.tabButton("Now").tap()
    XCTAssertTrue(app.otherElements["home.active-event"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "mutual")).firstMatch.exists)
    capture("now-active")
  }

  func testRecordsGridExposedLabelDoesNotAnnounceNumericMutuality() {
    openSavedDemoRecords()
    app.scrollViews["records.grid"].assertExists()
    let tile = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record.")).firstMatch
    tile.assertExists()
    // The tile intentionally replaces its children's labels with the event action.
    attachAccessibilitySnapshot(tile, name: "Records grid tile")
    XCTAssertEqual(tile.label, "Record for ETHGlobal Tokyo")
    assertSavedArtworkSummary(on: tile)
    assertNoNumericMutualLabel(in: app.scrollViews["records.grid"])
  }

  private func assertSavedArtworkSummary(on tile: XCUIElement) {
    let value = tile.value as? String ?? ""
    XCTAssertNotNil(value.range(
      of: #"Devices heard: \d+\. Intervals: \d+\. Mutual check not available yet\."#, options: .regularExpression
    ), "The tile should expose its rendered artwork summary as its value")
    XCTAssertEqual(value.components(separatedBy: "Devices heard:").count, 2,
                   "The tile should expose the artwork summary exactly once")
    XCTAssertNil(value.range(of: #"(?i)\d+\s+mutual"#, options: .regularExpression))
  }

  func testRecordsByEventArtworkAnnouncesUnavailableMutuality() {
    openSavedDemoRecords()
    app.selectRecordsGrouping("By event")
    let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "home.past-event.")).firstMatch
    row.assertExists()
    attachAccessibilitySnapshot(row, name: "Records grouped event row")
    XCTAssertNotNil(row.label.range(
      of: #"Devices heard: \d+\. Intervals: \d+\. Mutual check not available yet\."#, options: .regularExpression
    ))
    XCTAssertTrue(row.label.contains("ETHGlobal Tokyo"))
    assertNoNumericMutualLabel(in: app.scrollViews["records.events"])
  }

  func testSealedRecordArtworkAnnouncesFirstMoments() {
    launchSealedDemoRecord()
    let sealed = app.scrollViews["scan.sealed"]
    let picture = sealed.descendants(matching: .any)["firstRings.picture"].firstMatch
    XCTAssertEqual(picture.label, "First moments")
    let intervals = sealed.descendants(matching: .any)["sensing.window-bars"].firstMatch
    intervals.assertExists()
    XCTAssertTrue(intervals.label.hasPrefix("Devices heard in each five-minute interval, oldest first:"))
    sealed.staticTexts.matching(
      NSPredicate(format: "label IN %@", ["DEVICE HEARD", "DEVICES HEARD"])
    ).firstMatch.assertExists()
    assertNoNumericMutualLabel(in: sealed)
  }

  private func openSavedDemoRecords() {
    launchSealedDemoRecord()
    app.buttons["Done"].tap()
    app.staticTexts["home.stopped.title"].assertExists()
    app.buttons["home.saved.view-record"].assertExists()
    app.tabButton("Records").tap()
  }

  private func attachAccessibilitySnapshot(_ element: XCUIElement, name: String) {
    XCTContext.runActivity(named: name) { activity in
      let attachment = XCTAttachment(string: "label: \(element.label)\nvalue: \(String(describing: element.value))")
      attachment.lifetime = .keepAlways
      activity.add(attachment)
    }
  }

  private func launchSealedDemoRecord() {
    launchHome([])
    app.buttons["home.demo.join"].tap()
    XCTAssertTrue(app.buttons["Simulate Signal Lost"].waitForExistence(timeout: 30))
    app.buttons["scan.stop-sensing"].tap()
    app.alerts.buttons["Stop sensing"].assertHittable()
    app.alerts.buttons["Stop sensing"].tap()
    app.buttons["Done"].assertHittable()
    let sealed = app.scrollViews["scan.sealed"]
    sealed.descendants(matching: .any)["firstRings.picture"].firstMatch.assertExists()
  }

  /// One predicate query (one accessibility snapshot). Reading `.label` from
  /// every element of `allElementsBoundByIndex` re-resolves each element and
  /// costs one snapshot apiece.
  private func assertNoNumericMutualLabel(
    in container: XCUIElement, file: StaticString = #filePath, line: UInt = #line
  ) {
    let numeric = container.descendants(matching: .any).matching(
      NSPredicate(format: "label MATCHES[c] %@", #"(?s).*\d+\s+mutual.*"#)
    )
    XCTAssertEqual(numeric.count, 0, "A label announces a numeric mutual count", file: file, line: line)
  }

  func testEmptyRecordsExplainsBothGroupingsInPlace() {
    launchHome(["-beid-home-frame-04b"])
    app.tabButton("Records").tap()
    let explanation = app.staticTexts["Saved records appear here after sensing."]
    app.scrollViews["records.grid"].assertExists()
    explanation.assertHittable()
    capture("records-empty")
    XCTAssertTrue(app.staticTexts["A Record lets you revisit what this device observed during a sensing session at an event."].exists)
    app.selectRecordsGrouping("By event")
    app.scrollViews["records.events"].assertExists()
    explanation.assertHittable()
    XCTAssertTrue(app.recordsTitle.exists)
    XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "home.past-event.")).count, 0)
    app.selectRecordsGrouping("All records")
    app.scrollViews["records.grid"].assertExists()
    explanation.assertHittable()
  }

  func testRecordsGroupingToolbarKeepsSelectionAndMeetsHitTarget() {
    launchHome(["-beid-home-frame-04"])
    app.tabButton("Records").tap()
    let options = app.navigationBars.buttons["records.grouping"]
    options.assertHittable()
    XCTAssertEqual(options.label, "Record view options")
    XCTAssertEqual(app.segmentedControls.count, 0)
    options.tap()
    // Native Picker menu items omit identifiers, so use the English UI-test labels.
    let allRecords = app.buttons["All records"]
    let byEvent = app.buttons["By event"]
    allRecords.assertHittable()
    byEvent.assertHittable()
    XCTAssertTrue(allRecords.isSelected)
    XCTAssertFalse(byEvent.isSelected)
    capture("records-grouping-menu")
    byEvent.tap()
    byEvent.assertDisappears()
    app.scrollViews["records.events"].assertExists()
    XCTAssertTrue(app.recordsTitle.exists)
    options.tap()
    XCTAssertTrue(byEvent.isSelected)
    XCTAssertFalse(allRecords.isSelected)
    allRecords.tap()
    allRecords.assertDisappears()
    app.scrollViews["records.grid"].assertExists()
    XCTAssertTrue(app.recordsTitle.exists)
    // DESIGN.md requires a 44x44 pt touch region. The accessibility frame is not
    // a hit-area measurement, so tap the four corners (inset 2 points) of a
    // 44x44 region centered on the button; a smaller hit target misses the menu.
    let inset = 44.0 / 2 - 2.0
    for dx in [-inset, inset] {
      for dy in [-inset, inset] {
        options.assertHittable()
        options.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
          .withOffset(CGVector(dx: dx, dy: dy)).tap()
        allRecords.assertHittable()
        allRecords.tap()
        allRecords.assertDisappears()
        app.scrollViews["records.grid"].assertExists()
      }
    }
  }

  func testEmptyRecordsUsesSharedTitleAndExplanationAtAccessibilitySize() {
    launchHome([
      "-beid-home-frame-04b",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ])
    app.tabButton("Records").tap()
    let title = app.staticTexts["No records yet"]
    let description = app.staticTexts["Saved records appear here after sensing."]
    title.assertHittable()
    description.assertHittable()
    // Beside the list, the detail pane carries the message.
    let viewport = app.scrollViews[app.hasRegularWidthLayout ? "records.empty" : "records.grid"].frame
    XCTAssertTrue(viewport.contains(title.frame))
    XCTAssertTrue(viewport.contains(description.frame))
    XCTAssertLessThanOrEqual(title.frame.maxY, description.frame.minY)
    capture("records-empty-accessibility")
  }

  func testEmptyPastEventsKeepsItsExplanation() {
    launchHome(["-beid-home-frame-04b"])
    app.buttons["home.account"].tap()
    let close = app.navigationBars["Account"].buttons["Close"]
    close.assertHittable()
    let accountRows = app.collectionViews.firstMatch
    let organizer = app.buttons["Organizer tools"]
    for _ in 0..<8 where !organizer.isHittable { accountRows.swipeUp() }
    organizer.assertHittable()
    XCTAssertFalse(app.buttons["Past events"].exists)
    XCTAssertFalse(app.buttons["Join event"].exists)
    close.tap()

    app.openRecordsByEvent()
    app.staticTexts["No records yet"].assertHittable()
    let message = "Saved records appear here after sensing."
    app.staticTexts[message].assertHittable()
    XCTAssertEqual(app.staticTexts.matching(NSPredicate(format: "label == %@", message)).count, 1)
    XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "home.past-event.")).count, 0)
    capture("records-by-event-empty")
  }

  func testRecordsByEventRejoinsSavedEventWithoutTypingCode() {
    // The sealed presentation fixture seeds the same saved events while
    // leaving the join slot idle so Rejoin is available.
    launchHome([
      "-beid-home-frame-04", "-beid-now-capture-sealed",
      "-firstUploadNotice.continued.v1_1", "NO",
    ])
    app.openRecordsByEvent()
    let event = app.buttons["home.past-event.DEVCON-BANGKOK"]
    event.scrollToHittable(in: app, within: app.scrollViews["records.events"])
    event.tap()
    app.staticTexts["event-detail.heading"].assertExists()
    let rejoin = app.buttons["event-detail.rejoin"]
    rejoin.assertHittable()
    XCTAssertTrue(rejoin.isEnabled)
    rejoin.tap()
    XCTAssertFalse(app.textFields["Event code"].exists)
    let notNow = app.buttons["firstUpload.close"]
    notNow.assertHittable()
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    notNow.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
    XCTAssertFalse(app.textFields["Event code"].exists)
  }

  func testRejoinSurvivesOpeningASessionButNotGoingBackToRecords() {
    launchHome([
      "-beid-home-frame-04", "-beid-now-capture-sealed", "-beid-code-entry-progress-fixture",
      "-firstUploadNotice.continued.v1_1", "NO"
    ])
    app.openRecordsByEvent()
    let event = app.buttons["home.past-event.DEVCON-BANGKOK"]
    let receipt = app.buttons["fixture.code.succeed"]
    func waitForLookup(_ value: String) {
      let updated = expectation(for: NSPredicate(format: "label == %@", value), evaluatedWith: receipt)
      wait(for: [updated], timeout: UITestWait.timeout)
    }
    func rejoin() {
      event.scrollToHittable(in: app, within: app.scrollViews["records.events"])
      event.tap()
      app.buttons["event-detail.rejoin"].assertHittable()
      app.buttons["event-detail.rejoin"].tap()
      app.buttons["firstUpload.close"].assertHittable()
      app.buttons["firstUpload.close"].tap()
    }

    rejoin()
    waitForLookup("submissions=1 resumed=0")
    app.returnToRecords()
    event.assertHittable()
    receipt.tap()
    waitForLookup("submissions=1 resumed=1")
    XCTAssertFalse(app.buttons["scan.stop-sensing"].exists)
    event.assertHittable()

    rejoin()
    waitForLookup("submissions=2 resumed=1")
    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(
      in: app, within: app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch)
    session.tap()
    let title = app.staticTexts["observation-detail.title"]
    title.assertExists()
    app.popRecordsDetail(leaving: title)
    session.assertHittable()
    receipt.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  func testRecordsGridHasOneAttendancePerEventAndKeepsSessions() {
    launchHome(["-beid-home-frame-04"])
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertExists()
    let recordTiles = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record."))
    XCTAssertEqual(recordTiles.count, 4, "Two saved sessions of one event must share one record tile")
    XCTAssertFalse(app.staticTexts["4 records · 4 events"].exists)

    let repeatedEvent = app.buttons.matching(NSPredicate(format: "label == %@", "Record for DevCon Bangkok 2025"))
    XCTAssertEqual(repeatedEvent.count, 1)
    let tile = repeatedEvent.firstMatch
    let parentRecordID = String(tile.identifier.dropFirst("records.record.".count))
    tile.tap()
    let proofDetail = app.scrollViews["proof.detail.content"]
    proofDetail.assertExists()
    let sessions = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "record.session."))
    sessions.firstMatch.scrollToHittable(in: app, within: proofDetail)
    XCTAssertEqual(sessions.count, 2, "Both stored sessions must remain accessible from the event record")
    let identifiers = sessions.allElementsBoundByIndex.map(\.identifier)
    XCTAssertEqual(Set(identifiers).count, 2)
    XCTAssertTrue(identifiers.contains("record.session.\(parentRecordID)"))
    for identifier in identifiers {
      let session = app.buttons[identifier]
      session.scrollToHittable(in: app, within: proofDetail)
      session.tap()
      app.staticTexts["observation-detail.title"].assertExists()
      app.staticTexts["observation-detail.unavailable"].assertExists()
      let sessionRecordID = String(identifier.dropFirst("record.session.".count))
      let ownRecord = app.buttons["View this session's record"]
      if sessionRecordID == parentRecordID {
        XCTAssertFalse(ownRecord.exists, "Back already leads to this session's record")
      } else {
        XCTAssertTrue(ownRecord.exists, "A different session must link to its own record")
        let observation = app.scrollViews.containing(.staticText, identifier: "observation-detail.title").firstMatch
        ownRecord.scrollToHittable(in: app, within: observation)
        ownRecord.tap()
        app.scrollViews["proof.detail.content"].assertExists()
        app.staticTexts.matching(NSPredicate(format: "label == %@", "Record ID \(sessionRecordID)")).firstMatch.assertExists()
        app.popRecordsDetail()
        app.staticTexts["observation-detail.title"].assertExists()
      }
      app.popRecordsDetail()
      app.scrollViews["proof.detail.content"].assertExists()
      app.staticTexts.matching(NSPredicate(format: "label == %@", "Record ID \(parentRecordID)")).firstMatch.assertExists()
    }
    app.returnToRecords()
    app.openRecordsByEvent()
    app.buttons["home.past-event.DEVCON-BANGKOK"].assertHittable()
    app.buttons["home.past-event.DEVCON-BANGKOK"].tap()
    app.buttons["event-detail.observation.1"].assertHittable()
    app.buttons["event-detail.observation.1"].tap()
    let ownRecord = app.buttons["View this session's record"]
    let observation = app.scrollViews.containing(.staticText, identifier: "observation-detail.title").firstMatch
    ownRecord.scrollToHittable(in: app, within: observation)
    ownRecord.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    let recordID = String(identifiers[0].dropFirst("record.session.".count))
    app.staticTexts.matching(NSPredicate(format: "label == %@", "Record ID \(recordID)")).firstMatch.assertExists()
  }

  func testCodeFallbackAppearsAtThirtySecondsAndResetsAfterCandidates() {
    launchHome(["-beid-now-standby-fixture"])
    let entry = app.buttons["home.enter-code"]
    let promoted = app.staticTexts["Not found yet."]
    entry.assertHittable()
    XCTAssertEqual(app.buttons.matching(identifier: "home.enter-code").count, 1)
    XCTAssertEqual(entry.label, "Enter event code")
    XCTAssertGreaterThanOrEqual(entry.frame.width, 44)
    XCTAssertGreaterThanOrEqual(entry.frame.height, 44)
    let compactWidth = entry.frame.width
    entry.tap()
    let sheet = app.navigationBars["Enter event code"]
    sheet.buttons["Cancel"].assertHittable()
    sheet.buttons["Cancel"].tap()
    sheet.assertDisappears()
    app.staticTexts["Listening."].assertExists()
    advanceStandby("advance29")
    XCTAssertEqual(entry.frame.width, compactWidth, accuracy: 1)
    XCTAssertFalse(promoted.exists)
    advanceStandby("advance1")
    promoted.assertExists()
    XCTAssertEqual(app.buttons.matching(identifier: "home.enter-code").count, 1)
    XCTAssertEqual(entry.label, "Enter event code")
    XCTAssertGreaterThan(entry.frame.width, compactWidth)
    XCTAssertGreaterThanOrEqual(entry.frame.height, 48)
    advanceStandby("add-candidate")
    app.buttons["home.demo.join"].assertExists()
    XCTAssertFalse(entry.exists, "a joinable candidate ends the empty-discovery interval")
    advanceStandby("remove-candidate")
    advanceStandby("advance29")
    XCTAssertEqual(entry.frame.width, compactWidth, accuracy: 1)
    XCTAssertFalse(promoted.exists)
    advanceStandby("advance1")
    promoted.assertExists()
    capture("now-fallback")
  }

  private func advanceStandby(_ action: String) {
    let control = app.buttons["fixture.now." + action]
    control.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    control.tap()
  }

  func testLeavingNowAndBackgroundingRestartTheFallbackInterval() {
    launchHome(["-beid-now-standby-fixture"])
    let promoted = app.staticTexts["Not found yet."]
    advanceStandby("advance29")
    app.tabButton("Records").tap()
    app.tabButton("Now").tap()
    app.buttons["home.enter-code"].assertExists()
    advanceStandby("advance1")
    XCTAssertFalse(promoted.exists, "time from the previous visible interval is discarded")
    advanceStandby("advance29")
    promoted.assertExists()
    XCUIDevice.shared.press(.home)
    app.activate()
    app.staticTexts["home.listening"].assertExists()
    app.buttons["home.enter-code"].assertExists()
    XCTAssertFalse(promoted.exists, "background discovery time must not promote code entry")
    advanceStandby("advance29")
    XCTAssertFalse(promoted.exists)
    advanceStandby("advance1")
    promoted.assertExists()
  }

  func testCaptureNotFoundShowsCodeActionWithoutFixtureControls() {
    app.launchArguments = [
      "-beid-ui-test", "-beid-now-capture", "-beid-now-standby-fixture", "-beid-now-capture-not-found",
      "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
    ]
    app.launchBeid()
    XCTAssertTrue(app.staticTexts["Not found yet."].waitForExistence(timeout: 5))
    XCTAssertEqual(app.staticTexts["home.listening"].label, "STILL LISTENING")
    let code = app.buttons["home.enter-code"]
    code.scrollToHittable(in: app)
    XCTAssertGreaterThanOrEqual(code.frame.height, 48)
    XCTAssertFalse(app.buttons["fixture.now.advance29"].exists)
    code.tap()
    app.navigationBars["Enter event code"].staticTexts["Enter event code"].assertExists()
  }

  func testCaptureSignalLossShowsResumeGuidance() {
    launchHome(["-beid-home-frame-04", "-beid-now-capture-signal-lost"])
    XCTAssertTrue(app.staticTexts["Signal lost."].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["Move closer, then open sensing details to try again."].exists)
    let details = app.buttons["home.open-details"]
    details.scrollToHittable(in: app)
    XCTAssertEqual(details.label, "Open details to try again")
    XCTAssertGreaterThanOrEqual(details.frame.height, 48)
    XCTAssertFalse(app.staticTexts["LAST 5 MINUTES"].exists)
    details.tap()
    app.staticTexts["ETH Tokyo 2026"].assertExists()
    let retry = app.buttons["Try again"]
    retry.scrollToHittable(in: app)
    retry.tap()
    app.staticTexts["ETH Tokyo 2026"].assertExists()
    retry.assertDisappears()
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(app.staticTexts["Sensing."].waitForExistence(timeout: 5))
  }

  func testRecordingFixtureDoesNotInventRecentCount() {
    launchHome(["-beid-home-frame-04"])
    XCTAssertTrue(app.staticTexts["TOTAL DEVICES HEARD"].exists)
    XCTAssertFalse(app.staticTexts["LAST 5 MINUTES"].exists)
  }

  func testRecordingCaptureDisplaysTimestampedRecentCount() {
    launchHome(["-beid-home-frame-04", "-beid-now-capture-recent"])
    XCTAssertTrue(app.staticTexts["LAST 5 MINUTES"].exists)
    XCTAssertTrue(app.staticTexts["TOTAL DEVICES HEARD"].exists)
  }

  func testCaptureSealedUsesSavedRecordAndKeepsDiscoveryQuiet() {
    launchHome(["-beid-home-frame-04", "-beid-now-capture-sealed"])
    XCTAssertTrue(app.staticTexts["You're done."].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["You can close the app."].exists)
    XCTAssertTrue(app.buttons["home.saved.view-record"].exists)
    let view = app.buttons["home.saved.view-record"]
    let look = app.buttons["home.look-for-events"]
    let what = app.buttons["home.saved.what-was-sent"]
    XCTAssertEqual(view.frame.height, look.frame.height, accuracy: 1)
    XCTAssertLessThan(view.frame.maxY, look.frame.minY)
    XCTAssertLessThan(look.frame.maxY, what.frame.minY)
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    view.scrollToHittable(in: app)
    view.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    look.scrollToHittable(in: app)
    look.tap()
    XCTAssertTrue(app.staticTexts["home.listening"].waitForExistence(timeout: 5))
  }

  func testNearbyJoinIsExplicitAndAdditionalCandidatesKeepTheirOrder() {
    launchHome(["-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture", "-beid-adaptive-continuity"])
    XCTAssertTrue(app.staticTexts["Event found."].exists)
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    XCTAssertFalse(app.buttons["home.aboutSensing"].exists)
    app.staticTexts["Choose your event to join."].assertExists()
    let receipt = app.staticTexts["fixture.nearby-join.receipt"]
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    let card = app.buttons["home.nearby.join.9adc61d60dda843e"]
    card.assertExists()
    XCTAssertTrue(card.label.contains("Sample gathering"))
    let second = app.buttons["home.nearby.additional.eba7269617297b3b"]
    XCTAssertTrue(second.exists)
    XCTAssertEqual(second.label, "Join Second sample event")
    // Cards share a row without the heading where two fit (beid#1154).
    let sharesRow = app.nowNearbyCardColumns() > 1
    XCTAssertEqual(app.staticTexts["ALSO NEARBY"].exists, !sharesRow)
    if sharesRow {
      XCTAssertLessThan(card.frame.maxX, second.frame.minX, "The first candidate must remain first")
    } else {
      XCTAssertLessThan(card.frame.minY, second.frame.minY, "The first candidate must remain first")
    }
    XCTAssertTrue(card.isEnabled)
    XCTAssertFalse(app.otherElements["home.active-event"].exists)
    capture("now-candidates")
    card.tap()
    let joined = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "label BEGINSWITH %@", "joins=1 event="), object: receipt
    )
    XCTAssertEqual(XCTWaiter.wait(for: [joined], timeout: 5), .completed)
  }

  func testAdditionalCandidateJoinTargetsThatEvent() {
    launchHome(["-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture"])
    let receipt = app.staticTexts["fixture.nearby-join.receipt"]
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    let second = app.buttons["home.nearby.additional.eba7269617297b3b"]
    second.scrollToHittable(in: app)
    XCTAssertTrue(second.isEnabled)
    XCTAssertFalse((second.value as? String ?? "").isEmpty, "The event's date window must remain accessible")
    app.staticTexts["Second sample event"].tap()
    XCTAssertEqual(receipt.label, "joins=0 event=none")
    second.tap()
    let joined = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "label == %@", "joins=1 event=" + String(repeating: "23", count: 32)),
      object: receipt
    )
    XCTAssertEqual(XCTWaiter.wait(for: [joined], timeout: 5), .completed)
  }

  func testBluetoothOffPausesStandbyAndShowsStatusRow() {
    launchHome(["-beid-now-bluetooth-off-fixture"])
    XCTAssertTrue(app.staticTexts["Listening paused."].exists)
    let warning = app.staticTexts["home.bluetooth.warning"]
    XCTAssertTrue(warning.waitForExistence(timeout: 5))
    XCTAssertTrue(warning.label.contains("Bluetooth is off"))
    XCTAssertTrue(warning.label.contains("Turn it on in Settings > Bluetooth."))
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
    XCTAssertFalse(app.buttons["home.enter-code"].exists)
    XCTAssertFalse(app.buttons["home.bluetooth.open-settings"].exists)
    capture("now-bluetooth-off")
  }

  func testDemoStartsOnlyAfterJoinAndSavesARecordInRecords() {
    launchHome([])
    app.staticTexts["Tap JOIN to start the demo."].assertExists()
    XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.otherElements["home.active-event"].exists)
    XCTAssertTrue(
      app.staticTexts["DEMO EVENT · SAMPLE DATA"].exists,
      "The demo must identify sample data before explicit JOIN"
    )
    app.buttons["home.demo.join"].tap()
    XCTAssertTrue(app.scrollViews["scan.sensing-session"].waitForExistence(timeout: 30))
    XCTAssertFalse(app.buttons["Cancel"].exists, "Recording must not present a wallet sheet")
    let recording = app.buttons["Simulate Signal Lost"]
    XCTAssertTrue(recording.waitForExistence(timeout: 30))
    app.buttons["scan.stop-sensing"].tap()
    app.alerts.buttons["Stop sensing"].assertHittable()
    app.alerts.buttons["Stop sensing"].tap()
    app.buttons["Done"].assertHittable()
    app.buttons["Done"].tap()
    app.staticTexts["home.stopped.title"].assertExists()
    app.buttons["home.saved.view-record"].assertExists()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    XCTAssertTrue(app.scrollViews["records.grid"].exists)
    XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record.")).firstMatch.exists)
    capture("records-after-demo")
  }

  func testSavedRecordSurvivesAppRelaunch() {
    openSavedDemoRecords()
    let grid = app.scrollViews["records.grid"]
    grid.assertExists()
    let tiles = grid.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record."))
    let savedTiles = tiles.allElementsBoundByIndex
    XCTAssertEqual(savedTiles.count, 1, "Expected one Record after saving the demo")
    guard let savedTile = savedTiles.first else { return }
    let savedRecordID = savedTile.identifier

    app.terminate()
    launchHome(["-beid-keep-store"])
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    grid.assertExists()

    let restoredTiles = tiles.allElementsBoundByIndex
    XCTAssertEqual(restoredTiles.count, 1, "Expected one saved Record after relaunch")
    guard let restoredTile = restoredTiles.first else { return }
    XCTAssertEqual(restoredTile.identifier, savedRecordID)
    restoredTile.assertHittable()
    assertSavedArtworkSummary(on: restoredTile)
    assertNoNumericMutualLabel(in: grid)
  }

  private func launchHome(_ arguments: [String]) {
    app.launchArguments = ["-beid-ui-test"] + arguments
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    XCTAssertTrue(app.tabButton("Now").waitForExistence(timeout: 5))
  }

  private func capture(_ name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }
}
