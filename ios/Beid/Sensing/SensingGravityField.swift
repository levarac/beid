// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// The moving picture of the opening: devices drift at the rim, and one that
/// stays is pulled onto a ring along a spiral.
///
/// Display only. Lengths are fractions of the field's radius and times are
/// seconds since joining. The same detections always give the same picture, so
/// a person who leaves the screen and returns finds it as it would have been.
struct SensingGravityField {
  /// A device at the rim that has not stayed yet. Drawn hollow.
  struct Drifter: Equatable {
    let id: String
    var angle: Double
    var radius: Double
  }

  /// One device on one ring. The same device has one dot on every ring in
  /// which it was heard, and `previous` is its dot one ring further in.
  struct Dot: Equatable {
    let id: String
    let slot: Int
    let previous: Int?
    let bornAt: TimeInterval
    var angle: Double
    var radius: Double
    /// Angle relative to the turning ring, once the dot has landed.
    var seat: Double?
    var trail: [SIMD2<Double>] = []

    var position: SIMD2<Double> { SensingGravityField.position(angle, radius) }
  }

  struct Ring: Equatable {
    let slot: Int
    let bornAt: TimeInterval
    var phase = 0.0
  }

  static let ringDuration: TimeInterval = 10
  static let settleDuration: TimeInterval = 3
  static let innermostRing = 0.30
  static let ringSpacing = 0.155
  static let ringLimit = 5
  private static let rim = 0.96
  private static let step: TimeInterval = 1.0 / 60
  /// Two devices never set off in the same instant, and a crowd is on its way
  /// within four seconds.
  private static func gapBetweenDepartures(_ devices: Int) -> TimeInterval {
    min(0.35, 4 / Double(max(1, devices)))
  }

  private(set) var time: TimeInterval = 0
  private(set) var drifters: [Drifter] = []
  private(set) var dots: [Dot] = []
  private(set) var rings: [Ring] = []
  private var nextDeparture: TimeInterval = 0
  private var nextTrailPoint: TimeInterval = 0

  static func radius(ofRing index: Int) -> Double {
    innermostRing + Double(min(index, ringLimit - 1)) * ringSpacing
  }

  static func position(_ angle: Double, _ radius: Double) -> SIMD2<Double> {
    SIMD2(cos(angle), sin(angle)) * radius
  }

  /// One velocity field for everything: slow at the rim, fast near the centre.
  static func angularVelocity(at radius: Double) -> Double {
    1.2 * pow(innermostRing / max(radius, 0.04), 2)
  }

  /// `settlesAt` is when the picture has to be at rest, or nil while that is
  /// unknown. With `isStill` nothing travels: a dot appears where it belongs.
  mutating func advance(
    to target: TimeInterval, heard: [SensingArrival.Device], settlesAt: TimeInterval?, isStill: Bool
  ) {
    let end = min(target, settlesAt ?? .infinity)
    // Nothing older than a minute can still be on its way.
    if end - time > 60 { time = end - 60 }
    while time + Self.step <= end {
      time += Self.step
      let calm = settlesAt.map { Self.calm(at: time, settlesAt: $0) } ?? 1
      admit(heard, isSettling: calm < 1, isStill: isStill)
      move(calm: calm, isSettling: calm < 1, isStill: isStill)
    }
    if let settlesAt, time + Self.step > settlesAt { drifters = [] }
  }

  /// 1 while everything moves, easing to 0 over the last three seconds.
  static func calm(at time: TimeInterval, settlesAt: TimeInterval) -> Double {
    let progress = min(1, max(0, (time - (settlesAt - settleDuration)) / settleDuration))
    return 1 - progress * progress * (3 - 2 * progress)
  }

  private mutating func admit(_ heard: [SensingArrival.Device], isSettling: Bool, isStill: Bool) {
    for device in heard where device.firstHeard <= time {
      let isKnown = dots.contains { $0.id == device.id } || drifters.contains { $0.id == device.id }
      if !isKnown {
        drifters.append(Drifter(id: device.id, angle: Self.noise(device.id, 0) * 2 * .pi, radius: Self.rim))
      }
    }
    guard !isSettling else { return }
    for device in heard {
      guard let stayed = device.stayedSince, stayed <= time else { continue }
      let firstSlot = SensingArrival.ringSlot(at: stayed)
      for (slot, heardAt) in device.slots.sorted(by: { $0.key < $1.key })
      where slot >= firstSlot && max(heardAt, slot == firstSlot ? stayed : 0) <= time {
        guard isStill || time >= nextDeparture else { return }
        guard !dots.contains(where: { $0.id == device.id && $0.slot == slot }) else { continue }
        guard rings.contains(where: { $0.slot == slot }) || rings.count < Self.ringLimit else { continue }
        send(device.id, to: slot, isStill: isStill)
        nextDeparture = time + Self.gapBetweenDepartures(heard.count)
      }
    }
  }

  private mutating func send(_ id: String, to slot: Int, isStill: Bool) {
    if !rings.contains(where: { $0.slot == slot }) {
      rings.append(Ring(slot: slot, bornAt: time))
      rings.sort { $0.slot < $1.slot }
    }
    let previous = dots.lastIndex { $0.id == id }
    let drifter = drifters.first { $0.id == id }
    drifters.removeAll { $0.id == id }
    var dot = Dot(
      id: id, slot: slot, previous: previous, bornAt: time,
      angle: previous.map { dots[$0].angle } ?? drifter?.angle ?? Self.noise(id, 0) * 2 * .pi,
      radius: previous.map { dots[$0].radius } ?? drifter?.radius ?? Self.rim
    )
    if isStill { dot.radius = radius(ofSlot: slot) }
    dots.append(dot)
  }

  private func radius(ofSlot slot: Int) -> Double {
    Self.radius(ofRing: rings.firstIndex { $0.slot == slot } ?? 0)
  }

  private mutating func move(calm: Double, isSettling: Bool, isStill: Bool) {
    let dt = Self.step
    let turn = isStill ? 0 : calm * dt
    for index in rings.indices {
      rings[index].phase += Self.angularVelocity(at: Self.radius(ofRing: index)) * turn
    }
    for index in drifters.indices {
      let rest = 0.80 + 0.07 * Self.noise(drifters[index].id, 1)
      drifters[index].radius = Self.approach(drifters[index].radius, rest, dt)
      drifters[index].angle += Self.angularVelocity(at: drifters[index].radius) * turn
    }
    let leavesTrailPoint = !isStill && time >= nextTrailPoint
    if leavesTrailPoint { nextTrailPoint = time + 0.04 }
    for index in dots.indices {
      moveDot(index, turn: turn, isSettling: isSettling)
      guard leavesTrailPoint else { continue }
      dots[index].trail.append(dots[index].position)
      dots[index].trail.removeFirst(max(0, dots[index].trail.count - Int((10 * calm).rounded())))
    }
    spreadNeighbours()
  }

  private mutating func moveDot(_ index: Int, turn: Double, isSettling: Bool) {
    let dt = Self.step
    var dot = dots[index]
    let target = radius(ofSlot: dot.slot)
    let phase = rings.first { $0.slot == dot.slot }?.phase ?? 0
    dot.radius = Self.approach(dot.radius, target, dt)
    if var seat = dot.seat {
      // A device that stays drifts under its own dot one ring further in.
      if let previous = dot.previous {
        let offset = Self.wrapped(seat - Self.wrapped(dots[previous].angle - phase))
        seat -= isSettling ? offset * min(1, dt) : max(-0.08 * dt, min(0.08 * dt, offset))
      }
      dot.seat = seat
      dot.angle = phase + seat
    } else {
      // Free fall. It lands where it lands.
      dot.angle += Self.angularVelocity(at: dot.radius) * turn
      if abs(dot.radius - target) < 0.008 { dot.seat = Self.wrapped(dot.angle - phase) }
    }
    dots[index] = dot
  }

  /// Dots that share a ring and sit too close ease apart.
  private mutating func spreadNeighbours() {
    for ring in rings {
      let order = dots.indices.filter { dots[$0].slot == ring.slot && dots[$0].seat != nil }
        .sorted { Self.wrapped(dots[$0].seat ?? 0) < Self.wrapped(dots[$1].seat ?? 0) }
      guard order.count > 1 else { continue }
      let smallestGap = min(0.9, 2 * .pi / Double(order.count))
      for position in order.indices {
        let one = order[position]
        let next = order[(position + 1) % order.count]
        var gap = Self.wrapped((dots[next].seat ?? 0) - (dots[one].seat ?? 0))
        if gap < 0 { gap += 2 * .pi }
        guard gap < smallestGap else { continue }
        let push = min(0.12, 1.5 * (smallestGap - gap)) * Self.step
        dots[one].seat? -= push
        dots[next].seat? += push
      }
      for index in order { dots[index].angle = ring.phase + (dots[index].seat ?? 0) }
    }
  }

  /// The way inwards is never faster than the way around, so a device cannot
  /// drop straight to the centre.
  private static func approach(_ radius: Double, _ target: Double, _ dt: TimeInterval) -> Double {
    let limit = 0.9 * angularVelocity(at: radius) * radius * dt
    let wanted = (target - radius) * min(1, dt * 2.5)
    return radius + max(-limit, min(limit, wanted))
  }

  private static func wrapped(_ angle: Double) -> Double { atan2(sin(angle), cos(angle)) }

  /// The same number between 0 and 1 for the same device.
  private static func noise(_ id: String, _ salt: UInt64) -> Double {
    let hash = (SensingRadarProjection.stablePeerHash(id) ^ (salt &* 0x9e3779b97f4a7c15)) &* 0xff51afd7ed558ccd
    return Double((hash ^ (hash >> 33)) % 10_007) / 10_007
  }
}
