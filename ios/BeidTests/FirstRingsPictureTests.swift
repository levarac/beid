// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import zlib
@testable import Beid

final class FirstRingsPictureTests: XCTestCase {
  private func field(still: Bool, crowded: Bool = false) -> SensingGravityField {
    var arrival = SensingArrival()
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    arrival.join(at: start)
    for second in [1, 4, 11, 21, 31, 41] {
      let time = start.addingTimeInterval(Double(second))
      for index in 0..<(crowded ? 25 : 1) {
        arrival.hear("private-device-identifier-\(index)", at: time)
      }
      if !crowded, second == 21 { arrival.hear("brief", at: time) }
    }
    var field = SensingGravityField()
    let end = crowded ? 50.0 : 30.0
    field.advance(to: end, heard: arrival.devices, settlesAt: end, isStill: still)
    return field
  }

  func testRoundTripKeepsSettledDrawingAndLinksWithAndWithoutMotion() throws {
    for still in [false, true] {
      let source = field(still: still)
      let picture = try XCTUnwrap(FirstRingsPicture(field: source))
      let restored = try XCTUnwrap(FirstRingsPicture(data: picture.data))
      XCTAssertEqual(restored, picture)
      XCTAssertEqual(restored.data, picture.data)
      XCTAssertNil(picture.data.range(of: Data("private-device-identifier".utf8)))
      XCTAssertEqual(restored.rings.count, 3)
      XCTAssertEqual(restored.dots.count, 4)
      XCTAssertEqual(restored.dots.compactMap(\.previous), [0, 1])
      XCTAssertEqual(restored.dots.filter(\.isHollow).count, 1)
      for (ring, original) in zip(restored.rings, source.rings) {
        let filled = original.filledAt.map { min(1, (source.time - $0) / 4) } ?? 0
        XCTAssertEqual(ring.opacity, 0.12 + 0.23 * filled + 0.3 * original.openness, accuracy: 0.002)
        XCTAssertEqual(ring.openness, original.openness, accuracy: 0.002)
      }
      for (dot, original) in zip(restored.dots, source.dots) {
        XCTAssertEqual(dot.position.x, original.position.x, accuracy: 0.00013)
        XCTAssertEqual(dot.position.y, original.position.y, accuracy: 0.00013)
        XCTAssertEqual(dot.isHollow, original.isHollow)
        XCTAssertEqual(dot.ring, original.ring)
        XCTAssertEqual(dot.previous, original.previous)
        XCTAssertEqual(dot.appearance, min(1, (source.time - original.bornAt) / 4), accuracy: 0.002)
      }
    }
  }

  func testCrowdFitsAllFiveRingsWithinOneKiB() throws {
    let picture = try XCTUnwrap(FirstRingsPicture(field: field(still: true, crowded: true)))
    XCTAssertEqual(picture.rings.count, 5)
    XCTAssertEqual(picture.dots.count, 120)
    XCTAssertEqual(picture.data.count, FirstRingsPicture.maximumDataSize)
    XCTAssertLessThanOrEqual(picture.data.count, 1024)
    XCTAssertEqual(FirstRingsPicture(data: picture.data), picture)
    XCTAssertNil(FirstRingsPicture(data: picture.data + Data([0])))
  }

  func testNoFieldTruncationCorruptionAndNonzeroDataIndices() throws {
    XCTAssertNil(FirstRingsPicture(field: SensingGravityField()))
    let picture = try XCTUnwrap(FirstRingsPicture(field: field(still: false)))
    let data = picture.data
    XCTAssertEqual(data.first, 1)
    let sliced = try XCTUnwrap(FirstRingsPicture(data: (Data([0]) + data).dropFirst()))
    XCTAssertEqual(sliced, picture)
    XCTAssertEqual(sliced.data.startIndex, 0)
    XCTAssertNil(FirstRingsPicture(data: data + Data([0])))
    for index in data.indices {
      XCTAssertNil(FirstRingsPicture(data: data.prefix(index)))
      var changed = data
      changed[index] ^= 1
      XCTAssertNil(FirstRingsPicture(data: changed))
    }
  }

  func testInvalidGeometryRejectedEvenWithAValidChecksum() throws {
    let encoded = try XCTUnwrap(FirstRingsPicture(field: field(still: true))).data
    // v1 header, two bytes per ring, then eight bytes per dot.
    let first = 3 + 3 * 2
    let second = first + 8
    let hollow = first + 3 * 8
    func reject(_ index: Int, _ replacement: UInt8, file: StaticString = #filePath, line: UInt = #line) {
      var body = Array(encoded.dropLast(4))
      body[index] = replacement
      let crc = UInt32(crc32(0, body, UInt32(body.count)))
      let changed = Data(body + withUnsafeBytes(of: crc.bigEndian) { Array($0) })
      XCTAssertNil(FirstRingsPicture(data: changed), "byte \(index)", file: file, line: line)
    }

    reject(0, 2) // unsupported version
    reject(1, 0)
    reject(1, 6)
    reject(2, 121)
    reject(3, 255) // impossible opacity
    reject(first, 3) // missing ring
    reject(first + 1, 2) // unknown hollow flag
    reject(first + 2, 0) // self link
    reject(first + 2, 1) // forward link
    reject(first + 4, 127) // off-ring position
    reject(second + 1, 1) // linked hollow
    reject(second + 2, 99)
    reject(second + 8 + 2, 0) // skips a ring
    reject(hollow + 2, 1)
  }
}
