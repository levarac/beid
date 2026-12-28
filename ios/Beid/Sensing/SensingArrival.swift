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
    /// A local ordinal assigned by the coordinator.
    let id: String
    /// Pick geometry once on first hearing. Replaying this opening needs
    /// neither an identifier from the radio nor a seed for another drawing.
    let initialAngle = Double.random(in: 0..<(2 * Double.pi))
    let restingRadius = Double.random(in: 0.755..<0.795)
    let firstHeard: TimeInterval
    /// One entry for every ring during which it was heard.
    fileprivate(set) var visits: [Int: Visit]
    fileprivate var presentSince: TimeInterval
    fileprivate var lastHeard: TimeInterval
  }

  struct Visit: Equatable {
    let heardAt: TimeInterval
    /// When the device had been heard for two seconds. This can be after the
    /// ring has closed, for a device that came just before that.
    fileprivate(set) var stayedAt: TimeInterval?
  }

  /// The most devices the opening draws. More would touch on the inner ring.
  static let deviceLimit = 24
  static let stayDuration: TimeInterval = 2
  /// A device that was not heard for this long has to stay again.
  static let longestPause: TimeInterval = 15

  /// The last ring stays open, so it takes everything after it as well.
  static func ring(at seconds: TimeInterval) -> Int {
    min(SensingGravityField.ringLimit - 1, Int(seconds / SensingGravityField.ringDuration))
  }

  private(set) var devices: [Device] = []

  /// The picture stands still once the opening has finished.
  mutating func hear(_ id: String, at now: Date) {
    guard let joinedAt, !isFinished else { return }
    let seconds = max(0, now.timeIntervalSince(joinedAt))
    let ring = Self.ring(at: seconds)
    guard let index = devices.firstIndex(where: { $0.id == id }) else {
      guard devices.count < Self.deviceLimit else { return }
      devices.append(
        Device(
          id: id, firstHeard: seconds, visits: [ring: Visit(heardAt: seconds)], presentSince: seconds,
          lastHeard: seconds
        )
      )
      return
    }
    var device = devices[index]
    if seconds - device.lastHeard > Self.longestPause { device.presentSince = seconds }
    device.lastHeard = seconds
    if device.visits[ring] == nil { device.visits[ring] = Visit(heardAt: seconds) }
    if seconds - device.presentSince >= Self.stayDuration {
      for visited in Self.ring(at: device.presentSince)...ring where device.visits[visited]?.stayedAt == nil {
        device.visits[visited]?.stayedAt = seconds
      }
    }
    devices[index] = device
  }

  private(set) var joinedAt: Date?
  private(set) var recordCreatedAt: Date?
  /// Latched, so a clock that moves back cannot reopen the opening.
  private(set) var isFinished = false
  /// The person pressed Keep sensing. The screen shows the live details from then on.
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
