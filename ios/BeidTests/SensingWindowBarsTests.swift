// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI
import XCTest
@testable import Beid

final class SensingWindowBarsTests: XCTestCase {
  private func chart(_ counts: [Int64: Int], end: Int64?) -> SensingWindowBars {
    // A saved window can have an explicit zero count as well as be absent.
    let total = counts.values.reduce(0, +)
    let rows = counts.sorted { $0.key < $1.key }.map { index, count in
      "window\t\(index)\t\(count)\t\(count)\t0\t0\n"
    }
    let snapshot = """
      beid-session-aggregate-snapshot\t1
      device-count\t0
      observation-count\t\(total)
      observations-without-display-id-count\t\(total)
      mutual-device-count\t0
      mutual-observation-count\t0
      mutual-observations-without-display-id-count\t0
      windows\t\(counts.count)
      \(rows.joined())bands\t0
      end

      """
    let result = BeidSharedKit.aggregation.decodeSessionAggregateSnapshot(encoded: snapshot)
    XCTAssertTrue(result.isSuccess)
    return SensingWindowBars(aggregate: result.aggregate, demoCurrentWindowIndex: end)
  }

  private func bar(_ count: Int?, current: Bool = false) -> BeidSharedKit.sensing.SessionWindowBar {
    let bars = chart(count.map { [100: $0] } ?? [:], end: current ? 100 : 101).bars
    let bar = bars.barAt(index: current ? 5 : 4)!
    XCTAssertEqual(bar.peerCount.map { Int($0) }, count)
    return bar
  }

  private func color(_ count: Int?, current: Bool) -> Color {
    SensingWindowBars.barColor(bar(count, current: current).tone)
  }

  func testSixSlotsEndAtTheCurrentWallClockWindow() {
    let now = Date(timeIntervalSince1970: 300 * 100 + 17)
    XCTAssertEqual(SensingWindowBars.endWindowIndex(now: now, lastObservedWindowIndex: 7), 100)
    XCTAssertEqual(SensingWindowBars.endWindowIndex(now: nil, lastObservedWindowIndex: 7), 7)
    XCTAssertNil(SensingWindowBars.endWindowIndex(now: nil, lastObservedWindowIndex: nil))

    let slots = chart([95: 1, 96: 2, 97: 3, 98: 4, 99: 5, 100: 6], end: 100).slotPeerCounts
    XCTAssertEqual(slots, [1, 2, 3, 4, 5, 6])
  }

  func testWindowWithoutDetectionStaysAThinSlot() {
    let slots = chart([96: 2, 98: 4], end: 100).slotPeerCounts
    XCTAssertEqual(slots, [nil, 2, nil, 4, nil, nil])
    XCTAssertEqual(bar(nil).height, 4)
    XCTAssertEqual(bar(0).height, 4)
    XCTAssertEqual(bar(3).height, 20)
    XCTAssertEqual(bar(12).height, 38)
    XCTAssertEqual(bar(13).height, 40)
    XCTAssertEqual(bar(100).height, 40)
  }

  func testOnePeerStandsOutFromEmptySlotsAndOnlyTheCurrentSlotIsWhite() {
    XCTAssertEqual(bar(1).height, 16)
    XCTAssertEqual(bar(2).height, 18)
    XCTAssertEqual(color(1, current: false), DS.Color.textSecondaryOnInk)
    XCTAssertEqual(color(14, current: false), DS.Color.textSecondaryOnInk)
    for empty: Int? in [nil, 0] {
      XCTAssertEqual(color(empty, current: false), DS.Color.strokeHairlineOnInk)
    }
    for count: Int? in [nil, 0, 1, 20] {
      XCTAssertEqual(color(count, current: true), DS.Color.labelOnActionPrimary)
    }
  }

  func testSeventhWindowShiftsSlotsLeftAndDropsTheOldest() {
    let counts: [Int64: Int] = [95: 1, 96: 2, 97: 3, 98: 4, 99: 5, 100: 6, 101: 7]
    XCTAssertEqual(
      chart(counts, end: 100).slotPeerCounts,
      [1, 2, 3, 4, 5, 6]
    )
    XCTAssertEqual(
      chart(counts, end: 101).slotPeerCounts,
      [2, 3, 4, 5, 6, 7]
    )
  }

  func testCurrentWindowWithoutDetectionIsStillTheRightmostSlotAtBaseline() {
    let slots = chart([98: 4], end: 100).slotPeerCounts
    XCTAssertNil(slots[5])
    XCTAssertEqual(bar(slots[5]).height, 4)
  }

  func testDemoObservationsGrowBarsAndKeepAnEmptyCurrentWindow() {
    let now = Date(timeIntervalSince1970: 1_800_000_017)
    let end = SensingWindowTimeline.endIndex(now: now, lastObserved: 1, demoCurrent: 1, windowSeconds: 300)!
    let before = chart([1: 1], end: end).slotPeerCounts
    let after = chart([1: 3], end: end).slotPeerCounts
    XCTAssertGreaterThan(
      bar(after[5]).height, bar(before[5]).height
    )
    let next = SensingWindowTimeline.endIndex(now: now, lastObserved: 1, demoCurrent: 2, windowSeconds: 300)!
    let empty = chart([1: 3], end: next).slotPeerCounts
    XCTAssertEqual(empty[4], 3)
    XCTAssertNil(empty[5])
  }

  func testDemoSeventhWindowDropsFirstWithoutChangingIndices() {
    let now = Date(timeIntervalSince1970: 1_800_000_017)
    let end = SensingWindowTimeline.endIndex(now: now, lastObserved: 6, demoCurrent: 6, windowSeconds: 300)!
    let counts: [Int64: Int] = [0: 1, 1: 2, 2: 3, 3: 4, 4: 5, 5: 6, 6: 7]
    XCTAssertEqual(
      chart(counts, end: end).slotPeerCounts, [2, 3, 4, 5, 6, 7]
    )
  }

  func testVoiceOverReadsOneNumberPerWindowOfTheSession() {
    func summary(
      _ slots: [Int?], first: Int64?, ended: Bool = false, from: String? = nil, to: String? = nil
    ) -> String? {
      var counts: [Int64: Int] = [:]
      if let first { counts[first] = 1 }
      for (offset, count) in slots.enumerated() {
        counts[95 + Int64(offset)] = count
      }
      return SensingWindowBars.accessibilitySummary(
        bars: chart(counts, end: 100).bars, endsSession: ended, startTime: from, endTime: to
      )
    }
    XCTAssertEqual(
      summary([1, 2, 3, 4, 5, 6], first: 90, from: "10:05 AM"),
      "Devices heard in each five-minute interval, oldest first: 1, 2, 3, 4, 5, 6. "
        + "The last number is the current interval. The chart starts at 10:05 AM."
    )
    // Three slots from before the session are left out. A silent window and
    // the current one are read as zero.
    XCTAssertEqual(
      summary([nil, nil, nil, 4, nil, nil], first: 98),
      "Devices heard in each five-minute interval, oldest first: 4, 0, 0. The last number is the current interval."
    )
    XCTAssertEqual(
      summary([nil, nil, nil, nil, 2, 3], first: 99, ended: true, from: "10:05 AM", to: "10:30 AM"),
      "Devices heard in each five-minute interval, oldest first: 2, 3. "
        + "The last number is the last interval of the session. "
        + "The chart starts at 10:05 AM. The chart ends at 10:30 AM."
    )
    XCTAssertNil(summary([nil, nil, nil, nil, nil, nil], first: nil))
  }

  func testSealedBarsUseTheLastObservationAndNeedAnAnchorForWhite() {
    let sealed = chart([97: 2, 100: 1], end: nil)
    XCTAssertEqual(sealed.slotPeerCounts, [nil, nil, 2, nil, nil, 1])
    XCTAssertEqual(sealed.bars.barAt(index: 5)?.tone, .CURRENT)
    let empty = chart([:], end: nil).bars
    XCTAssertNil(empty.oldestWindowStart)
    XCTAssertEqual(empty.barAt(index: 5)?.tone, .EMPTY)
  }

  func testLeftLabelIsTheStartOfTheOldestVisibleWindow() {
    XCTAssertEqual(
      chart([:], end: 100).bars.oldestWindowStart,
      95 * 300
    )
  }
}
