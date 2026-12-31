// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

@MainActor
final class DiagnosticsSelfAliasTests: XCTestCase {
  private let firstCode = "11111111-1111-4111-8111-111111111111." + (0..<32).map { String(format: "%02x", $0) }.joined()
  private let start: Int64 = 1_800_000_000_000

  func testSelfAliasRequiresVerifiedConsentAndActiveUpload() async throws {
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(queue: queue, clock: clock)
    defer { try? controller.revoke() }
    let interval = rotation(start: start, end: start + 300_000)

    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 100_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "An unverified installation must not derive or buffer a self alias")

    try await controller.enable()
    try controller.revoke()
    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 100_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "A revoked consent must not derive or buffer a self alias")
  }

  func testSelfAliasUsesB002DigestAndClampsToConsentAndTrial() async throws {
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(queue: queue, clock: clock)
    defer { try? controller.revoke() }
    try await controller.enable()
    let interval = rotation(start: start, end: start + 300_000)
    clock.value = .init(wall: start + 120_000, monotonic: 120_000)

    XCTAssertTrue(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 120_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ))

    let batch = try XCTUnwrap(queue.nextBatch(throughUTC: start + 300_000))
    let event = try XCTUnwrap(events(batch).first)
    XCTAssertEqual(event["kind"] as? String, "self_alias")
    XCTAssertEqual(event["alias_kind"] as? String, "b002_rpid_v1")
    XCTAssertEqual(event["peer_alias"] as? String, "2c4fa415c500b5fd66ae13a75e9efa13291453df3bb9bcd4331c670c78c47055")
    XCTAssertNil(event["role"], "Participant self aliases carry no operator role")
    XCTAssertEqual(event["valid_from_ms"] as? Int64, start + 100_000)
    XCTAssertEqual(event["valid_until_ms"] as? Int64, start + 300_000)
    XCTAssertGreaterThan(event["valid_until_ms"] as? Int64 ?? 0, event["valid_from_ms"] as? Int64 ?? Int64.max)
    XCTAssertFalse(
      String(decoding: batch.body, as: UTF8.self).contains(hex(validPayload)),
      "The raw RPI payload must never reach the wire"
    )
  }

  func testSelfAliasClampsNonzeroOffsetAndEmptyIntervalDoesNotReserveRotation() async throws {
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(
      queue: queue, clock: clock, trialStart: start + 50_000, trialEnd: start + 200_000,
      offset: 1_000, uncertainty: 200
    )
    defer { try? controller.revoke() }
    try await controller.enable()
    clock.value = .init(wall: start + 120_000, monotonic: 120_000)

    XCTAssertFalse(queue.recordSelfAlias(
      payload: validPayload, rotationStart: start, validFrom: start + 100_000,
      validUntil: start + 100_000, at: clock.value
    ), "An empty half-open interval must be rejected without reserving the rotation")

    XCTAssertTrue(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 120_000),
      rotationStartedAt: date(start), rotationEndsAt: date(start + 300_000)
    ))
    let event = try XCTUnwrap(events(XCTUnwrap(queue.nextBatch(throughUTC: start + 300_000))).first)
    XCTAssertEqual(event["valid_from_ms"] as? Int64, start + 100_000)
    XCTAssertEqual(event["valid_until_ms"] as? Int64, start + 183_400)
  }

  func testSelfAliasDeduplicatesPerRotationAcrossRestartAndAllowsNextRotation() async throws {
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(queue: queue, clock: clock)
    defer { try? controller.revoke() }
    try await controller.enable()
    let first = rotation(start: start, end: start + 300_000)
    clock.value = .init(wall: start + 120_000, monotonic: 120_000)
    XCTAssertTrue(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 120_000),
      rotationStartedAt: date(first.lowerBound), rotationEndsAt: date(first.upperBound)
    ))
    clock.value = .init(wall: start + 130_000, monotonic: 130_000)
    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 130_000),
      rotationStartedAt: date(first.lowerBound), rotationEndsAt: date(first.upperBound)
    ), "Repeated reads in one rotation must produce one self alias")
    XCTAssertEqual(try events(XCTUnwrap(queue.nextBatch(throughUTC: start + 300_000))).filter { $0["kind"] as? String == "self_alias" }.count, 1)

    let restoredQueue = makeQueue(clock: clock, directory: directory)
    let restored = makeController(queue: restoredQueue, clock: clock)
    restored.setForeground(true)
    for _ in 0..<20 where restored.isPaused { await Task.yield() }
    XCTAssertTrue(restored.isOptedIn)
    XCTAssertTrue(restored.isEnabled, "Restored consent must be rechecked before diagnostics resume")
    clock.value = .init(wall: start + 140_000, monotonic: 140_000)
    XCTAssertFalse(restored.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 140_000),
      rotationStartedAt: date(first.lowerBound), rotationEndsAt: date(first.upperBound)
    ), "The persisted rotation marker must suppress a repeat after restart")

    clock.value = .init(wall: start + 350_000, monotonic: 350_000)
    let second = rotation(start: start + 300_000, end: start + 600_000)
    XCTAssertTrue(restored.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 350_000),
      rotationStartedAt: date(second.lowerBound), rotationEndsAt: date(second.upperBound)
    ), "A new rotation must be reported")
    try restored.revoke()
  }

  func testSelfAliasRejectsMalformedPayloadAndStaleOrUncertainTimes() async throws {
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(queue: queue, clock: clock)
    defer { try? controller.revoke() }
    try await controller.enable()
    let interval = rotation(start: start, end: start + 300_000)
    clock.value = .init(wall: start + 110_000, monotonic: 110_000)

    XCTAssertFalse(controller.recordSelfAlias(
      payload: Data(validPayload.dropFirst()), generatedAt: date(start + 110_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "A truncated payload must be rejected")
    var unsupported = validPayload
    unsupported[0] = 2
    XCTAssertFalse(controller.recordSelfAlias(
      payload: unsupported, generatedAt: date(start + 110_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "An unsupported format version must be rejected")
    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 99_999),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "A generation time before consent must be rejected")
    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 110_001),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "A generation time after dispatch must be rejected")

    clock.value = .init(wall: start + 400_001, monotonic: 400_001)
    XCTAssertFalse(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(start + 150_000),
      rotationStartedAt: date(interval.lowerBound), rotationEndsAt: date(interval.upperBound)
    ), "An expired clock correction must reject a stale payload")
  }

  func testSealedNameWaitsForElapsedValidityAndRevokePurgesIt() async throws {
    for revokeEarly in [true, false] {
      let directory = temporaryDirectory()
      defer { remove(directory) }
      let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
      let queue = makeQueue(clock: clock, directory: directory)
      let trialStart = start
      var uploads = [Data]()
      let controller = DiagnosticsController(queue: queue, enroll: {
        DiagnosticsEnrollment(
          trial: try XCTUnwrap(DiagnosticsTrial(code: self.firstCode)),
          started: trialStart, ended: trialStart + 900_000, uploadUntil: trialStart + 900_000,
          sample: .init(sampledAt: clock.value, offset: 10_000, uncertainty: 100)
        )
      }) { data in uploads.append(data); return 202 }
      defer { try? controller.revoke() }
      try await controller.enable()
      XCTAssertTrue(controller.recordSelfAlias(
        payload: validPayload, generatedAt: date(start + 100_000),
        rotationStartedAt: date(start), rotationEndsAt: date(start + 300_000)
      ))
      controller.flush()
      let alias = try XCTUnwrap(queue.nextBatch(throughUTC: .max))
      // An ordinary batch queued behind the alias must go out first.
      XCTAssertTrue(controller.record(.lifecycle(.joined)))
      let ordinary = try XCTUnwrap(queue.nextBatch())
      controller.flush()
      let delivered = try await SubmissionTestWait.until { queue.nextBatch(sealingDraft: false) == nil }
      XCTAssertTrue(delivered)
      XCTAssertEqual(uploads, [ordinary.body])
      XCTAssertEqual(queue.nextBatch(throughUTC: .max)?.id, alias.id)
      if revokeEarly { try controller.revoke() }
      clock.value = .init(wall: start + 300_200, monotonic: 300_200)
      controller.flush()
      if revokeEarly {
        XCTAssertFalse(queue.hasSealedBatch)
        XCTAssertEqual(uploads, [ordinary.body])
      } else {
        let drained = try await SubmissionTestWait.until { !queue.hasSealedBatch }
        XCTAssertTrue(drained)
        XCTAssertEqual(uploads, [ordinary.body, alias.body])
      }
    }
  }


  func testRestartPreservesReleaseTimeWithoutBlockingOrdinaryReports() async throws {
    let directory = temporaryDirectory()
    defer { remove(directory) }
    let clock = ClockBox(.init(wall: start + 100_000, monotonic: 100_000))
    let queue = makeQueue(clock: clock, directory: directory)
    let controller = makeController(queue: queue, clock: clock, offset: 1_000)
    try await controller.enable()
    XCTAssertTrue(controller.recordSelfAlias(
      payload: validPayload, generatedAt: date(clock.value.wall),
      rotationStartedAt: date(start), rotationEndsAt: date(start + 300_000)
    ))
    XCTAssertTrue(controller.record(.lifecycle(.joined)))
    queue.seal()
    let restored = makeQueue(clock: clock, directory: directory)
    let ordinary = try XCTUnwrap(restored.nextBatch(throughUTC: start + 300_999))
    XCTAssertEqual(try events(ordinary).first?["kind"] as? String, "joined")
    XCTAssertTrue(restored.removeBatch(ordinary.id))
    XCTAssertNil(restored.nextBatch(throughUTC: start + 300_999))
    let name = try XCTUnwrap(restored.nextBatch(throughUTC: start + 301_000))
    XCTAssertEqual(try events(name).first?["kind"] as? String, "self_alias")
    XCTAssertNotEqual(try events(ordinary).first?["seq"] as? Int64, try events(name).first?["seq"] as? Int64)
    try controller.revoke()
  }

  private var validPayload: Data {
    Data([UInt8(1)] + (240...255).map { UInt8($0) })
  }

  private func makeQueue(clock: ClockBox, directory: URL) -> DiagnosticsQueue {
    DiagnosticsQueue(directory: directory, clock: { clock.value })
  }

  private func makeController(
    queue: DiagnosticsQueue, clock: ClockBox,
    trialStart: Int64? = nil, trialEnd: Int64? = nil,
    offset: Int64 = 0, uncertainty: Int64 = 100
  ) -> DiagnosticsController {
    let start = trialStart ?? self.start
    let end = trialEnd ?? start + 900_000
    return DiagnosticsController(queue: queue, enroll: {
      DiagnosticsEnrollment(
        trial: try XCTUnwrap(DiagnosticsTrial(code: self.firstCode)), started: start, ended: end, uploadUntil: end,
        sample: .init(sampledAt: clock.value, offset: offset, uncertainty: uncertainty)
      )
    }) { _ in 202 }
  }

  private func date(_ milliseconds: Int64) -> Date {
    Date(timeIntervalSince1970: Double(milliseconds) / 1_000)
  }

  private func rotation(start: Int64, end: Int64) -> Range<Int64> {
    start..<end
  }

  private func temporaryDirectory() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathComponent("diagnostics")
  }

  private func remove(_ directory: URL) {
    try? FileManager.default.removeItem(at: directory.deletingLastPathComponent())
  }

  private func hex(_ payload: Data) -> String {
    payload.map { String(format: "%02x", $0) }.joined()
  }

  private func events(_ batch: DiagnosticsQueuedBatch) throws -> [[String: Any]] {
    let body = try XCTUnwrap(JSONSerialization.jsonObject(with: batch.body) as? [String: Any])
    return try XCTUnwrap(body["events"] as? [[String: Any]])
  }
}

private final class ClockBox {
  var value: DiagnosticsTimestamp

  init(_ value: DiagnosticsTimestamp) {
    self.value = value
  }
}
