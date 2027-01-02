// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import UIKit

/// Stream C's deterministic Figma comparison tour. Every app-side sample is
/// gated by -beid-ui-test and -beid-sensing-shot. The 05b frame is excluded by
/// the owner: it depicts a verification process and reciprocal connections
/// that v1.0 cannot establish on-device.
final class FlatScreenshotTourC: XCTestCase {
  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  /// TestFlight 331 reported empty space below the content after scrolling
  /// the live Sensing screen up. Scrolling should leave only the content
  /// padding (16 pt) and footer padding (8 pt) above Stop. When the content
  /// fits, the last control stays fully visible and stationary.
  func testSensingScrollStopsAtTheContentEnd() throws {
    for code in ["05a", "05a3"] {
      let app = launchSensingFixture(code)
      let last = app.descendants(matching: .any).matching(NSPredicate(
        format: "identifier == 'scan.first-time.about' OR identifier == 'scan.about'")).firstMatch
      let stop = app.buttons["scan.stop-sensing"]
      XCTAssertTrue(last.waitForExistence(timeout: 10) && stop.exists, code)
      let scroll = app.scrollViews.containing(.button, identifier: last.identifier).firstMatch
      scroll.assertExists()
      let viewport = app.visibleScrollFrame(for: scroll.frame, ignoringBackgroundTabBar: true)
      let before = last.frame
      let expectedGap: CGFloat = 24
      let fits = !before.isEmpty && viewport.contains(before) && stop.frame.minY - before.maxY >= expectedGap
      let swipeTarget = app.hasRegularWidthLayout ? scroll : app
      for _ in 0..<6 { swipeTarget.swipeUp(velocity: .slow) }
      Thread.sleep(forTimeInterval: 2)
      let after = last.frame
      let gap = stop.frame.minY - after.maxY
      if fits {
        XCTAssertTrue(last.isHittable && !after.isEmpty && viewport.contains(after) && gap >= 0,
                      "\(code): the last link must be fully visible above Stop")
        XCTAssertEqual(after.minY, before.minY, accuracy: 1, "\(code): content that fits must stay in place")
      } else {
        XCTAssertEqual(gap, expectedGap, accuracy: 4,
          "\(code): content ends \(gap) pt above the Stop control after scrolling to the bottom")
      }
      app.terminate()
    }

    let steady = launchSensingFixture("05")
    let stop = steady.buttons["scan.stop-sensing"]
    let top = stop.frame.minY
    let text = steady.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Keep the app open'")).firstMatch
    let before = text.frame.minY
    // Regular-width panes scroll independently, so swipe the one that holds the text.
    let steadyTarget = steady.hasRegularWidthLayout
      ? steady.scrollViews.containing(NSPredicate(format: "label BEGINSWITH 'Keep the app open'")).firstMatch
      : steady
    steadyTarget.assertExists()
    steadyTarget.swipeUp(velocity: .slow)
    Thread.sleep(forTimeInterval: 1)
    XCTAssertEqual(text.frame.minY, before, accuracy: 1, "a layout that fits must not scroll")
    XCTAssertEqual(stop.frame.minY, top, accuracy: 1)
  }

  func testShot_05a_Detecting() { capture("05a") }
  func testShot_05a2_Detecting20s() { capture("05a2") }
  func testShot_05a3_DetectingFirstTime() { capture("05a3") }

  func testDetectingCaptionOnlyAppearsAfterJoinBeforeAnyPhoneIsHeard() {
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-nearby-join-fixture"]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Now").assertExists()
    XCTAssertFalse(app.staticTexts["scan.detecting.caption"].exists)

    let card = app.buttons["home.nearby.join.9adc61d60dda843e"]
    card.assertHittable()
    card.tap()
    let caption = app.staticTexts["scan.detecting.caption"]
    caption.scrollToHittable(in: app)
    XCTAssertEqual(caption.label, "LOOKING FOR PEERS · STAY NEARBY")
    let radar = app.descendants(matching: .any).matching(identifier: "sensing.radar").firstMatch
    let heardMetric = app.staticTexts["DEVICES HEARD"]
    let elapsedMetric = app.staticTexts["ELAPSED"]
    radar.assertHittable()
    XCTAssertEqual(radar.label, "0 devices heard in the last 5 minutes")
    heardMetric.assertHittable()
    elapsedMetric.assertHittable()
    XCTAssertFalse(app.staticTexts["MUTUAL"].exists)
    XCTAssertFalse(app.staticTexts["DETECTED"].exists)
    app.buttons["scan.stop-sensing"].assertHittable()
    app.terminate()

    // 05a's sample already contains five heard devices. Its presentation
    // name must not override the actual sensing state and claim zero peers.
    let heard = launchSensingFixture("05a")
    XCTAssertFalse(heard.staticTexts["scan.detecting.caption"].exists)
    XCTAssertTrue(heard.staticTexts["DEVICES HEARD"].exists)
    XCTAssertTrue(heard.staticTexts["ELAPSED"].exists)
  }

  func testSensingHeaderAndFirstTimeExplanationMatchTheApprovedFrames() {
    for code in ["05", "05a3"] {
      let app = launchSensingFixture(code)
      // Check the initial frame before navigation can change the metrics.
      if code == "05" { capture(code, in: app) }
      let status = app.navigationBars.staticTexts.matching(
        NSPredicate(format: "label ==[c] %@", "Sensing")
      ).firstMatch
      status.assertExists()
      XCTAssertFalse(app.staticTexts["MUTUAL"].exists)
      XCTAssertFalse(app.staticTexts["DETECTED"].exists)
      XCTAssertTrue(app.staticTexts["DEVICES HEARD"].exists)
      XCTAssertTrue(app.staticTexts["ELAPSED"].exists)
      app.buttons["scan.stop-sensing"].assertHittable()

      if code == "05a3" {
        let hint = app.buttons["scan.first-time.about"]
        hint.scrollToHittable(in: app)
        XCTAssertEqual(hint.label, "How sensing works")
        XCTAssertEqual(hint.frame.midX, app.windows.firstMatch.frame.midX, accuracy: 1)
        hint.tap()
        app.staticTexts["HOW IT WORKS"].assertExists()
        app.navigationBars.buttons.firstMatch.tap()
        hint.scrollToHittable(in: app)
      }

      // Native Back must still leave the live session available in Now.
      app.navigationBars.buttons.firstMatch.assertHittable()
      app.navigationBars.buttons.firstMatch.tap()
      app.buttons["home.open-details"].assertHittable()
      app.buttons["home.open-details"].tap()
      app.descendants(matching: .any)["scan.sensing-session"].assertExists()
      app.staticTexts["ETH Tokyo 2026"].assertExists()
      if code == "05a3" { app.buttons["scan.first-time.about"].assertExists() }
      XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
      app.terminate()
    }
  }

  func testShot_06_Sealed() { capture("06") }

  func testSensingGuidanceRemainsReachableAfterScrolling() {
    let app = launchSensingFixture("05a3")
    SensingVisualOracle.assertPostScrollGuidance(in: app, test: self, name: "05a3-fixture")
  }

  func testProductionFirstSensingHintPersistsAcrossRelaunch() {
    let app = XCUIApplication()
    addTeardownBlock { [weak self] in
      guard let self, let run = self.testRun, run.totalFailureCount > 0 else { return }
      let hierarchy = XCTAttachment(string: app.debugDescription)
      hierarchy.name = "First sensing hint failure accessibility tree"
      hierarchy.lifetime = .keepAlways
      self.add(hierarchy)
    }

    for firstLaunch in [true, false] {
      app.launchArguments = ["-beid-ui-test", "-beid-controlled-demo"]
      if firstLaunch {
        app.launchArguments += ["-beid.sensing.firstTimeHintShown", "NO"]
      }
      app.launchBeid()
      app.buttons["Continue"].assertHittable()
      app.buttons["Continue"].tap()
      app.buttons["bluetooth.permission.continue"].assertHittable()
      app.buttons["bluetooth.permission.continue"].tap()
      app.tabButton("Now").assertHittable()
      app.buttons["home.demo.join"].assertHittable()
      app.buttons["home.demo.join"].tap()
      // Recording mounts its own scroll view. Drive the demo to that
      // phase before reading or changing the scroll position.
      app.advanceDemo(to: .recording)
      let sensing = app.scrollViews["scan.sensing-session"]
      sensing.assertExists()
      let hint = app.buttons["scan.first-time.about"]
      if firstLaunch {
        hint.scrollToHittable(in: app, within: sensing)
        let stop = app.buttons["scan.stop-sensing"]
        stop.assertHittable()
        XCTAssertLessThanOrEqual(hint.frame.maxY, stop.frame.minY, "The hint must scroll fully above Stop")
        // The glyph-bearing control supplies a spoken label for VoiceOver.
        XCTAssertEqual(hint.label, "How sensing works")
        hint.tap()
        let about = app.scrollViews["aboutSensing.scroll"]
        let heading = about.staticTexts["HOW IT WORKS"]
        heading.scrollToHittable(in: app, within: about)
        app.navigationBars.buttons.firstMatch.assertHittable()
        app.navigationBars.buttons.firstMatch.tap()
        hint.scrollToHittable(in: app, within: sensing)
      } else {
        for _ in 0..<3 { app.swipeUp() }
        XCTAssertFalse(hint.exists)
      }
      app.terminate()
    }
  }
  func testShot_09_ProofDetail() { capture("09") }

  func testRecordDetailKeepsItsIDAndDisclosureRoute() {
    let app = launchSensingFixture("09")
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    let recordID = app.staticTexts["Record ID 9C410000-0000-4000-8000-00000000E2A7"]
    recordID.assertExists()
    let eventName = app.buttons["record.event-name.disclosure"]
    eventName.scrollToHittable(in: app, within: detail)
    eventName.tap()
    detail.staticTexts.matching(identifier: "record.event-name.disclosure")
      .matching(NSPredicate(format: "label == %@", "ETH Tokyo 2026")).firstMatch.assertExists()
    app.staticTexts["DATE"].assertExists()
    app.staticTexts["WITH"].assertExists()
    app.staticTexts["Signed and kept on this device"].scrollToHittable(in: app, within: detail)

    let disclosure = app.buttons["record.detail.what-we-send"]
    disclosure.scrollToHittable(in: app, within: detail)
    XCTAssertTrue(disclosure.label.localizedCaseInsensitiveContains("what we send"))
    disclosure.tap()
    app.descendants(matching: .any)["whatWeSend.firstRow"].assertExists()
    app.navigationBars.buttons.firstMatch.assertHittable()
    app.navigationBars.buttons.firstMatch.tap()
    detail.assertExists()
  }

  func testEventRowOpensTheSavedFirstRecordAndMarksOnlyTheUnsavedSecondSession() {
    let app = launchRecords(arguments: ["-beid-ui-test", "-beid-event-detail-frame-08c", "-beid-unsaved-second-session"])
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    event.assertHittable()
    XCTAssertFalse(event.label.contains("Not saved"))
    XCTAssertFalse((event.value as? String ?? "").contains("Not saved"))
    event.tap()
    let first = app.buttons["event-detail.observation.1"]
    let second = app.buttons["event-detail.observation.2"]
    first.assertExists()
    second.assertExists()
    XCTAssertFalse(first.label.contains("Not saved"))
    XCTAssertTrue(second.label.contains("Not saved"), second.label)
    XCTAssertFalse(app.buttons["event-detail.observation.3"].exists)
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app, within: app.scrollViews["event-detail"])
    XCTAssertFalse(record.label.contains("Not saved"))
    record.tap()
    app.staticTexts["Record ID 00000000-0000-4000-8000-000000000631"].assertExists()
    let saved = app.buttons["record.session.00000000-0000-4000-8000-000000000631"]
    let unsaved = app.buttons["record.session.00000000-0000-4000-8000-000000000632"]
    saved.assertExists()
    unsaved.assertExists()
    XCTAssertFalse(saved.label.contains("Not saved"))
    XCTAssertTrue(unsaved.label.contains("Not saved"), unsaved.label)
  }

  func testEventWithOnlyAnUnsavedRecordOpensItFromEventDetail() {
    let app = launchRecords(arguments: ["-beid-ui-test", "-beid-event-detail-frame-08c", "-beid-unsaved-only-session"])
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    event.assertHittable()
    event.tap()
    app.staticTexts["RECORDS · 1"].assertExists()
    XCTAssertFalse(app.staticTexts["RECORDS · 0"].exists)
    let record = app.buttons["event-detail.proof.1"]
    record.assertExists()
    XCTAssertTrue(record.label.contains("Not saved"), record.label)
    record.scrollToHittable(in: app, within: app.scrollViews["event-detail"])
    record.tap()
    app.staticTexts["Record ID 00000000-0000-4000-8000-000000000631"].assertExists()
    let title = app.staticTexts.matching(identifier: "record.ladder.1")
      .matching(NSPredicate(format: "label == %@", "Not saved")).firstMatch
    title.assertExists()
  }

  func testEventDetailShowsOneRecordWithoutLosingSessions() {
    let app = launchEventDetailFixture(extraArguments: ["-beid-report-links-701"])
    openReportDetail(app)
    let reportID = app.descendants(matching: .any)["report-detail.record-id"]
    reportID.assertExists()
    XCTAssertTrue(reportID.label.contains(Self.linkedReportID), reportID.label)
    XCTAssertTrue(app.staticTexts["report-detail.status"].label.contains("PREPARED ON THIS DEVICE"))
    let delivery = app.descendants(matching: .any)["report-detail.delivery"]
    XCTAssertTrue(delivery.label.contains("NOT SENT"))
    app.popRecordsDetail(leaving: delivery)
    let observationTitle = app.staticTexts["observation-detail.title"]
    observationTitle.assertExists()
    app.popRecordsDetail(leaving: observationTitle)
    app.staticTexts["event-detail.heading"].assertExists()

    for ordinal in 1...3 {
      XCTAssertTrue(app.buttons["event-detail.observation.\(ordinal)"].exists)
    }
    let firstSession = app.buttons["event-detail.observation.1"]
    XCTAssertTrue(
      firstSession.label.localizedCaseInsensitiveContains("prepared"),
      "The first session must include its linked prepared report status; got: \(firstSession.label)"
    )
    let records = app.buttons.matching(
      NSPredicate(format: "identifier BEGINSWITH %@", "event-detail.proof.")
    )
    XCTAssertEqual(records.count, 1, "One event has one record; all three sessions remain accessible")
  }

  func testEventDetailFoldsReportsIntoSessionsAndKeepsUnassignedReportsReachable() {
    let app = launchEventDetailFixture(extraArguments: [])
    XCTAssertFalse(app.staticTexts["Reports"].exists)
    XCTAssertFalse(app.staticTexts["NO REPORTS YET"].exists)
    XCTAssertFalse(app.staticTexts["OTHER STORED REPORTS"].exists)
    XCTAssertFalse(app.buttons["event-detail.report.\(Self.linkedReportID)"].exists)
    let session = app.buttons["event-detail.observation.1"]
    XCTAssertTrue(session.waitForExistence(timeout: 5))
    XCTAssertTrue(
      session.label.contains("NO REPORTS LINKED TO THIS SESSION"),
      "VoiceOver should scope the empty linked-report state to this session; got: \(session.label)"
    )
    openSession(1, in: app)
    let report = app.buttons["observation-detail.unassigned-report.\(Self.linkedReportID)"]
    report.scrollToHittable(in: app)
    XCTAssertTrue(app.staticTexts["The session is unavailable for these event reports."].exists)
    report.tap()
    app.staticTexts["report-detail.heading"].assertExists()
    XCTAssertFalse(app.descendants(matching: .any)["report-detail.session"].exists)
  }

  func testRecordDetailSeparatesLocalRecordFromExternalResults() {
    let app = launchEventDetailFixture(extraArguments: ["-beid-report-links-701"])
    XCTContext.runActivity(named: "Open the first Record from Event Detail") { _ in
      let record = app.buttons["event-detail.proof.1"]
      record.scrollToHittable(in: app)
      record.tap()
      app.scrollViews["proof.detail.content"].assertExists()
    }
    XCTContext.runActivity(named: "Check the local record and signature state") { _ in
      XCTAssertTrue(app.navigationBars["ETH Tokyo 2026"].exists)
      XCTAssertTrue(app.staticTexts["Kept on this device, not signed"].exists)
      XCTAssertFalse(app.staticTexts["record.incomplete.title"].exists)
      XCTAssertFalse(app.staticTexts["record.incomplete.reason"].exists)
      assertSignatureUnavailable(app)
      XCTAssertFalse(app.staticTexts["STATUS"].exists)
      XCTAssertFalse(app.staticTexts["Bound to wallet"].exists)
      XCTAssertFalse(app.buttons["Connect wallet"].exists)
      XCTAssertFalse(app.staticTexts["VERIFIED"].exists)
    }

    XCTContext.runActivity(named: "Check record evidence rows") { _ in
      let expectedTitles = ["ON THIS DEVICE", "DELIVERY TO EVENT OPERATOR", "OPERATOR RECEIPT", "THIRD-PARTY RESULT"]
      for (index, expected) in expectedTitles.enumerated() {
        // Match the exposed row identifier and title, excluding its detail text.
        let rung = app.staticTexts.matching(identifier: "record.ladder.\(index + 1)")
          .matching(NSPredicate(format: "label == %@", expected)).firstMatch
        rung.scrollToHittable(in: app)
        XCTAssertEqual(rung.label, expected)
      }
    }
    XCTContext.runActivity(named: "Check unavailable external results") { _ in
      let receipt = app.staticTexts.matching(NSPredicate(format: "label == %@", "No receipt yet")).firstMatch
      receipt.assertExists()
      let result = app.staticTexts.matching(identifier: "record.ladder.4")
        .matching(NSPredicate(format: "label == %@", "NOT YET AVAILABLE")).firstMatch
      result.assertExists()
    }
  }

  func testRecordDetailSaysThatOneRingCoversFiveMinutes() {
    assertRecordDetailSays("Each ring covers 5 minutes of sensing.", in: launchStoppedReportFixture())
  }

  func testRecordDetailOfALongSessionSaysHowManyMinutesShareARing() {
    assertRecordDetailSays(
      "Each ring covers 10 minutes of sensing.",
      in: launchStoppedReportFixture(extraArguments: ["-beid-long-session-fixture"]))
  }

  private func assertRecordDetailSays(_ text: String, in app: XCUIApplication) {
    app.buttons["home.past-event.ETHTOKYO2026"].scrollToHittable(in: app)
    app.buttons["home.past-event.ETHTOKYO2026"].tap()
    app.buttons["event-detail.proof.1"].scrollToHittable(in: app)
    app.buttons["event-detail.proof.1"].tap()
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    let minutes = app.staticTexts["record.sigil.minutes-per-ring"]
    minutes.scrollToHittable(in: app, within: detail)
    XCTAssertEqual(minutes.label, text)
    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = "record-detail-minutes-per-ring"
    screenshot.lifetime = .keepAlways
    add(screenshot)
  }

  func testStoppedReportMarkerAndDetailStatusAppearInRecords() {
    let app = launchStoppedReportFixture()

    XCTAssertFalse(app.staticTexts["Submission stopped for 1 report"].exists)

    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    XCTAssertTrue(event.waitForExistence(timeout: 5))
    XCTAssertFalse(event.label.contains("Submission stopped for 1 report"), event.label)
    event.tap()

    let record = app.buttons["event-detail.proof.1"]
    XCTAssertTrue(record.waitForExistence(timeout: 5))
    record.tap()
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    let stopFixture = app.buttons["stopped-report.fixture.stop"]
    stopFixture.scrollToHittable(in: app, within: detail)
    stopFixture.tap()
    let status = "Submission stopped for 1 report. Your Record is kept on this device. This app can't resend stopped reports."
    let stoppedStatus = app.staticTexts.matching(identifier: "record.ladder.2")
      .matching(NSPredicate(format: "label == %@", status)).firstMatch
    XCTAssertTrue(stoppedStatus.waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["RECEIPT UNAVAILABLE"].exists)

    app.returnToRecords()
    detail.assertDisappears()
    let eventDetailHeading = app.staticTexts["event-detail.heading"]
    eventDetailHeading.assertExists()
    app.returnToRecords()
    eventDetailHeading.assertDisappears()
    let recordsList = app.scrollViews["records.events"]
    recordsList.assertHittable()
    event.assertHittable()
    let rowLabel = event.label
    let stoppedMarker = "Submission stopped for 1 report"
    let artworkSummary = "Devices heard: 31. Intervals: 3. Mutual check not available yet."
    XCTAssertEqual(rowLabel.components(separatedBy: stoppedMarker).count - 1, 1, rowLabel)
    XCTAssertEqual(rowLabel.components(separatedBy: artworkSummary).count - 1, 1, rowLabel)
    guard let statusRange = rowLabel.range(of: stoppedMarker),
          let artworkRange = rowLabel.range(of: artworkSummary) else {
      XCTFail("Stopped group label must include status and artwork summary: \(rowLabel)")
      return
    }
    XCTAssertLessThan(statusRange.lowerBound, artworkRange.lowerBound, rowLabel)
    XCTAssertTrue(rowLabel.contains("ETH Tokyo 2026"), rowLabel)
    XCTAssertFalse(rowLabel.localizedCaseInsensitiveContains("record"), rowLabel)
    XCTAssertFalse(rowLabel.contains("→"), rowLabel)

    app.selectRecordsGrouping("All records")
    app.scrollViews["records.grid"].assertExists()
    let tile = app.buttons["records.record.00000000-0000-4000-8000-000000000633"]
    tile.assertExists()
    XCTAssertEqual(tile.label, "Record for ETH Tokyo 2026")
    let tileValue = tile.value as? String ?? ""
    XCTAssertEqual(tileValue.components(separatedBy: stoppedMarker).count - 1, 1, tileValue)
    XCTAssertEqual(tileValue.components(separatedBy: artworkSummary).count - 1, 1, tileValue)
    guard let tileStatusRange = tileValue.range(of: stoppedMarker),
          let tileArtworkRange = tileValue.range(of: artworkSummary) else {
      XCTFail("Stopped grid tile value must include status and artwork summary: \(tileValue)")
      return
    }
    XCTAssertLessThan(tileStatusRange.lowerBound, tileArtworkRange.lowerBound, tileValue)

    tile.tap()
    let latestRecordDetail = app.scrollViews["proof.detail.content"]
    latestRecordDetail.assertExists()
    app.staticTexts["Record ID 00000000-0000-4000-8000-000000000633"].assertExists()
    XCTAssertFalse(stoppedStatus.exists, "The latest session must not inherit the older session's report status")
    let stoppedSession = app.buttons["record.session.00000000-0000-4000-8000-000000000631"]
    stoppedSession.scrollToHittable(in: app, within: latestRecordDetail)
    XCTAssertTrue(stoppedSession.label.contains(stoppedMarker), stoppedSession.label)
    stoppedSession.tap()

    let observation = app.scrollViews.containing(.staticText, identifier: "observation-detail.title").firstMatch
    observation.assertExists()
    XCTAssertTrue(app.staticTexts["Stopped"].exists)
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Submission stopped")).firstMatch.exists)
    let sessionRecordLink = app.buttons["View this session's record"]
    sessionRecordLink.scrollToHittable(in: app, within: observation)
    sessionRecordLink.tap()
    let selectedSessionDetail = app.scrollViews["proof.detail.content"]
    selectedSessionDetail.assertExists()
    let selectedSessionStatus = app.staticTexts.matching(identifier: "record.ladder.2")
      .matching(NSPredicate(format: "label == %@", status)).firstMatch
    XCTAssertTrue(selectedSessionStatus.waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["RECEIPT UNAVAILABLE"].exists)
    app.staticTexts["Record ID 00000000-0000-4000-8000-000000000631"].assertExists()

    app.tabButton("Now").tap()
    XCTAssertFalse(app.staticTexts["Submission stopped for 1 report"].exists)
    XCTAssertFalse(app.otherElements["home.unsent-notice"].exists)
  }

  func testRecordDetailShowsObservedDeliveryTime() {
    let sentAt = Date(timeIntervalSince1970: 1_774_487_280)
    assertRecordDeliveryTime(
      fixture: ["-beid-record-delivery-time-fixture"],
      expected: sentAt.formatted(date: .abbreviated, time: .shortened)
    )
  }

  func testDeliveryTimeMatchesAcrossRecordReportAndObservationDetails() {
    let sentAt = Date(timeIntervalSince1970: 1_774_487_280)
    assertDeliveryTimeAcrossDetails(
      fixture: ["-beid-record-delivery-time-fixture"],
      expected: sentAt.formatted(date: .abbreviated, time: .shortened)
    )
  }

  func testRecordDetailShowsUnavailableDeliveryTimeForLegacyReceipt() {
    assertDeliveryTimeAcrossDetails(
      fixture: ["-beid-record-legacy-delivery-time-fixture"],
      expected: "NOT YET AVAILABLE"
    )
  }

  func testRecordDetailShowsUnavailableDeliveryTimeForPendingReport() {
    assertDeliveryTimeAcrossDetails(fixture: [], expected: "NOT YET AVAILABLE")
  }

  private func assertDeliveryTimeAcrossDetails(fixture: [String], expected: String) {
    let args = ["-beid-report-links-701"] + fixture
    // Without a known window, the linked report opens standalone Report Detail.
    let app = launchEventDetailFixture(extraArguments: args)
    let recordTimeRow = recordDeliveryTimeRow(in: app)
    let recordTime = recordTimeRow.label
    XCTAssertEqual(recordTime, "DELIVERY TIME, \(expected)")
    app.popRecordsDetail(leaving: recordTimeRow)
    app.staticTexts["event-detail.heading"].assertExists()
    openReportDetail(app)
    let reportID = app.descendants(matching: .any)["report-detail.record-id"]
    XCTAssertTrue(reportID.label.contains(Self.linkedReportID), reportID.label)
    let reportTime = sharedDeliveryTime(in: app)
    app.terminate()

    // With the same report mapped to a window, its evidence appears in Observation Detail.
    let observation = launchEventDetailFixture(extraArguments: args + ["-beid-report-delivery-time-observed-window"])
    openSession(1, in: observation)
    let observedReportID = observation.descendants(matching: .any)["session-report.record-id"]
    observedReportID.scrollToHittable(in: observation)
    XCTAssertTrue(observedReportID.label.contains(Self.linkedReportID), observedReportID.label)
    let observationTime = sharedDeliveryTime(in: observation)
    XCTAssertEqual([reportTime, observationTime], [recordTime, recordTime],
                   "Delivery time in Report and Observation details must match Record detail")
  }

  private func sharedDeliveryTime(in app: XCUIApplication) -> String {
    let row = app.descendants(matching: .any)
      .matching(NSPredicate(format: "label BEGINSWITH %@", "DELIVERY TIME, ")).firstMatch
    row.scrollToHittable(in: app)
    return row.label
  }

  private func assertRecordDeliveryTime(fixture: [String], expected: String) {
    let app = launchEventDetailFixture(extraArguments: ["-beid-report-links-701"] + fixture)
    XCTAssertEqual(recordDeliveryTimeRow(in: app).label, "DELIVERY TIME, \(expected)")
  }

  private func recordDeliveryTimeRow(in app: XCUIApplication) -> XCUIElement {
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    let time = detail.staticTexts.matching(identifier: "record.ladder.2")
      .matching(NSPredicate(format: "label BEGINSWITH %@", "DELIVERY TIME, ")).firstMatch
    time.scrollToHittable(in: app, within: detail)
    return time
  }

  func testRecordDetailKeepsLongEventNameAvailable() {
    let eventName = "International Community Gathering and Technology Festival Tokyo 2026"
    for category in [UIContentSizeCategory.large, .accessibilityExtraLarge] {
      let app = launchEventDetailFixture(extraArguments: [
        "-beid-long-record-name-fixture", "-UIPreferredContentSizeCategoryName", category.rawValue
      ])
      let record = app.buttons["event-detail.proof.1"]
      record.scrollToHittable(in: app)
      record.tap()
      let content = app.scrollViews["proof.detail.content"]
      XCTAssertTrue(content.waitForExistence(timeout: 5))
      XCTAssertTrue(app.navigationBars[eventName].exists)
      let disclosure = app.buttons["record.event-name.disclosure"]
      disclosure.scrollToHittable(in: app)
      disclosure.tap()
      let fullName = app.staticTexts.matching(identifier: "record.event-name.disclosure")
        .matching(NSPredicate(format: "label == %@", eventName)).firstMatch
      fullName.scrollToHittable(in: app, within: content)
      XCTAssertEqual(fullName.label, eventName)
      // This exact fixture measures 498.5pt on one line in Body/15 at Large.
      // Use the name's available width, not the device idiom: narrow windows
      // must wrap even at Large, while a regular-width window can fit it.
      // Allow 1pt for accessibility-frame rounding at the one-line boundary.
      let requiresWrappingAtLarge = fullName.frame.width < 498.5 - 1
      if category.isAccessibilityCategory || requiresWrappingAtLarge {
        let traits = UITraitCollection(preferredContentSizeCategory: category)
        let singleLineHeight = UIFont.preferredFont(forTextStyle: .subheadline, compatibleWith: traits).lineHeight
        XCTAssertGreaterThan(
          fullName.frame.height, singleLineHeight * 1.5,
          "The full name must wrap without truncation at \(category.rawValue); frame: \(fullName.frame)"
        )
      }
      let hierarchy = XCTAttachment(string: app.debugDescription)
      hierarchy.name = "record-detail-long-event-name-\(category.rawValue)-hierarchy"
      hierarchy.lifetime = .keepAlways
      add(hierarchy)
      let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
      attachment.name = "record-detail-long-event-name-\(category.rawValue)"
      attachment.lifetime = .keepAlways
      add(attachment)
      if category.isAccessibilityCategory {
        assertRecordDetailKeyValueRowsStack(in: app, within: content)
      }
      app.swipeUp()
      XCTAssertTrue(app.navigationBars[eventName].exists)
      app.terminate()
    }
  }

  private func assertRecordDetailKeyValueRowsStack(
    in app: XCUIApplication,
    within content: XCUIElement
  ) {
    let rows = [
      ("RECORD ID", "Record ID 00000000-0000-4000-8000-000000000631"),
      ("DATE", Date(timeIntervalSince1970: 1_774_486_920).formatted(date: .abbreviated, time: .omitted)),
      ("METHOD", "Bluetooth sensing"),
      ("SIGNATURE", "NOT AVAILABLE"),
      ("WITH", "See each session")
    ]
    for (labelText, valueText) in rows {
      let label = content.staticTexts[labelText]
      let value = content.staticTexts[valueText]
      label.scrollToHittable(in: app, within: content)
      value.scrollToHittable(in: app, within: content)
      XCTAssertTrue(label.exists, "Missing separate Record detail label: \(labelText)")
      XCTAssertTrue(value.exists, "Missing separate Record detail value: \(valueText)")
      XCTAssertLessThan(
        label.frame.maxY, value.frame.minY,
        "At accessibility text sizes, \(labelText) must appear above its separate value."
      )
    }
  }

  func testRecordDetailDoesNotRepeatEventNameAsHeading() {
    let app = launchEventDetailFixture(extraArguments: [])
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    XCTAssertTrue(app.navigationBars["ETH Tokyo 2026"].waitForExistence(timeout: 5))
    XCTAssertFalse(app.staticTexts["proof.detail.title"].exists,
                   "The event name should not appear as a second heading")
    XCTAssertTrue(app.buttons["record.event-name.disclosure"].exists)
  }

  func testSessionOpenedFromRecordHasNoParentRecordLink() {
    let app = launchEventDetailFixture(extraArguments: [])
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    let session = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "record.session.")).firstMatch
    scrollToRecordDetailElement(session, in: app)
    session.tap()
    let observationTitle = app.staticTexts["observation-detail.title"]
    XCTAssertTrue(observationTitle.waitForExistence(timeout: 5))
    XCTAssertFalse(app.buttons["View this session's record"].exists,
                   "Back already returns to the parent record")
    app.popRecordsDetail(leaving: observationTitle)
    XCTAssertTrue(app.navigationBars["ETH Tokyo 2026"].waitForExistence(timeout: 5))
    app.scrollViews["proof.detail.content"].assertExists()
  }

  private func recordDetailPane(in app: XCUIApplication) -> XCUIElement? {
    app.staticTexts["records.primary.title"].exists ? app.scrollViews["proof.detail.content"] : nil
  }

  private func scrollToRecordDetailElement(
    _ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line
  ) {
    if let pane = recordDetailPane(in: app) {
      element.scrollToHittable(in: app, within: pane, file: file, line: line)
    } else {
      element.scrollToHittable(in: app, file: file, line: line)
    }
  }

  func testIncompleteRecordExplainsKeyChangeAndKeepsSessionAndReportRoutes() {
    assertIncompleteRecordKeepsSessionAndReportRoutes(legacyBinding: false)
  }

  func testIncompleteRecordWithLegacyBindingDoesNotInventSignatureEvidence() {
    assertIncompleteRecordKeepsSessionAndReportRoutes(legacyBinding: true)
  }

  private func assertIncompleteRecordKeepsSessionAndReportRoutes(legacyBinding: Bool) {
    var arguments = ["-beid-report-links-701", "-beid-record-incomplete-fixture"]
    if legacyBinding { arguments.append("-beid-record-legacy-binding-fixture") }
    let app = launchEventDetailFixture(extraArguments: arguments)
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    let status = app.staticTexts["record.incomplete.title"]
    status.scrollToHittable(in: app)
    XCTAssertEqual(status.label, "Recording incomplete")
    let reason = app.staticTexts["record.incomplete.reason"]
    reason.scrollToHittable(in: app)
    XCTAssertEqual(reason.label,
                   "This recording could not be signed because its signing key changed or could not be verified. The record is kept on this device.")
    XCTAssertTrue(app.windows.firstMatch.frame.contains(reason.frame))
    assertSignatureUnavailable(app)
    app.staticTexts["Kept on this device. Signing didn't complete."].scrollToHittable(in: app)
    attachScreenshot(legacyBinding ? "09-incomplete-legacy-binding" : "09-incomplete-record")
    assertRecordKeepsSessionAndReportRoutes(app)
    XCTAssertEqual(reason.label,
                   "This recording could not be signed because its signing key changed or could not be verified. The record is kept on this device.")
  }

  func testLegacyBindingWithoutSelfProofDoesNotInventSignatureEvidence() {
    // The fixture loads a matching BindingRecord from an isolated store,
    // without creating a SelfProofRecord or overriding presentation values.
    // Placeholder signature bytes establish stored shape, not cryptographic validity.
    let app = launchEventDetailFixture(extraArguments: [
      "-beid-report-links-701", "-beid-record-legacy-binding-fixture"
    ])
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    assertSignatureUnavailable(app)
    XCTAssertFalse(app.staticTexts["record.incomplete.title"].exists)
    XCTAssertFalse(app.staticTexts["record.incomplete.reason"].exists)
    let rung = app.staticTexts["ON THIS DEVICE"]
    rung.scrollToHittable(in: app)
    if !app.hasRegularWidthLayout {
      // Reproduce a fling that leaves the rung behind the navigation bar.
      let navigationBar = app.navigationBars.firstMatch
      let scrollView = app.scrollViews.firstMatch
      for _ in 0..<5 {
        if rung.frame.maxY < navigationBar.frame.maxY { break }
        scrollView.swipeUp()
      }
      XCTAssertTrue(rung.exists)
      XCTAssertFalse(rung.isHittable)
      XCTAssertLessThan(rung.frame.maxY, navigationBar.frame.maxY, "The rung must start above the readable area.")
      rung.scrollToHittable(in: app)
      XCTAssertEqual(rung.label, "ON THIS DEVICE")
    }
    attachScreenshot("09-legacy-binding")
    assertRecordKeepsSessionAndReportRoutes(app)
    XCTAssertFalse(app.staticTexts["record.incomplete.title"].exists)
    XCTAssertFalse(app.staticTexts["record.incomplete.reason"].exists)
  }

  private func assertSignatureUnavailable(_ app: XCUIApplication) {
    app.staticTexts["SIGNATURE"].scrollToHittable(in: app)
    app.staticTexts["NOT AVAILABLE"].scrollToHittable(in: app)
    XCTAssertEqual(app.staticTexts["NOT AVAILABLE"].label, "NOT AVAILABLE")
    XCTAssertFalse(app.staticTexts["Self-signed on device"].exists)
    XCTAssertFalse(app.staticTexts["Signed and kept on this device"].exists)
    assertNoWalletOrBindingPresentation(app)
  }

  private func assertNoWalletOrBindingPresentation(_ app: XCUIApplication) {
    let elements = app.descendants(matching: .any).allElementsBoundByIndex
    for element in elements {
      let text = element.label + " " + (element.value as? String ?? "")
      for word in ["wallet", "bind", "bound"] {
        XCTAssertFalse(text.localizedCaseInsensitiveContains(word), text)
      }
    }
  }

  private func assertRecordKeepsSessionAndReportRoutes(_ app: XCUIApplication) {
    let detail = app.scrollViews["proof.detail.content"]
    let swipeTarget = recordDetailPane(in: app) ?? app
    let recordID = app.staticTexts["Record ID 00000000-0000-4000-8000-000000000631"]
    XCTAssertTrue(recordID.exists)
    XCTAssertTrue(app.staticTexts["See each session"].exists)
    let report = app.buttons["proof-detail.report.\(Self.linkedReportID)"]
    // The linked report is above the ladder; return to the top before scrolling to it.
    for _ in 0..<5 { swipeTarget.swipeDown() }
    scrollToRecordDetailElement(report, in: app)
    let reportLabel = report.label
    report.tap()
    app.staticTexts["report-detail.heading"].assertExists()
    XCTAssertTrue(app.descendants(matching: .any)["report-detail.record-id"].label.contains(Self.linkedReportID))
    XCTAssertTrue(app.staticTexts["report-detail.status"].label.contains("PREPARED ON THIS DEVICE"))
    let delivery = app.descendants(matching: .any)["report-detail.delivery"]
    XCTAssertTrue(delivery.label.contains("NOT SENT"))
    app.popRecordsDetail(leaving: delivery)
    detail.assertExists()
    for number in 1...3 {
      XCTAssertTrue(app.buttons["record.session.00000000-0000-4000-8000-00000000063\(number)"].exists)
    }
    let session = app.buttons["record.session.00000000-0000-4000-8000-000000000631"]
    scrollToRecordDetailElement(session, in: app)
    session.tap()
    let observationTitle = app.staticTexts["observation-detail.title"]
    observationTitle.assertExists()
    XCTAssertFalse(app.staticTexts["observation-detail.unavailable"].exists)
    app.popRecordsDetail(leaving: observationTitle)
    detail.assertExists()
    for _ in 0..<5 { swipeTarget.swipeDown() }
    XCTAssertTrue(recordID.exists)
    assertSignatureUnavailable(app)
    XCTAssertEqual(report.label, reportLabel)
  }

  func testSelectingObservedWindowExposesThatSelection() {
    let app = launchObservationFixture()
    let record = app.buttons["event-detail.proof.1"]
    record.scrollToHittable(in: app)
    record.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    let fullSigil = app.descendants(matching: .any).matching(
      NSPredicate(format: "label == %@", "Devices heard: 23. Intervals: 6. Mutual check not available yet.")
    ).firstMatch
    fullSigil.assertExists()
    app.popRecordsDetail(leaving: app.scrollViews["proof.detail.content"])
    app.staticTexts["event-detail.heading"].assertExists()

    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(in: app)
    session.tap()
    app.staticTexts["observation-detail.title"].assertExists()
    app.descendants(matching: .any)["observation-detail.chart"].assertExists()
    let fourthWindow = app.descendants(matching: .any).matching(
      NSPredicate(
        format: "label == %@",
        "Observed interval 4; peer count 19; preceding unobserved interval count 1"
      )
    ).firstMatch
    fourthWindow.assertHittable()
    fourthWindow.tap()
    XCTAssertTrue(
      app.descendants(matching: .any).matching(
        NSPredicate(format: "label == %@", "Devices heard: 23. Intervals: 4. Mutual check not available yet.")
      ).firstMatch.exists,
      "Selected window 4 must render four observed windows from stored Sigil input"
    )
    XCTAssertTrue(fourthWindow.isSelected)

    let firstWindow = app.descendants(matching: .any).matching(
      NSPredicate(format: "label == %@", "Observed interval 1; peer count 4")
    ).firstMatch
    firstWindow.assertHittable()
    firstWindow.tap()
    XCTAssertTrue(
      app.descendants(matching: .any).matching(
        NSPredicate(format: "label == %@", "Devices heard: 4. Intervals: 1. Mutual check not available yet.")
      ).firstMatch.exists,
      "Selected window 1 must exclude peers first observed in later windows"
    )
    XCTAssertTrue(firstWindow.isSelected)
    XCTAssertFalse(fourthWindow.isSelected)

    let secondWindow = app.descendants(matching: .any).matching(
      NSPredicate(format: "label == %@", "Observed interval 2; peer count 8")
    ).firstMatch
    secondWindow.assertHittable()
    secondWindow.tap()
    XCTAssertTrue(
      app.descendants(matching: .any).matching(
        NSPredicate(format: "label == %@", "Devices heard: 12. Intervals: 2. Mutual check not available yet.")
      ).firstMatch.exists,
      "Selected window 2 must include only the first two observed windows"
    )
    XCTAssertTrue(secondWindow.isSelected)
    app.popRecordsDetail(leaving: secondWindow)
    app.staticTexts["event-detail.heading"].assertExists()
    record.scrollToHittable(in: app)
    record.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    fullSigil.assertExists()
  }

  func testDisclosureDescribesASignatureWithoutPresenceClaims() {
    let app = launchSensingFixture("09")
    let disclosure = app.buttons["record.detail.what-we-send"]
    disclosure.scrollToHittable(in: app, within: app.scrollViews["proof.detail.content"])
    disclosure.tap()
    app.descendants(matching: .any)["whatWeSend.firstRow"].assertExists()
    let scroll = app.scrollViews["whatWeSend.scroll"]
    scroll.assertExists()
    for title in ["A fingerprint of the event’s details", "A random record ID"] {
      let row = app.descendants(matching: .any).matching(
        NSPredicate(format: "label BEGINSWITH %@", title)
      ).firstMatch
      XCTAssertTrue(row.exists, "What we send must list: \(title)")
    }
    let signatureTitle = "A signature from this device"
    let signature = app.descendants(matching: .any).matching(
      NSPredicate(format: "label BEGINSWITH %@ AND label != %@", signatureTitle, signatureTitle)
    ).firstMatch
    for _ in 0..<6 where !signature.isHittable { scroll.swipeUp() }
    signature.assertHittable()
    XCTAssertTrue(
      signature.label.localizedCaseInsensitiveContains("public key"),
      "The signature row must name the public key that checks it; got: \(signature.label)"
    )
    XCTAssertFalse(
      signature.label.localizedCaseInsensitiveContains("proves"),
      "The signature description must explain a signed record without a proves claim; got: \(signature.label)"
    )
    XCTAssertFalse(signature.label.localizedCaseInsensitiveContains("attendance"))
    XCTAssertFalse(signature.label.localizedCaseInsensitiveContains("was there"))
  }

  func testShot_11_ObservationDetail() {
    let app = launchObservationFixture()
    let row = app.buttons["event-detail.observation.1"]
    XCTAssertTrue(row.waitForExistence(timeout: 5))
    if !row.isHittable { app.swipeUp() }
    row.tap()
    XCTAssertTrue(app.staticTexts["observation-detail.title"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["PEERS PER OBSERVED INTERVAL"].exists)
    XCTAssertTrue(app.staticTexts["23"].exists)
    XCTAssertTrue(app.staticTexts["6"].exists)
    XCTAssertFalse(app.staticTexts["MUTUAL"].exists)
    XCTAssertTrue(app.staticTexts["AVG SIGNAL"].exists)
    XCTAssertTrue(app.staticTexts["INTERVAL DURATION"].exists)
    XCTAssertTrue(app.staticTexts["NOT YET AVAILABLE"].exists)
    XCTAssertFalse(app.staticTexts["INCLUDED IN REPORTS"].exists)

    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = "11"
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  func testUnavailableIntervalValuesFitAtLargestTextSize() {
    let app = launchPastEvent(arguments: [
      "-beid-ui-test", "-beid-observation-frame-11",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    let row = app.buttons["event-detail.observation.1"]
    row.scrollToHittable(in: app)
    row.tap()
    let detail = app.scrollViews.containing(.staticText, identifier: "observation-detail.title").firstMatch
    XCTAssertTrue(detail.waitForExistence(timeout: 10))
    let values = detail.staticTexts.matching(NSPredicate(format: "label == %@", "NOT YET AVAILABLE"))
    for (index, name) in ["INTERVAL DURATION", "AVG SIGNAL"].enumerated() {
      let label = detail.staticTexts[name]
      let value = values.element(boundBy: index)
      label.scrollToHittable(in: app, within: detail)
      value.scrollToHittable(in: app, within: detail)
      XCTAssertLessThan(label.frame.maxY, value.frame.minY, "Keep each unavailable value below its label")
    }
  }

  func testObservationDetailWithMissingSnapshotShowsOneUnavailableState() {
    let app = launchObservationFixture()
    let row = app.buttons["event-detail.observation.3"]
    XCTAssertTrue(row.waitForExistence(timeout: 5))
    if !row.isHittable { app.swipeUp() }
    row.tap()
    XCTAssertTrue(app.staticTexts["observation-detail.title"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.staticTexts["observation-detail.unavailable"].exists)
    XCTAssertFalse(app.staticTexts["PEERS PER OBSERVED INTERVAL"].exists)
    XCTAssertFalse(app.staticTexts["DEVICES HEARD"].exists)
  }

  // MARK: - beid#701 report-to-proof links

  private static let linkedReportID = "00000000-0000-4000-8000-000000000639"

  /// The 08 fixture's report, linked to Session 1 only.
  func testLinkedReportDetailShowsItsSessionAndSessionProof() {
    let app = launchEventDetailFixture(extraArguments: ["-beid-report-links-701"])
    openReportDetail(app)

    let session = app.descendants(matching: .any)["report-detail.session"]
    for _ in 0..<5 where !session.isHittable { app.swipeUp() }
    XCTAssertTrue(session.waitForExistence(timeout: 5))
    XCTAssertTrue(session.label.contains("Session 1"), session.label)
    // Not a link: 11 opens 12, so a 12 → 11 link would cycle without end.
    XCTAssertFalse(app.buttons["report-detail.session"].exists)

    XCTAssertTrue(app.staticTexts["SESSION RECORD"].exists)
    let proofRow = app.buttons["report-detail.session-proof"]
    for _ in 0..<5 where !proofRow.isHittable { app.swipeUp() }
    XCTAssertTrue(proofRow.waitForExistence(timeout: 5))
    XCTAssertTrue(proofRow.label.contains("Record for session 1"), proofRow.label)
    XCTAssertFalse(app.descendants(matching: .any).matching(
      NSPredicate(format: "label CONTAINS[c] %@", "verif")
    ).firstMatch.exists)
    attachScreenshot("12-linked")

    proofRow.tap()
    XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
    assertFromReportsListsTheLinkedReport(app)
  }

  func testLinkedSessionListsItsReportAndOtherSessionsDoNot() {
    let app = launchEventDetailFixture(extraArguments: ["-beid-report-links-701"])
    openSession(1, in: app)
    let included = app.staticTexts["OTHER STORED REPORTS"]
    for _ in 0..<5 where !included.isHittable { app.swipeUp() }
    XCTAssertTrue(included.waitForExistence(timeout: 5))
    let report = app.buttons["observation-detail.report.\(Self.linkedReportID)"]
    XCTAssertTrue(report.exists)
    XCTAssertTrue(report.label.contains("Report #1"), report.label)
    attachScreenshot("11-linked")

    app.popRecordsDetail(leaving: report)
    XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    openSession(2, in: app)
    for _ in 0..<3 { app.swipeUp() }
    XCTAssertFalse(app.staticTexts["OTHER STORED REPORTS"].exists)
    XCTAssertFalse(app.buttons["observation-detail.report.\(Self.linkedReportID)"].exists)
  }

  /// The same report without a link row is every pre-#701 record: 12 shows
  /// exactly its old screen and 09 has no report section.
  func testUnlinkedReportShowsNoLinkContent() {
    let app = launchEventDetailFixture(extraArguments: [])
    openReportDetail(app)
    for _ in 0..<3 { app.swipeUp() }
    let observationsIncluded = app.staticTexts["OBSERVATIONS INCLUDED"]
    XCTAssertTrue(observationsIncluded.exists)
    XCTAssertFalse(app.descendants(matching: .any)["report-detail.session"].exists)
    XCTAssertFalse(app.staticTexts["SESSION RECORD"].exists)
    XCTAssertFalse(app.buttons["report-detail.session-proof"].exists)

    app.popRecordsDetail(leaving: observationsIncluded)
    let observationTitle = app.staticTexts["observation-detail.title"]
    observationTitle.assertExists()
    app.popRecordsDetail(leaving: observationTitle)
    app.staticTexts["event-detail.heading"].assertExists()
    let proof = app.buttons["event-detail.proof.1"]
    for _ in 0..<5 where !proof.isHittable { app.swipeUp() }
    XCTAssertTrue(proof.waitForExistence(timeout: 5))
    proof.tap()
    XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
    for _ in 0..<3 { app.swipeUp() }
    XCTAssertFalse(app.staticTexts["FROM REPORTS"].exists)
  }

  private func assertFromReportsListsTheLinkedReport(
    _ app: XCUIApplication,
    file: StaticString = #filePath,
    line: UInt = #line
  ) {
    let heading = app.staticTexts["FROM REPORTS"]
    for _ in 0..<5 where !heading.isHittable { app.swipeUp() }
    XCTAssertTrue(heading.waitForExistence(timeout: 5), file: file, line: line)
    let report = app.buttons["proof-detail.report.\(Self.linkedReportID)"]
    XCTAssertTrue(report.exists, file: file, line: line)
    XCTAssertTrue(report.label.contains("Report #1"), report.label, file: file, line: line)
  }

  private func openReportDetail(_ app: XCUIApplication) {
    openSession(1, in: app)
    let linked = app.buttons["observation-detail.report.\(Self.linkedReportID)"]
    let unassigned = app.buttons["observation-detail.unassigned-report.\(Self.linkedReportID)"]
    let report = linked.exists ? linked : unassigned
    report.scrollToHittable(in: app)
    report.tap()
    let heading = app.staticTexts["report-detail.heading"]
    XCTAssertTrue(heading.waitForExistence(timeout: 5))
    XCTAssertEqual(heading.label, "Report #1")
  }

  private func openSession(_ number: Int, in app: XCUIApplication) {
    let row = app.buttons["event-detail.observation.\(number)"]
    XCTAssertTrue(row.waitForExistence(timeout: 5))
    if !row.isHittable { app.swipeUp() }
    row.tap()
    let title = app.staticTexts["observation-detail.title"]
    XCTAssertTrue(title.waitForExistence(timeout: 5))
    let starts: [TimeInterval] = [1_774_486_920, 1_774_498_500, 1_774_510_200]
    XCTAssertEqual(title.label, Date(timeIntervalSince1970: starts[number - 1]).formatted(date: .omitted, time: .shortened))
  }

  private func launchEventDetailFixture(extraArguments: [String]) -> XCUIApplication {
    launchPastEvent(arguments: ["-beid-ui-test", "-beid-event-detail-frame-08"] + extraArguments)
  }

  private func launchStoppedReportFixture(extraArguments: [String] = []) -> XCUIApplication {
    let app = XCUIApplication()
    app.launchArguments = [
      "-beid-ui-test", "-beid-event-detail-frame-08", "-beid-stopped-report-899-fixture"
    ] + extraArguments
    app.launchBeid()
    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 10))
    getStarted.tap()
    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 10))
    allowBluetooth.tap()
    XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 10))
    app.openRecordsByEvent()
    return app
  }

  private func launchObservationFixture() -> XCUIApplication {
    launchPastEvent(arguments: ["-beid-ui-test", "-beid-observation-frame-11"])
  }

  private func launchRecords(arguments: [String]) -> XCUIApplication {
    let app = XCUIApplication()
    app.launchArguments = arguments
    XCTContext.runActivity(named: "Launch past-event fixture") { _ in
      app.launchBeid()
    }
    XCTContext.runActivity(named: "Complete onboarding and reach Now") { _ in
      let getStarted = app.buttons["Continue"]
      XCTAssertTrue(getStarted.waitForExistence(timeout: 10))
      getStarted.tap()
      let allowBluetooth = app.buttons["bluetooth.permission.continue"]
      XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 10))
      allowBluetooth.tap()
      XCTAssertTrue(app.buttons["home.demo.join"].waitForExistence(timeout: 10))
    }
    XCTContext.runActivity(named: "Open Records by event") { _ in
      app.openRecordsByEvent()
    }
    return app
  }

  private func launchPastEvent(arguments: [String]) -> XCUIApplication {
    let app = launchRecords(arguments: arguments)
    XCTContext.runActivity(named: "Open the fixture Event Detail") { _ in
      let event = app.buttons["home.past-event.ETHTOKYO2026"]
      XCTAssertTrue(event.waitForExistence(timeout: 10))
      event.tap()
      XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    }
    return app
  }

  private func attachScreenshot(_ name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }

  private func launchSensingFixture(
    _ code: String, extraArguments: [String] = [], file: StaticString = #filePath, line: UInt = #line
  ) -> XCUIApplication {
    let app = XCUIApplication()
    app.launchArguments = ["-beid-ui-test", "-beid-sensing-shot", code] + extraArguments
    app.launchBeid()

    let getStarted = app.buttons["Continue"]
    XCTAssertTrue(getStarted.waitForExistence(timeout: 10), file: file, line: line)
    getStarted.tap()

    let allowBluetooth = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(allowBluetooth.waitForExistence(timeout: 10), file: file, line: line)
    allowBluetooth.tap()

    let senseEvent = app.buttons["home.demo.join"]
    XCTAssertTrue(senseEvent.waitForExistence(timeout: 10), file: file, line: line)
    senseEvent.tap()

    XCTAssertTrue(app.staticTexts["ETH Tokyo 2026"].waitForExistence(timeout: 10), file: file, line: line)
    return app
  }

  private func capture(_ code: String, file: StaticString = #filePath, line: UInt = #line) {
    capture(code, in: launchSensingFixture(code, file: file, line: line), file: file, line: line)
  }

  private func capture(
    _ code: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line
  ) {
    if ["05", "05a", "05a2", "05a3", "06"].contains(code) {
      XCTAssertFalse(app.staticTexts["MUTUAL"].exists, file: file, line: line)
      XCTAssertTrue(app.staticTexts["DEVICES HEARD"].exists, file: file, line: line)
      XCTAssertTrue(app.staticTexts["ELAPSED"].exists, file: file, line: line)
    }
    if ["05", "06"].contains(code) {
      let bars = app.descendants(matching: .any).matching(identifier: "sensing.window-bars").firstMatch
      XCTAssertTrue(bars.exists, file: file, line: line)
      XCTAssertTrue(
        bars.label.hasPrefix("Devices heard in each five-minute interval, oldest first: "), bars.label,
        file: file, line: line
      )
      let ending = code == "05"
        ? "The last number is the current interval." : "The last number is the last interval of the session."
      XCTAssertTrue(bars.label.contains(ending), bars.label, file: file, line: line)
    }
    if code == "06" {
      XCTAssertTrue(app.staticTexts["DONE · YOU CAN CLOSE THE APP"].exists, file: file, line: line)
    }
    if code == "09" {
      XCTAssertTrue(app.scrollViews["proof.detail.content"].exists, file: file, line: line)
      XCTAssertTrue(app.staticTexts["Self-signed on device"].exists, file: file, line: line)
      assertNoWalletOrBindingPresentation(app)
      XCTAssertFalse(app.staticTexts["Bound to wallet"].exists, file: file, line: line)
      XCTAssertFalse(app.buttons["Transparency"].exists, file: file, line: line)
      XCTAssertFalse(app.buttons["View participation summary"].exists, file: file, line: line)
      let externalResult = app.staticTexts["THIRD-PARTY RESULT"]
      for _ in 0..<4 where !externalResult.isHittable { app.swipeUp() }
      XCTAssertTrue(externalResult.exists, file: file, line: line)
      XCTAssertTrue(app.staticTexts["NOT YET AVAILABLE"].exists, file: file, line: line)
      for _ in 0..<4 { app.swipeDown() }
      XCTAssertFalse(app.staticTexts["FROM REPORTS"].exists, file: file, line: line)
    }
    let initial = XCUIScreen.main.screenshot()
    let attachment = XCTAttachment(screenshot: initial)
    attachment.name = code
    attachment.lifetime = .keepAlways
    add(attachment)
    let values: [String: (heard: String, elapsed: String)] = [
      "05": ("13", "25:00"), "05a": ("5", "0:10"), "05a2": ("5", "0:24"),
      "05a3": ("5", "2:00"), "06": ("13", "30:00")
    ]
    if let expected = values[code] {
      SensingVisualOracle.assertInitialMetrics(in: app, test: self, name: code, expected: expected,
                                               screenshot: initial, file: file, line: line)
    }
    if code == "06" { SensingVisualOracle.assertSavedCaption(in: app, test: self, name: "06-fixture", file: file, line: line) }
  }
}
