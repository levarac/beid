// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// The first minute of a session, as the Sensing screen presents it.
///
/// Display only. Reaching `finished` stops nothing: the radio, the signing
/// windows and the submission queue do not read this type. It never counts
/// devices, because a device cannot know whether the others heard it.
struct SensingArrival: Equatable {
  enum Stage: Equatable {
    /// Joined, no Record yet.
    case looking
    /// Joined for a while and still no Record.
    case nobodyYet
    /// The session's Record is stored.
    case recordCreated
    /// The Record is stored and the opening is over.
    case finished
  }

  private(set) var joinedAt: Date?
  private(set) var recordCreatedAt: Date?
  /// Latched, so a clock that moves back cannot reopen the opening.
  private(set) var isFinished = false
  /// The person pressed Done. The screen shows the live details from then on.
  private(set) var isAcknowledged = false

  mutating func join(at now: Date) {
    guard joinedAt == nil else { return }
    joinedAt = now
  }

  mutating func createRecord(at now: Date) {
    guard joinedAt != nil, recordCreatedAt == nil else { return }
    recordCreatedAt = now
  }

  /// The earliest moment the opening may end, or nil before a Record exists.
  var finishDate: Date? {
    guard let joinedAt, let recordCreatedAt else { return nil }
    return max(
      joinedAt.addingTimeInterval(BeidConfig.sensingFinishAfterJoin),
      recordCreatedAt.addingTimeInterval(BeidConfig.sensingFinishAfterRecord)
    )
  }

  /// A Record that is not stored on this device never finishes the opening.
  mutating func finishIfDue(at now: Date, recordIsStored: Bool) {
    guard recordIsStored, let finishDate, now >= finishDate else { return }
    isFinished = true
  }

  mutating func acknowledge() {
    guard isFinished else { return }
    isAcknowledged = true
  }

  func stage(at now: Date, recordIsStored: Bool) -> Stage {
    if isFinished { return .finished }
    if recordIsStored { return .recordCreated }
    // A Record that could not be stored means that a device was heard.
    guard let joinedAt, recordCreatedAt == nil,
      now.timeIntervalSince(joinedAt) >= BeidConfig.sensingNobodyYetAfterJoin
    else { return .looking }
    return .nobodyYet
  }
}
