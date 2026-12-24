// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation

enum ElapsedTimeFormat {
  static func minutesSeconds(_ seconds: TimeInterval) -> String {
    let elapsed = max(0, Int(seconds))
    if BeidSharedKit.sensing.elapsedShowsHours(seconds: Int64(elapsed)) {
      return String(format: "%d:%02d:%02d", elapsed / 3600, elapsed / 60 % 60, elapsed % 60)
    }
    return "\(elapsed / 60):\(String(format: "%02d", elapsed % 60))"
  }

  static func range(from start: Date, to end: Date) -> String {
    let calendar = Calendar.current
    let withDates = BeidSharedKit.sensing.recordingShowsDates(
      firstDay: calendar.startOfDay(for: start).timeIntervalSince1970,
      lastDay: calendar.startOfDay(for: end).timeIntervalSince1970
    )
    let date: Date.FormatStyle.DateStyle = withDates ? .abbreviated : .omitted
    return start.formatted(date: date, time: .shortened) + " – " + end.formatted(date: date, time: .shortened)
  }
}
