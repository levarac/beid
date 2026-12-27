// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// The moving picture of the opening: devices drift at the rim, and one that
/// stays is pulled onto a ring along a spiral. One that does not stay follows
/// when its ring closes, and remains hollow.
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

  /// One device on one ring. A device that stayed has one dot on every ring
  /// during which it was heard. `previous` is its filled dot one ring further
  /// in, and is nil when it did not stay there.
  struct Dot: Equatable {
    let id: String
    let ring: Int
    /// The device was heard, but not for two seconds.
    let isHollow: Bool
    let previous: Int?
    let bornAt: TimeInterval
    var angle: Double
    var radius: Double
    /// Angle relative to the turning ring, once the dot has landed.
    var seat: Double?
    var trail: [SIMD2<Double>] = []

    var position: SIMD2<Double> { SensingGravityField.position(angle, radius) }
  }

  /// One for every ten seconds that have begun, with devices or without.
  struct Ring: Equatable {
    let bornAt: TimeInterval
    /// When the first device that stayed was pulled in.
    var filledAt: TimeInterval?
    /// 1 while new devices land on it, easing to 0 when the next one opens.
    var openness = 1.0
    var phase = 0.0
  }

  static let ringDuration: TimeInterval = 10
  static let settleDuration: TimeInterval = 3
  static let innermostRing = 0.28
  static let ringSpacing = 0.102
  static let ringLimit = 5
  private static let rim = 0.96
  private static let step: TimeInterval = 1.0 / 60

  private(set) var time: TimeInterval = 0
  private(set) var drifters: [Drifter] = []
  private(set) var dots: [Dot] = []
  private(set) var rings: [Ring] = []
  /// Time for the waves around this device. It slows down with the rest.
  private(set) var waveTime: TimeInterval = 0
  private var nextDeparture: TimeInterval = 0
  private var nextHollowDeparture: TimeInterval = 0
  private var nextTrailPoint: TimeInterval = 0

  static func radius(ofRing index: Int) -> Double { innermostRing + Double(index) * ringSpacing }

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
      let isSettling = calm < 1
      openRings(isSettling: isSettling)
      // What is heard during the last three seconds no longer changes the picture.
      let cutoff = min(time, (settlesAt ?? .infinity) - Self.settleDuration)
      if !isSettling { welcome(heard, isStill: isStill) }
      pullIn(heard, cutoff: cutoff, isSettling: isSettling, isStill: isStill)
      releaseHollow(heard, cutoff: cutoff, isSettling: isSettling, isStill: isStill)
      if isStill {
        holdStill()
      } else {
        move(calm: calm, timeLeft: isSettling ? (settlesAt ?? time) - time : nil)
      }
    }
    if let settlesAt, time + Self.step > settlesAt { drifters = [] }
  }

  /// Settle a copy at Stop without waiting or opening a future ring. Stop
  /// can arrive before the first animation step of the current ring.
  mutating func settleForStop(
    at elapsed: TimeInterval, finish: TimeInterval, heard: [SensingArrival.Device], isStill: Bool
  ) {
    let ringStart = Double(SensingArrival.ring(at: max(0, elapsed))) * Self.ringDuration
    let cutoff = max(elapsed, ringStart + Self.step)
    let end = min(finish, cutoff + Self.settleDuration)
    advance(to: end, heard: heard, settlesAt: end, isStill: isStill)
  }

  /// 1 while everything moves, easing to 0 over the last three seconds.
  static func calm(at time: TimeInterval, settlesAt: TimeInterval) -> Double {
    let progress = min(1, max(0, (time - (settlesAt - settleDuration)) / settleDuration))
    return 1 - progress * progress * (3 - 2 * progress)
  }

  private mutating func openRings(isSettling: Bool) {
    let open = SensingArrival.ring(at: time)
    while !isSettling, rings.count <= open {
      rings.append(Ring(bornAt: Double(rings.count) * Self.ringDuration))
    }
    for index in rings.indices {
      let target = index == rings.count - 1 && !isSettling ? 1.0 : 0
      rings[index].openness += (target - rings[index].openness) * min(1, Self.step * 1.5)
    }
  }

  private static func closing(ofRing index: Int) -> TimeInterval {
    index < ringLimit - 1 ? Double(index + 1) * ringDuration : .infinity
  }

  private mutating func welcome(_ heard: [SensingArrival.Device], isStill: Bool) {
    for device in heard where device.firstHeard <= time {
      let isKnown = drifters.contains { $0.id == device.id } || dots.contains { $0.id == device.id }
      guard !isKnown else { continue }
      drifters.append(
        Drifter(
          id: device.id, angle: Self.noise(device.id, 0) * 2 * .pi, radius: isStill ? Self.rest(device.id) : Self.rim
        )
      )
    }
  }

  /// Two devices never set off in the same instant, and a crowd is on its way
  /// within four seconds.
  private mutating func pullIn(
    _ heard: [SensingArrival.Device], cutoff: TimeInterval, isSettling: Bool, isStill: Bool
  ) {
    for index in rings.indices {
      for device in heard {
        guard isStill || time >= nextDeparture else { return }
        guard let stayed = device.visits[index]?.stayedAt, stayed <= cutoff, stayed < Self.closing(ofRing: index),
          !hasDot(device.id, ring: index)
        else { continue }
        send(device.id, to: index, isHollow: false, isStill: isStill)
        nextDeparture = time + min(0.35, (isSettling ? 0.6 : 4) / Double(heard.count))
      }
    }
  }

  /// A device that came and went goes to the ring of its time once that ring
  /// has closed, one after another. A device that came just before the closing
  /// gets its two seconds first.
  private mutating func releaseHollow(
    _ heard: [SensingArrival.Device], cutoff: TimeInterval, isSettling: Bool, isStill: Bool
  ) {
    for index in rings.indices {
      let decided = Self.closing(ofRing: index) + SensingArrival.stayDuration
      guard isSettling || time >= decided else { return }
      for device in heard {
        guard isStill || time >= nextHollowDeparture else { return }
        guard let visit = device.visits[index], visit.heardAt <= cutoff, !hasDot(device.id, ring: index),
          visit.stayedAt.map({ $0 > min(cutoff, decided) }) ?? true
        else { continue }
        send(device.id, to: index, isHollow: true, isStill: isStill)
        nextHollowDeparture = time + min(0.7, (isSettling ? 0.6 : 4) / Double(heard.count))
      }
    }
  }

  private func hasDot(_ id: String, ring: Int) -> Bool { dots.contains { $0.ring == ring && $0.id == id } }

  private mutating func send(_ id: String, to ring: Int, isHollow: Bool, isStill: Bool) {
    let last = dots.last { $0.id == id }
    let drifter = drifters.first { $0.id == id }
    let start = last?.angle ?? drifter?.angle ?? Self.noise(id, 0) * 2 * .pi
    drifters.removeAll { $0.id == id }
    if !isHollow, rings[ring].filledAt == nil { rings[ring].filledAt = time }
    dots.append(
      Dot(
        id: id, ring: ring, isHollow: isHollow,
        previous: isHollow ? nil : dots.lastIndex { $0.id == id && !$0.isHollow && $0.ring == ring - 1 },
        bornAt: time,
        angle: isStill ? freeAngle(near: start, onRing: ring) : start,
        radius: isStill ? Self.radius(ofRing: ring) : last?.radius ?? drifter?.radius ?? Self.rim
      )
    )
  }

  /// Where a dot that cannot move afterwards has room: at `wanted`, or in the
  /// middle of the widest gap when a neighbour is too close.
  private func freeAngle(near wanted: Double, onRing ring: Int) -> Double {
    let taken = dots.filter { $0.ring == ring }.map { Self.wrapped($0.angle) }.sorted()
    let room = min(0.9, .pi / Double(taken.count + 1))
    guard taken.contains(where: { abs(Self.wrapped($0 - wanted)) < room }) else { return wanted }
    let gaps = taken.indices.map { index in
      index + 1 < taken.count ? taken[index + 1] - taken[index] : taken[0] + 2 * .pi - taken[index]
    }
    let widest = gaps.indices.max { gaps[$0] < gaps[$1] } ?? 0
    return taken[widest] + gaps[widest] / 2
  }

  /// Everything stays where it was placed. This also ends a movement that was
  /// under way when Reduce Motion was turned on.
  private mutating func holdStill() {
    for index in drifters.indices { drifters[index].radius = Self.rest(drifters[index].id) }
    for index in dots.indices {
      dots[index].radius = Self.radius(ofRing: dots[index].ring)
      dots[index].seat = Self.wrapped(dots[index].angle - rings[dots[index].ring].phase)
      dots[index].trail = []
    }
  }

  private mutating func move(calm: Double, timeLeft: TimeInterval?) {
    let dt = Self.step
    let turn = calm * dt
    waveTime += turn
    for index in rings.indices {
      rings[index].phase += Self.angularVelocity(at: Self.radius(ofRing: index)) * rings[index].openness * turn
    }
    for index in drifters.indices {
      drifters[index].radius = Self.approach(drifters[index].radius, Self.rest(drifters[index].id), dt)
      drifters[index].angle += Self.angularVelocity(at: drifters[index].radius) * turn
    }
    let leavesTrailPoint = time >= nextTrailPoint
    if leavesTrailPoint { nextTrailPoint = time + 0.04 }
    for index in dots.indices {
      moveDot(index, turn: turn, timeLeft: timeLeft)
      guard leavesTrailPoint, !dots[index].isHollow else { continue }
      dots[index].trail.append(dots[index].position)
      dots[index].trail.removeFirst(max(0, dots[index].trail.count - Int((10 * calm).rounded())))
    }
    spreadNeighbours()
  }

  private static func rest(_ id: String) -> Double { 0.755 + 0.04 * noise(id, 1) }

  private mutating func moveDot(_ index: Int, turn: Double, timeLeft: TimeInterval?) {
    let dt = Self.step
    var dot = dots[index]
    let target = Self.radius(ofRing: dot.ring)
    let phase = rings[dot.ring].phase
    dot.radius = Self.approach(dot.radius, target, dt)
    // Every dot is on its ring when the picture comes to rest.
    if let timeLeft, timeLeft < 1 { dot.radius += (target - dot.radius) * min(1, dt / max(dt, timeLeft)) }
    if var seat = dot.seat {
      // A device that stays drifts under its own dot one ring further in.
      if let previous = dot.previous {
        let offset = Self.wrapped(seat - Self.wrapped(dots[previous].angle - phase))
        seat -= timeLeft != nil ? offset * min(1, dt) : max(-0.08 * dt, min(0.08 * dt, offset))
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
    for ring in rings.indices {
      let order = dots.indices.filter { dots[$0].ring == ring && dots[$0].seat != nil }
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
      for index in order { dots[index].angle = rings[ring].phase + (dots[index].seat ?? 0) }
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
