// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import zlib

/// A local drawing of a settled opening. Lines refer to earlier marks in this
/// picture only. No device key, random seed, clock, or sensing samples survive.
struct FirstRingsPicture: Equatable, Sendable {
  struct Ring: Equatable, Sendable {
    let opacity: Double
    let openness: Double
  }

  struct Dot: Equatable, Sendable {
    let ring: Int
    let isHollow: Bool
    let previous: Int?
    let appearance: Double
    let position: SIMD2<Double>
  }

  let rings: [Ring]
  let dots: [Dot]
  let data: Data

  // Version 1 fixes the field's original limits independently of future changes
  // to the animation. A header of three bytes (version, rings, dots), two bytes
  // per ring, eight per dot, then a big-endian CRC32 of all preceding bytes.
  private static let ringLimit = 5
  private static let dotsPerRing = 24
  private static let dotSize = 8
  private static let scale = 4096.0
  static let maximumDataSize = 3 + 2 * ringLimit + dotSize * ringLimit * dotsPerRing + 4

  /// Quantize once, so the view before and after a restart uses identical data.
  init?(field: SensingGravityField) {
    guard (1...Self.ringLimit).contains(field.rings.count),
          (1...Self.ringLimit * Self.dotsPerRing).contains(field.dots.count),
          field.drifters.isEmpty, field.time.isFinite else { return nil }
    func appearance(_ birth: TimeInterval) -> Double {
      min(1, max(0, (field.time - birth) / 4))
    }
    func fraction(_ value: Double) -> UInt8 { UInt8((value * 255).rounded()) }

    var bytes: [UInt8] = [1, UInt8(field.rings.count), UInt8(field.dots.count)]
    for ring in field.rings {
      guard (0...1).contains(ring.openness) else { return nil }
      let opacity = 0.12 + 0.23 * (ring.filledAt.map(appearance) ?? 0) + 0.3 * ring.openness
      bytes += [fraction(opacity * min(1, max(0, field.time - ring.bornAt))), fraction(ring.openness)]
    }
    for dot in field.dots {
      guard field.rings.indices.contains(dot.ring), dot.trail.isEmpty,
            let previous = UInt8(exactly: dot.previous ?? 255) else { return nil }
      bytes += [UInt8(dot.ring), dot.isHollow ? 1 : 0, previous, fraction(appearance(dot.bornAt))]
      let point = dot.position
      for coordinate in [point.x, point.y] {
        guard let value = Int16(exactly: (coordinate * Self.scale).rounded()) else { return nil }
        bytes += withUnsafeBytes(of: value.bigEndian) { Array($0) }
      }
    }
    let checksum = Self.checksum(bytes)
    self.init(data: Data(bytes + checksum))
  }

  /// Verify the complete shape and links before any renderer can index them.
  init?(data: Data) {
    guard (7...Self.maximumDataSize).contains(data.count) else { return nil }
    let bytes = Array(data.dropLast(4))
    let ringCount = Int(bytes[1])
    let dotCount = Int(bytes[2])
    let firstDot = 3 + 2 * ringCount
    guard bytes[0] == 1, (1...Self.ringLimit).contains(ringCount),
          (1...ringCount * Self.dotsPerRing).contains(dotCount),
          bytes.count == firstDot + Self.dotSize * dotCount,
          data.suffix(4).elementsEqual(Self.checksum(bytes)) else { return nil }

    func fraction(_ index: Int) -> Double { Double(bytes[index]) / 255 }
    func coordinate(_ index: Int) -> Double {
      let bits = UInt16(bytes[index]) << 8 | UInt16(bytes[index + 1])
      return Double(Int16(bitPattern: bits)) / Self.scale
    }

    var rings: [Ring] = []
    for index in stride(from: 3, to: firstDot, by: 2) {
      let ring = Ring(opacity: fraction(index), openness: fraction(index + 1))
      guard ring.opacity <= 0.35 + 0.3 * ring.openness + 1.0 / 255 else { return nil }
      rings.append(ring)
    }
    var dots: [Dot] = []
    var counts = Array(repeating: 0, count: ringCount)
    var linked = Set<Int>()
    for index in stride(from: firstDot, to: bytes.count, by: Self.dotSize) {
      let ring = Int(bytes[index])
      guard rings.indices.contains(ring), counts[ring] < Self.dotsPerRing, bytes[index + 1] <= 1 else { return nil }
      counts[ring] += 1
      let isHollow = bytes[index + 1] == 1
      let previous = bytes[index + 2] == 255 ? nil : Int(bytes[index + 2])
      if let previous {
        guard !isHollow, dots.indices.contains(previous), !dots[previous].isHollow,
              dots[previous].ring == ring - 1, linked.insert(previous).inserted else { return nil }
      }
      let point = SIMD2(coordinate(index + 4), coordinate(index + 6))
      guard abs(hypot(point.x, point.y) - SensingGravityField.radius(ofRing: ring)) <= 0.001 else { return nil }
      dots.append(Dot(
        ring: ring, isHollow: isHollow, previous: previous, appearance: fraction(index + 3), position: point
      ))
    }
    self.rings = rings
    self.dots = dots
    // A store may pass a slice after its private header. Rebase the public bytes.
    self.data = Data(data)
  }

  private static func checksum(_ bytes: [UInt8]) -> [UInt8] {
    let crc = UInt32(crc32(0, bytes, UInt32(bytes.count)))
    return withUnsafeBytes(of: crc.bigEndian) { Array($0) }
  }
}
