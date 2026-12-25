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
    XCTAssertEqual(last.radius, 0.30, accuracy: 0.01)
  }

  func testThirtySecondsGiveThreeRingsAndOneLineOfDots() {
    let field = picture(of: arrival(hearing: ["a": every(1...29)]), at: 30, settlesAt: 30)
    XCTAssertEqual(field.rings.map(\.slot), [0, 1, 2])
    XCTAssertEqual(field.dots.map(\.previous), [nil, 0, 1])
    for (dot, radius) in zip(field.dots, [0.30, 0.455, 0.61]) {
      XCTAssertEqual(dot.radius, radius, accuracy: 0.01)
    }
  }

  func testARingAppearsOnlyWhenADeviceWasHeardInIt() {
    XCTAssertTrue(picture(of: arrival(hearing: [:]), at: 60).rings.isEmpty)
    let gap = picture(of: arrival(hearing: ["a": [1, 4, 25]]), at: 26)
    XCTAssertEqual(gap.rings.map(\.slot), [0, 2])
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
    XCTAssertEqual(early.dots[0].radius, 0.30, accuracy: 0.001)
    XCTAssertTrue(early.dots[0].trail.isEmpty)
    let later = picture(of: heard, at: 19, isStill: true)
    XCTAssertEqual(later.dots[0].angle, early.dots[0].angle, accuracy: 0.001)
    XCTAssertEqual(later.dots[1].angle, later.dots[0].angle, accuracy: 0.001)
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
