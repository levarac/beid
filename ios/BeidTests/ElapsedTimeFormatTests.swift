// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class ElapsedTimeFormatTests: XCTestCase {
  func testMinutesSecondsFormatting() {
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(0), "0:00")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(59), "0:59")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(60), "1:00")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(3599), "59:59")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(3600), "1:00:00")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(3601), "1:00:01")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(95_126), "26:25:26")
    XCTAssertEqual(ElapsedTimeFormat.minutesSeconds(-5), "0:00")
  }

  func testDatesAppearAtBothEndsOnlyAcrossLocalMidnight() {
    let midnight = Calendar.current.startOfDay(for: Date(timeIntervalSince1970: 1_800_000_000))
    let earlier = midnight.addingTimeInterval(-60)
    let later = midnight.addingTimeInterval(60)
    XCTAssertEqual(
      ElapsedTimeFormat.range(from: earlier, to: midnight),
      earlier.formatted(date: .abbreviated, time: .shortened) + " – " + midnight.formatted(date: .abbreviated, time: .shortened)
    )
    XCTAssertEqual(
      ElapsedTimeFormat.range(from: midnight, to: later),
      midnight.formatted(date: .omitted, time: .shortened) + " – " + later.formatted(date: .omitted, time: .shortened)
    )
  }
}
