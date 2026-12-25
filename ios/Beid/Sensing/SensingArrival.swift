// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// The first minute of a session, as the Sensing screen presents it.
///
/// Display only. Reaching `finished` stops nothing: the radio, the signing
/// windows and the submission queue do not read this type. It keeps which
/// devices were heard only to draw them, and gives no count, because a device
/// cannot know whether the others heard it.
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

  /// A device as the opening draws it. Times are seconds since joining.
  struct Device: Equatable {
    let id: String
    let firstHeard: TimeInterval
    /// Set once the device was heard again two seconds or more later.
    fileprivate(set) var stayedSince: TimeInterval?
    /// For every ten seconds in which it was heard, the first time in them.
    fileprivate(set) var slots: [Int: TimeInterval]
  }

  /// The most devices the opening draws. More would touch on the inner ring.
  static let deviceLimit = 24

  static func ringSlot(at seconds: TimeInterval) -> Int {
    Int(seconds / SensingGravityField.ringDuration)
  }

  private(set) var devices: [Device] = []

  /// The picture stands still once the opening has finished.
  mutating func hear(_ id: String, at now: Date) {
    guard let joinedAt, !isFinished else { return }
    let seconds = max(0, now.timeIntervalSince(joinedAt))
    let slot = Self.ringSlot(at: seconds)
    guard let index = devices.firstIndex(where: { $0.id == id }) else {
      guard devices.count < Self.deviceLimit else { return }
      devices.append(Device(id: id, firstHeard: seconds, slots: [slot: seconds]))
      return
    }
    if devices[index].stayedSince == nil, seconds - devices[index].firstHeard >= 2 {
      devices[index].stayedSince = seconds
    }
    if devices[index].slots[slot] == nil { devices[index].slots[slot] = seconds }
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
