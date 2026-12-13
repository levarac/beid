// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

final class DiagnosticsQueueTests: XCTestCase {
  private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
  private let firstCode = "11111111-1111-4111-8111-111111111111." + String(repeating: "ab", count: 32)
  private let secondCode = "22222222-2222-4222-8222-222222222222." + String(repeating: "cd", count: 32)
  private let identity = "01" + String(repeating: "ef", count: 16)

  private static func activeTrial(_: UUID) async throws -> DiagnosticsEnrollment {
    let now = DiagnosticsTimestamp.now()
    return DiagnosticsEnrollment(
      started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
      sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
    )
  }

  override func tearDown() {
    try? FileManager.default.removeItem(at: directory)
    try? FileManager.default.removeItem(at: directory.appendingPathExtension("revoked"))
    super.tearDown()
  }

  func testFreshInstallStartsWithConsentOff() {
    let queue = DiagnosticsQueue(directory: directory)

    XCTAssertFalse(queue.isEnabled, "A fresh install must require explicit consent")
    queue.record(.lifecycle(.foreground))
    XCTAssertNil(queue.nextBatch())
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
  }

  @MainActor
  func testEnrollmentChecksOnlyRunIDAndStopsAtCorrectedEnd() async throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let start = now.wall + 60_000
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    var requests = [UUID]()
    var uploads = 0
    let controller = DiagnosticsController(queue: queue, enroll: { run in
      requests.append(run)
      return DiagnosticsEnrollment(
        started: start, ended: start + 60_000, uploadUntil: start + 120_000,
        sample: .init(sampledAt: now, offset: 60_000, uncertainty: 0)
      )
    }) { _ in uploads += 1; return 202 }
    try await controller.enable(code: firstCode)
    XCTAssertEqual(requests.map { $0.uuidString.lowercased() }, [String(firstCode.prefix(36))])
    controller.record(.lifecycle(.foreground))
    let valid = try XCTUnwrap(queue.nextBatch())
    XCTAssertEqual(try events(valid).count, 1)
    let clock = try XCTUnwrap(json(valid)["clock_sync"] as? [String: Any])
    XCTAssertEqual(clock["offset_ms"] as? Int64, 60_000)
    controller.flush()
    now = .init(wall: now.wall + 60_000, monotonic: now.monotonic + 60_000)
    controller.record(.lifecycle(.background))
    await Task.yield()
    XCTAssertEqual(uploads, 0)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertFalse(queue.isEnabled)
    XCTAssertNil(queue.nextBatch())
    do {
      try await controller.enable(code: firstCode)
      XCTFail("Revoked code was reused")
    } catch DiagnosticsQueue.Failure.revokedTrial {}
    XCTAssertEqual(requests.count, 1)
  }

  @MainActor
  func testLastDetectionOutsideTrialDoesNotInvalidateEarlierEvents() async throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let start = now.wall + 60_000
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      DiagnosticsEnrollment(
        started: start, ended: start + 600_000, uploadUntil: start + 600_000,
        sample: .init(sampledAt: now, offset: 60_000, uncertainty: 0)
      )
    }) { _ in 202 }
    try await controller.enable(code: firstCode)
    controller.record(.lifecycle(.foreground))
    controller.recordLastDetection(
      displayID: "stale", rpid: identity, timestamp: Date(timeIntervalSince1970: 1_799_999_999),
      reason: .detection
    )
    let valid = try XCTUnwrap(queue.nextBatch())
    XCTAssertEqual(try events(valid).count, 1)
    queue.removeBatch(valid.id)
    now = .init(wall: now.wall + 301_000, monotonic: now.monotonic + 301_000)
    controller.record(.lifecycle(.background))
    XCTAssertNil(queue.nextBatch(), "A stale correction must not put unaligned events in the trial")
    controller.setClockCorrection(.init(sampledAt: now, offset: 360_000, uncertainty: 1))
    controller.record(.lifecycle(.foreground))
    XCTAssertNil(queue.nextBatch(), "A new sample cannot move an event beyond the approved end")
    controller.setClockCorrection(.init(sampledAt: now, offset: 60_000, uncertainty: 1))
    controller.record(.lifecycle(.foreground))
    XCTAssertEqual(try events(XCTUnwrap(queue.nextBatch())).count, 1)
    try controller.revoke()
  }

  @MainActor
  func testBadEnrollmentNeverCreatesConsent() async throws {
    let now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    for (from, end, upload) in [(1, 100, 100), (-100, 0, 100), (0, 80, 79), (0, 28_800_001, 28_800_001)] {
      let controller = DiagnosticsController(queue: queue, enroll: { _ in
        DiagnosticsEnrollment(
          started: now.wall + Int64(from), ended: now.wall + Int64(end), uploadUntil: now.wall + Int64(upload),
          sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
        )
      }) { _ in XCTFail("Unexpected upload"); return 202 }
      do {
        try await controller.enable(code: firstCode)
        XCTFail("Invalid or inactive enrollment")
      } catch {}
      XCTAssertFalse(queue.isEnabled)
      XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
    }
  }

  @MainActor
  func testOfflineRestoreWaitsForConfirmationThenSendsTheOriginalReport() async throws {
    let original = DiagnosticsQueue(directory: directory)
    try original.enable(code: firstCode)
    original.record(.lifecycle(.foreground))
    let report = try XCTUnwrap(original.nextBatch())
    let queue = DiagnosticsQueue(directory: directory)
    let offline = expectation(description: "First verification failed")
    let uploaded = expectation(description: "Original report sent after confirmation")
    var attempts = 0
    var sent = [Data]()
    let controller = DiagnosticsController(queue: queue, enroll: { id in
      XCTAssertEqual(id, original.runID)
      attempts += 1
      if attempts == 1 {
        offline.fulfill()
        throw URLError(.notConnectedToInternet)
      }
      return try await Self.activeTrial(id)
    }) { bytes in
      sent.append(bytes)
      uploaded.fulfill()
      return 202
    }
    controller.setForeground(true)
    await fulfillment(of: [offline], timeout: 1)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(controller.consentGeneration)
    XCTAssertFalse(controller.record(.lifecycle(.foreground)))
    controller.flush()
    XCTAssertTrue(sent.isEmpty)
    XCTAssertEqual(queue.generation, original.generation)
    XCTAssertEqual(DiagnosticsQueue(directory: directory).nextBatch(), report)

    controller.setForeground(false)
    controller.setForeground(true)
    await fulfillment(of: [uploaded], timeout: 1)
    XCTAssertEqual(attempts, 2)
    XCTAssertEqual(controller.consentGeneration, original.generation)
    XCTAssertEqual(sent, [report.body])
    try controller.revoke()
  }

  @MainActor
  func testPausedRestorePrunesAtFirstEventPlus24HoursAndAllowsOptOut() async throws {
    var wall: Int64 = 1_800_000_000_000
    let queue = DiagnosticsQueue(directory: directory, clock: { .init(wall: wall, monotonic: wall) })
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    wall += 1_000
    queue.seal()
    let first = expectation(description: "Check while offline")
    let second = expectation(description: "Recheck while still offline")
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      attempts += 1
      (attempts == 1 ? first : second).fulfill()
      throw URLError(.timedOut)
    }) { _ in XCTFail("Sent without confirmation"); return 202 }
    controller.setForeground(true)
    await fulfillment(of: [first], timeout: 1)
    XCTAssertTrue(queue.hasSealedBatch)
    controller.setForeground(false)
    wall += 86_399_000
    controller.setForeground(true)
    await fulfillment(of: [second], timeout: 1)
    XCTAssertFalse(queue.hasSealedBatch)
    XCTAssertTrue(queue.isEnabled)
    XCTAssertFalse(controller.isEnabled)
    try controller.revoke()
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
  }

  func testOnlyExplicitEnrollmentRejectionsEndTheTrial() throws {
    try DiagnosticsTransport.validateCheckStatus(200)
    for status in [401, 404, 410] {
      XCTAssertThrowsError(try DiagnosticsTransport.validateCheckStatus(status)) { error in
        guard case DiagnosticsQueue.Failure.inactiveTrial = error else { return XCTFail("Expected rejection") }
      }
    }
    for status in [302, 429, 500, 503] {
      XCTAssertThrowsError(try DiagnosticsTransport.validateCheckStatus(status)) { error in
        XCTAssertEqual((error as? URLError)?.code, .badServerResponse)
      }
    }
  }

  @MainActor
  func testPausedTrialRetriesOnlyInForegroundAndCannotResumeAfterOptOut() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let offline = expectation(description: "Offline before leaving the app")
    var leaveApp: (() -> Void)?
    let retrying = expectation(description: "Timed retry after returning to the app")
    let finished = expectation(description: "Delayed response after opt-out")
    var response: CheckedContinuation<Void, Never>?
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: { id in
      attempts += 1
      if attempts == 1 {
        leaveApp?()
        offline.fulfill()
      }
      if attempts < 3 { throw URLError(.timedOut) }
      await withCheckedContinuation { continuation in
        response = continuation
        retrying.fulfill()
      }
      finished.fulfill()
      return try await Self.activeTrial(id)
    }, verificationRetryDelay: .milliseconds(10)) { _ in XCTFail("Sent after opt-out"); return 202 }

    XCTAssertTrue(controller.isPaused)
    XCTAssertEqual(attempts, 0)
    leaveApp = { [weak controller] in controller?.setForeground(false) }
    controller.setForeground(true)
    await fulfillment(of: [offline], timeout: 1)
    try await Task.sleep(for: .milliseconds(50))
    XCTAssertEqual(attempts, 1)
    controller.setForeground(true)
    await fulfillment(of: [retrying], timeout: 1)
    XCTAssertTrue(controller.isPaused)
    XCTAssertFalse(controller.record(.lifecycle(.foreground)))
    try controller.revoke()
    XCTAssertFalse(queue.hasSealedBatch)
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    response?.resume()
    await fulfillment(of: [finished], timeout: 1)
    XCTAssertFalse(controller.isPaused)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(controller.consentGeneration)
    XCTAssertEqual(attempts, 3)
  }

  func testLegacyConsentUsesOriginalReservationTimeInsteadOfRestartTime() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    let file = directory.appendingPathComponent("consent.json")
    var saved = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
    XCTAssertNotNil(saved.removeValue(forKey: "enabledAtWall"))
    try JSONSerialization.data(withJSONObject: saved).write(to: file)
    let now = DiagnosticsTimestamp.now()
    let restored = DiagnosticsQueue(directory: directory, clock: {
      .init(wall: now.wall + 31 * 3_600_000, monotonic: 0)
    })
    XCTAssertTrue(restored.isEnabled)
    XCTAssertGreaterThan(restored.verificationTimeRemaining, .zero)
    XCTAssertLessThanOrEqual(restored.verificationTimeRemaining, .seconds(3_601))
    let later = DiagnosticsQueue(directory: directory, clock: {
      .init(wall: now.wall + 33 * 3_600_000, monotonic: 0)
    })
    XCTAssertEqual(later.verificationTimeRemaining, .zero)
  }

  @MainActor
  func testRestoredConsentExpiresAt32HoursWithoutAnotherRequestAfterReboot() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 10_000)
    let original = DiagnosticsQueue(directory: directory, clock: { now })
    try original.enable(code: firstCode)
    now = .init(wall: start + 115_200_000 - 60_000, monotonic: 100)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let offline = expectation(description: "Last check before the local deadline")
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      attempts += 1
      if attempts == 1 { offline.fulfill() }
      throw URLError(.badServerResponse)
    }) { _ in XCTFail("Sent after local expiry"); return 202 }
    controller.setForeground(true)
    await fulfillment(of: [offline], timeout: 1)
    XCTAssertTrue(controller.isPaused)
    controller.setForeground(false)
    now = .init(wall: start + 115_200_000, monotonic: 101)
    controller.setForeground(true)
    XCTAssertEqual(attempts, 1)
    XCTAssertEqual(controller.stopReason, .expired)
    XCTAssertFalse(controller.isPaused)
    XCTAssertFalse(DiagnosticsQueue(directory: directory, clock: { now }).isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
    try controller.revoke()
  }

  @MainActor
  func testTrialCheckCannotReactivateConsentPastLocalDeadline() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 0)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try queue.enable(code: firstCode)
    let checked = expectation(description: "Reply arrived at the deadline")
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      now = .init(wall: start + 115_200_000, monotonic: 115_200_000)
      checked.fulfill()
      return DiagnosticsEnrollment(
        started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in XCTFail("Unexpected upload"); return 202 }
    controller.setForeground(true)
    await fulfillment(of: [checked], timeout: 1)
    XCTAssertEqual(controller.stopReason, .expired)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertFalse(queue.isEnabled)
    try controller.revoke()
  }

  @MainActor
  func testExplicitTrialRejectionStillRevokesRestoredConsent() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let checked = expectation(description: "Server rejected trial")
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      checked.fulfill()
      throw DiagnosticsQueue.Failure.inactiveTrial
    }) { _ in XCTFail("Sent after rejection"); return 202 }
    controller.setForeground(true)
    await fulfillment(of: [checked], timeout: 1)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertFalse(queue.hasSealedBatch)
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
  }

  @MainActor
  func testUnavailableUploadCannotActivateOrRestoreConsent() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let unavailable = DiagnosticsController(queue: queue, upload: nil)
    do {
      try await unavailable.enable(code: firstCode)
      XCTFail("Enabled without an uploader")
    } catch DiagnosticsQueue.Failure.uploadUnavailable {}
    XCTAssertFalse(unavailable.isEnabled)
    XCTAssertFalse(queue.isEnabled)

    try queue.enable(code: secondCode)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let restored = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), upload: nil)
    XCTAssertFalse(restored.isEnabled)
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
  }

  @MainActor
  func testTerminalRejectionsStopSharingAndPurgeQueuedData() async throws {
    for status in [401, 404, 410, 422] {
      let location = directory.appendingPathComponent(String(status))
      let queue = DiagnosticsQueue(directory: location)
      let attempted = expectation(description: "Received response")
      let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in
        attempted.fulfill()
        return status
      }
      try await controller.enable(code: firstCode)
      controller.record(.lifecycle(.foreground))
      controller.flush()
      await fulfillment(of: [attempted], timeout: 1)
      XCTAssertFalse(controller.isEnabled, "HTTP \(status)")
      XCTAssertNotNil(controller.stopReason)
      XCTAssertNil(queue.nextBatch())
      XCTAssertFalse(DiagnosticsQueue(directory: location).isEnabled)
    }
  }

  func testRevokedRunCannotBeReusedAcrossRestartsOrAfterAnotherRun() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    try queue.revoke()
    let restored = DiagnosticsQueue(directory: directory)
    XCTAssertThrowsError(try restored.enable(code: firstCode))
    XCTAssertThrowsError(try restored.enable(code: firstCode.prefix(37) + String(repeating: "ef", count: 32)))
    try restored.enable(code: secondCode)
    try restored.revoke()
    XCTAssertThrowsError(try DiagnosticsQueue(directory: directory).enable(code: firstCode))
  }

  @MainActor
  func testConsentOffAndSynchronousRevocationBeforeDispatchNeverCallUpload() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let uploadCalled = expectation(description: "Upload called without current consent")
    uploadCalled.isInverted = true
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in
      uploadCalled.fulfill()
      return 202
    }
    controller.setForeground(true)
    controller.record(.lifecycle(.foreground))
    controller.flush()
    try await controller.enable(code: firstCode)
    controller.record(.lifecycle(.background))
    controller.flush()
    try controller.revoke()
    await fulfillment(of: [uploadCalled], timeout: 0.05)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(queue.nextBatch())
  }

  @MainActor
  func testOfflineRevocationCancelsInFlightUploadAndCannotTouchNewConsent() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let uploadStarted = expectation(description: "Offline upload began")
    let uploadCancelled = expectation(description: "In-flight upload task cancelled")
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in
      uploadStarted.fulfill()
      do {
        try await Task.sleep(for: .seconds(30))
        return 202
      } catch {
        uploadCancelled.fulfill()
        throw error
      }
    }
    try await controller.enable(code: firstCode)
    controller.record(.lifecycle(.foreground))
    controller.flush()
    await fulfillment(of: [uploadStarted], timeout: 1)

    try controller.revoke()
    do {
      try await controller.enable(code: firstCode)
      XCTFail("Revoked trial must stay off")
    } catch DiagnosticsQueue.Failure.revokedTrial {}
    try await controller.enable(code: secondCode)
    controller.record(.lifecycle(.foreground))
    let reopted = try XCTUnwrap(queue.nextBatch())
    await fulfillment(of: [uploadCancelled], timeout: 1)
    XCTAssertEqual(queue.nextBatch(), reopted)
    try controller.revoke()
  }

  func testOfflineRevocationErasesQueueAndIdentityAcrossRestartAndReoptIn() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    let old = try XCTUnwrap(queue.nextBatch())

    try queue.revoke()
    XCTAssertFalse(queue.isEnabled)
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))

    let restarted = DiagnosticsQueue(directory: directory)
    XCTAssertFalse(restarted.isEnabled)
    XCTAssertNil(restarted.nextBatch())
    XCTAssertThrowsError(try restarted.enable(code: firstCode))
    try restarted.enable(code: secondCode)
    XCTAssertNil(restarted.nextBatch())
    restarted.record(.lifecycle(.foreground))
    let new = try XCTUnwrap(restarted.nextBatch())
    XCTAssertNotEqual(try json(old)["debug_id"] as? String, try json(new)["debug_id"] as? String)
    XCTAssertNotEqual(old.id, new.id)
  }

  func testRevocationStillBlocksReuseAfterMarkerFailureAndRestart() throws {
    let files = ConsentRemovalFailure()
    let queue = DiagnosticsQueue(directory: directory, fileManager: files)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    XCTAssertNotNil(queue.nextBatch())

    files.failMarkerWrite = true
    XCTAssertThrowsError(try queue.revoke())
    XCTAssertFalse(queue.isEnabled)
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
    files.failMarkerWrite = false
    try queue.revoke()
    XCTAssertThrowsError(try queue.validatedTrial(code: firstCode))
    let restarted = DiagnosticsQueue(directory: directory)
    XCTAssertNil(restarted.nextBatch())
    XCTAssertThrowsError(try restarted.enable(code: firstCode))
    try restarted.enable(code: secondCode)
    XCTAssertThrowsError(try DiagnosticsQueue(directory: directory).validatedTrial(code: firstCode))
  }

  func testCannotEnableWithoutDurableReuseProtection() throws {
    let files = ConsentRemovalFailure()
    files.failMarkerWrite = true
    let queue = DiagnosticsQueue(directory: directory, fileManager: files)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
    XCTAssertFalse(queue.isEnabled)
    XCTAssertFalse(DiagnosticsQueue(directory: directory, fileManager: files).isEnabled)
    files.failMarkerWrite = false
    try queue.enable(code: firstCode)
    XCTAssertTrue(DiagnosticsQueue(directory: directory).isEnabled)
  }

  func testRevocationKeepsConsentOffAfterRestartWhenConsentFileCannotBeRemoved() throws {
    let fileManager = ConsentRemovalFailure()
    let queue = DiagnosticsQueue(directory: directory, fileManager: fileManager)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    let oldBatch = try XCTUnwrap(queue.nextBatch())

    fileManager.failConsentRemoval = true
    XCTAssertThrowsError(try queue.revoke())
    XCTAssertFalse(queue.isEnabled)
    XCTAssertTrue(FileManager.default.fileExists(atPath: directory.appendingPathComponent("consent.json").path))

    let restarted = DiagnosticsQueue(directory: directory)
    XCTAssertFalse(restarted.isEnabled, "A cleanup error must not restore the revoked consent")
    XCTAssertNil(restarted.nextBatch(), "The previous trial's queued batch must stay offline")

    XCTAssertThrowsError(try restarted.enable(code: firstCode))
    try restarted.enable(code: secondCode)
    XCTAssertNil(restarted.nextBatch())
    restarted.record(.lifecycle(.foreground))
    let newBatch = try XCTUnwrap(restarted.nextBatch())
    XCTAssertNotEqual(try json(oldBatch)["debug_id"] as? String, try json(newBatch)["debug_id"] as? String)
  }

  func testPendingBatchBytesAndSequenceSurviveRestart() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    let first = try XCTUnwrap(queue.nextBatch())

    let restarted = DiagnosticsQueue(directory: directory)
    XCTAssertTrue(restarted.isEnabled)
    let retry = try XCTUnwrap(restarted.nextBatch())
    XCTAssertEqual(first, retry)
    restarted.removeBatch(first.id)
    restarted.record(.lifecycle(.background))
    let next = try XCTUnwrap(restarted.nextBatch())
    XCTAssertEqual(try events(next).first?["seq"] as? Int, 2)
  }

  func testBatchByteLimitQueueCapacityAndAgeEvictOldest() throws {
    var now: Int64 = 1_795_676_400_000
    let queue = DiagnosticsQueue(
      directory: directory, batchByteLimit: 800, queueByteLimit: 1600, maxAgeMilliseconds: 100,
      clock: { DiagnosticsTimestamp(wall: now, monotonic: now) }
    )
    try queue.enable(code: firstCode)
    for _ in 0..<24 {
      queue.record(.peerDetected(rpid: identity, rssi: -61))
    }
    var delivered: [Int] = []
    var discarded = 0
    var totalBytes = 0
    while let batch = queue.nextBatch() {
      XCTAssertLessThanOrEqual(batch.body.count, 800)
      totalBytes += batch.body.count
      delivered += try events(batch).compactMap { $0["seq"] as? Int }
      discarded += try XCTUnwrap(json(batch)["dropped_events"] as? Int)
      queue.removeBatch(batch.id)
    }
    XCTAssertLessThanOrEqual(totalBytes, 1600)
    XCTAssertEqual(delivered.last, 24)
    XCTAssertGreaterThan(delivered.first ?? 0, 1)
    XCTAssertGreaterThan(discarded, 0)

    queue.record(.lifecycle(.foreground))
    XCTAssertNotNil(queue.nextBatch())
    now += 100
    XCTAssertNil(queue.nextBatch())
  }

  func testSyntheticIdentifiersUseOnlyTrialScopedCanonicalAliases() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.peerDetected(rpid: identity, rssi: -64))
    queue.record(.rssiUpdated(rpid: identity.uppercased(), rssi: -63))
    queue.record(.peerDetected(rpid: "02" + String(repeating: "ef", count: 16), rssi: -62))
    let batch = try XCTUnwrap(queue.nextBatch())
    let firstEvents = try events(batch)
    XCTAssertEqual(firstEvents.count, 2)
    let alias = try XCTUnwrap(firstEvents.first?["peer_alias"] as? String)
    XCTAssertEqual(alias, "5d0730aa54e013e68ec85926e34b222f6596e9d88b249cfa2c61a9aea149c30b")
    XCTAssertEqual(alias, firstEvents.last?["peer_alias"] as? String)
    XCTAssertEqual(firstEvents.first?["alias_kind"] as? String, "b002_rpid_v1")
    let wire = String(decoding: batch.body, as: UTF8.self)
    XCTAssertFalse(wire.contains(identity))
    XCTAssertFalse(wire.contains(String(firstCode.split(separator: ".")[1])))

    try queue.revoke()
    try queue.enable(code: secondCode)
    queue.record(.peerDetected(rpid: identity, rssi: -64))
    let otherBatch = try XCTUnwrap(queue.nextBatch())
    XCTAssertNotEqual(alias, try events(otherBatch).first?["peer_alias"] as? String)
  }

  @MainActor
  func testBackgroundDetectionsRefreshOnlyDuringConfirmedConsent() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 0)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      DiagnosticsEnrollment(
        started: start, ended: start + 900_000, uploadUntil: start + 900_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    var refreshes = 0
    let sampleRequested = expectation(description: "Refresh before the correction expires")
    controller.refreshClock = {
      refreshes += 1
      if refreshes == 1 { sampleRequested.fulfill() }
    }
    let detection = DiagnosticsObservation.peerDetected(rpid: identity, rssi: -64)
    XCTAssertFalse(controller.record(detection))
    await Task.yield()
    XCTAssertEqual(refreshes, 0)
    try await controller.enable(code: firstCode)
    XCTAssertTrue(controller.record(detection))
    now = .init(wall: start + 240_000, monotonic: 240_000)
    for _ in 0..<3 { XCTAssertTrue(controller.record(detection)) }
    await fulfillment(of: [sampleRequested], timeout: 1)
    now = .init(wall: start + 269_999, monotonic: 269_999)
    XCTAssertTrue(controller.record(detection))
    await Task.yield()
    XCTAssertEqual(refreshes, 1, "A failed refresh must not make every callback retry")
    try controller.revoke()
    now = .init(wall: start + 330_000, monotonic: 330_000)
    XCTAssertFalse(controller.record(detection))
    await Task.yield()
    XCTAssertEqual(refreshes, 1)
  }

  @MainActor
  func testNoClockRequestDuringEnrollmentOrAfterOptOutBeforeDispatch() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 0)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let detection = DiagnosticsObservation.peerDetected(rpid: identity, rssi: -64)
    let unexpected = expectation(description: "Clock request outside confirmed sharing")
    unexpected.isInverted = true
    weak var checking: DiagnosticsController?
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      XCTAssertEqual(checking?.isChecking, true)
      XCTAssertEqual(checking?.record(detection), false)
      await Task.yield()
      return DiagnosticsEnrollment(
        started: start, ended: start + 900_000, uploadUntil: start + 900_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    checking = controller
    controller.refreshClock = { unexpected.fulfill() }
    try await controller.enable(code: firstCode)
    now = .init(wall: start + 300_000, monotonic: 300_000)
    XCTAssertFalse(controller.record(detection))
    try controller.revoke()
    await fulfillment(of: [unexpected], timeout: 0.1)
  }

  @MainActor
  func testBackgroundRefreshCoalescesAndReportsMissedEventsAfterRecovery() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 0)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      DiagnosticsEnrollment(
        started: start, ended: start + 900_000, uploadUntil: start + 900_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    var refreshes = 0
    var pending: CheckedContinuation<Void, Never>?
    let startedRefresh = expectation(description: "Stale sample starts a background refresh")
    let finished = expectation(description: "A fresh correction reaches the queue")
    controller.refreshClock = {
      refreshes += 1
      guard refreshes == 1 else { return }
      await withCheckedContinuation { continuation in
        pending = continuation
        startedRefresh.fulfill()
      }
      queue.setClockCorrection(.init(sampledAt: now, offset: 0, uncertainty: 0))
      finished.fulfill()
    }
    try await controller.enable(code: firstCode)
    let detection = DiagnosticsObservation.peerDetected(rpid: identity, rssi: -64)
    now = .init(wall: start + 300_000, monotonic: 300_000)
    XCTAssertFalse(controller.record(detection))
    await fulfillment(of: [startedRefresh], timeout: 1)
    now = .init(wall: start + 331_000, monotonic: 331_000)
    XCTAssertFalse(controller.record(detection))
    await Task.yield()
    XCTAssertEqual(refreshes, 1)
    XCTAssertNil(queue.nextBatch())
    pending?.resume()
    await fulfillment(of: [finished], timeout: 1)
    XCTAssertTrue(controller.record(detection))
    let batch = try XCTUnwrap(queue.nextBatch())
    XCTAssertEqual(try json(batch)["dropped_events"] as? Int, 2)
    XCTAssertEqual(try events(batch).count, 1)
    now = .init(wall: start + 900_000, monotonic: 900_000)
    XCTAssertFalse(controller.record(detection))
    await Task.yield()
    XCTAssertEqual(refreshes, 1)
    XCTAssertFalse(controller.isEnabled)
  }

  @MainActor
  func testLeavingAndReopeningRadarRendersTheSamePeerWithoutAnotherDetection() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable(code: firstCode)
    controller.recordLastDetection(displayID: "a", rpid: identity, timestamp: Date(), reason: .detection)
    controller.recordRadarProjection(["a"])
    controller.recordRadarProjection([])
    controller.recordRadarProjection([])
    controller.recordRadarProjection(["a"])
    controller.recordRadarProjection(["a"])
    controller.resetRadarAssociations()
    controller.recordRadarProjection(["a"])

    let rows = try events(XCTUnwrap(queue.nextBatch()))
    XCTAssertEqual(rows.compactMap { $0["kind"] as? String }, [
      "last_detection_updated", "radar_peer_rendered", "radar_peer_removed",
      "radar_peer_rendered", "radar_peer_removed"
    ])
    XCTAssertEqual(Set(rows.compactMap { $0["peer_alias"] as? String }).count, 1)
    try controller.revoke()
  }

  @MainActor
  func testSessionResetClosesEachRenderedRadarAliasExactlyOnce() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable(code: firstCode)
    for (id, byte) in [("a", "11"), ("b", "22"), ("hidden", "33")] {
      controller.recordLastDetection(
        displayID: id, rpid: "01" + String(repeating: byte, count: 16), timestamp: Date(), reason: .detection
      )
    }
    controller.recordRadarProjection(["a", "b"])
    // The display has not yet rendered this replacement alias when sensing stops.
    controller.recordLastDetection(displayID: "a", rpid: identity, timestamp: Date(), reason: .detection)
    controller.resetRadarAssociations()
    controller.recordRadarProjection([])
    controller.resetRadarAssociations()

    let rows = try events(XCTUnwrap(queue.nextBatch()))
    let rendered = rows.filter { $0["kind"] as? String == "radar_peer_rendered" }
      .compactMap { $0["peer_alias"] as? String }
    let removed = rows.filter { $0["kind"] as? String == "radar_peer_removed" }
      .compactMap { $0["peer_alias"] as? String }
    XCTAssertEqual(Set(rendered).count, 2)
    XCTAssertEqual(removed, rendered)
    XCTAssertTrue(controller.isEnabled)
    try controller.revoke()
  }

  @MainActor
  func testSessionResetAfterOptOutCannotCarryRemovalsIntoAnotherTrial() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable(code: firstCode)
    controller.recordLastDetection(displayID: "a", rpid: identity, timestamp: Date(), reason: .detection)
    controller.recordRadarProjection(["a"])
    XCTAssertEqual(try events(XCTUnwrap(queue.nextBatch())).last?["kind"] as? String, "radar_peer_rendered")
    try controller.revoke()
    controller.resetRadarAssociations()
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(queue.nextBatch())

    try await controller.enable(code: secondCode)
    controller.resetRadarAssociations()
    controller.recordRadarProjection([])
    XCTAssertNil(queue.nextBatch())
    try controller.revoke()
  }

  @MainActor
  func testVisiblePeerRotationClosesTheRenderedAliasAndOpensItsReplacement() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let controller = DiagnosticsController(queue: queue, enroll: Self.activeTrial) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable(code: firstCode)
    let displayID = "stable-local-display-id"
    let visible: Set<String> = [displayID]
    let replacement = "01" + String(repeating: "12", count: 16)
    controller.recordLastDetection(displayID: displayID, rpid: identity, timestamp: Date(), reason: .detection)
    let first = try XCTUnwrap(controller.radarProjection(for: visible))
    controller.recordRadarProjection(visible)
    controller.recordLastDetection(displayID: displayID, rpid: replacement, timestamp: Date(), reason: .detection)
    XCTAssertNotEqual(first, try XCTUnwrap(controller.radarProjection(for: visible)))
    controller.recordRadarProjection(visible)
    controller.recordRadarProjection(visible)
    controller.recordRadarProjection([])
    let batch = try XCTUnwrap(queue.nextBatch())
    let rows = try events(batch)
    let aliases = rows.filter { $0["kind"] as? String == "last_detection_updated" }
      .compactMap { $0["peer_alias"] as? String }
    XCTAssertEqual(Set(aliases).count, 2)
    let transitions = rows.filter { ($0["kind"] as? String)?.hasPrefix("radar_peer_") == true }
    XCTAssertEqual(transitions.compactMap { $0["kind"] as? String }, [
      "radar_peer_rendered", "radar_peer_removed", "radar_peer_rendered", "radar_peer_removed"
    ])
    XCTAssertEqual(transitions.compactMap { $0["peer_alias"] as? String }, aliases.flatMap { [$0, $0] })
    let body = String(decoding: batch.body, as: UTF8.self)
    for value in [displayID, identity, replacement] { XCTAssertFalse(body.contains(value)) }
    try controller.revoke()
  }

  @MainActor
  func testSharedFixtureAndRadarTransitionsUseObservedAliasOnly() async throws {
    let now = DiagnosticsTimestamp(wall: 1_795_676_401_000, monotonic: 1_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: { _ in
      DiagnosticsEnrollment(
        started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    let key = (0...31).map { String(format: "%02x", $0) }.joined()
    let rpid = "01" + (240...255).map { String(format: "%02x", $0) }.joined()
    let displayID = "synthetic-stable-display-id"
    controller.setForeground(true)
    try await controller.enable(code: "11111111-1111-4111-8111-111111111111." + key)
    controller.recordRadarProjection(["unresolved"])
    controller.recordLastDetection(
      displayID: displayID, rpid: rpid, timestamp: Date(timeIntervalSince1970: 1_795_676_401),
      reason: .detection
    )
    controller.recordRadarProjection([displayID])
    controller.recordRadarProjection([displayID])
    controller.recordRadarProjection([])

    let batch = try XCTUnwrap(queue.nextBatch())
    let wireEvents = try events(batch)
    XCTAssertEqual(wireEvents.compactMap { $0["kind"] as? String }, [
      "last_detection_updated", "radar_peer_rendered", "radar_peer_removed"
    ])
    XCTAssertEqual(wireEvents.first?["last_seen_ms"] as? Int64, 1_795_676_401_000)
    XCTAssertEqual(Set(wireEvents.compactMap { $0["peer_alias"] as? String }), [
      "2c4fa415c500b5fd66ae13a75e9efa13291453df3bb9bcd4331c670c78c47055"
    ])
    let body = String(decoding: batch.body, as: UTF8.self)
    XCTAssertFalse(body.contains(displayID))
    XCTAssertFalse(body.contains(rpid))
    XCTAssertFalse(body.contains(key))
    try controller.revoke()
  }

  func testStrictEnvelopeAndClockJumpStartsNewBatch() throws {
    var now = DiagnosticsTimestamp(wall: 1_795_676_400_000, monotonic: 9_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    now = DiagnosticsTimestamp(wall: now.wall + 3_000, monotonic: now.monotonic + 100)
    queue.record(.lifecycle(.background))

    let first = try XCTUnwrap(queue.nextBatch())
    queue.removeBatch(first.id)
    let second = try XCTUnwrap(queue.nextBatch())
    let envelope = try json(first)
    XCTAssertEqual(Set(envelope.keys), [
      "v", "run_id", "debug_id", "batch_id", "model", "os_version", "app_build",
      "source_sha", "clock_sync", "dropped_events", "events"
    ])
    XCTAssertTrue(envelope["source_sha"] is NSNull)
    let clock = try XCTUnwrap(envelope["clock_sync"] as? [String: Any])
    XCTAssertEqual(Set(clock.keys), ["wall_ms", "monotonic_ms", "offset_ms", "uncertainty_ms"])
    XCTAssertTrue(clock["offset_ms"] is NSNull)
    XCTAssertTrue(clock["uncertainty_ms"] is NSNull)
    XCTAssertEqual(try events(first).map { $0["kind"] as? String }, ["foreground"])
    XCTAssertEqual(try events(second).map { $0["kind"] as? String }, ["background"])
  }

  func testWireClockUsesTimeSinceEnableAcrossBatchesAndResetsWithNewConsent() throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 987_654_321)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try queue.enable(code: firstCode)
    now = .init(wall: now.wall + 70, monotonic: now.monotonic + 70)
    queue.record(.lifecycle(.foreground))
    now = .init(wall: now.wall + 31, monotonic: now.monotonic + 30)
    queue.record(.lifecycle(.background))
    let first = try XCTUnwrap(queue.nextBatch())
    let clock = try XCTUnwrap(json(first)["clock_sync"] as? [String: Any])
    XCTAssertEqual(clock["wall_ms"] as? Int64, 1_800_000_000_070)
    XCTAssertEqual(clock["monotonic_ms"] as? Int64, 70)
    XCTAssertEqual(try events(first).map { $0["monotonic_ms"] as? Int64 }, [70, 100])
    XCTAssertTrue(queue.removeBatch(first.id))

    let restored = DiagnosticsQueue(directory: directory, clock: { now })
    now = .init(wall: now.wall + 50, monotonic: now.monotonic + 50)
    restored.record(.lifecycle(.foreground))
    let second = try XCTUnwrap(restored.nextBatch())
    let nextClock = try XCTUnwrap(json(second)["clock_sync"] as? [String: Any])
    XCTAssertEqual(nextClock["monotonic_ms"] as? Int64, 150)
    XCTAssertEqual(try events(second).first?["monotonic_ms"] as? Int64, 150)

    try restored.revoke()
    try restored.enable(code: secondCode)
    restored.record(.lifecycle(.foreground))
    let fresh = try XCTUnwrap(restored.nextBatch())
    let freshClock = try XCTUnwrap(json(fresh)["clock_sync"] as? [String: Any])
    XCTAssertEqual(freshClock["monotonic_ms"] as? Int64, 0)
    XCTAssertEqual(try events(fresh).first?["monotonic_ms"] as? Int64, 0)
  }

  func testWireClockStartsAgainAfterMonotonicClockResets() throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 500_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try queue.enable(code: firstCode)
    now = .init(wall: now.wall + 100_000, monotonic: 8_000)
    let restored = DiagnosticsQueue(directory: directory, clock: { now })
    restored.record(.lifecycle(.foreground))
    let batch = try XCTUnwrap(restored.nextBatch())
    let clock = try XCTUnwrap(json(batch)["clock_sync"] as? [String: Any])
    XCTAssertEqual(clock["monotonic_ms"] as? Int64, 0)
    XCTAssertEqual(try events(batch).first?["monotonic_ms"] as? Int64, 0)
  }

  func testClockCorrectionStartsNewBatchAndExpiresAfterClockJump() throws {
    var now = DiagnosticsTimestamp(wall: 1_795_676_400_000, monotonic: 9_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    queue.setClockCorrection(DiagnosticsClockCorrection(sampledAt: now, offset: -19, uncertainty: 5))
    now = DiagnosticsTimestamp(wall: now.wall + 500, monotonic: now.monotonic + 500)
    queue.record(.lifecycle(.background))
    now = DiagnosticsTimestamp(wall: now.wall + 4_000, monotonic: now.monotonic + 1_000)
    queue.record(.lifecycle(.foreground))

    let uncorrected = try XCTUnwrap(queue.nextBatch())
    queue.removeBatch(uncorrected.id)
    let corrected = try XCTUnwrap(queue.nextBatch())
    queue.removeBatch(corrected.id)
    let afterJump = try XCTUnwrap(queue.nextBatch())
    let measured = try XCTUnwrap(json(corrected)["clock_sync"] as? [String: Any])
    let unavailable = try XCTUnwrap(json(afterJump)["clock_sync"] as? [String: Any])
    XCTAssertEqual(measured["offset_ms"] as? Int, -19)
    XCTAssertEqual(measured["uncertainty_ms"] as? Int, 5)
    XCTAssertTrue(unavailable["offset_ms"] is NSNull)
    XCTAssertTrue(unavailable["uncertainty_ms"] is NSNull)
  }

  private func json(_ batch: DiagnosticsQueuedBatch) throws -> [String: Any] {
    try XCTUnwrap(JSONSerialization.jsonObject(with: batch.body) as? [String: Any])
  }

  private func events(_ batch: DiagnosticsQueuedBatch) throws -> [[String: Any]] {
    try XCTUnwrap(json(batch)["events"] as? [[String: Any]])
  }
}

private final class ConsentRemovalFailure: FileManager, @unchecked Sendable {
  var failConsentRemoval = false
  var failMarkerWrite = false

  override func createDirectory(
    at url: URL, withIntermediateDirectories createIntermediates: Bool,
    attributes: [FileAttributeKey: Any]? = nil
  ) throws {
    if failMarkerWrite && url.pathExtension == "revoked" { throw CocoaError(.fileWriteOutOfSpace) }
    try super.createDirectory(at: url, withIntermediateDirectories: createIntermediates, attributes: attributes)
  }

  override func moveItem(at source: URL, to destination: URL) throws {
    if failMarkerWrite && destination.deletingLastPathComponent().pathExtension == "revoked" {
      throw CocoaError(.fileWriteOutOfSpace)
    }
    try super.moveItem(at: source, to: destination)
  }

  override func removeItem(at url: URL) throws {
    if failConsentRemoval && url.lastPathComponent == "consent.json" {
      throw CocoaError(.fileWriteNoPermission)
    }
    try super.removeItem(at: url)
  }
}
