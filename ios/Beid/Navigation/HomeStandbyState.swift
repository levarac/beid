// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation

/// A visible, uninterrupted interval with nothing to join, measured by uptime.
/// Only a joinable candidate ends it: a nearby event whose JOIN control is
/// disabled (for example an expired registration) does not.
///
/// `BeidSharedKit.event` decides when the interval starts, continues or resets
/// and which code action to show. This type owns the clock readings only.
struct HomeStandbyState: Equatable {
  private(set) var listeningStartedAt: TimeInterval?

  mutating func update(isEnabled: Bool, hasJoinableCandidates: Bool, now: TimeInterval) {
    let action = BeidSharedKit.event.homeStandbyIntervalAction(
      isListening: listeningStartedAt != nil,
      isEnabled: isEnabled,
      hasJoinableCandidates: hasJoinableCandidates
    )
    // Swift Export represents the Kotlin enum as a class of static members.
    if action == .START {
      listeningStartedAt = now
    } else if action == .RESET {
      listeningStartedAt = nil
    }
  }

  func elapsed(at now: TimeInterval) -> TimeInterval {
    guard let listeningStartedAt else { return 0 }
    return max(0, now - listeningStartedAt)
  }

  func codeEntryStyle(at now: TimeInterval) -> BeidSharedKit.event.HomeStandbyCodeEntryStyle {
    BeidSharedKit.event.homeStandbyCodeEntryStyle(
      isListening: listeningStartedAt != nil,
      elapsedSeconds: elapsed(at: now)
    )
  }
}

enum HomeTab: Hashable {
  case now
  case records
}

/// Display metadata retained from an eligible event, never join authority.
struct HomeEventRegistration {
  let name: String
  let startsAt: Date
  let endsAt: Date
}
