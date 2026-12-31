// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import notify
import XCTest
import UIKit

final class BeidIPadLayoutTests: XCTestCase {
  private let app = XCUIApplication()

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testPrimaryFlowInPortrait() throws {
    XCUIDevice.shared.orientation = .portrait
    try capturePrimaryFlow(orientation: "portrait")
  }

  func testPrimaryFlowInLandscape() throws {
    // Decided before rotating or launching (beid#878), so a skip leaves the
    // device as the next case expects; checked again on the launched window.
    if !UITestLayoutLimits.appCanBecomeWiderThanTall {
      throw XCTSkip("The current window did not become wider than tall")
    }
    XCUIDevice.shared.orientation = .landscapeLeft
    try capturePrimaryFlow(orientation: "landscape")
  }

  func testRecordCardsNavigateIndependentlyInPortrait() throws {
    try captureRecordNavigation(orientation: .portrait, name: "portrait")
  }

  func testRecordCardsNavigateIndependentlyInLandscape() throws {
    try captureRecordNavigation(orientation: .landscapeLeft, name: "landscape")
  }

  func testByEventSidebarKeepsLongTitleAndActionReadableAtAccessibilitySize() {
    XCUIDevice.shared.orientation = .portrait
    app.launchArguments = [
      "-beid-ui-test",
      "-beid-event-detail-frame-08",
      "-beid-long-record-name-fixture",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraLarge.rawValue
    ]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.openRecordsByEvent()

    let eventName = "International Community Gathering and Technology Festival Tokyo 2026"
    let event = app.buttons["home.past-event.ETHTOKYO2026"]
    event.assertExists()
    let list = app.scrollViews["records.events"]
    let titleElement = list.staticTexts[eventName].firstMatch
    let captionElement = list.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "3 sessions")).firstMatch
    titleElement.assertExists()
    captionElement.assertExists()
    let titleFrame = titleElement.frame
    if app.hasRegularWidthLayout {
      XCTAssertEqual(
        titleFrame.minX, event.frame.minX, accuracy: 1,
        "In the narrow list pane, the event title starts at the row's leading edge: title=\(titleFrame), row=\(event.frame)"
      )
      XCTAssertGreaterThanOrEqual(
        titleFrame.width, event.frame.width * 0.9,
        "In the narrow list pane, the event title should span nearly all of the row content: title=\(titleFrame), row=\(event.frame)"
      )
      XCTAssertLessThanOrEqual(titleFrame.maxY, captionElement.frame.minY + 1, "The caption follows the complete title")
      // Preserve the original geometry gate: this ceiling rejects the RED
      // one-character-per-line layout while allowing normal multiline wrapping.
      XCTAssertLessThan(
        event.frame.height, 600,
        "The long event name must wrap across the sidebar width instead of one character at a time. Frame: \(event.frame)"
      )
    } else {
      XCTAssertGreaterThan(
        titleFrame.minX, event.frame.minX,
        "In a full-width row, the title stays beside the Sigil: title=\(titleFrame), row=\(event.frame)"
      )
      XCTAssertLessThan(
        titleFrame.width, event.frame.width - 4,
        "The title does not become a full-width stacked row: title=\(titleFrame), row=\(event.frame)"
      )
      XCTAssertLessThanOrEqual(titleFrame.maxY, captionElement.frame.minY + 1, "The caption follows the title")
    }
    let label = event.label.lowercased()
    let title = label.range(of: eventName.lowercased())
    let dateText = Date(timeIntervalSince1970: 1_774_486_920)
      .formatted(.dateTime.month(.abbreviated).day()).lowercased()
    let date = label.range(of: dateText)
    let sessions = label.range(of: "3 sessions")
    XCTAssertNotNil(title, "The complete event title must remain in the sidebar row label: \(label)")
    XCTAssertNotNil(date, "The session date must remain in the row label: \(label)")
    XCTAssertNotNil(sessions, "The saved session count must remain in the row label: \(label)")
    XCTAssertFalse(label.contains("record"), "The row label must not count records: \(label)")
    if let title, let date, let sessions {
      XCTAssertLessThan(title.lowerBound, date.lowerBound, "The title precedes the date")
      XCTAssertLessThan(date.lowerBound, sessions.lowerBound, "The date precedes the session count")
    }
    let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    screenshot.name = "by-event-sidebar-accessibility-extra-large"
    screenshot.lifetime = .keepAlways
    add(screenshot)
    let hierarchy = XCTAttachment(string: app.debugDescription)
    hierarchy.name = "by-event-sidebar-accessibility-extra-large-hierarchy"
    hierarchy.lifetime = .keepAlways
    add(hierarchy)
  }

  /// The long name needs more height than the row's minimum in the list pane,
  /// so only the row's own padding keeps the text off the dividers, which sit
  /// on the row's top and bottom edges (beid#1153).
  func testByEventRowKeepsFullNameClearOfDividers() {
    let eventName = "International Community Gathering and Technology Festival Tokyo 2026"
    // Two lines at the default size and five at the largest are fewer than
    // any supported row needs for the whole name.
    let sizes: [(name: String, category: UIContentSizeCategory, leastTitleHeight: CGFloat)] = [
      ("default", .large, 40), ("largest", .accessibilityExtraExtraExtraLarge, 240)
    ]
    for size in sizes {
      launchToNow([
        "-beid-event-detail-frame-08", "-beid-long-record-name-fixture",
        "-UIPreferredContentSizeCategoryName", size.category.rawValue
      ])
      app.openRecordsByEvent()
      let row = app.buttons["home.past-event.ETHTOKYO2026"]
      row.assertExists()
      let list = app.scrollViews["records.events"]
      let title = list.staticTexts[eventName].firstMatch
      let caption = list.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "3 sessions")).firstMatch
      title.assertExists()
      caption.assertExists()
      capture(named: "by-event-long-name-\(size.name)")
      let (rowFrame, titleFrame, captionFrame) = (row.frame, title.frame, caption.frame)
      let frames = "\(size.name): row=\(rowFrame), title=\(titleFrame), caption=\(captionFrame)"
      // DS.Space.m is 16 points.
      XCTAssertGreaterThanOrEqual(titleFrame.minY - rowFrame.minY, 15, "No space above the name. \(frames)")
      XCTAssertGreaterThanOrEqual(rowFrame.maxY - captionFrame.maxY, 15, "No space below the caption. \(frames)")
      XCTAssertLessThanOrEqual(titleFrame.maxY, captionFrame.minY + 1, "The caption overlaps the name. \(frames)")
      XCTAssertGreaterThan(titleFrame.height, size.leastTitleHeight, "The name is cut short. \(frames)")
      XCTAssertTrue(row.label.contains(eventName), row.label)
      XCTAssertFalse(row.label.localizedCaseInsensitiveContains("record"), row.label)
      XCTAssertFalse(row.label.contains("→"), row.label)
    }
  }

  /// The row whose record or event is open beside the list is marked until it
  /// is closed or another one is opened (beid#1153).
  func testOpenRowIsMarkedInBothRecordsListsUntilClosed() throws {
    // Decided before launching where the device can never show both panes
    // (beid#878); the launched window decides the rest.
    if UITestLayoutLimits.appWindowCannotReach(width: 680) {
      throw XCTSkip("Requires a window that shows the Records list and detail side by side")
    }
    openFixtureRecords([])
    guard app.hasRegularWidthLayout else {
      throw XCTSkip("Requires a window that shows the Records list and detail side by side")
    }
    let tokyo = recordTile(named: "ETH Tokyo 2026")
    let bangkok = recordTile(named: "DevCon Bangkok 2025")
    // The newest record is open from the start (beid#1158).
    app.scrollViews["proof.detail.content"].assertExists()
    assertOpenRowMark(on: tokyo, isShown: true)
    assertOpenRowMark(on: bangkok, isShown: false)
    app.returnToRecords()
    app.staticTexts["Select a record"].assertHittable()
    assertOpenRowMark(on: tokyo, isShown: false)

    tokyo.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    assertOpenRowMark(on: tokyo, isShown: true)
    assertOpenRowMark(on: bangkok, isShown: false)
    capture(named: "records-open-row-all-records")
    bangkok.tap()
    assertOpenRowMark(on: bangkok, isShown: true)
    assertOpenRowMark(on: tokyo, isShown: false)
    app.returnToRecords()
    app.staticTexts["Select a record"].assertHittable()
    assertOpenRowMark(on: bangkok, isShown: false)

    // Changing the list's view closes nothing, so the event stays marked.
    bangkok.tap()
    app.scrollViews["proof.detail.content"].assertExists()
    app.selectRecordsGrouping("By event")
    let bangkokRow = app.buttons["home.past-event.DEVCON-BANGKOK"]
    let tokyoRow = app.buttons["home.past-event.ACTIVE-EVENT"]
    assertOpenRowMark(on: bangkokRow, isShown: true)
    assertOpenRowMark(on: tokyoRow, isShown: false)

    tokyoRow.tap()
    app.staticTexts["event-detail.heading"].assertExists()
    assertOpenRowMark(on: tokyoRow, isShown: true)
    assertOpenRowMark(on: bangkokRow, isShown: false)
    capture(named: "records-open-row-by-event")
    app.returnToRecords()
    app.staticTexts["Select an event"].assertHittable()
    assertOpenRowMark(on: tokyoRow, isShown: false)
  }

  // MARK: - The newest record opens beside the list (beid#1158)

  func testRecordsOpensTheNewestRecordBesideTheList() throws {
    try openWideRecords()
    assertOpenRecord("ETH Tokyo 2026")
    XCTAssertFalse(recordTile(named: "DevCon Bangkok 2025").isSelected)
    XCTAssertFalse(app.staticTexts["Select a record"].exists)
    capture(named: "records-newest-open-portrait")
    inLandscapeWhereSupported { _ in
      self.assertOpenRecord("ETH Tokyo 2026")
      self.capture(named: "records-newest-open-landscape")
    }

    app.selectRecordsGrouping("By event")
    assertOpenEvent("ETH Tokyo 2026", row: "ACTIVE-EVENT")
    XCTAssertFalse(app.buttons["home.past-event.DEVCON-BANGKOK"].isSelected)
    capture(named: "events-newest-open-portrait")
    inLandscapeWhereSupported { _ in
      self.assertOpenEvent("ETH Tokyo 2026", row: "ACTIVE-EVENT")
      self.capture(named: "events-newest-open-landscape")
    }
    app.selectRecordsGrouping("All records")
    assertOpenRecord("ETH Tokyo 2026")
  }

  func testOpenedRecordStaysAfterResizingAndVisitingNow() throws {
    try openWideRecords()
    recordTile(named: "DevCon Bangkok 2025").tap()
    assertOpenRecord("DevCon Bangkok 2025")
    changeRecordsLayout("compact")
    app.navigationBars["DevCon Bangkok 2025"].assertExists()
    app.scrollViews["proof.detail.content"].assertHittable()
    changeRecordsLayout("regular")
    assertOpenRecord("DevCon Bangkok 2025")
    visitNowAndReturn()
    assertOpenRecord("DevCon Bangkok 2025")

    app.selectRecordsGrouping("By event")
    app.buttons["home.past-event.ETH-DENVER"].assertHittable()
    app.buttons["home.past-event.ETH-DENVER"].tap()
    assertOpenEvent("ETH Denver 2025", row: "ETH-DENVER")
    visitNowAndReturn()
    assertOpenEvent("ETH Denver 2025", row: "ETH-DENVER")
  }

  /// Going on inside the record the app opened makes it the person's: neither
  /// the width nor the grouping nor a visit to Now takes the page away.
  func testPageOpenedInsideTheNewestRecordStays() throws {
    try openWideRecords(["-beid-record-save-fixture"])
    assertOpenRecord("ETH Tokyo 2026")
    let session = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "record.session.")).firstMatch
    session.scrollToHittable(in: app, within: app.scrollViews["proof.detail.content"])
    session.tap()
    let page = app.staticTexts["observation-detail.title"]
    page.assertHittable()

    changeRecordsLayout("compact")
    page.assertHittable()
    changeRecordsLayout("regular")
    page.assertHittable()
    app.selectRecordsGrouping("By event")
    page.assertHittable()
    visitNowAndReturn()
    page.assertHittable()

    // The record under the page is the person's as well. A newer one that is
    // saved meanwhile does not take its place.
    app.selectRecordsGrouping("All records")
    saveRecord(showingTopOf: app.scrollViews["records.grid"])
    recordTile(named: "Saved event 1").assertExists()
    page.assertHittable()
    app.popRecordsDetail(leaving: page)
    assertOpenRecord("ETH Tokyo 2026")
  }

  /// The same for an event, which has links of its own to its sessions.
  func testPageOpenedInsideTheNewestEventStays() throws {
    try openWideRecords(["-beid-record-save-fixture"])
    app.selectRecordsGrouping("By event")
    assertOpenEvent("ETH Tokyo 2026", row: "ACTIVE-EVENT")
    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(
      in: app, within: app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch)
    session.tap()
    let page = app.staticTexts["observation-detail.title"]
    page.assertHittable()

    saveRecord(showingTopOf: app.scrollViews["records.events"])
    app.buttons["home.past-event.SAVED-1"].assertExists()
    page.assertHittable()
    app.popRecordsDetail(leaving: page)
    assertOpenEvent("ETH Tokyo 2026", row: "ACTIVE-EVENT")
  }

  func testClosedRecordStaysClosedUntilRecordsIsEnteredAgain() throws {
    try openWideRecords()
    assertOpenRecord("ETH Tokyo 2026")
    app.returnToRecords()
    app.staticTexts["Select a record"].assertHittable()
    changeRecordsLayout("compact")
    app.scrollViews["records.grid"].assertHittable()
    changeRecordsLayout("regular")
    app.staticTexts["Select a record"].assertHittable()
    XCTAssertFalse(app.scrollViews["proof.detail.content"].exists)
    XCTAssertFalse(recordTile(named: "ETH Tokyo 2026").isSelected)
    app.selectRecordsGrouping("By event")
    app.staticTexts["Select an event"].assertHittable()
    app.selectRecordsGrouping("All records")
    app.staticTexts["Select a record"].assertHittable()

    visitNowAndReturn()
    assertOpenRecord("ETH Tokyo 2026")
  }

  func testNarrowRecordsShowsTheListAndWideningOpensTheNewest() throws {
    try launchToWideNow()
    changeRecordsLayout("compact")
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertHittable()
    XCTAssertFalse(app.scrollViews["proof.detail.content"].exists)
    changeRecordsLayout("regular")
    assertOpenRecord("ETH Tokyo 2026")
    changeRecordsLayout("compact")
    app.scrollViews["records.grid"].assertHittable()
    XCTAssertFalse(app.scrollViews["proof.detail.content"].exists)

    // The person goes back from another one, then leaves the tab. Widening on
    // Now does not bring it back.
    openBangkokAndGoBack()
    app.tabButton("Now").tap()
    app.scrollViews["home.now"].assertHittable()
    changeRecordsLayout("regular")
    app.tabButton("Records").tap()
    assertOpenRecord("ETH Tokyo 2026")

    // Widening on the same visit does: the newest stays out.
    changeRecordsLayout("compact")
    app.scrollViews["records.grid"].assertHittable()
    openBangkokAndGoBack()
    changeRecordsLayout("regular")
    assertOpenRecord("DevCon Bangkok 2025")
    changeRecordsLayout("compact")
    app.scrollViews["proof.detail.content"].assertHittable()
    app.navigationBars["DevCon Bangkok 2025"].assertExists()
  }

  private func openBangkokAndGoBack() {
    recordTile(named: "DevCon Bangkok 2025").tap()
    app.scrollViews["proof.detail.content"].assertHittable()
    app.returnToRecords()
    app.scrollViews["records.grid"].assertHittable()
  }

  /// The Rejoin sheet belongs to the event page the app opened.
  func testRejoinSheetInTheNewestEventSurvivesResizing() throws {
    // The sealed fixture leaves the join slot idle, so Rejoin is available.
    try launchToWideNow(["-beid-now-capture-sealed", "-firstUploadNotice.continued.v1_1", "NO"])
    app.openRecordsByEvent()
    assertOpenEvent("ETH Tokyo 2026", row: "ACTIVE-EVENT")
    app.buttons["event-detail.rejoin"].assertHittable()
    app.buttons["event-detail.rejoin"].tap()
    let notNow = app.buttons["firstUpload.close"]
    notNow.assertHittable()
    changeRecordsLayout("compact")
    notNow.assertHittable()
    capture(named: "rejoin-sheet-narrow")
    changeRecordsLayout("regular")
    notNow.assertHittable()
    // Its answer still reaches the join that waited for it.
    notNow.tap()
    app.buttons["scan.stop-sensing"].assertHittable()
  }

  /// Every record is saved while Records is on screen and is of another event.
  func testNewlySavedRecordReplacesOnlyTheOneTheAppOpened() throws {
    try openWideRecords(["-beid-record-save-fixture"])
    let grid = app.scrollViews["records.grid"]
    assertOpenRecord("ETH Tokyo 2026")
    saveRecord(showingTopOf: grid)
    assertOpenRecord("Saved event 1")

    let tokyo = recordTile(named: "ETH Tokyo 2026")
    tokyo.scrollToHittable(in: app, within: grid)
    tokyo.tap()
    app.navigationBars["ETH Tokyo 2026"].assertExists()
    saveRecord(showingTopOf: grid)
    recordTile(named: "Saved event 2").assertExists()
    XCTAssertTrue(app.navigationBars["ETH Tokyo 2026"].exists, "A record the person opened must stay")

    app.returnToRecords()
    app.selectRecordsGrouping("By event")
    let events = app.scrollViews["records.events"]
    visitNowAndReturn()
    assertOpenEvent("Saved event 2", row: "SAVED-2")
    saveRecord(showingTopOf: events)
    assertOpenEvent("Saved event 3", row: "SAVED-3")

    let row = app.buttons["home.past-event.DEVCON-BANGKOK"]
    row.scrollToHittable(in: app, within: events)
    row.tap()
    assertOpenEvent("DevCon Bangkok 2025", row: "DEVCON-BANGKOK")
    saveRecord(showingTopOf: events)
    app.buttons["home.past-event.SAVED-4"].assertExists()
    XCTAssertEqual(app.staticTexts["event-detail.heading"].label, "DevCon Bangkok 2025")

    let detail = app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch
    let session = app.buttons["event-detail.observation.1"]
    session.scrollToHittable(in: app, within: detail)
    session.tap()
    app.staticTexts["observation-detail.title"].assertHittable()
    saveRecord(showingTopOf: events)
    app.buttons["home.past-event.SAVED-5"].assertExists()
    app.staticTexts["observation-detail.title"].assertHittable()
  }

  private static let needsBothSides = "Requires a window that shows the Records list and detail side by side"

  /// Decided before launching where the device can never show both sides
  /// (beid#878); the launched window decides the rest.
  private func skipWhereListAndDetailNeverFit() throws {
    if UITestLayoutLimits.appWindowCannotReach(width: 680) { throw XCTSkip(Self.needsBothSides) }
  }

  private func launchToWideNow(_ arguments: [String] = []) throws {
    try skipWhereListAndDetailNeverFit()
    addTeardownBlock { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchToNow(["-beid-home-frame-04", "-beid-adaptive-continuity"] + arguments)
    guard layoutSizeClass() == "regular" else { throw XCTSkip(Self.needsBothSides) }
  }

  private func openWideRecords(_ arguments: [String] = []) throws {
    try launchToWideNow(arguments)
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertHittable()
  }

  private func visitNowAndReturn() {
    app.tabButton("Now").tap()
    app.scrollViews["home.now"].assertHittable()
    app.tabButton("Records").tap()
  }

  /// The record is open beside the list and its row is the selected one.
  private func assertOpenRecord(_ event: String, file: StaticString = #filePath, line: UInt = #line) {
    app.navigationBars[event].assertExists(file: file, line: line)
    app.scrollViews["proof.detail.content"].assertHittable(file: file, line: line)
    let tile = recordTile(named: event)
    tile.assertHittable(file: file, line: line)
    XCTAssertTrue(tile.isSelected, "The open record must be marked in the list", file: file, line: line)
  }

  private func assertOpenEvent(_ event: String, row code: String, file: StaticString = #filePath, line: UInt = #line) {
    app.staticTexts.matching(identifier: "event-detail.heading")
      .matching(NSPredicate(format: "label == %@", event)).firstMatch.assertHittable(file: file, line: line)
    let row = app.buttons["home.past-event.\(code)"]
    row.assertHittable(file: file, line: line)
    XCTAssertTrue(row.isSelected, "The open event must be marked in the list", file: file, line: line)
  }

  /// Saves the next "Saved event" through the fixture's button in the list's
  /// bar. The list can keep its place, so its new first row is scrolled to.
  private func saveRecord(showingTopOf list: XCUIElement) {
    app.buttons["records.fixture.save"].assertHittable()
    app.buttons["records.fixture.save"].tap()
    list.swipeDown()
  }

  /// With no records there is one message and nothing to select, in both views
  /// of the list and at every width (beid#1153).
  func testEmptyRecordsShowsOneMessageInWideAndNarrowWindows() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchToNow(["-beid-home-frame-04b", "-beid-adaptive-continuity"])
    let startsWithBothPanes = layoutSizeClass() == "regular"
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    assertOnlyEmptyRecordsMessage(besideList: startsWithBothPanes)
    capture(named: "records-empty-full")
    app.selectRecordsGrouping("By event")
    assertOnlyEmptyRecordsMessage(besideList: startsWithBothPanes)
    capture(named: "records-empty-full-by-event")

    changeRecordsLayout("compact")
    changeRecordsLayout("records-narrow")
    assertOnlyEmptyRecordsMessage(besideList: false)
    capture(named: "records-empty-narrow")
    changeLayout("restore")
    assertOnlyEmptyRecordsMessage(besideList: startsWithBothPanes)
  }

  private func assertOnlyEmptyRecordsMessage(
    besideList: Bool, file: StaticString = #filePath, line: UInt = #line
  ) {
    let pane = besideList
      ? app.scrollViews["records.empty"]
      : app.scrollViews.matching(NSPredicate(format: "identifier IN %@", ["records.grid", "records.events"])).firstMatch
    pane.assertExists(file: file, line: line)
    let titles = app.staticTexts.matching(NSPredicate(format: "label == %@", "No records yet"))
    let explainer = app.staticTexts["records.explainer"]
    titles.firstMatch.assertHittable(file: file, line: line)
    app.staticTexts["Saved records appear here after sensing."].assertHittable(file: file, line: line)
    explainer.assertHittable(file: file, line: line)
    XCTAssertEqual(titles.count, 1, "The empty message must appear once", file: file, line: line)
    for prompt in ["Select a record", "Select an event"] {
      XCTAssertFalse(app.staticTexts[prompt].exists, "Nothing can be selected: \(prompt)", file: file, line: line)
    }
    let (paneFrame, titleFrame) = (pane.frame, titles.firstMatch.frame)
    XCTAssertTrue(paneFrame.contains(titleFrame), "\(titleFrame) outside \(paneFrame)", file: file, line: line)
    guard besideList else { return }
    XCTAssertEqual(titleFrame.midX, paneFrame.midX, accuracy: 2, "Centered in the wide pane", file: file, line: line)
    // The bars take different heights at the top and bottom of the pane.
    let messageMidY = (titleFrame.minY + explainer.frame.maxY) / 2
    XCTAssertEqual(
      messageMidY, paneFrame.midY, accuracy: paneFrame.height * 0.15, "Centered in the wide pane", file: file, line: line
    )
  }

  /// The mark is decoration without an accessibility element, so this reads
  /// what is drawn, in grayscale, in the strip before the row's leading edge:
  /// the outline sits 8 points out and the fill is between it and the row.
  private func assertOpenRowMark(
    on row: XCUIElement, isShown: Bool, file: StaticString = #filePath, line: UInt = #line
  ) {
    row.assertHittable(file: file, line: line)
    var seen = "nothing read"
    let drawn = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      let frame = row.frame
      guard let outline = self.grayPixels(in: CGRect(x: frame.minX - 12, y: frame.midY, width: 8, height: 1)),
            let fill = self.grayPixels(in: CGRect(x: frame.minX - 5, y: frame.midY, width: 2, height: 1)),
            let outlineTone = outline.values.min(), let fillTone = fill.values.max() else { return false }
      seen = "darkest outline pixel \(outlineTone), lightest fill pixel \(fillTone), row \(frame)"
      return isShown ? outlineTone < 100 && fillTone < 250 : outlineTone > 250 && fillTone > 250
    }, object: nil)
    XCTAssertEqual(
      XCTWaiter.wait(for: [drawn], timeout: UITestWait.timeout), .completed,
      "Expected the open-row mark to be \(isShown ? "drawn" : "absent"): \(seen)", file: file, line: line
    )
  }

  /// The screen's pixels under `area` (in points) as 8-bit gray, row by row.
  private func grayPixels(in area: CGRect) -> (columns: Int, scale: CGFloat, values: [UInt8])? {
    let screenshot = XCUIScreen.main.screenshot().image
    let pixelArea = area.applying(CGAffineTransform(scaleX: screenshot.scale, y: screenshot.scale)).integral
    guard let crop = screenshot.cgImage?.cropping(to: pixelArea), crop.width > 0, crop.height > 0 else { return nil }
    var values = [UInt8](repeating: 0, count: crop.width * crop.height)
    let isDrawn = values.withUnsafeMutableBytes { buffer -> Bool in
      guard let context = CGContext(
        data: buffer.baseAddress, width: crop.width, height: crop.height, bitsPerComponent: 8,
        bytesPerRow: crop.width, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue
      ) else { return false }
      context.draw(crop, in: CGRect(x: 0, y: 0, width: crop.width, height: crop.height))
      return true
    }
    return isDrawn ? (crop.width, screenshot.scale, values) : nil
  }

  /// Session rows end in the Record row's arrow, clear of their text, and
  /// VoiceOver keeps the same label without the arrow (beid#1156).
  func testSessionRowsShowTheRecordRowArrowClearOfTheirText() {
    for size in [("default", UIContentSizeCategory.large), ("largest", .accessibilityExtraExtraExtraLarge)] {
      openFixtureRecords(["-UIPreferredContentSizeCategoryName", size.1.rawValue])
      app.selectRecordsGrouping("By event")
      let event = app.buttons["home.past-event.DEVCON-BANGKOK"]
      event.scrollToHittable(in: app, within: app.scrollViews["records.events"])
      event.tap()
      app.staticTexts["event-detail.heading"].assertExists()
      let detail = app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch

      let first = app.buttons["event-detail.observation.1"]
      first.scrollToHittable(in: app, within: detail)
      capture(named: "event-sessions-\(size.0)")
      let firstTime = Date(timeIntervalSince1970: 1_763_380_800).formatted(date: .omitted, time: .shortened)
      XCTAssertEqual(first.label, "Open session 1, \(firstTime), NO REPORTS LINKED TO THIS SESSION")
      let firstArrow = arrow(endingRow: first, name: "session 1, \(size.0)")
      let second = app.buttons["event-detail.observation.2"]
      second.scrollToHittable(in: app, within: detail)
      let secondArrow = arrow(endingRow: second, name: "session 2, \(size.0)")
      let record = app.buttons["event-detail.proof.1"]
      record.scrollToHittable(in: app, within: detail)
      capture(named: "event-record-row-\(size.0)")
      let recordArrow = arrow(endingRow: record, name: "Record, \(size.0)")

      guard let recordArrow else { continue }
      for (name, sessionArrow) in [("session 1", firstArrow), ("session 2", secondArrow)] {
        guard let sessionArrow else { continue }
        let frames = "\(size.0) \(name): \(sessionArrow), Record: \(recordArrow)"
        XCTAssertEqual(sessionArrow.lowerBound, recordArrow.lowerBound, accuracy: 1, frames)
        XCTAssertEqual(sessionArrow.upperBound, recordArrow.upperBound, accuracy: 1, frames)
      }
    }
  }

  /// The horizontal extent, in screen points, of the arrow that ends the row,
  /// after checking that the row's text stays clear of it. Both are read from
  /// the screenshot, because the frames of the elements do not tell where the
  /// text ends and the arrow begins.
  private func arrow(
    endingRow row: XCUIElement, name: String, file: StaticString = #filePath, line: UInt = #line
  ) -> ClosedRange<CGFloat>? {
    let frame = row.frame
    // The end of the row holds the arrow and the end of any text beside it.
    // Two points in from the top and bottom leave out the hairlines.
    let area = CGRect(x: frame.maxX - 80, y: frame.minY + 2, width: 80, height: frame.height - 4)
    guard let pixels = grayPixels(in: area) else {
      XCTFail("No pixels at the end of \(name): row \(frame)", file: file, line: line)
      return nil
    }
    let columns = Set(pixels.values.indices.filter { pixels.values[$0] < 200 }.map { $0 % pixels.columns }).sorted()
    guard let trailing = columns.last else {
      XCTFail("No arrow is drawn at the end of \(name)", file: file, line: line)
      return nil
    }
    // The arrow is one unbroken shape. Without it, this is the last letter of
    // the text, with the letter before it close by.
    var start = columns.count - 1
    while start > 0, columns[start - 1] == columns[start] - 1 { start -= 1 }
    let leading = columns[start]
    let textEnd = start > 0 ? columns[start - 1] : 0
    XCTAssertGreaterThanOrEqual(
      CGFloat(leading - textEnd) / pixels.scale, 12,
      "No arrow clear of the text at the end of \(name)", file: file, line: line
    )
    let origin = (area.minX * pixels.scale).rounded(.down)
    return (origin + CGFloat(leading)) / pixels.scale...(origin + CGFloat(trailing)) / pixels.scale
  }

  func testRecordsSplitRetainsSelectionAndSessionAcrossCollapse() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    openFixtureRecords(["-beid-adaptive-continuity"])
    app.staticTexts["adaptive.receipt"].assertExists()

    let startsWithBothPanes = app.hasRegularWidthLayout
    let layouts = startsWithBothPanes ? ["compact", "regular"] : ["compact"]
    if startsWithBothPanes {
      assertOpenRecord("ETH Tokyo 2026")
    } else {
      XCTAssertFalse(app.scrollViews["proof.detail.content"].exists)
    }
    let proof = recordTile(named: "DevCon Bangkok 2025")
    proof.scrollToHittable(in: app, within: app.scrollViews["records.grid"])
    let recordID = String(proof.identifier.dropFirst("records.record.".count))
    proof.tap()
    app.scrollViews["proof.detail.content"].assertExists()

    for width in layouts {
      changeRecordsLayout(width)
      let identity = app.staticTexts["Record ID \(recordID)"]
      identity.scrollToHittable(in: app, within: app.scrollViews["proof.detail.content"])
      XCTAssertEqual(identity.label, "Record ID \(recordID)")
    }

    if !startsWithBothPanes { app.returnToRecords() }
    app.selectRecordsGrouping("By event")
    let event = app.buttons["home.past-event.DEVCON-BANGKOK"]
    event.scrollToHittable(in: app, within: app.scrollViews["records.events"])
    event.tap()
    let session = app.buttons["event-detail.observation.2"]
    let eventDetail = app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch
    session.scrollToHittable(in: app, within: eventDetail)
    session.tap()
    let heading = app.staticTexts["observation-detail.title"]
    heading.assertHittable()
    let expectedTime = Date(timeIntervalSince1970: 1_763_467_200).formatted(date: .omitted, time: .shortened)
    let sessionOrdinal = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Session 2 ·")).firstMatch
    sessionOrdinal.assertExists()
    XCTAssertEqual(heading.label, expectedTime)

    for width in layouts {
      changeRecordsLayout(width)
      heading.assertHittable()
      XCTAssertEqual(heading.label, expectedTime)
      sessionOrdinal.assertExists()
      XCTAssertTrue(app.navigationBars["DevCon Bangkok 2025"].exists)
    }
    let back = app.navigationBars["DevCon Bangkok 2025"].buttons["BackButton"]
    back.assertHittable()
    back.tap()
    XCTAssertEqual(app.staticTexts["event-detail.heading"].label, "DevCon Bangkok 2025")
    session.scrollToHittable(in: app, within: eventDetail)
    XCTAssertFalse(heading.exists)
  }

  func testRecordsGridUsesOneColumnAtNarrowWidthAndAccessibilitySize() {
    openFixtureRecords(["-beid-adaptive-continuity"])
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }

    changeRecordsLayout("compact")
    let (first, second) = firstRecordTileFrames()
    XCTAssertLessThanOrEqual(min(first.maxX, second.maxX), max(first.minX, second.minX),
                             "The two cards should occupy separate columns")
    XCTAssertLessThan(max(first.minY, second.minY), min(first.maxY, second.maxY),
                      "The default text size must allow two cards on the same row before narrowing")
    changeRecordsLayout("records-narrow")
    XCTAssertLessThan(app.scrollViews["records.grid"].frame.width, 350)
    assertFirstRecordTilesStacked()

    openFixtureRecords([
      "-beid-adaptive-continuity",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    changeRecordsLayout("compact")
    assertFirstRecordTilesStacked()
  }

  /// Nearby candidate cards take columns from Now's usable width (beid#894),
  /// and share a row wherever two fit (beid#1154). The wide check runs only
  /// where the window can hold two cards; every device then narrows its own
  /// window, so iPhone still checks one column.
  func testNowNearbyCardsUseComputedColumnsAndKeepTheirOrder() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchToNow(["-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture", "-beid-adaptive-continuity"])
    let first = app.buttons["home.nearby.join.9adc61d60dda843e"]
    let second = app.buttons["home.nearby.additional.eba7269617297b3b"]
    let width = layoutWidth()
    capture(named: "now-nearby-full")

    let columns = app.nowNearbyCardColumns()
    if columns > 1 {
      assertNearbyCards(first, second, columns: columns, windowWidth: width)
      capture(named: "now-nearby-wide")
    }
    inLandscapeWhereSupported { width in
      let columns = self.app.nowNearbyCardColumns()
      XCTAssertGreaterThan(columns, 1, "A landscape iPad window holds two cards in a row")
      self.assertNearbyCards(first, second, columns: columns, windowWidth: width)
      self.capture(named: "now-nearby-landscape")
    }
    let narrow = changeLayout("narrow")
    XCTAssertEqual(app.nowNearbyCardColumns(), 1, "The narrow window holds one card in a row")
    assertNearbyCards(first, second, columns: 1, windowWidth: narrow)
    capture(named: "now-nearby-narrow")
    let restored = changeLayout("restore")
    assertNearbyCards(first, second, columns: app.nowNearbyCardColumns(), windowWidth: restored)

    _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
    app.terminate()
    launchToNow([
      "-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture", "-beid-adaptive-continuity",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    assertNearbyCards(first, second, columns: 1, windowWidth: layoutWidth())
    capture(named: "now-nearby-accessibility")
  }

  /// Four cards fill each row in order before the next row starts (beid#1154).
  func testNowNearbyCardsFillEachRowInOrder() {
    launchToNow(["-beid-nearby-join-fixture", "-beid-nearby-four-fixture", "-beid-adaptive-continuity"])
    let cards = [
      app.buttons["home.nearby.join.9adc61d60dda843e"],
      app.buttons["home.nearby.additional.eba7269617297b3b"],
      app.buttons["home.nearby.additional.eec83231388ba5f6"],
      app.buttons["home.nearby.additional.ef10d747dfd582f6"]
    ]
    assertRowsFill(cards)
    capture(named: "now-nearby-four")
    inLandscapeWhereSupported { _ in
      self.assertRowsFill(cards)
      self.capture(named: "now-nearby-four-landscape")
    }
  }

  /// Now's Account button and heading start where they stay after every
  /// return to Now, and Account shares the tab bar's row in a wide window
  /// (beid#1155). Each orientation needs its own launch: rotating a running
  /// app lays the bar out again and would hide a wrong first position. In a
  /// narrow window the Back button keeps the name Now.
  func testNowStartsWithAccountInItsLastingPosition() {
    defer { XCUIDevice.shared.orientation = .portrait }
    assertNowKeepsItsFirstPosition(orientation: .portrait, name: "portrait")
    guard UITestLayoutLimits.appCanBecomeWiderThanTall else { return }
    app.terminate()
    assertNowKeepsItsFirstPosition(orientation: .landscapeLeft, name: "landscape")
  }

  /// After Stop, Now's completion actions stay in the readable column, in
  /// order, at every width and at accessibility text sizes (beid#894). The
  /// column is centered in regular width, except at those sizes (beid#1159).
  func testNowRecordSavedKeepsCompletionActionsInReadableColumn() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchToNow(["-beid-home-frame-04", "-beid-now-capture-sealed", "-beid-adaptive-continuity"])
    assertNowCompletionActions(windowWidth: layoutWidth())
    capture(named: "now-saved-full")
    inLandscapeWhereSupported { width in
      self.assertNowCompletionActions(windowWidth: width)
      self.capture(named: "now-saved-landscape")
    }
    assertNowCompletionActions(windowWidth: changeLayout("narrow"))
    capture(named: "now-saved-narrow")

    _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
    app.terminate()
    launchToNow([
      "-beid-home-frame-04", "-beid-now-capture-sealed", "-beid-adaptive-continuity",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    assertNowCompletionActions(windowWidth: layoutWidth(), isAccessibilitySize: true)
    capture(named: "now-saved-accessibility")
  }

  /// In a wide window the cards and the text above them are one group in the
  /// middle of the screen. One card spans the group, two share its row, and
  /// the third is centered in a row of its own (beid#1159).
  func testNowCentersItsGroupWhenEventsAreFound() throws {
    try skipWhereNowIsNeverWide()
    let hashes = ["9adc61d60dda843e", "eba7269617297b3b", "eec83231388ba5f6"]
    let fixtures: [[String]] = [[], ["-beid-nearby-multiple-fixture"], ["-beid-nearby-three-fixture"]]
    for (index, fixture) in fixtures.enumerated() {
      let count = index + 1
      let heading = launchNowState(
        ["-beid-home-frame-04b", "-beid-nearby-join-fixture"] + fixture, heading: "Event found."
      )
      try requireWideNow()
      let cards = hashes.prefix(count).map { app.otherElements["home.nearby.card.\($0)"].firstMatch }
      assertFoundGroupIsCentered(heading, cards, windowWidth: layoutWidth())
      capture(named: "now-centered-found-\(count)-portrait")
      inLandscapeWhereSupported { width in
        self.assertFoundGroupIsCentered(heading, cards, windowWidth: width)
        self.capture(named: "now-centered-found-\(count)-landscape")
      }
    }
  }

  /// After Stop, the same group holds the saved Record and what the person can
  /// do next (beid#1159).
  func testNowCentersItsGroupWhenFinished() throws {
    try skipWhereNowIsNeverWide()
    let heading = launchNowState(["-beid-home-frame-04", "-beid-now-capture-sealed"], heading: "You're done.")
    try requireWideNow()
    let content = [heading, app.otherElements["home.saved-record"].firstMatch, app.buttons["home.saved.view-record"]]
    assertNowGroupIsCentered(content, windowWidth: layoutWidth())
    capture(named: "now-centered-finished-portrait")
    inLandscapeWhereSupported { width in
      self.assertNowGroupIsCentered(content, windowWidth: width)
      self.capture(named: "now-centered-finished-landscape")
    }
  }

  /// Takes the picture of each of Now's five states in both orientations, and
  /// checks that all five share the group's leading edge and the larger
  /// heading (beid#1159).
  func testNowShowsItsFiveStatesInTheCenteredGroup() throws {
    try skipWhereNowIsNeverWide()
    let states: [(name: String, arguments: [String], heading: String)] = [
      ("listening", ["-beid-home-frame-04b"], "Listening."),
      (
        "not-found", ["-beid-home-frame-04b", "-beid-now-standby-fixture", "-beid-now-capture-not-found"],
        "Not found yet."
      ),
      (
        "found", ["-beid-home-frame-04b", "-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture"],
        "Event found."
      ),
      ("sensing", ["-beid-home-frame-04"], "Sensing."),
      ("finished", ["-beid-home-frame-04", "-beid-now-capture-sealed"], "You're done.")
    ]
    for state in states {
      let heading = launchNowState(state.arguments, heading: state.heading)
      try requireWideNow()
      assertWideHeading(heading, windowWidth: layoutWidth(), state: state.name)
      capture(named: "now-state-\(state.name)-portrait")
      inLandscapeWhereSupported { width in
        self.assertWideHeading(heading, windowWidth: width, state: state.name)
        self.capture(named: "now-state-\(state.name)-landscape")
      }
    }
  }

  /// The first accessibility text size changes the layout in a wide window, but
  /// it must not make the heading smaller, on any device (beid#1159).
  func testNowHeadingGrowsAtTheFirstAccessibilitySize() throws {
    let heights = try [UIContentSizeCategory.large, .accessibilityMedium].map { size in
      let heading = launchNowState([
        "-beid-home-frame-04b", "-beid-nearby-join-fixture", "-UIPreferredContentSizeCategoryName", size.rawValue
      ], heading: "Event found.")
      return try XCTUnwrap(settledFrames([heading]).first).height
    }
    capture(named: "now-found-first-accessibility-size")
    XCTAssertGreaterThan(heights[1], heights[0])
  }

  /// Compact width and accessibility text sizes keep the leading column that
  /// starts at the top, on every device. Resizing changes only the layout: the
  /// session's owner, phase and start and stop counts stay (beid#1159).
  func testNowKeepsTheLeadingColumnInCompactWidthAndAtAccessibilitySize() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    let found = (
      name: "found", heading: "Event found.", content: app.otherElements["home.nearby.card.9adc61d60dda843e"].firstMatch,
      arguments: ["-beid-home-frame-04b", "-beid-nearby-join-fixture", "-beid-nearby-multiple-fixture"]
    )
    let sensing = (
      name: "sensing", heading: "Sensing.", content: app.otherElements["home.live-panel"].firstMatch,
      arguments: ["-beid-home-frame-04"]
    )
    let finished = (
      name: "finished", heading: "You're done.", content: app.buttons["home.saved.view-record"],
      arguments: ["-beid-home-frame-04", "-beid-now-capture-sealed"]
    )
    for state in [found, sensing, finished] {
      let heading = launchNowState(state.arguments, heading: state.heading)
      let initialSizeClass = layoutSizeClass()
      let session = sessionReceipt()
      changeRecordsLayout("compact")
      assertNowIsLeadingColumn(heading, state.content, state: "\(state.name), compact")
      capture(named: "now-leading-\(state.name)-compact")
      changeLayout("narrow")
      assertNowIsLeadingColumn(heading, state.content, state: "\(state.name), narrow")
      if let frame = settledFrames([heading]).first {
        XCTAssertLessThan(frame.height, 52, "Compact width keeps the 46-point heading, \(state.name)")
      }
      capture(named: "now-leading-\(state.name)-narrow")
      let width = changeLayout("restore")
      waitForSizeClass(initialSizeClass)
      if initialSizeClass == "regular" { assertStartsAtGroupEdge(heading, windowWidth: width, state: state.name) }
      XCTAssertEqual(sessionReceipt(), session, "Resizing must not touch the session, \(state.name)")
    }
    for state in [found, finished] {
      let heading = launchNowState(state.arguments + [
        "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
      ], heading: state.heading)
      assertNowIsLeadingColumn(heading, state.content, state: "\(state.name), accessibility size")
      capture(named: "now-leading-\(state.name)-accessibility")
    }
  }

  /// Record saved places the Sigil beside the facts when both fit, and stacks
  /// them in the readable column otherwise. Done stays in the navigation bar.
  func testRecordSavedPlacesSigilBesideFactsWhenTheyFit() {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchSealedRecord([])
    // Regular width, and the panel (capped at 960, less 2 × (24 + 16) of
    // margins) holds the 300-point Sigil, the 24-point gutter and 260 points
    // of facts. A narrower regular window, like any compact one, stacks.
    let wide = layoutSizeClass() == "regular" && min(layoutWidth(), 960) - 80 >= 300 + 24 + 260
    assertSealedArrangement(sideBySide: wide)
    capture(named: "record-saved-full")
    inLandscapeWhereSupported { width in
      // A landscape iPad window is regular and wider than portrait.
      self.assertSealedArrangement(sideBySide: min(width, 960) - 80 >= 300 + 24 + 260)
      self.capture(named: "record-saved-landscape")
    }
    changeLayout("narrow")
    assertSealedArrangement(sideBySide: false)
    capture(named: "record-saved-narrow")

    _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
    app.terminate()
    launchSealedRecord([
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    assertSealedArrangement(sideBySide: false)
    capture(named: "record-saved-accessibility")
  }

  /// Decided before launching where the device can never give the app a wide
  /// window (beid#878); `requireWideNow` decides the rest.
  private func skipWhereNowIsNeverWide() throws {
    if UITestLayoutLimits.appWindowCannotReach(width: 680) {
      throw XCTSkip("Requires a regular-width window, which centers Now's group")
    }
  }

  private func requireWideNow() throws {
    guard layoutSizeClass() == "regular" else {
      throw XCTSkip("Requires a regular-width window, which centers Now's group")
    }
  }

  /// Opens Now directly in one of its states, without the fixture controls
  /// that other launches add below the content.
  private func launchNowState(
    _ arguments: [String], heading: String, file: StaticString = #filePath, line: UInt = #line
  ) -> XCUIElement {
    XCUIDevice.shared.orientation = .portrait
    app.launchArguments = ["-beid-ui-test", "-beid-now-capture", "-beid-adaptive-continuity"] + arguments
    app.launchBeid()
    let title = app.staticTexts[heading]
    title.assertExists(file: file, line: line)
    return title
  }

  /// Now's group is at most 600 points wide (DS.Layout.stateContentMaxWidth)
  /// inside margins of 20 points.
  private func nowGroupWidth(in windowWidth: CGFloat) -> CGFloat { min(600, windowWidth - 2 * 20) }

  /// `elements` starts with the heading and together spans the whole group.
  @discardableResult
  private func assertNowGroupIsCentered(
    _ elements: [XCUIElement], windowWidth: CGFloat, file: StaticString = #filePath, line: UInt = #line
  ) -> [CGRect] {
    let frames = settledFrames(elements, file: file, line: line)
    guard frames.count == elements.count, let heading = frames.first else { return [] }
    let group = frames.reduce(CGRect.null) { $0.union($1) }
    let area = app.visibleScrollFrame(for: app.scrollViews["home.now"].frame)
    let context = "group=\(group), visible area=\(area), window width=\(windowWidth)"
    XCTAssertEqual(group.midX, windowWidth / 2, accuracy: 1, "Not centered from left to right. \(context)", file: file, line: line)
    // A card's outline is 2 points thick and half of it lies outside the card.
    XCTAssertEqual(group.width, nowGroupWidth(in: windowWidth), accuracy: 2, context, file: file, line: line)
    XCTAssertEqual(heading.minX, group.minX, accuracy: 1, "The text stays left-aligned. \(context)", file: file, line: line)
    // The area ends at the window's edge, below the home indicator's inset, so
    // the middle the app uses is a little higher.
    if group.height + 2 * 24 <= area.height {
      XCTAssertEqual(group.midY, area.midY, accuracy: 24, "Not centered from top to bottom. \(context)", file: file, line: line)
    } else {
      XCTAssertEqual(group.minY, area.minY, accuracy: 24, "A tall group starts at the top. \(context)", file: file, line: line)
    }
    return frames
  }

  private func assertFoundGroupIsCentered(
    _ heading: XCUIElement, _ cards: [XCUIElement], windowWidth: CGFloat,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let fitting = app.nowNearbyCardColumns(file: file, line: line)
    XCTAssertEqual(fitting, 2, "The group holds two cards in a row", file: file, line: line)
    let cardFrames = assertNowGroupIsCentered([heading] + cards, windowWidth: windowWidth, file: file, line: line).dropFirst()
    let columns = min(fitting, cards.count)
    let lastRow = cardFrames.suffix((cards.count - 1) % columns + 1)
    guard let first = cardFrames.first, let rowStart = lastRow.first, let rowEnd = lastRow.last else { return }
    XCTAssertEqual((rowStart.minX + rowEnd.maxX) / 2, windowWidth / 2, accuracy: 1,
                   "The last row is centered: \(Array(cardFrames))", file: file, line: line)
    for card in cardFrames {
      XCTAssertEqual(card.width, first.width, accuracy: 1, "All cards are equally wide", file: file, line: line)
    }
  }

  @discardableResult
  private func assertStartsAtGroupEdge(
    _ heading: XCUIElement, windowWidth: CGFloat, state: String, file: StaticString = #filePath, line: UInt = #line
  ) -> CGRect? {
    guard let frame = settledFrames([heading], file: file, line: line).first else { return nil }
    XCTAssertEqual(frame.minX, (windowWidth - nowGroupWidth(in: windowWidth)) / 2, accuracy: 1,
                   "\(state) starts at the centered group's leading edge", file: file, line: line)
    return frame
  }

  private func assertWideHeading(
    _ heading: XCUIElement, windowWidth: CGFloat, state: String, file: StaticString = #filePath, line: UInt = #line
  ) {
    guard let frame = assertStartsAtGroupEdge(
      heading, windowWidth: windowWidth, state: state, file: file, line: line
    ) else { return }
    // The line is as high as the type: 60 points here, 46 on iPhone.
    XCTAssertGreaterThan(frame.height, 52, "\(state) needs the larger heading", file: file, line: line)
  }

  private func assertNowIsLeadingColumn(
    _ heading: XCUIElement, _ content: XCUIElement, state: String, file: StaticString = #filePath, line: UInt = #line
  ) {
    let margin: CGFloat = layoutSizeClass() == "regular" ? 20 : 16
    let frames = settledFrames([heading, content], file: file, line: line)
    guard frames.count == 2 else { return }
    let area = app.visibleScrollFrame(for: app.scrollViews["home.now"].frame)
    for frame in frames {
      XCTAssertEqual(frame.minX, margin, accuracy: 1, "\(state) must start at the leading margin: \(frames)", file: file, line: line)
    }
    XCTAssertLessThanOrEqual(frames[0].minY - area.minY, 60,
                             "\(state) must start at the top: \(frames[0]) in \(area)", file: file, line: line)
  }

  /// What a resize must leave alone, from the layout receipt.
  private func sessionReceipt() -> [String] {
    let fields = receiptFields() ?? [:]
    return ["owner", "session", "phase", "starts", "stops", "finalizations"].map { "\($0)=\(fields[$0] ?? "missing")" }
  }

  private func waitForSizeClass(_ sizeClass: String, file: StaticString = #filePath, line: UInt = #line) {
    let delivered = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      self.receiptFields()?["sizeClass"] as? String == sizeClass
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [delivered], timeout: UITestWait.timeout), .completed,
                   "The window did not return to \(sizeClass) width", file: file, line: line)
  }

  /// Upright, every full-screen iPad window has the room in both directions:
  /// the panel, the radar and the two numbers are at least 25 percent larger
  /// than the 552-point panel's (beid#1160).
  func testSensingPanelIsLargeInPortrait() throws {
    try requireWindowForLargeSensingPanel()
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    try launchSensingPanel(orientation: .portrait)
    let large = sensingPanelFrames()
    XCTAssertGreaterThanOrEqual(large.panel.width, 690)
    XCTAssertGreaterThanOrEqual(large.radar.width, 240 * 1.25)
    // One line of the 40-point number is 48 points high.
    XCTAssertGreaterThanOrEqual(large.number.height, 48 * 1.25)
    assertStopVisible(below: large.panel)
    capture(named: "sensing-panel-portrait")

    app.terminate()
    try launchSensingPanel(orientation: .portrait, arguments: [
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraExtraExtraLarge.rawValue
    ])
    let accessible = sensingPanelFrames()
    XCTAssertEqual(accessible.panel.width, large.panel.width, accuracy: 1)
    XCTAssertGreaterThan(accessible.number.height, large.number.height * 1.25,
                         "Dynamic Type must still scale the larger numbers")
    assertStopVisible()
    capture(named: "sensing-panel-portrait-accessibility")
  }

  /// On its side a 13-inch iPad keeps the large panel. A shorter window, such
  /// as iPad mini's, has the width but not the height, and keeps 552 points.
  func testSensingPanelFollowsTheHeightInLandscape() throws {
    try requireWindowForLargeSensingPanel()
    defer {
      _ = notify_post("org.levarac.beid.ui-test.adaptive.restore")
      XCUIDevice.shared.orientation = .portrait
    }
    let window = try launchSensingPanel(orientation: .landscapeLeft)
    XCTAssertGreaterThan(window.width, window.height)
    let frames = sensingPanelFrames()
    // The bars and Stop take less than 300 points, so 1000 points of window
    // leave the 700 the large panel needs. iPad landscape windows are either
    // at least 1024 points high (13-inch) or at most 834.
    if window.height >= 1000 {
      XCTAssertGreaterThanOrEqual(frames.panel.width, 690)
    } else {
      XCTAssertEqual(frames.panel.width, 552, accuracy: 1)
      XCTAssertEqual(frames.radar.width, 240, accuracy: 1)
      XCTAssertEqual(frames.number.height, 48, accuracy: 2)
    }
    assertStopVisible(below: frames.panel)
    capture(named: "sensing-panel-landscape")
  }

  /// A window that becomes too low and high again changes the panel's size
  /// and nothing else: same session and Record, and the clock goes on.
  func testSensingPanelResizeKeepsTheSessionAndTheClock() throws {
    try requireWindowForLargeSensingPanel()
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    launchToNow(["-beid-adaptive-continuity", "-beid.sensing.firstTimeHintShown", "NO"])
    app.buttons["home.demo.join"].assertHittable()
    app.buttons["home.demo.join"].tap()
    let recording = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      let fields = self.receiptFields()
      return fields?["phase"] as? String == "recording" && fields?["record"] as? String != ""
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [recording], timeout: UITestWait.timeout), .completed)
    let session = try sensingSessionIdentity()
    let initial = settledFrames([app.otherElements["scan.live-panel"]]).first ?? .zero
    XCTAssertGreaterThanOrEqual(initial.width, 690)
    var clock = try displayedClockSeconds()

    for (command, name) in [("short", "sensing-panel-low-window"), ("full", "sensing-panel-full-window")] {
      changeLayout(command)
      let panel = recordingPanelFrame()
      if command == "short" {
        XCTAssertEqual(panel.width, 552, accuracy: 1, "A low window has no room for the large panel")
      } else {
        XCTAssertGreaterThanOrEqual(panel.width, 690)
      }
      assertStopVisible()
      XCTAssertEqual(try sensingSessionIdentity(), session, "after \(command)")
      let previous = clock
      let advanced = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
        guard let current = try? self.displayedClockSeconds(), current > previous else { return false }
        clock = current
        return true
      }, object: nil)
      XCTAssertEqual(XCTWaiter.wait(for: [advanced], timeout: UITestWait.timeout), .completed,
                     "The elapsed time must go on from \(previous) seconds after \(command)")
      capture(named: name)
    }
  }

  /// Labels in the panel are 11 points in regular width and stay 10 points in
  /// compact width, where the radar and the numbers also keep their size. The
  /// layout host sets the size class, so this runs on every device.
  func testSensingPanelLabelsGrowOnlyInRegularWidth() throws {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    try launchSensingPanel(orientation: .portrait)
    changeSensingSizeClass("regular")
    let regular = sensingPanelFrames()
    changeSensingSizeClass("compact")
    let compact = sensingPanelFrames()
    XCTAssertEqual(regular.label.width / compact.label.width, 1.1, accuracy: 0.03)
    XCTAssertEqual(compact.panel.width, layoutWidth() - 2 * 24, accuracy: 1)
    XCTAssertEqual(compact.radar.width, 240, accuracy: 1)
    XCTAssertEqual(compact.number.height, 48, accuracy: 2)
    assertStopVisible()
    capture(named: "sensing-panel-compact")
  }

  /// Known before launch on iPhone (beid#878).
  private func requireWindowForLargeSensingPanel() throws {
    if UITestLayoutLimits.appWindowCannotReach(width: 744) {
      throw XCTSkip("The large Sensing panel needs a window at least 744 points wide")
    }
  }

  /// Opens the fixed 05 sample, whose clock stands at 25:00.
  @discardableResult
  private func launchSensingPanel(orientation: UIDeviceOrientation, arguments: [String] = []) throws -> CGSize {
    launchToNow(["-beid-sensing-shot", "05", "-beid-adaptive-continuity"] + arguments, orientation: orientation)
    app.buttons["home.demo.join"].scrollToHittable(in: app)
    app.buttons["home.demo.join"].tap()
    app.otherElements["scan.live-panel"].assertExists()
    let width = layoutWidth()
    return CGSize(width: width, height: try XCTUnwrap(receiptFields()?["height"] as? Double))
  }

  private var sensingClock: XCUIElement {
    app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "^[0-9]+:[0-9]{2}$")).firstMatch
  }

  private func displayedClockSeconds() throws -> Int {
    let parts = sensingClock.label.split(separator: ":").compactMap { Int($0) }
    let minutes = try XCTUnwrap(parts.first)
    let seconds = try XCTUnwrap(parts.last)
    return minutes * 60 + seconds
  }

  /// The opening can finish during a resize. Measure the panel independently
  /// of the live radar, but require a drawing inside it in either state.
  private func recordingPanelFrame(file: StaticString = #filePath, line: UInt = #line) -> CGRect {
    let panel = app.otherElements["scan.live-panel"]
    let frame = settledFrames([panel], file: file, line: line).first ?? .zero
    let drawing = panel.descendants(matching: .any).matching(
      NSPredicate(format: "identifier IN %@", ["sensing.radar", "firstRings.picture"])
    ).firstMatch
    let window = app.windows.containing(.button, identifier: "scan.stop-sensing").firstMatch
    let visible = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let bounds = drawing.resolvedFrame, !bounds.isEmpty else { return false }
      return bounds.intersects(frame) && bounds.intersects(window.frame)
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [visible], timeout: UITestWait.timeout), .completed,
                   "Missing radar or First moments picture inside the recording panel", file: file, line: line)
    return frame
  }

  private func sensingPanelFrames(
    file: StaticString = #filePath, line: UInt = #line
  ) -> (panel: CGRect, radar: CGRect, number: CGRect, label: CGRect) {
    let radar = app.descendants(matching: .any).matching(identifier: "sensing.radar").firstMatch
    let frames = settledFrames([
      app.otherElements["scan.live-panel"], radar, sensingClock, app.staticTexts["DEVICES HEARD"]
    ], file: file, line: line)
    guard frames.count == 4 else { return (.zero, .zero, .zero, .zero) }
    return (frames[0], frames[1], frames[2], frames[3])
  }

  private func assertStopVisible(
    below panel: CGRect? = nil, file: StaticString = #filePath, line: UInt = #line
  ) {
    let stop = app.buttons["scan.stop-sensing"]
    stop.assertHittable(file: file, line: line)
    let window = app.windows.containing(.button, identifier: "scan.stop-sensing").firstMatch.frame
    XCTAssertTrue(window.contains(stop.frame), "Stop must stay wholly inside the window", file: file, line: line)
    if let panel {
      XCTAssertLessThanOrEqual(panel.maxY, stop.frame.minY, "The panel must end above Stop", file: file, line: line)
    }
  }

  private func sensingSessionIdentity() throws -> [String] {
    let fields = try XCTUnwrap(receiptFields())
    let identity = ["owner", "session", "record"].compactMap { fields[$0] as? String }
    XCTAssertEqual(identity.filter { !$0.isEmpty }.count, 3)
    return identity + ["starts", "stops"].map { "\($0)=\(fields[$0] as? Int ?? -1)" }
  }

  private func changeSensingSizeClass(_ sizeClass: String) {
    changeLayout(sizeClass)
    let applied = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      self.receiptFields()?["sizeClass"] as? String == sizeClass
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [applied], timeout: UITestWait.timeout), .completed)
  }

  private func assertNowKeepsItsFirstPosition(orientation: UIDeviceOrientation, name: String) {
    launchToNow(["-beid-home-frame-04"], orientation: orientation)
    let window = app.windows.firstMatch.frame
    XCTAssertEqual(window.width > window.height, orientation.isLandscape,
                   "The \(name) check needs a \(name) window, not \(window.size)")
    let account = app.buttons["home.account"]
    let heading = app.staticTexts["Sensing."]
    let atLaunch = settledFrames([account, heading])
    capture(named: "now-first-display-\(name)")
    guard atLaunch.count == 2 else { return }
    let sharesTabBarRow = app.hasRegularWidthLayout
    if sharesTabBarRow {
      let tab = app.tabButton("Now").frame
      XCTAssertEqual(atLaunch[0].midY, tab.midY, accuracy: tab.height / 2,
                     "Account must share the tab bar's row at first display, \(name)")
      XCTAssertGreaterThan(atLaunch[0].minX, tab.maxX)
    }

    let details = app.buttons["home.open-details"]
    details.assertHittable()
    details.tap()
    let stop = app.buttons["scan.stop-sensing"]
    stop.assertExists()
    let back = app.navigationBars.buttons.firstMatch
    if !sharesTabBarRow { XCTAssertEqual(back.label, "Now", "Back names the screen it returns to") }
    back.tap()
    stop.assertDisappears()
    assertSamePosition([account, heading], as: atLaunch, after: "returning from Sensing, \(name)")
    capture(named: "now-after-sensing-\(name)")

    account.assertHittable()
    account.tap()
    let sheet = app.navigationBars["Account"]
    let close = sheet.buttons["Close"]
    close.assertHittable()
    close.tap()
    sheet.assertDisappears()
    assertSamePosition([account, heading], as: atLaunch, after: "closing Account, \(name)")

    let records = app.tabButton("Records")
    records.assertHittable()
    records.tap()
    app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record.")).firstMatch.assertExists()
    let now = app.tabButton("Now")
    now.assertHittable()
    now.tap()
    heading.assertHittable()
    assertSamePosition([account, heading], as: atLaunch, after: "visiting Records, \(name)")
  }

  private func assertSamePosition(
    _ elements: [XCUIElement], as expected: [CGRect], after event: String,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let frames = settledFrames(elements, file: file, line: line)
    guard frames.count == expected.count else { return }
    for (frame, first) in zip(frames, expected) {
      XCTAssertEqual(frame.minY, first.minY, accuracy: 1,
                     "Now moved after \(event)", file: file, line: line)
    }
  }

  private func assertNearbyCards(
    _ first: XCUIElement, _ second: XCUIElement, columns: Int, windowWidth: CGFloat,
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let also = app.staticTexts["ALSO NEARBY"]
    first.scrollToHittable(in: app, file: file, line: line)
    XCTAssertEqual(first.label, "Join Sample gathering", file: file, line: line)
    second.scrollToHittable(in: app, file: file, line: line)
    XCTAssertEqual(second.label, "Join Second sample event", file: file, line: line)
    if columns > 1 {
      let frames = settledFrames([first, second], file: file, line: line)
      guard frames.count == 2 else { return }
      XCTAssertEqual(frames[0].minY, frames[1].minY, accuracy: 1,
                     "Two cards that fit must share a row", file: file, line: line)
      XCTAssertLessThan(frames[0].maxX, frames[1].minX,
                        "The first event takes the first place", file: file, line: line)
      XCTAssertEqual(frames[0].width, frames[1].width, accuracy: 1, file: file, line: line)
      XCTAssertLessThan(frames[0].width, windowWidth / 2,
                        "A wide Now must give each nearby card one computed column", file: file, line: line)
      XCTAssertFalse(also.exists, "Cards in one row are equal choices without a heading", file: file, line: line)
    } else {
      also.assertExists(file: file, line: line)
      let frames = settledFrames([first, also, second], file: file, line: line)
      guard frames.count == 3 else { return }
      // One column keeps the first card, then ALSO NEARBY, then the others.
      XCTAssertLessThan(frames[0].maxY, frames[1].minY, file: file, line: line)
      XCTAssertLessThan(frames[1].maxY, frames[2].minY, file: file, line: line)
      XCTAssertEqual(frames[0].minX, frames[2].minX, accuracy: 1, file: file, line: line)
      XCTAssertEqual(frames[0].width, frames[2].width, accuracy: 1, file: file, line: line)
      XCTAssertGreaterThan(frames[0].width, windowWidth * 0.6,
                           "A narrow or large-text Now uses one column", file: file, line: line)
    }
  }

  private func assertRowsFill(
    _ cards: [XCUIElement], file: StaticString = #filePath, line: UInt = #line
  ) {
    cards.forEach { $0.assertExists(file: file, line: line) }
    let columns = app.nowNearbyCardColumns(file: file, line: line)
    XCTAssertEqual(app.staticTexts["ALSO NEARBY"].exists, columns == 1, file: file, line: line)
    let frames = settledFrames(cards, file: file, line: line)
    guard frames.count == cards.count else { return }
    for index in 1..<frames.count {
      if index % columns == 0 {
        XCTAssertGreaterThan(frames[index].minY, frames[index - 1].maxY,
                             "Card \(index + 1) starts a new row", file: file, line: line)
        XCTAssertEqual(frames[index].minX, frames[0].minX, accuracy: 1, file: file, line: line)
      } else {
        XCTAssertEqual(frames[index].minY, frames[index - 1].minY, accuracy: 1,
                       "Card \(index + 1) continues the row", file: file, line: line)
        XCTAssertGreaterThan(frames[index].minX, frames[index - 1].maxX, file: file, line: line)
      }
    }
  }

  /// Frames read together once two passes agree, so a notice that appears
  /// above the content between two reads cannot skew a comparison.
  private func settledFrames(
    _ elements: [XCUIElement], file: StaticString = #filePath, line: UInt = #line
  ) -> [CGRect] {
    var frames: [CGRect] = []
    let settled = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      let latest = elements.compactMap(\.resolvedFrame)
      defer { frames = latest }
      return latest.count == elements.count && latest == frames
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [settled], timeout: UITestWait.timeout), .completed,
                   "The elements did not come to rest: \(frames)", file: file, line: line)
    return frames
  }

  private func assertNowCompletionActions(
    windowWidth: CGFloat, isAccessibilitySize: Bool = false, file: StaticString = #filePath, line: UInt = #line
  ) {
    let isRegular = layoutSizeClass() == "regular"
    let leadingEdge = isRegular && !isAccessibilitySize
      ? (windowWidth - nowGroupWidth(in: windowWidth)) / 2 : (isRegular ? 20 : 16)
    let view = app.buttons["home.saved.view-record"]
    let look = app.buttons["home.look-for-events"]
    let what = app.buttons["home.saved.what-was-sent"]
    for action in [view, look, what] {
      action.scrollToHittable(in: app, file: file, line: line)
      XCTAssertLessThanOrEqual(action.frame.maxX, windowWidth + 1, file: file, line: line)
    }
    XCTAssertLessThan(view.frame.maxY, look.frame.minY, file: file, line: line)
    XCTAssertLessThan(look.frame.maxY, what.frame.minY, file: file, line: line)
    XCTAssertEqual(view.frame.minX, look.frame.minX, accuracy: 1, file: file, line: line)
    XCTAssertEqual(view.frame.minX, leadingEdge, accuracy: 1, file: file, line: line)
    // The readable state column is 600 points (DS.Layout.stateContentMaxWidth).
    XCTAssertLessThanOrEqual(view.frame.width, 600 + 1, file: file, line: line)
    XCTAssertEqual(view.frame.width, look.frame.width, accuracy: 1, file: file, line: line)
  }

  private func assertSealedArrangement(
    sideBySide: Bool, file: StaticString = #filePath, line: UInt = #line
  ) {
    app.descendants(matching: .any)["scan.sealed"].firstMatch.assertExists(file: file, line: line)
    let done = app.buttons["Done"]
    done.assertHittable(file: file, line: line)
    let title = app.staticTexts["ETH Tokyo 2026"].firstMatch
    title.assertExists(file: file, line: line)
    // Return to the top after an earlier check scrolled down.
    for _ in 0..<3 where !title.isHittableOnceSettled { app.scrollViews.firstMatch.swipeDown() }
    let heard = app.staticTexts["DEVICES HEARD"].firstMatch
    heard.assertExists(file: file, line: line)
    let titleFrame = title.frame
    let heardFrame = heard.frame
    // DS.Size.sensingSealedSigil is 300 points; the gutter is DS.Space.l.
    if sideBySide {
      XCTAssertGreaterThanOrEqual(heardFrame.minX, titleFrame.minX + 300 + 24 - 1,
                                  "Facts must sit beside the Sigil when both fit", file: file, line: line)
      XCTAssertLessThan(heardFrame.minY, titleFrame.maxY + 32 + 300, file: file, line: line)
    } else {
      XCTAssertEqual(heardFrame.minX, titleFrame.minX, accuracy: 1,
                     "Facts must share the column's leading edge when stacked", file: file, line: line)
      XCTAssertGreaterThanOrEqual(heardFrame.minY, titleFrame.maxY + 300, file: file, line: line)
    }
    app.staticTexts["DONE · YOU CAN CLOSE THE APP"].scrollToHittable(in: app, file: file, line: line)
    app.staticTexts["scan.sealed.explainer"].scrollToHittable(in: app, file: file, line: line)
    done.assertHittable(file: file, line: line)
  }

  /// Rotates a device whose app can become wider than tall, runs the check
  /// with the landscape width, and returns to portrait before the caller's
  /// next layout command, whose restore frame is the portrait window's.
  private func inLandscapeWhereSupported(_ check: (CGFloat) -> Void) {
    guard UITestLayoutLimits.appCanBecomeWiderThanTall else { return }
    let portrait = layoutWidth()
    XCUIDevice.shared.orientation = .landscapeLeft
    defer {
      XCUIDevice.shared.orientation = .portrait
      _ = waitForLayoutWidth { abs($0 - portrait) < 1 }
    }
    guard let landscape = waitForLayoutWidth({ $0 > portrait + 10 }) else {
      XCTFail("The window did not become wider after rotating to landscape")
      return
    }
    check(landscape)
  }

  private func waitForLayoutWidth(_ condition: @escaping (CGFloat) -> Bool) -> CGFloat? {
    var width: CGFloat?
    let changed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), let value = fields["width"] as? Double,
            let root = fields["rootWidth"] as? Double, abs(value - root) < 1, condition(value) else { return false }
      width = value
      return true
    }, object: nil)
    return XCTWaiter.wait(for: [changed], timeout: UITestWait.timeout) == .completed ? width : nil
  }

  private func launchToNow(_ arguments: [String], orientation: UIDeviceOrientation = .portrait) {
    XCUIDevice.shared.orientation = orientation
    app.launchArguments = ["-beid-ui-test"] + arguments
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Now").assertExists()
  }

  private func launchSealedRecord(_ arguments: [String]) {
    launchToNow(["-beid-sensing-shot", "06", "-beid-adaptive-continuity"] + arguments)
    // At accessibility sizes the demo card sits below the fold on iPhone.
    app.buttons["home.demo.join"].scrollToHittable(in: app)
    app.buttons["home.demo.join"].tap()
    app.descendants(matching: .any)["scan.sealed"].assertExists()
  }

  /// The app window's laid-out width, read from the layout receipt rather
  /// than the XCTest window list, which also holds the receipt's window.
  private func layoutWidth() -> CGFloat {
    var width: CGFloat = 0
    let laidOut = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), let value = fields["width"] as? Double,
            let root = fields["rootWidth"] as? Double, value > 0, abs(value - root) < 1 else { return false }
      width = value
      return true
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [laidOut], timeout: UITestWait.timeout), .completed)
    return width
  }

  private func layoutSizeClass() -> String {
    _ = layoutWidth()
    return receiptFields()?["sizeClass"] as? String ?? ""
  }

  @discardableResult
  private func changeLayout(_ command: String) -> CGFloat {
    let before = layoutWidth()
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.adaptive.\(command)"), 0)
    var width: CGFloat = 0
    let updated = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let fields = self.receiptFields(), fields["command"] as? String == command,
            let value = fields["width"] as? Double, let root = fields["rootWidth"] as? Double,
            abs(value - root) < 1, value < before - 10 || command != "narrow" else { return false }
      width = value
      return true
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: UITestWait.timeout), .completed)
    return width
  }

  private func receiptFields() -> [String: Any]? {
    guard let value = app.staticTexts["adaptive.receipt"].value as? String else { return nil }
    return try? JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any]
  }

  private func openFixtureRecords(_ arguments: [String]) {
    XCUIDevice.shared.orientation = .portrait
    app.launchArguments = ["-beid-ui-test", "-beid-home-frame-04"] + arguments
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.tabButton("Records").assertHittable()
    app.tabButton("Records").tap()
    app.scrollViews["records.grid"].assertHittable()
  }

  private func changeRecordsLayout(_ command: String) {
    let receipt = app.staticTexts["adaptive.receipt"]
    receipt.assertExists()
    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.adaptive.\(command)"), 0)
    let updated = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
      guard let value = receipt.value as? String,
            let fields = try? JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any],
            fields["command"] as? String == command else { return false }
      if command == "records-narrow" {
        guard let width = fields["width"] as? Double,
              let root = fields["rootWidth"] as? Double else { return false }
        return abs(width - root) < 1 && width < 350 && fields["sizeClass"] as? String == "compact"
      }
      return fields["sizeClass"] as? String == command
    }, object: nil)
    XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: UITestWait.timeout), .completed)
  }

  private func recordTile(named event: String) -> XCUIElement {
    app.scrollViews["records.grid"].buttons.matching(NSPredicate(format: "label == %@", "Record for \(event)")).firstMatch
  }

  /// The list's row: the event the app opened beside it has the same name.
  private var demoEventRow: XCUIElement {
    app.scrollViews["records.events"].buttons
      .matching(NSPredicate(format: "label CONTAINS %@", "ETHGlobal Tokyo")).firstMatch
  }

  private func assertFirstRecordTilesStacked() {
    let (first, second) = firstRecordTileFrames()
    XCTAssertEqual(first.minX, second.minX, accuracy: 1)
    XCTAssertLessThanOrEqual(min(first.maxY, second.maxY), max(first.minY, second.minY))
  }

  private func firstRecordTileFrames() -> (CGRect, CGRect) {
    let cards = app.scrollViews["records.grid"].buttons.matching(
      NSPredicate(format: "identifier BEGINSWITH %@", "records.record.")
    )
    let first = cards.element(boundBy: 0)
    let second = cards.element(boundBy: 1)
    first.assertExists()
    second.assertExists()
    let frames = (first.frame, second.frame)
    XCTAssertFalse(frames.0.isEmpty)
    XCTAssertFalse(frames.1.isEmpty)
    return frames
  }

  private func captureRecordNavigation(orientation: UIDeviceOrientation, name: String) throws {
    // A width the device can never give the app skips before launching
    // (beid#878). The ratio check needs the launched window, because a
    // width limit says only what the window cannot exceed.
    if UITestLayoutLimits.appWindowCannotReach(width: 680) {
      throw XCTSkip("Requires regular width and at least 600 points for the wide Records checks")
    }
    let initialOrientation = XCUIDevice.shared.orientation
    defer { XCUIDevice.shared.orientation = initialOrientation }
    XCUIDevice.shared.orientation = orientation
    app.launchArguments = ["-beid-ui-test", "-beid-home-frame-04"]
    app.launchBeid()
    // The geometry under test, not the hardware family, selects this coverage.
    // A Duo inner display can qualify; a narrow iPad window cannot.
    let viewport = app.windows.firstMatch.frame
    guard app.hasRegularWidthLayout, viewport.width >= 600 else {
      throw XCTSkip("Requires regular width and at least 600 points for the wide Records checks")
    }
    if orientation == .landscapeLeft, viewport.width <= viewport.height {
      throw XCTSkip("The current window did not become wider than tall")
    }
    let welcome = app.buttons["Continue"]
    XCTAssertTrue(welcome.waitForExistence(timeout: 5))
    welcome.tap()
    let permission = app.buttons["bluetooth.permission.continue"]
    XCTAssertTrue(permission.waitForExistence(timeout: 5))
    permission.tap()
    let records = app.tabButton("Records")
    XCTAssertTrue(records.waitForExistence(timeout: 5))
    records.tap()
    let grid = app.scrollViews["records.grid"]
    XCTAssertTrue(grid.waitForExistence(timeout: 5))
    let window = app.windows.firstMatch
    XCTAssertEqual(window.frame.width > window.frame.height, orientation == .landscapeLeft)

    // Event names come from the fixture specification, independently of the
    // selected card's UUID. Matching both catches a card opening another event.
    let titles = ["DeFi Summit Singapore", "ETH Denver 2025", "DevCon Bangkok 2025", "ETH Tokyo 2026"]
    let expectedTitles = Dictionary(uniqueKeysWithValues: titles.map { ("Record for \($0)", $0) })
    let cards = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "records.record."))
    captureRecordState("records-\(name)-initial")
    let heading = app.recordsTitle
    assertVisibleInWindow(heading)

    // Observe two distinct, simultaneously visible cards before any scrolling.
    let visibleCards = cards.allElementsBoundByIndex.filter {
      $0.isHittable && window.frame.contains($0.frame) && !$0.frame.isEmpty
    }
    XCTAssertGreaterThanOrEqual(visibleCards.count, 2)
    if let firstCard = visibleCards.first {
      XCTAssertEqual(firstCard.frame.minX, heading.frame.minX, accuracy: 1.0,
                     "The grid should align with the navigation title")
    }
    let selectedCards = Array(visibleCards.prefix(2)).map { ($0.identifier, $0.label) }
    XCTAssertEqual(Set(selectedCards.map { $0.0 }).count, 2)
    XCTAssertEqual(Set(selectedCards.map { $0.1 }).count, 2)

    var inventory: [String: String] = [:]
    for step in 0..<5 {
      for card in cards.allElementsBoundByIndex where card.isHittable {
        XCTAssertNotNil(expectedTitles[card.label], "Unexpected fixture card: \(card.label)")
        let recordID = String(card.identifier.dropFirst("records.record.".count))
        XCTAssertNotNil(UUID(uuidString: recordID), "Card must expose a full UUID")
        if let previous = inventory[card.label] { XCTAssertEqual(previous, card.identifier) }
        inventory[card.label] = card.identifier
      }
      if inventory.count == expectedTitles.count { break }
      if step < 4 { grid.swipeUp() }
    }
    XCTAssertEqual(Set(inventory.keys), Set(expectedTitles.keys))
    XCTAssertEqual(Set(inventory.values).count, 4)
    // Return to the original viewport; selection still uses the two cards
    // observed together before inventory collection, never replacement cards.
    for _ in 0..<4 { grid.swipeDown() }
    assertVisibleInWindow(heading)
    captureRecordState("records-\(name)-before-navigation")

    for (index, selected) in selectedCards.enumerated() {
      let (identifier, label) = selected
      let title = try XCTUnwrap(expectedTitles[label])
      let recordID = String(identifier.dropFirst("records.record.".count))
      let card = app.buttons[identifier]
      XCTAssertEqual(card.label, label)
      assertVisibleInWindow(card)
      card.tap()
      let navigation = app.navigationBars[title]
      XCTAssertTrue(navigation.waitForExistence(timeout: 5))
      XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
      XCTAssertEqual(navigation.staticTexts[title].label, title)
      let fullID = app.staticTexts["Record ID \(recordID)"]
      fullID.scrollToHittable(in: app, within: app.scrollViews["proof.detail.content"])
      XCTAssertEqual(fullID.label, "Record ID \(recordID)")
      let back = navigation.buttons["records.detail.back"]
      assertVisibleInWindow(back)
      captureRecordState("record-\(name)-\(index)-detail")
      back.tap()
      app.staticTexts["Select a record"].assertHittable()
      XCTAssertTrue(grid.waitForExistence(timeout: 5))
      assertVisibleInWindow(heading)
      for original in selectedCards {
        let returned = app.buttons[original.0]
        XCTAssertEqual(returned.label, original.1)
        assertVisibleInWindow(returned)
      }
      captureRecordState("records-\(name)-\(index)-returned")
    }

    let account = app.buttons["home.account"]
    assertVisibleInWindow(account)
    captureRecordState("records-\(name)-before-account")
    account.tap()
    let close = app.navigationBars["Account"].buttons["Close"]
    XCTAssertTrue(close.waitForExistence(timeout: 5))
    assertVisibleInWindow(close)
    captureRecordState("account-\(name)-open")
    close.tap()
    XCTAssertTrue(close.waitForNonExistence(timeout: 5))
    XCTAssertTrue(grid.waitForExistence(timeout: 5))
    assertVisibleInWindow(heading)
    for original in selectedCards { assertVisibleInWindow(app.buttons[original.0]) }
    captureRecordState("records-\(name)-after-account")
  }

  private func assertVisibleInWindow(
    _ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line
  ) {
    XCTAssertTrue(element.exists, "Expected element in the XCTest hierarchy", file: file, line: line)
    XCTAssertTrue(element.isHittable, "Expected a hittable element", file: file, line: line)
    XCTAssertFalse(element.frame.isEmpty, file: file, line: line)
    XCTAssertTrue(app.windows.firstMatch.frame.contains(element.frame), file: file, line: line)
  }

  private func captureRecordState(_ name: String) {
    capture(named: name)
    let hierarchy = XCTAttachment(string: app.debugDescription)
    hierarchy.name = "\(name)-accessibility"
    hierarchy.lifetime = .keepAlways
    add(hierarchy)
  }

  private func capturePrimaryFlow(orientation: String) throws {
    let fitArguments = [
      "-beid.sensing.firstTimeHintShown", "NO",
      "-UIPreferredContentSizeCategoryName", UIContentSizeCategory.large.rawValue
    ]
    app.launchControlledDemo(extraArguments: fitArguments + ["-beid-threshold-override", "3"])
    let viewport = app.windows.firstMatch.frame
    if orientation == "landscape", viewport.width <= viewport.height {
      throw XCTSkip("The current window did not become wider than tall")
    }
    let checksSensingFit = app.hasRegularWidthLayout && viewport.width >= 600 && viewport.height >= viewport.width

    assertWelcomeLayout(named: "welcome-\(orientation)")
    app.buttons["Continue"].tap()

    // OnboardingMode.current is .guestFirst (event-first, the default — see
    // OnboardingFlagTests): Welcome's CTA routes straight to the
    // Bluetooth-permission screen, with no wallet-connect/event-code step.
    XCTAssertTrue(app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5))
    capture(named: "bluetooth-permission-\(orientation)")

    app.buttons["bluetooth.permission.continue"].tap()
    let senseEvent = app.buttons["home.demo.join"]
    XCTAssertTrue(senseEvent.waitForExistence(timeout: 5))
    capture(named: "collection-empty-\(orientation)")

    app.buttons["home.account"].tap()
    XCTAssertTrue(app.navigationBars["Account"].buttons["Close"].waitForExistence(timeout: 5))
    capture(named: "account-\(orientation)")
    app.navigationBars["Account"].buttons["Close"].tap()

    let resumedSenseEvent = app.buttons["home.demo.join"]
    XCTAssertTrue(resumedSenseEvent.waitForExistence(timeout: 5))
    resumedSenseEvent.tap()
    app.advanceDemo(to: .sensing)
    XCTAssertTrue(
      app.descendants(matching: .any)["scan.sensing"].waitForExistence(timeout: 30),
      "Expected the transient sensing screen in \(orientation).\n\(app.debugDescription)"
    )
    capture(named: "sensing-\(orientation)")

    app.advanceDemo(to: .eventFound)
    XCTAssertTrue(
      app.staticTexts["scan.event-found"].waitForExistence(timeout: 30),
      "Expected the transient event-found screen in \(orientation).\n\(app.debugDescription)"
    )
    capture(named: "event-found-\(orientation)")

    // Recording remains live until the user confirms stopping. Threshold
    // confirmation auto-flips into `.recording`; the "Simulate Signal Lost"
    // affordance existing is the earliest reliable signal that happened.
    let signalLost = app.buttons["Simulate Signal Lost"]
    app.advanceDemo(to: .recording)
    XCTAssertTrue(signalLost.waitForExistence(timeout: 30))
    dismissBindingSheetToReachLiveRecording()
    if checksSensingFit {
      assertSensingFooterVisibleInPortrait()
    }
    capture(named: "recording-\(orientation)")

    // A confirmed stop shows the seal. Done returns to Now before opening Records.
    app.buttons["scan.stop-sensing"].tap()
    XCTAssertTrue(app.staticTexts["Stop sensing?"].waitForExistence(timeout: 5))
    capture(named: "stop-confirm-\(orientation)")
    // Cancelling must leave the existing sensing session live.
    app.alerts.buttons["Cancel"].tap()
    XCTAssertTrue(app.buttons["scan.stop-sensing"].isHittable)
    XCTAssertFalse(app.descendants(matching: .any)["scan.sealed"].exists)
    app.buttons["scan.stop-sensing"].tap()
    XCTAssertTrue(app.staticTexts["Stop sensing?"].waitForExistence(timeout: 5))
    app.alerts.buttons["Stop sensing"].tap()
    let done = app.buttons["Done"]
    done.assertHittable()
    capture(named: "sealed-\(orientation)")
    app.staticTexts["scan.sealed.explainer"].scrollToHittable(in: app)
    done.assertHittable()
    closeSealAndAssertQuietNow()
    if app.hasRegularWidthLayout && viewport.height >= 744 {
      assertSavedPictureAndActionsFit()
    }
    capture(named: "now-after-stop-\(orientation)")
    app.tabButton("Records").tap()

    XCTAssertTrue(app.scrollViews["records.grid"].waitForExistence(timeout: 5))
    capture(named: "collection-with-proof-\(orientation)")
    app.openRecordsByEvent()
    demoEventRow.tap()
    XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    app.buttons["event-detail.proof.1"].tap()
    XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
    capture(named: "proof-detail-\(orientation)")
    assertSavedRecordIdentityAndSeal()
    app.popRecordsDetail()
    XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    app.returnToRecords()
    app.scrollViews["records.events"].assertExists()
    app.selectRecordsGrouping("All records")
    XCTAssertTrue(app.scrollViews["records.grid"].waitForExistence(timeout: 5))
    app.tabButton("Now").tap()
    // After an explicit stop, Now stays quiet until Look for events reopens discovery.
    // First moments can push it below the fold in iPad mini landscape.
    let lookForEvents = app.buttons["home.look-for-events"]
    lookForEvents.scrollToHittable(in: app, within: app.scrollViews["home.now"])
    lookForEvents.tap()

    XCTAssertTrue(resumedSenseEvent.waitForExistence(timeout: 5))
    resumedSenseEvent.tap()
    app.advanceDemo(to: .recording)
    // Generous timeout: re-entering the scan flow a second time in one test
    // run has been observed to take noticeably longer than the first entry
    // (accumulated simulator/accessibility-tree overhead from the
    // intervening Collection/Proof Detail navigation), not a hang.
    XCTAssertTrue(signalLost.waitForExistence(timeout: 30))
    dismissBindingSheetToReachLiveRecording()
    signalLost.tap()
    XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "signal lost"))
      .firstMatch.waitForExistence(timeout: 30))
    capture(named: "signal-lost-\(orientation)")
  }

  // MARK: - Venue broadcast on the whole screen (beid#1162)

  /// A broadcast fills a wide window. Rotation, a touch by a person who
  /// passes by and a narrow window leave it running until Stop.
  func testVenueBroadcastFillsWideWindowThroughRotationAndResizeUntilStop() throws {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    try openCheckedVenuePack()
    let sheetNameHeight = app.staticTexts["Simulator Venue Event"].frame.height
    let sheetRemainingHeight = app.staticTexts["venue.remaining"].frame.height
    XCTAssertFalse(venueFullScreen.exists, "Setting up stays in the sheet")
    capture(named: "venue-sheet-ready")

    app.buttons["Start broadcasting"].tap()
    assertVenueFullScreen(showing: "remaining")
    XCTAssertGreaterThanOrEqual(venueText("event").frame.height, 2 * sheetNameHeight)
    XCTAssertGreaterThanOrEqual(venueText("remaining").frame.height, 2 * sheetRemainingHeight)
    capture(named: "venue-full-screen-portrait")

    venueFullScreen.swipeDown(velocity: .fast)
    venueFullScreen.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5)).tap()
    assertVenueFullScreen(showing: "remaining")
    inLandscapeWhereSupported { _ in
      self.assertVenueFullScreen(showing: "remaining")
      self.capture(named: "venue-full-screen-landscape")
    }

    let stop = app.buttons["Stop broadcasting"]
    changeLayout("compact")
    venueFullScreen.assertDisappears()
    app.staticTexts["venue.remaining"].assertHittable()
    stop.assertHittable()
    capture(named: "venue-narrow-broadcasting")
    changeLayout("restore")
    assertVenueFullScreen(showing: "remaining")

    stop.tap()
    venueFullScreen.assertDisappears()
    app.buttons["venue.checkSavedPack"].assertHittable()
    XCTAssertEqual(app.staticTexts["venue.savedPack.source"].label, "Simulator fixture")
    XCTAssertFalse(stop.exists)
    capture(named: "venue-sheet-after-stop")
  }

  /// A broadcast that started in a narrow window fills it once it is wide. A
  /// long name is readable to its last word, and nothing needs scrolling.
  func testVenueBroadcastStartedInNarrowWindowFillsItWhenWideWithLongName() throws {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    try openCheckedVenuePack(["-beid-venue-long-name"])
    changeLayout("compact")
    let start = app.buttons["Start broadcasting"]
    start.assertHittable()
    start.tap()
    app.buttons["Stop broadcasting"].assertHittable()
    XCTAssertFalse(venueFullScreen.exists, "A narrow window keeps the sheet")

    changeLayout("restore")
    let assertName = { (name: String) in
      self.assertVenueFullScreen(showing: "remaining")
      let event = self.venueText("event")
      XCTAssertEqual(
        event.label, "International Community Gathering and Open Technology Festival of Greater Tokyo 2026")
      // On one 60-point line the name is about 2380 points wide. One line less
      // than it needs has no room for the last words, in either orientation.
      let room = event.frame.width * event.frame.height / 60
      XCTAssertGreaterThan(room, 2300, "The end of the name is cut off: \(event.frame)")
      self.capture(named: name)
    }
    assertName("venue-full-screen-long-name-portrait")
    inLandscapeWhereSupported { _ in assertName("venue-full-screen-long-name-landscape") }
  }

  /// Bluetooth that turns off is as large as the remaining time was, and only
  /// Stop is offered.
  func testVenueBluetoothProblemKeepsFullScreenAndItsSize() throws {
    try openCheckedVenuePack()
    app.buttons["Start broadcasting"].tap()
    assertVenueFullScreen(showing: "remaining")
    let normalHeight = venueText("remaining").frame.height

    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.venue.radio-off"), 0)
    assertVenueFullScreen(showing: "problem")
    XCTAssertEqual(venueText("problem").label, "Broadcast interrupted")
    XCTAssertEqual(venueText("message").label, "Bluetooth is unavailable for this device.")
    XCTAssertEqual(venueText("bluetooth").label, "Bluetooth failed.")
    XCTAssertGreaterThanOrEqual(venueText("problem").frame.height, normalHeight - 1)
    XCTAssertFalse(app.buttons["venue.checkSavedPack"].exists, "Loading a pack would end the broadcast")
    capture(named: "venue-full-screen-bluetooth-off-portrait")
    inLandscapeWhereSupported { _ in
      self.assertVenueFullScreen(showing: "problem")
      self.capture(named: "venue-full-screen-bluetooth-off-landscape")
    }
    app.buttons["Stop broadcasting"].tap()
    venueFullScreen.assertDisappears()
    app.buttons["venue.checkSavedPack"].assertHittable()
  }

  /// A refreshed pack that cannot be saved is told beside the remaining time
  /// and the Bluetooth state, because the broadcast goes on.
  func testVenuePackThatIsNotSavedIsToldBesideTheRunningBroadcast() throws {
    try openCheckedVenuePack(["-beid-venue-refresh-not-saved"])
    XCTAssertFalse(app.staticTexts["Not saved"].exists, "The pack is saved until its refresh")
    app.buttons["Start broadcasting"].tap()
    let assertWarning = { (name: String) in
      self.assertVenueFullScreen(showing: "remaining", "notSaved", "notSavedMessage")
      XCTAssertEqual(self.venueText("notSaved").label, "Not saved")
      XCTAssertEqual(
        self.venueText("notSavedMessage").label,
        "This pack could not be saved. It stays on this device only until the app closes.")
      XCTAssertGreaterThanOrEqual(self.venueText("notSaved").frame.height, 34, "As large as the Bluetooth state")
      self.capture(named: name)
    }
    assertWarning("venue-full-screen-not-saved-portrait")
    inLandscapeWhereSupported { _ in assertWarning("venue-full-screen-not-saved-landscape") }
  }

  /// A return from the background that cannot reach the registry stays on the
  /// full screen, and Check again brings the broadcast back.
  func testVenueRegistryProblemKeepsFullScreenAndChecksAgain() throws {
    try openCheckedVenuePack()
    app.buttons["Start broadcasting"].tap()
    assertVenueFullScreen(showing: "remaining")

    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.venue.registry-off"), 0)
    XCUIDevice.shared.press(.home)
    XCTAssertTrue(app.wait(for: .runningBackground, timeout: UITestWait.timeout))
    app.activate()
    let checkAgain = app.buttons["venue.checkSavedPack"]
    checkAgain.assertHittable()
    assertVenueFullScreen(showing: "problem")
    XCTAssertEqual(checkAgain.label, "Check again")
    XCTAssertTrue(venueText("message").label.hasPrefix("The event record could not be reached."))
    capture(named: "venue-full-screen-registry-unreachable")

    XCTAssertEqual(notify_post("org.levarac.beid.ui-test.venue.registry-on"), 0)
    checkAgain.tap()
    assertVenueFullScreen(showing: "remaining")
  }

  private var venueFullScreen: XCUIElement { app.scrollViews["venue.fullScreen"] }

  private func venueText(_ name: String) -> XCUIElement { app.staticTexts["venue.fullScreen.\(name)"] }

  /// Opens Venue broadcast in the Account sheet and checks the saved pack.
  private func openCheckedVenuePack(_ arguments: [String] = []) throws {
    let requirement = "Requires a wide window, which shows a venue broadcast on the whole screen"
    if UITestLayoutLimits.appWindowCannotReach(width: 680) { throw XCTSkip(requirement) }
    launchToNow(["-beid-venue-saved-flow", "-beid-adaptive-continuity"] + arguments)
    guard layoutSizeClass() == "regular" else { throw XCTSkip(requirement) }
    app.buttons["home.account"].assertHittable()
    app.buttons["home.account"].tap()
    app.navigationBars["Account"].buttons["Close"].assertHittable()
    let organizer = app.buttons["Organizer tools"]
    let list = app.collectionViews.firstMatch
    for _ in 0..<8 where !organizer.isHittable { list.swipeUp() }
    organizer.assertHittable()
    organizer.tap()
    app.buttons["organizer.venueBroadcast"].assertHittable()
    app.buttons["organizer.venueBroadcast"].tap()
    app.buttons["venue.checkSavedPack"].assertHittable()
    app.buttons["venue.checkSavedPack"].tap()
    app.buttons["Start broadcasting"].assertHittable()
  }

  /// The screen fills the window and shows everything above Stop at once.
  private func assertVenueFullScreen(
    showing details: String..., file: StaticString = #filePath, line: UInt = #line
  ) {
    let stop = app.buttons["Stop broadcasting"]
    let texts = (["event"] + details + ["bluetooth"]).map(venueText)
    for element in texts + [stop] { element.assertHittable(file: file, line: line) }
    let screen = venueFullScreen.frame
    XCTAssertEqual(screen.width, layoutWidth(), accuracy: 1, "The broadcast fills the window", file: file, line: line)
    for text in texts {
      let frame = text.frame
      XCTAssertTrue(screen.contains(frame), "\(text.identifier) \(frame) in \(screen)", file: file, line: line)
      XCTAssertLessThanOrEqual(frame.maxY, stop.frame.minY, text.identifier, file: file, line: line)
    }
  }

  /// A finished DemoEvent creates a matching SelfProofRecord. That record
  /// supports Sealed; no third-party verification or wallet binding follows.
  func testProofDetailStatusReflectsStoredSelfProof() {
    navigateToCollectionWithProof()
    openFirstProof()

    XCTContext.runActivity(named: "Check that the record is complete") { _ in
      XCTAssertFalse(app.staticTexts["record.incomplete.title"].exists)
      XCTAssertFalse(app.staticTexts["record.incomplete.reason"].exists)
    }
    XCTContext.runActivity(named: "Find the local seal on Record Detail") { _ in
      app.staticTexts["Signed and kept on this device"].scrollToHittable(in: app)
      XCTAssertTrue(app.staticTexts["Signed and kept on this device"].exists)
    }
    XCTContext.runActivity(named: "Check the local signature and external status") { _ in
      XCTAssertTrue(app.staticTexts["Self-signed on device"].exists)
      XCTAssertFalse(app.staticTexts["Verified"].exists)
      XCTAssertFalse(app.staticTexts["Bound to wallet"].exists)
    }
  }

  /// D1 forbids numeric mutual counts anywhere on Record Detail, including
  /// separate values beside a mutual label and the artwork's VoiceOver text.
  func testParticipationSummaryHeadlineHidesNumericMutualCount() {
    navigateToCollectionWithProof()
    openFirstProof()

    assertRecordDetailHidesNumericMutualCount()
  }

  func testRecordDetailHidesNumericMutualCountWithMeasuredSnapshot() {
    app.launchArguments = ["-beid-ui-test", "-beid-observation-frame-11"]
    app.launchBeid()
    app.buttons["Continue"].assertHittable()
    app.buttons["Continue"].tap()
    app.buttons["bluetooth.permission.continue"].assertHittable()
    app.buttons["bluetooth.permission.continue"].tap()
    app.openRecordsByEvent()
    app.buttons["home.past-event.ETHTOKYO2026"].assertHittable()
    app.buttons["home.past-event.ETHTOKYO2026"].tap()
    app.staticTexts["event-detail.heading"].assertExists()
    let record = app.buttons["event-detail.proof.1"]
    let eventDetail = app.scrollViews.containing(.staticText, identifier: "event-detail.heading").firstMatch
    record.scrollToHittable(in: app, within: eventDetail)
    record.tap()

    // A Record from before the opening picture still narrates its stored artwork.
    let detail = app.scrollViews["proof.detail.content"]
    detail.assertExists()
    XCTAssertFalse(detail.descendants(matching: .any)["firstRings.picture"].exists)
    // This is a real stored aggregate (23 devices, six observed windows),
    // not a missing snapshot that could hide a fabricated measured zero.
    detail.descendants(matching: .any).matching(NSPredicate(
      format: "label == %@", "Devices heard: 23. Intervals: 6. Mutual check not available yet."
    )).firstMatch.assertExists()
    assertRecordDetailHidesNumericMutualCount()
  }

  private func assertRecordDetailHidesNumericMutualCount(
    file: StaticString = #filePath, line: UInt = #line
  ) {
    let titles = ["ON THIS DEVICE", "DELIVERY TO EVENT OPERATOR", "OPERATOR RECEIPT", "THIRD-PARTY RESULT"]
    let scroll = app.scrollViews["proof.detail.content"]
    scroll.assertExists(file: file, line: line)
    scroll.buttons["record.event-name.disclosure"].assertHittable(file: file, line: line)
    let window = app.windows.firstMatch
    let sessions = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "record.session."))
    guard sessions.count > 0 else {
      XCTFail("Expected stored session routes on Record Detail", file: file, line: line)
      return
    }
    let lastSession = sessions.element(boundBy: sessions.count - 1)
    var seenRungs = Set<Int>()
    var reachedEnd = false
    for _ in 0..<10 {
      let mutualLabels = scroll.descendants(matching: .any).matching(
        NSPredicate(format: "label CONTAINS[c] %@", "mutual")
      ).allElementsBoundByIndex.filter {
        !$0.frame.isEmpty && window.frame.intersects($0.frame)
      }
      let numericValues = scroll.staticTexts.matching(
        NSPredicate(format: "label MATCHES %@", #"(?s)\s*\d.*"#)
      ).allElementsBoundByIndex
      for (index, title) in titles.enumerated() {
        // SwiftUI exposes the enclosing rung's identifier on its text children.
        let rung = app.staticTexts.matching(identifier: "record.ladder.\(index + 1)")
          .matching(NSPredicate(format: "label == %@", title)).firstMatch
        if rung.exists && !rung.frame.isEmpty && window.frame.contains(rung.frame) {
          XCTAssertEqual(rung.label, title, file: file, line: line)
          seenRungs.insert(index + 1)
        }
      }
      for mutual in mutualLabels {
        // Device/window numbers in other sentences of the Sigil label are
        // allowed; a number in its mutual statement is not (D1).
        let statements = mutual.label.components(separatedBy: CharacterSet(charactersIn: ".!?;"))
        for statement in statements where statement.localizedCaseInsensitiveContains("mutual") {
          XCTAssertNil(statement.rangeOfCharacter(from: .decimalDigits),
                       "D1: numeric mutual wording: \(mutual.label)", file: file, line: line)
        }
        let mutualFrame = mutual.frame
        let adjacentValues = numericValues.filter { value in
          let valueFrame = value.frame
          let sameRow = valueFrame.minY < mutualFrame.maxY && valueFrame.maxY > mutualFrame.minY
          let below = valueFrame.minY >= mutualFrame.maxY && valueFrame.minY - mutualFrame.maxY <= 12
            && valueFrame.minX < mutualFrame.maxX && valueFrame.maxX > mutualFrame.minX
          return sameRow || below
        }
        XCTAssertTrue(adjacentValues.isEmpty,
                      "D1: numeric value next to \(mutual.label): \(adjacentValues.map(\.label))", file: file, line: line)
      }
      if lastSession.exists && lastSession.isHittable && !lastSession.frame.isEmpty
        && window.frame.contains(lastSession.frame) {
        reachedEnd = true
        break
      }
      scroll.swipeUp()
    }
    XCTAssertEqual(seenRungs, Set(1...4), "Must inspect all four evidence rungs", file: file, line: line)
    XCTAssertTrue(reachedEnd, "Must inspect Record Detail through its last session route", file: file, line: line)
  }

  /// Two independent launches share the installed container but must not
  /// accumulate DemoEvent sessions. Their common event code makes an extra
  /// session route a witness that the first launch's stored record leaked.
  func testProofStoreDoesNotAccumulateAcrossUITestLaunches() {
    navigateToCollectionWithProof()

    // Force-quit-and-relaunch (documented `XCUIApplication.launch()`
    // behavior for an already-running app), simulating the process
    // boundary between two independent UI-test launches that share one
    // installed app container — the exact scenario beid#244 reported.
    app.terminate()
    navigateToCollectionWithProof()
    openFirstProof()

    let sessions = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "record.session."))
    sessions.firstMatch.scrollToHittable(in: app, within: app.scrollViews["proof.detail.content"])
    XCTAssertEqual(
      sessions.count, 1,
      "The second launch must retain one session; an extra route means the first launch's record leaked"
    )
    sessions.firstMatch.tap()
    XCTAssertTrue(app.staticTexts["observation-detail.title"].waitForExistence(timeout: 5))
    app.popRecordsDetail()
    XCTAssertTrue(app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5))
  }

  /// beid#218, DECISIONS 2026-08-20: the Recording screen must show a
  /// diagnostic caption with both the identified and unidentified device
  /// counts, unconditionally (not `#if DEBUG`-gated), so a field tester can
  /// read them without a debugger attached. Asserts the caption's static
  /// structure only ("Diagnostics:" prefix, "identified"/"unidentified"
  /// present) — not an exact numeric value for the identified count, since
  /// `devicesVerified` grows across several `Task.sleep`-gated steps in the
  /// DemoEvent sequence and pinning a number would make this test racy for
  /// reasons unrelated to whether the fix is correct. The unidentified
  /// count IS asserted exactly as "0": DemoEvent's synthetic devices always
  /// carry a `detectedDisplayId` (`observeOneDemoDevice()`), so none should
  /// ever land in the unidentified bucket — this also serves as the
  /// empirical, on-screen confirmation of that (not just a code-reading
  /// claim); the full caption text is printed to the test log for manual
  /// review.
  func testRecordingScreenShowsDiagnosticCounters() {
    reachRecordingScreen()

    let diagnosticCaption = app.staticTexts.matching(
      NSPredicate(format: "label CONTAINS %@", "Diagnostics:")
    ).firstMatch
    XCTAssertTrue(diagnosticCaption.waitForExistence(timeout: 5))

    let label = diagnosticCaption.label
    print("RECORDING DIAGNOSTIC CAPTION: \(label)")
    XCTAssertTrue(label.contains("identified"), "Expected an \"identified\" count in: \(label)")
    XCTAssertTrue(label.contains("unidentified"), "Expected an \"unidentified\" count in: \(label)")
    XCTAssertTrue(
      label.contains("0 unidentified"),
      "Expected the DemoEvent sequence's unidentified count to stay 0; got: \(label)"
    )
  }

  /// Shared navigation prefix: joins the DemoEvent event and waits until
  /// `.recording` begins without a wallet presentation. Used by both the
  /// Recording-screen test above and `navigateToCollectionWithProof` below.
  private func reachRecordingScreen() {
    XCTContext.runActivity(named: "Launch controlled demo") { _ in
      app.launchControlledDemo(extraArguments: ["-beid-threshold-override", "3"])
    }

    XCTContext.runActivity(named: "Complete onboarding and reach Now") { _ in
      app.buttons["Continue"].tap()
      XCTAssertTrue(
        app.buttons["bluetooth.permission.continue"].waitForExistence(timeout: 5),
        "Expected Bluetooth permission after Get Started.\n\(app.debugDescription)"
      )
      app.buttons["bluetooth.permission.continue"].tap()
    }

    XCTContext.runActivity(named: "Join the demo event from Now") { _ in
      let senseEvent = app.buttons["home.demo.join"]
      XCTAssertTrue(
        senseEvent.waitForExistence(timeout: 5),
        "Expected Home after allowing Bluetooth.\n\(app.debugDescription)"
      )
      senseEvent.tap()
    }
    XCTContext.runActivity(named: "Advance controlled demo to Sensing") { _ in
      app.advanceDemo(to: .sensing)
      XCTAssertTrue(
        app.descendants(matching: .any)["scan.sensing"].waitForExistence(timeout: 30),
        "Expected the transient sensing screen after Scan.\n\(app.debugDescription)"
      )
    }
    XCTContext.runActivity(named: "Advance controlled demo to Event Found") { _ in
      app.advanceDemo(to: .eventFound)
      XCTAssertTrue(
        app.staticTexts["scan.event-found"].waitForExistence(timeout: 30),
        "Expected the transient event-found screen after sensing.\n\(app.debugDescription)"
      )
    }

    XCTContext.runActivity(named: "Advance controlled demo to Recording") { _ in
      app.advanceDemo(to: .recording)
      XCTAssertTrue(
        app.buttons["Simulate Signal Lost"].waitForExistence(timeout: 30),
        "Expected recording after Event Found.\n\(app.debugDescription)"
      )
      dismissBindingSheetToReachLiveRecording()
    }
  }

  private func assertSavedPictureAndActionsFit() {
    let now = app.scrollViews["home.now"]
    let picture = now.descendants(matching: .any)["firstRings.picture"]
    let view = app.buttons["home.saved.view-record"]
    let look = app.buttons["home.look-for-events"]
    let frames = settledFrames([picture, view, look])
    guard frames.count == 3 else { return }

    let window = app.windows.firstMatch.frame
    let viewport = app.visibleScrollFrame(for: now.frame)
    // Wide windows can show the tabs at the top without exposing a tab bar.
    let bar = app.tabBars.firstMatch
    let tabs = bar.exists ? bar.frame : app.tabButton("Now").frame
    XCTAssertFalse(tabs.isEmpty)
    for (name, frame) in zip(["First moments", "View record", "Look for events"], frames) {
      let context = "\(name) before scrolling: \(frame), window: \(window), viewport: \(viewport), tabs: \(tabs)"
      XCTAssertTrue(!frame.isEmpty && window.contains(frame) && viewport.contains(frame), context)
      XCTAssertFalse(frame.intersects(tabs), context)
    }
    let drawing = frames[0]
    XCTAssertEqual(drawing.width, drawing.height, accuracy: 1)
    XCTAssertGreaterThanOrEqual(min(drawing.width, drawing.height), 104)
    // Both orientations on the 13-inch iPad and portrait on iPad mini.
    if window.height >= 1024 {
      XCTAssertEqual(drawing.height, 240, accuracy: 1)
    } else if window.height == 744 {
      XCTAssertLessThan(drawing.height, 240)
    }
    view.assertHittable()
    look.assertHittable()
  }

  private func assertSensingFooterVisibleInPortrait() {
    let scroll = app.scrollViews["scan.sensing-session"]
    let guidance = scroll.staticTexts["Keep the app open nearby to help devices observe each other and keep signed records."]
    let help = scroll.buttons["scan.first-time.about"]
    let stop = app.buttons["scan.stop-sensing"]
    scroll.assertExists()
    guidance.assertExists()
    help.assertExists()
    stop.assertHittable()
    let viewport = app.visibleScrollFrame(for: scroll.frame)
    let stopFrame = stop.frame
    XCTAssertTrue(app.windows.firstMatch.frame.contains(stopFrame))

    for (element, label) in [(guidance, "Sensing guidance"), (help, "First-time help")] {
      let frame = element.frame
      XCTAssertTrue(
        !frame.isEmpty && viewport.contains(frame),
        "\(label) must fit in the scroll viewport without scrolling. Frame: \(frame), viewport: \(viewport)"
      )
      XCTAssertLessThanOrEqual(frame.maxY, stopFrame.minY, "\(label) must fit above the fixed Stop control.")
      element.assertHittable()
    }
  }

  private func dismissBindingSheetToReachLiveRecording() {
    XCTAssertFalse(app.buttons["Cancel"].exists, "Recording must not present a wallet sheet")
    XCTAssertTrue(app.buttons["Simulate Signal Lost"].waitForExistence(timeout: 5))
    XCTAssertTrue(app.buttons["scan.stop-sensing"].isHittable)
  }

  /// Ends the session `reachRecordingScreen()` just started, landing on
  /// Collection with the resulting proof. Same steps `capturePrimaryFlow`
  /// already exercises, without its screenshot/orientation concerns.
  private func navigateToCollectionWithProof() {
    reachRecordingScreen()
    XCTContext.runActivity(named: "Stop sensing and confirm the stop") { _ in
      app.buttons["scan.stop-sensing"].tap()
      XCTAssertTrue(app.staticTexts["Stop sensing?"].waitForExistence(timeout: 5))
      app.alerts.buttons["Stop sensing"].tap()
    }
    XCTContext.runActivity(named: "Close the seal and return to quiet Now") { _ in
      closeSealAndAssertQuietNow()
    }
    XCTContext.runActivity(named: "Open Records using the tab bar") { _ in
      app.tabButton("Records").tap()

      XCTAssertTrue(
        app.scrollViews["records.grid"].waitForExistence(timeout: 5),
        "Expected Records after ending recording.\n\(app.debugDescription)"
      )
    }
  }

  /// Opens the DemoEvent proof `navigateToCollectionWithProof` just left on
  /// Collection, and waits for Proof Detail to appear.
  private func openFirstProof() {
    XCTContext.runActivity(named: "Open Records by event and select the demo event") { _ in
      app.openRecordsByEvent()
      demoEventRow.tap()
      XCTAssertTrue(app.staticTexts["event-detail.heading"].waitForExistence(timeout: 5))
    }
    XCTContext.runActivity(named: "Open the demo Record Detail") { _ in
      app.buttons["event-detail.proof.1"].tap()
      XCTAssertTrue(
        app.scrollViews["proof.detail.content"].waitForExistence(timeout: 5),
        "Expected Proof Detail after opening the DemoEvent proof.\n\(app.debugDescription)"
      )
    }
  }

  private func closeSealAndAssertQuietNow() {
    app.buttons["Done"].assertHittable()
    app.buttons["Done"].tap()
    app.staticTexts["home.stopped.title"].assertExists()
    app.buttons["home.saved.view-record"].assertExists()
    app.buttons["home.look-for-events"].assertExists()
    XCTAssertFalse(app.buttons["View records"].exists)
    XCTAssertFalse(app.staticTexts["home.listening"].exists)
  }

  private func assertSavedRecordIdentityAndSeal() {
    let recordID = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Record ID ")).firstMatch
    recordID.scrollToHittable(in: app)
    XCTAssertEqual(recordID.label.count, "Record ID ".count + 36, "VoiceOver needs the full UUID")
    assertVisibleInWindow(recordID)
    app.staticTexts["Signed and kept on this device"].scrollToHittable(in: app)
  }

  // MARK: - Welcome and Bluetooth denied (beid#1161)

  /// In a wide window with room for everything, the text and the button stand
  /// together: at most 48 points lie between the last text and the button, on
  /// both screens (DESIGN.md §7).
  func testWelcomeAndBluetoothDeniedButtonStandsWithinOneGapOfTheText() throws {
    try skipWithoutWideWindow()
    for screen in StateScreen.allCases {
      try XCTContext.runActivity(named: screen.rawValue) { _ in
        try showStateScreen(screen)
        let button = app.buttons[screen.button]
        button.assertHittable()
        let last = screen.lastText(in: app)
        last.assertExists()
        let gap = button.frame.minY - last.frame.maxY
        XCTAssertGreaterThanOrEqual(gap, 0, "\(screen.rawValue): the button follows the last text")
        XCTAssertLessThanOrEqual(gap, 48, "\(screen.rawValue): the button is within 48 points of the last text")
        capture(named: "state-\(screen.rawValue)-together-portrait")
        app.terminate()
      }
    }
  }

  /// The group of text and button is centered from top to bottom of the
  /// window, not pushed to the top or to the bottom edge.
  func testWelcomeAndBluetoothDeniedTextAndButtonAreCenteredTopToBottom() throws {
    try skipWithoutWideWindow()
    for screen in StateScreen.allCases {
      try XCTContext.runActivity(named: screen.rawValue) { _ in
        try showStateScreen(screen)
        let button = app.buttons[screen.button]
        button.assertHittable()
        let first = screen.firstText(in: app)
        first.assertExists()
        let window = layoutWindow()
        // The safe areas above and below differ by a few points.
        XCTAssertEqual(
          (first.frame.minY + button.frame.maxY) / 2, window.midY, accuracy: 12,
          "\(screen.rawValue): the group is centered from top to bottom"
        )
        XCTAssertGreaterThan(first.frame.minY, window.minY + 24, "\(screen.rawValue): the group has room above it")
        XCTAssertLessThan(button.frame.maxY, window.maxY - 24, "\(screen.rawValue): and room below it")
        app.terminate()
      }
    }
  }

  /// When the content does not fit (the largest accessibility text size in a
  /// short window), the button is fixed at the bottom edge and the text
  /// scrolls above it: it moves with a swipe and its end can be reached. The
  /// same window goes back to the same place when it is tall again, with the
  /// same button and action.
  func testWelcomeAndBluetoothDeniedButtonStaysAtBottomEdgeWhenContentDoesNotFit() throws {
    try skipWithoutWideWindow()
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    for screen in StateScreen.allCases {
      try XCTContext.runActivity(named: screen.rawValue) { _ in
        try showStateScreen(screen, textSize: .accessibilityExtraExtraExtraLarge)
        let button = app.buttons[screen.button]
        button.assertHittable()
        let tall = button.frame
        let tallWindow = layoutWindow()
        XCTAssertTrue(tallWindow.contains(tall), "\(screen.rawValue): the button is inside the window")
        capture(named: "state-\(screen.rawValue)-ax5-portrait")

        changeLayout("short")
        let short = layoutWindow()
        XCTAssertLessThan(short.height, tallWindow.height - 100, "The window became short")
        button.assertHittable()
        let fixed = button.frame
        XCTAssertTrue(short.contains(fixed), "\(screen.rawValue): the button is inside the short window: \(fixed)")
        XCTAssertGreaterThanOrEqual(fixed.maxY, short.maxY - 80, "\(screen.rawValue): the button is at the bottom edge")
        let scroll = app.scrollViews.firstMatch
        scroll.assertExists()
        XCTAssertLessThanOrEqual(scroll.frame.maxY, fixed.minY + 1, "\(screen.rawValue): the text scrolls above the button")
        let first = screen.firstText(in: app)
        let last = screen.lastText(in: app)
        first.assertExists()
        last.assertExists()
        let firstBefore = first.frame.minY
        XCTAssertGreaterThan(last.frame.maxY, fixed.minY, "\(screen.rawValue): the end of the text starts out of reach")
        capture(named: "state-\(screen.rawValue)-ax5-short")

        scrollToEnd(scroll, of: last)
        XCTAssertLessThan(first.frame.minY, firstBefore - 20, "\(screen.rawValue): the text moved with the swipe")
        XCTAssertLessThanOrEqual(last.frame.maxY, scroll.frame.maxY + 1, "\(screen.rawValue): the end of the text can be reached")
        XCTAssertEqual(button.frame.minY, fixed.minY, accuracy: 1, "\(screen.rawValue): the button stays fixed while the text scrolls")
        for _ in 0..<12 where first.frame.minY < firstBefore - 1 { scroll.swipeDown() }

        changeLayout("restore")
        button.assertHittable()
        XCTAssertEqual(button.frame.minY, tall.minY, accuracy: 1, "\(screen.rawValue): no flip after the window is tall again")
        XCTAssertEqual(
          app.buttons.matching(NSPredicate(format: "label == %@", screen.button)).count, 1,
          "\(screen.rawValue): one button"
        )
        if screen == .welcome {
          button.tap()
          app.buttons["bluetooth.permission.continue"].assertExists()
        }
        app.terminate()
      }
    }
  }

  /// A compact window, and an iPhone, keep the button at the bottom edge
  /// when the text would fit: only a regular-width window groups them.
  func testWelcomeAndBluetoothDeniedKeepButtonAtBottomEdgeInCompactWindow() throws {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    for screen in StateScreen.allCases {
      try XCTContext.runActivity(named: screen.rawValue) { _ in
        try showCompactStateScreen(screen)
        let button = app.buttons[screen.button]
        button.assertHittable()
        let window = layoutWindow()
        XCTAssertTrue(window.contains(button.frame), "\(screen.rawValue): the button is inside the window")
        XCTAssertGreaterThanOrEqual(
          button.frame.maxY, window.maxY - 80, "\(screen.rawValue): the button is at the bottom edge"
        )
        capture(named: "state-\(screen.rawValue)-compact")
        app.terminate()
      }
    }
  }

  /// Compact layouts keep their old spacing where the text scrolls to its ends
  /// (the numbers of commit 5d11deb3): Bluetooth denied has 48 + 24 points
  /// between its last line and the button; Welcome starts at the 72-point
  /// eyebrow anchor and has 24 points between its last control and the button.
  func testWelcomeAndBluetoothDeniedKeepTheirCompactSpacingAtBothEndsOfTheScroll() throws {
    defer { _ = notify_post("org.levarac.beid.ui-test.adaptive.restore") }
    for screen in StateScreen.allCases {
      try XCTContext.runActivity(named: screen.rawValue) { _ in
        try showCompactStateScreen(screen, textSize: .accessibilityExtraExtraExtraLarge)
        let button = app.buttons[screen.button]
        button.assertHittable()
        let scroll = app.scrollViews.firstMatch
        scroll.assertExists()
        let first = screen.firstText(in: app)
        let last = screen.lastText(in: app)
        first.assertExists()
        last.assertExists()
        for _ in 0..<12 where first.frame.minY < scroll.frame.minY { scroll.swipeDown() }
        guard last.frame.maxY > scroll.frame.maxY else {
          throw XCTSkip("\(screen.rawValue): the content fits this window, so it has no scrolled ends")
        }
        if screen == .welcome {
          XCTAssertEqual(first.frame.minY, 72, accuracy: 1, "Welcome starts at the eyebrow anchor")
        }
        capture(named: "state-\(screen.rawValue)-compact-ax5-start")
        scrollToEnd(scroll, of: last)
        let expected: CGFloat = screen == .welcome ? 24 : 72
        XCTAssertEqual(
          button.frame.minY - last.frame.maxY, expected, accuracy: 1,
          "\(screen.rawValue): the gap between the last text and the button at the end of the scroll"
        )
        capture(named: "state-\(screen.rawValue)-compact-ax5-end")
        app.terminate()
      }
    }
  }

  private enum StateScreen: String, CaseIterable {
    case welcome, denied

    var button: String { self == .welcome ? "Continue" : "Open Settings" }
    var fixture: [String] { self == .denied ? ["-beid-bluetooth-denied-fixture"] : [] }

    /// The first text the screen shows: Welcome's brand label, Bluetooth
    /// denied's heading.
    func firstText(in app: XCUIApplication) -> XCUIElement {
      switch self {
      case .welcome:
        return app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "beid")).firstMatch
      case .denied:
        return app.staticTexts["beid needs Bluetooth"]
      }
    }

    /// The last text of the screen, named by what it is: Welcome's "How it
    /// works" control and Bluetooth denied's explanation.
    func lastText(in app: XCUIApplication) -> XCUIElement {
      switch self {
      case .welcome:
        return app.buttons["welcome.howItWorks"]
      case .denied:
        return app.staticTexts[
          "beid uses Bluetooth to find nearby events and hear nearby devices. Turn it on for beid in Settings."
        ]
      }
    }
  }

  /// Decided before launching where the device can never give a wide window
  /// (beid#878); `showStateScreen` checks the launched window.
  private func skipWithoutWideWindow() throws {
    if UITestLayoutLimits.appWindowCannotReach(width: 600) {
      throw XCTSkip("Requires a regular-width window")
    }
  }

  /// Launches the screen with the layout controls and, for Bluetooth denied,
  /// walks Welcome and the permission request first. A test that needs a wide
  /// window skips when the launched window is not one.
  private func showStateScreen(
    _ screen: StateScreen, textSize: UIContentSizeCategory? = nil, requiresWideWindow: Bool = true
  ) throws {
    XCUIDevice.shared.orientation = .portrait
    app.launchArguments = ["-beid-ui-test", "-beid-adaptive-continuity"] + screen.fixture
      + (textSize.map { ["-UIPreferredContentSizeCategoryName", $0.rawValue] } ?? [])
    app.launchBeid()
    if screen == .denied {
      app.buttons["Continue"].assertHittable()
      app.buttons["Continue"].tap()
      let allow = app.buttons["bluetooth.permission.continue"]
      allow.assertExists()
      allow.scrollToHittable(in: app)
      allow.tap()
    }
    app.buttons[screen.button].assertExists()
    if requiresWideWindow, !app.hasRegularWidthLayout { throw XCTSkip("Requires a regular-width window") }
  }

  /// The screen in a compact window: the iPhone's own, or an iPad window
  /// narrowed to 375 points.
  private func showCompactStateScreen(_ screen: StateScreen, textSize: UIContentSizeCategory? = nil) throws {
    try showStateScreen(screen, textSize: textSize, requiresWideWindow: false)
    if app.hasRegularWidthLayout {
      changeLayout("narrow")
      guard layoutSizeClass() == "compact" else { throw XCTSkip("The narrow window did not become compact") }
    }
  }

  /// Swipes up until `element` stops moving.
  private func scrollToEnd(_ scroll: XCUIElement, of element: XCUIElement) {
    var previous = element.frame.maxY
    for _ in 0..<12 {
      scroll.swipeUp()
      let now = element.frame.maxY
      if abs(now - previous) < 0.5 { return }
      previous = now
    }
  }

  /// The window's laid-out frame, from the layout receipt.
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

  private func assertWelcomeLayout(named name: String) {
    let getStarted = app.buttons["Continue"]
    let appWindow = app.windows.firstMatch
    XCTAssertTrue(getStarted.waitForExistence(timeout: 5), "Expected Welcome CTA: \(name)")
    XCTAssertTrue(appWindow.exists, "Expected an app window: \(name)")
    XCTAssertLessThan(
      getStarted.frame.width,
      appWindow.frame.width,
      "The primary CTA must not stretch across an iPad screen."
    )
    XCTAssertGreaterThanOrEqual(getStarted.frame.height, 44)
    capture(named: name)
  }

  private func capture(named name: String) {
    let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
  }
}
