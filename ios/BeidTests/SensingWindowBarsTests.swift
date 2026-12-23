// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class SensingWindowBarsTests: XCTestCase {
  func testSixSlotsEndAtTheCurrentWallClockWindow() {
    let now = Date(timeIntervalSince1970: 300 * 100 + 17)
    XCTAssertEqual(SensingWindowBars.endWindowIndex(now: now, lastObservedWindowIndex: 7), 100)
    XCTAssertEqual(SensingWindowBars.endWindowIndex(now: nil, lastObservedWindowIndex: 7), 7)
    XCTAssertNil(SensingWindowBars.endWindowIndex(now: nil, lastObservedWindowIndex: nil))

    let slots = SensingWindowBars.slotCounts(
      peerCountsByWindow: [95: 1, 96: 2, 97: 3, 98: 4, 99: 5, 100: 6], endWindowIndex: 100
    )
    XCTAssertEqual(slots, [1, 2, 3, 4, 5, 6])
  }

  func testWindowWithoutDetectionStaysAThinSlot() {
    let slots = SensingWindowBars.slotCounts(
      peerCountsByWindow: [96: 2, 98: 4], endWindowIndex: 100
    )
    XCTAssertEqual(slots, [nil, 2, nil, 4, nil, nil])
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: nil), 4)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 0), 4)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 3), 20)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 12), 38)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 13), 40)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 100), 40)
  }

  func testOnePeerStandsOutFromEmptySlotsAndOnlyTheCurrentSlotIsWhite() {
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 1), 16)
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: 2), 18)
    XCTAssertEqual(SensingWindowBars.barColor(peerCount: 1, isCurrent: false), DS.Color.textSecondaryOnInk)
    XCTAssertEqual(SensingWindowBars.barColor(peerCount: 14, isCurrent: false), DS.Color.textSecondaryOnInk)
    for empty: Int? in [nil, 0] {
      XCTAssertEqual(SensingWindowBars.barColor(peerCount: empty, isCurrent: false), DS.Color.strokeHairlineOnInk)
    }
    for count: Int? in [nil, 0, 1, 20] {
      XCTAssertEqual(SensingWindowBars.barColor(peerCount: count, isCurrent: true), DS.Color.labelOnActionPrimary)
    }
  }

  func testSeventhWindowShiftsSlotsLeftAndDropsTheOldest() {
    let counts: [Int64: Int] = [95: 1, 96: 2, 97: 3, 98: 4, 99: 5, 100: 6, 101: 7]
    XCTAssertEqual(
      SensingWindowBars.slotCounts(peerCountsByWindow: counts, endWindowIndex: 100),
      [1, 2, 3, 4, 5, 6]
    )
    XCTAssertEqual(
      SensingWindowBars.slotCounts(peerCountsByWindow: counts, endWindowIndex: 101),
      [2, 3, 4, 5, 6, 7]
    )
  }

  func testCurrentWindowWithoutDetectionIsStillTheRightmostSlotAtBaseline() {
    let slots = SensingWindowBars.slotCounts(peerCountsByWindow: [98: 4], endWindowIndex: 100)
    XCTAssertNil(slots[5])
    XCTAssertEqual(SensingWindowBars.barHeight(peerCount: slots[5]), 4)
  }

  func testDemoObservationsGrowBarsAndKeepAnEmptyCurrentWindow() {
    let now = Date(timeIntervalSince1970: 1_800_000_017)
    let end = SensingWindowTimeline.endIndex(now: now, lastObserved: 1, demoCurrent: 1, windowSeconds: 300)!
    let before = SensingWindowBars.slotCounts(peerCountsByWindow: [1: 1], endWindowIndex: end)
    let after = SensingWindowBars.slotCounts(peerCountsByWindow: [1: 3], endWindowIndex: end)
    XCTAssertGreaterThan(
      SensingWindowBars.barHeight(peerCount: after[5]), SensingWindowBars.barHeight(peerCount: before[5])
    )
    let next = SensingWindowTimeline.endIndex(now: now, lastObserved: 1, demoCurrent: 2, windowSeconds: 300)!
    let empty = SensingWindowBars.slotCounts(peerCountsByWindow: [1: 3], endWindowIndex: next)
    XCTAssertEqual(empty[4], 3)
    XCTAssertNil(empty[5])
  }

  func testDemoSeventhWindowDropsFirstWithoutChangingIndices() {
    let now = Date(timeIntervalSince1970: 1_800_000_017)
    let end = SensingWindowTimeline.endIndex(now: now, lastObserved: 6, demoCurrent: 6, windowSeconds: 300)!
    let counts: [Int64: Int] = [0: 1, 1: 2, 2: 3, 3: 4, 4: 5, 5: 6, 6: 7]
    XCTAssertEqual(
      SensingWindowBars.slotCounts(peerCountsByWindow: counts, endWindowIndex: end), [2, 3, 4, 5, 6, 7]
    )
  }

  func testLeftLabelIsTheStartOfTheOldestVisibleWindow() {
    XCTAssertEqual(
      SensingWindowBars.oldestWindowStart(endWindowIndex: 100).timeIntervalSince1970,
      95 * 300
    )
  }
}
