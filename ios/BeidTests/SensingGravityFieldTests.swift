// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class SensingGravityFieldTests: XCTestCase {
  private let start = Date(timeIntervalSince1970: 1_800_000_000)

  func testADeviceIsPulledInOnlyAfterTwoSeconds() {
    let once = arrival(hearing: ["a": [1]])
    XCTAssertEqual(picture(of: once, at: 9).drifters.map(\.id), ["a"])
    XCTAssertTrue(picture(of: once, at: 9).dots.isEmpty)

    let stays = arrival(hearing: ["a": [1, 2, 3]])
    XCTAssertTrue(picture(of: stays, at: 2.9).dots.isEmpty)
    let pulled = picture(of: stays, at: 3.1)
    XCTAssertEqual(pulled.dots.map(\.id), ["a"])
    XCTAssertTrue(pulled.drifters.isEmpty)
  }

  func testItTravelsAroundTheCentreAndNotStraightIn() {
    let heard = arrival(hearing: ["a": [0, 2]])
    var field = SensingGravityField()
    field.advance(to: 2.1, heard: heard.devices, settlesAt: nil, isStill: false)
    var last = field.dots[0]
    for tick in 1...300 {
      field.advance(to: 2.1 + Double(tick) / 60, heard: heard.devices, settlesAt: nil, isStill: false)
      let dot = field.dots[0]
      let inwards = last.radius - dot.radius
      let around = atan2(sin(dot.angle - last.angle), cos(dot.angle - last.angle)) * last.radius
      XCTAssertGreaterThanOrEqual(inwards, -0.0001)
      XCTAssertLessThanOrEqual(inwards, around + 0.0001, "tick \(tick)")
      last = dot
    }
    XCTAssertEqual(last.radius, 0.28, accuracy: 0.01)
  }

  func testThirtySecondsGiveThreeRingsAndOneLineOfDots() {
    let field = picture(of: arrival(hearing: ["a": every(1...29)]), at: 30, settlesAt: 30)
    XCTAssertEqual(field.rings.map(\.bornAt), [0, 10, 20])
    XCTAssertEqual(field.dots.map(\.ring), [0, 1, 2])
    XCTAssertEqual(field.dots.map(\.previous), [nil, 0, 1])
    for (dot, radius) in zip(field.dots, [0.28, 0.382, 0.484]) {
      XCTAssertEqual(dot.radius, radius, accuracy: 0.01)
    }
  }

  func testNoLineCrossesARingOnWhichTheDeviceDidNotStay() {
    let field = picture(of: arrival(hearing: ["a": [5, 8, 21, 23]]), at: 30, settlesAt: 30)
    XCTAssertEqual(field.dots.map(\.ring), [0, 2])
    XCTAssertEqual(field.dots.map(\.isHollow), [false, false])
    XCTAssertEqual(field.dots.map(\.previous), [nil, nil])
  }

  func testARingIsFilledOnlyByADeviceThatStayed() {
    let empty = picture(of: arrival(hearing: [:]), at: 60)
    XCTAssertEqual(empty.rings.count, 5)
    XCTAssertTrue(empty.rings.allSatisfy { $0.filledAt == nil })
    let field = picture(of: arrival(hearing: ["a": [1, 4], "b": [12]]), at: 25)
    XCTAssertEqual(field.rings.map { $0.filledAt != nil }, [true, false, false])
  }

  func testADeviceThatDidNotStayFollowsWhenItsRingCloses() {
    let heard = arrival(hearing: ["a": [3], "b": [4]])
    XCTAssertEqual(picture(of: heard, at: 11.9).drifters.map(\.id), ["a", "b"])
    let released = picture(of: heard, at: 12.5)
    XCTAssertEqual(released.dots.map(\.id), ["a"], "one after another")
    let landed = picture(of: heard, at: 20)
    XCTAssertEqual(landed.dots.map(\.ring), [0, 0])
    XCTAssertTrue(landed.dots.allSatisfy(\.isHollow))
    XCTAssertEqual(landed.dots[0].radius, 0.28, accuracy: 0.01)
  }

  func testADeviceThatComesJustBeforeARingClosesGoesToTheNextOne() {
    let field = picture(of: arrival(hearing: ["a": [9, 10, 11, 12]]), at: 15)
    XCTAssertEqual(field.dots.map(\.ring), [1])
    XCTAssertEqual(field.dots.map(\.isHollow), [false])
  }

  func testADeviceThatWasAwayHasToStayAgain() {
    let field = picture(of: arrival(hearing: ["a": [1, 4, 25]]), at: 30, settlesAt: 30)
    XCTAssertEqual(field.dots.map(\.ring), [0, 2])
    XCTAssertEqual(field.dots.map(\.isHollow), [false, true])
  }

  func testAClosedRingStopsWhileTheOpenOneTurns() {
    var field = SensingGravityField()
    field.advance(to: 16, heard: [], settlesAt: nil, isStill: false)
    let before = field.rings.map(\.phase)
    field.advance(to: 18, heard: [], settlesAt: nil, isStill: false)
    XCTAssertEqual(field.rings[0].phase, before[0], accuracy: 0.01)
    XCTAssertGreaterThan(field.rings[1].phase, before[1] + 0.5)
  }

  func testEveryDotIsOnItsRingAtTheEnd() {
    let field = picture(of: arrival(hearing: ["a": [21, 26.9], "b": [26], "c": [28]]), at: 30, settlesAt: 30)
    XCTAssertEqual(field.dots.map(\.id), ["a", "b"])
    XCTAssertEqual(field.dots.map(\.isHollow), [false, true])
    for dot in field.dots { XCTAssertEqual(dot.radius, 0.484, accuracy: 0.001) }
    XCTAssertTrue(field.drifters.isEmpty)
  }

  func testThePictureIsAtRestWhenTheOpeningFinishes() {
    let heard = arrival(hearing: ["a": every(1...30), "b": every(4...30)])
    let field = picture(of: heard, at: 30, settlesAt: 30)
    XCTAssertTrue(field.dots.allSatisfy { $0.trail.isEmpty })
    XCTAssertEqual(picture(of: heard, at: 300, settlesAt: 30).dots.map(\.angle), field.dots.map(\.angle))
    XCTAssertEqual(SensingGravityField.calm(at: 27, settlesAt: 30), 1)
    XCTAssertEqual(SensingGravityField.calm(at: 28.5, settlesAt: 30), 0.5, accuracy: 0.001)
    XCTAssertEqual(SensingGravityField.calm(at: 30, settlesAt: 30), 0)
  }

  func testAPersonWhoComesBackFindsTheSamePicture() {
    let heard = arrival(hearing: ["a": every(1...20), "b": every(4...20)])
    var watched = SensingGravityField()
    for tick in 1...(20 * 60) {
      watched.advance(to: Double(tick) / 60, heard: heard.devices, settlesAt: nil, isStill: false)
    }
    let returned = picture(of: heard, at: 20)
    XCTAssertEqual(watched.dots.count, returned.dots.count)
    for (one, other) in zip(watched.dots, returned.dots) {
      XCTAssertEqual(one.radius, other.radius, accuracy: 0.02)
    }
  }

  func testReduceMotionPlacesDotsWithoutTravel() {
    let heard = arrival(hearing: ["a": every(1...19)])
    let early = picture(of: heard, at: 3.1, isStill: true)
    XCTAssertEqual(early.dots[0].radius, 0.28, accuracy: 0.001)
    XCTAssertTrue(early.dots[0].trail.isEmpty)
    let later = picture(of: heard, at: 19, isStill: true)
    XCTAssertEqual(later.dots[0].angle, early.dots[0].angle, accuracy: 0.001)
    XCTAssertEqual(later.dots[1].angle, later.dots[0].angle, accuracy: 0.001)
  }

  func testUnderReduceMotionDotsStayWhereTheyWerePlacedAndKeepApart() {
    for ids in [["a", "b", "c", "d"], (0..<24).map { "device-\($0)" }] {
      let heard = arrival(hearing: Dictionary(uniqueKeysWithValues: ids.map { ($0, every(1...29)) }))
      var field = SensingGravityField()
      var placed: [Double] = []
      for second in 1...30 {
        field.advance(to: Double(second) + 0.1, heard: heard.devices, settlesAt: 30, isStill: true)
        for (index, dot) in field.dots.enumerated() {
          if index == placed.count { placed.append(dot.angle) }
          XCTAssertEqual(dot.angle, placed[index], accuracy: 0.0001, "\(dot.id), second \(second)")
        }
      }
      XCTAssertEqual(field.dots.count, 3 * ids.count)
      for (index, one) in field.dots.enumerated() {
        for other in field.dots[(index + 1)...] where other.ring == one.ring {
          let gap = abs(atan2(sin(one.angle - other.angle), cos(one.angle - other.angle)))
          XCTAssertGreaterThan(gap, 0.13, "\(one.id) and \(other.id)")
        }
      }
    }
  }

  func testTurningReduceMotionOnStopsEverythingAtOnce() {
    let heard = arrival(hearing: ["a": every(1...19), "b": [12]])
    var field = SensingGravityField()
    field.advance(to: 12.5, heard: heard.devices, settlesAt: nil, isStill: false)
    XCTAssertFalse(field.dots.allSatisfy(\.trail.isEmpty))
    field.advance(to: 12.6, heard: heard.devices, settlesAt: nil, isStill: true)
    let stopped = field
    field.advance(to: 13.6, heard: heard.devices, settlesAt: nil, isStill: true)
    XCTAssertTrue(stopped.dots.allSatisfy(\.trail.isEmpty))
    XCTAssertEqual(field.dots.map(\.position), stopped.dots.map(\.position))
    XCTAssertEqual(field.drifters, stopped.drifters)
  }

  func testTheOpeningKeepsAtMostTwentyFourDevicesAndStopsWhenFinished() {
    var arrival = arrival(hearing: Dictionary(uniqueKeysWithValues: (0..<40).map { ("device-\($0)", [1.0]) }))
    XCTAssertEqual(arrival.devices.count, 24)
    arrival.createRecord(at: start.addingTimeInterval(1))
    arrival.finishIfDue(at: start.addingTimeInterval(30), recordIsStored: true)
    let devices = arrival.devices
    arrival.hear(devices[0].id, at: start.addingTimeInterval(31))
    XCTAssertEqual(arrival.devices, devices)
  }

  private func every(_ seconds: ClosedRange<Int>) -> [TimeInterval] { seconds.map(TimeInterval.init) }

  private func arrival(hearing devices: [String: [TimeInterval]]) -> SensingArrival {
    var arrival = SensingArrival()
    arrival.join(at: start)
    let calls = devices.flatMap { id, times in times.map { (id, $0) } }
      .sorted { ($0.1, $0.0) < ($1.1, $1.0) }
    for (id, time) in calls { arrival.hear(id, at: start.addingTimeInterval(time)) }
    return arrival
  }

  private func picture(
    of arrival: SensingArrival, at time: TimeInterval, settlesAt: TimeInterval? = nil, isStill: Bool = false
  ) -> SensingGravityField {
    var field = SensingGravityField()
    field.advance(to: time, heard: arrival.devices, settlesAt: settlesAt, isStill: isStill)
    return field
  }
}
