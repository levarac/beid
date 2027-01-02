// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

final class DiagnosticsQueueTests: XCTestCase {
  private let temporaryRoot = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
  private var directory: URL { temporaryRoot.appendingPathComponent("diagnostics") }
  private let firstCode = "11111111-1111-4111-8111-111111111111." + String(repeating: "ab", count: 32)
  private let secondCode = "22222222-2222-4222-8222-222222222222." + String(repeating: "cd", count: 32)
  private let identity = "01" + String(repeating: "ef", count: 16)

  private func trial(_ code: String? = nil) throws -> DiagnosticsTrial {
    try XCTUnwrap(DiagnosticsTrial(code: code ?? firstCode))
  }

  private func activeTrial(at now: DiagnosticsTimestamp = .now(), code: String? = nil) throws -> DiagnosticsEnrollment {
    return DiagnosticsEnrollment(
      trial: try trial(code), started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
      sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
    )
  }

  override func tearDown() {
    try? FileManager.default.removeItem(at: temporaryRoot)
    super.tearDown()
  }

  func testSharingPreferenceDoesNotFollowRestoredAppData() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.setOptedIn(true)
    XCTAssertTrue(DiagnosticsQueue(directory: directory).isOptedIn)
    // Simulate a restore by copying only entries included in the app backup.
    let files = FileManager.default
    let restoredRoot = temporaryRoot.appendingPathComponent("restore")
    let entries = try files.contentsOfDirectory(
      at: temporaryRoot, includingPropertiesForKeys: [.isExcludedFromBackupKey]
    )
    try files.createDirectory(at: restoredRoot, withIntermediateDirectories: true)
    for item in entries {
      let flags = try item.resourceValues(forKeys: [.isExcludedFromBackupKey])
      if flags.isExcludedFromBackup != true {
        try files.copyItem(at: item, to: restoredRoot.appendingPathComponent(item.lastPathComponent))
      }
    }
    let restored = DiagnosticsQueue(directory: restoredRoot.appendingPathComponent("diagnostics"))
    XCTAssertFalse(restored.isOptedIn)
  }

  func testFreshInstallStartsWithConsentOff() {
    let queue = DiagnosticsQueue(directory: directory)

    XCTAssertFalse(queue.isEnabled, "A fresh install must require explicit consent")
    queue.record(.lifecycle(.foreground))
    XCTAssertNil(queue.nextBatch())
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
  }

  @MainActor
  func testOptInDefaultsOffWhenDiagnosticsAreAvailable() {
    let controller = DiagnosticsController(
      queue: DiagnosticsQueue(directory: directory),
      enroll: { try self.activeTrial() }
    ) { _ in 204 }

    XCTAssertTrue(controller.canUpload)
    XCTAssertFalse(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
  }

  @MainActor
  func testEnrollmentWithoutCodeRollsOverAtCorrectedEnd() async throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let period: Int64 = 3_600_000
    let start = now.wall + 60_000
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let first = try trial()
    let second = try trial(secondCode)
    var enrollments = 0
    let rolledOver = expectation(description: "Enrolled in the next period")
    let controller = DiagnosticsController(queue: queue, enroll: {
      enrollments += 1
      let secondPeriod = enrollments > 1
      let currentStart = secondPeriod ? start + period : start
      if secondPeriod { rolledOver.fulfill() }
      return DiagnosticsEnrollment(
        trial: secondPeriod ? second : first,
        started: currentStart, ended: currentStart + period,
        uploadUntil: currentStart + period + 86_400_000,
        sample: .init(sampledAt: now, offset: 60_000, uncertainty: 0)
      )
    }) { _ in XCTFail("The expired batch must never be sent"); return 202 }

    XCTAssertFalse(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
    try await controller.enable()
    XCTAssertEqual(enrollments, 1)
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertTrue(controller.isEnabled)
    XCTAssertEqual(queue.runID, first.runID)
    XCTAssertTrue(controller.record(.lifecycle(.foreground)))
    let original = try XCTUnwrap(queue.nextBatch())
    XCTAssertEqual(try events(original).count, 1)
    let clock = try XCTUnwrap(json(original)["clock_sync"] as? [String: Any])
    XCTAssertEqual(clock["offset_ms"] as? Int64, 60_000)

    controller.flush()
    now = .init(wall: now.wall + period, monotonic: now.monotonic + period)
    XCTAssertFalse(controller.record(.lifecycle(.background)))
    await Task.yield()
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertFalse(queue.isEnabled)
    XCTAssertNil(queue.nextBatch())

    controller.setForeground(true)
    await fulfillment(of: [rolledOver], timeout: 1)
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertTrue(controller.isEnabled)
    XCTAssertEqual(queue.runID, second.runID)
    XCTAssertTrue(controller.record(.lifecycle(.foreground)))
    let newReport = try XCTUnwrap(queue.nextBatch())
    XCTAssertNotEqual(try json(original)["debug_id"] as? String, try json(newReport)["debug_id"] as? String)
    XCTAssertEqual(try events(newReport).count, 1)
    try controller.revoke()
  }

  @MainActor
  func testLastDetectionOutsideTrialDoesNotInvalidateEarlierEvents() async throws {
    var now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let start = now.wall + 60_000
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: {
      DiagnosticsEnrollment(
        trial: try self.trial(), started: start, ended: start + 600_000, uploadUntil: start + 600_000,
        sample: .init(sampledAt: now, offset: 60_000, uncertainty: 0)
      )
    }) { _ in 202 }
    try await controller.enable()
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
  func testBadEnrollmentNeverActivatesTheQueue() async throws {
    let now = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    for (from, end, upload) in [(1, 100, 100), (-100, 0, 100), (0, 80, 79), (0, 3_600_001, 3_600_001)] {
      let controller = DiagnosticsController(queue: queue, enroll: {
        DiagnosticsEnrollment(
          trial: try self.trial(), started: now.wall + Int64(from), ended: now.wall + Int64(end),
          uploadUntil: now.wall + Int64(upload), sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
        )
      }) { _ in XCTFail("Unexpected upload"); return 202 }
      try await controller.enable()
      XCTAssertTrue(controller.isOptedIn)
      XCTAssertFalse(controller.isEnabled)
      XCTAssertFalse(queue.isEnabled)
      XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
      try controller.revoke()
    }
  }

  @MainActor
  private func startSharing(_ queue: DiagnosticsQueue) async throws {
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial(at: queue.now) }) { _ in
      XCTFail("Unexpected upload while setting up restored sharing")
      return 202
    }
    try await controller.enable()
    XCTAssertTrue(controller.isEnabled)
  }

  @MainActor
  func testOfflineRestoreWaitsForConfirmationThenSendsTheOriginalReport() async throws {
    let original = DiagnosticsQueue(directory: directory)
    try await startSharing(original)
    original.record(.lifecycle(.foreground))
    let report = try XCTUnwrap(original.nextBatch())
    let queue = DiagnosticsQueue(directory: directory)
    let offline = expectation(description: "First verification failed")
    let uploaded = expectation(description: "Original report sent after confirmation")
    var attempts = 0
    var sent = [Data]()
    let controller = DiagnosticsController(queue: queue, enroll: {
      XCTAssertEqual(queue.runID, original.runID)
      attempts += 1
      if attempts == 1 {
        offline.fulfill()
        throw URLError(.notConnectedToInternet)
      }
      return try self.activeTrial()
    }) { bytes in
      sent.append(bytes)
      uploaded.fulfill()
      return 202
    }
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertTrue(controller.isPaused)
    controller.setForeground(true)
    await fulfillment(of: [offline], timeout: 1)
    XCTAssertTrue(controller.isOptedIn)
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
  func testOfflineRestoreDropsExpiredRunAndAllowsOptOut() async throws {
    var wall: Int64 = 1_800_000_000_000
    let queue = DiagnosticsQueue(directory: directory, clock: { .init(wall: wall, monotonic: wall) })
    try await startSharing(queue)
    queue.record(.lifecycle(.foreground))
    wall += 1_000
    queue.seal()
    let first = expectation(description: "Check while offline")
    let second = expectation(description: "Recheck while still offline")
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: {
      attempts += 1
      (attempts == 1 ? first : second).fulfill()
      throw URLError(.timedOut)
    }) { _ in XCTFail("Sent without confirmation"); return 202 }
    controller.setForeground(true)
    await fulfillment(of: [first], timeout: 1)
    XCTAssertTrue(queue.hasSealedBatch)
    controller.setForeground(false)
    wall += 59_000
    controller.setForeground(true)
    await fulfillment(of: [second], timeout: 1)
    XCTAssertFalse(queue.hasSealedBatch)
    XCTAssertFalse(queue.isEnabled)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertTrue(controller.isOptedIn)
    try controller.revoke()
    XCTAssertFalse(controller.isOptedIn)
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
  }

  @MainActor
  func testPausedTrialRetriesOnlyInForegroundAndCannotResumeAfterOptOut() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    try await startSharing(queue)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let offline = expectation(description: "Offline before leaving the app")
    var leaveApp: (() -> Void)?
    let retrying = expectation(description: "Timed retry after returning to the app")
    let finished = expectation(description: "Delayed response after opt-out")
    var response: CheckedContinuation<Void, Never>?
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: {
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
      return try self.activeTrial()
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
    XCTAssertFalse(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(controller.consentGeneration)
    XCTAssertFalse(queue.isEnabled)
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
  func testRestoredRunCannotReactivatePastItsLocalDeadlineAfterReboot() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 10_000)
    let original = DiagnosticsQueue(directory: directory, clock: { now })
    try await startSharing(original)
    original.record(.lifecycle(.foreground))
    original.seal()
    now = .init(wall: start + 60_000, monotonic: 100)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let checked = expectation(description: "Attempted enrollment after reboot")
    let controller = DiagnosticsController(queue: queue, enroll: {
      checked.fulfill()
      // Even if the receiver reused the same run ID, expired local consent
      // must not permit it to revive the saved reports or install ID.
      return try self.activeTrial(at: now)
    }) { _ in XCTFail("Sent after local expiry"); return 202 }

    controller.setForeground(true)
    await fulfillment(of: [checked], timeout: 1)
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertTrue(controller.isPaused)
    XCTAssertFalse(queue.isEnabled)
    XCTAssertNil(queue.nextBatch())
    XCTAssertThrowsError(try queue.enable(code: firstCode))
    try controller.revoke()
  }

  @MainActor
  func testEnrollmentResponseCannotReviveRestoredRunAfterItsLocalDeadline() async throws {
    let start: Int64 = 1_800_000_000_000
    var now = DiagnosticsTimestamp(wall: start, monotonic: 0)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    try await startSharing(queue)
    let checked = expectation(description: "Response arrived after expiry")
    let restored = DiagnosticsController(queue: queue, enroll: {
      now = .init(wall: start + 60_000, monotonic: 60_000)
      checked.fulfill()
      return try self.activeTrial(at: now)
    }) { _ in XCTFail("Unexpected upload"); return 202 }

    restored.setForeground(true)
    await fulfillment(of: [checked], timeout: 1)
    XCTAssertTrue(restored.isOptedIn)
    XCTAssertFalse(restored.isEnabled)
    XCTAssertFalse(queue.isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))
    try restored.revoke()
  }

  @MainActor
  func testIdleEnrollmentDropsTheRestoredRunAndKeepsOptIn() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    try await startSharing(queue)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let idle = expectation(description: "Receiver reports idle")
    let controller = DiagnosticsController(queue: queue, enroll: {
      idle.fulfill()
      return nil
    }) { _ in
      XCTFail("Sent while collection was idle")
      return 202
    }
    XCTAssertTrue(controller.isOptedIn)
    controller.setForeground(true)
    await fulfillment(of: [idle], timeout: 1)
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertTrue(controller.isPaused)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertEqual(controller.stopReason, .idle)
    XCTAssertFalse(queue.hasSealedBatch)
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    XCTAssertThrowsError(try queue.enable(code: firstCode))

    let checked = expectation(description: "Relaunch enrolls with saved opt-in")
    let relaunched = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), enroll: {
      checked.fulfill()
      return try self.activeTrial(code: self.secondCode)
    }) { _ in XCTFail("Idle reports survived relaunch"); return 202 }
    XCTAssertTrue(relaunched.isOptedIn)
    XCTAssertFalse(relaunched.isEnabled)
    relaunched.setForeground(true)
    await fulfillment(of: [checked], timeout: 1)
    XCTAssertTrue(relaunched.isEnabled)
    try relaunched.revoke()

    let optedOut = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), upload: nil)
    XCTAssertFalse(optedOut.isOptedIn)
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
  }

  @MainActor
  func testUnavailableUploadCannotActivateOrRestoreConsent() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let unavailable = DiagnosticsController(queue: queue, upload: nil)
    do {
      try await unavailable.enable()
      XCTFail("Enabled without an uploader")
    } catch DiagnosticsQueue.Failure.uploadUnavailable {}
    XCTAssertFalse(unavailable.isEnabled)
    XCTAssertFalse(queue.isEnabled)

    try await startSharing(queue)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    let restored = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), upload: nil)
    XCTAssertFalse(restored.isEnabled)
    XCTAssertTrue(restored.isOptedIn)
    XCTAssertEqual(restored.stopReason, .authorization, "this build cannot send, and the connection is not the cause")
    XCTAssertFalse(DiagnosticsQueue(directory: directory).isEnabled)
    try restored.revoke()
  }

  @MainActor
  func testLegacyCodeConsentResetsToOffAndPurgesPendingReports() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    queue.seal()
    XCTAssertTrue(queue.hasSealedBatch)

    let restored = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), enroll: {
      XCTFail("Legacy consent must not trigger enrollment")
      return try self.activeTrial()
    }) { _ in XCTFail("Legacy consent must not upload"); return 202 }
    restored.setForeground(true)
    restored.flush()
    await Task.yield()
    XCTAssertFalse(restored.isOptedIn)
    XCTAssertFalse(restored.isEnabled)
    XCTAssertNil(restored.consentGeneration)
    let cleanedQueue = DiagnosticsQueue(directory: directory)
    XCTAssertFalse(cleanedQueue.isEnabled)
    XCTAssertNil(cleanedQueue.nextBatch())
  }

  @MainActor
  func testTerminalRejectionsStopSharingAndPurgeQueuedData() async throws {
    let statuses: [(Int, DiagnosticsController.StopReason)] = [
      (401, .authorization), (404, .unknownTrial), (410, .expired), (422, .limit)
    ]
    for (status, reason) in statuses {
      let location = directory.appendingPathComponent(String(status))
      let queue = DiagnosticsQueue(directory: location)
      let attempted = expectation(description: "Received response")
      let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { _ in
        attempted.fulfill()
        return status
      }
      try await controller.enable()
      controller.record(.lifecycle(.foreground))
      controller.flush()
      await fulfillment(of: [attempted], timeout: 1)
      XCTAssertFalse(controller.isEnabled, "HTTP \(status)")
      XCTAssertTrue(controller.isOptedIn)
      XCTAssertEqual(controller.stopReason, reason)
      XCTAssertNil(queue.nextBatch())
      XCTAssertFalse(DiagnosticsQueue(directory: location).isEnabled)
      try controller.revoke()
    }
  }

  @MainActor
  func testRefusedRedirectKeepsTheOriginalDiagnosticsBatch() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let attempted = expectation(description: "Upload returned a redirect")
    var sent: Data?
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { bytes in
      sent = bytes
      attempted.fulfill()
      return 307
    }
    try await controller.enable()
    controller.record(.lifecycle(.foreground))
    controller.flush()
    await fulfillment(of: [attempted], timeout: 1)
    let original = try XCTUnwrap(sent)
    XCTAssertEqual(queue.nextBatch()?.body, original)
    XCTAssertEqual(DiagnosticsQueue(directory: directory).nextBatch()?.body, original)
    try controller.revoke()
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
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { _ in
      uploadCalled.fulfill()
      return 202
    }
    controller.setForeground(true)
    controller.record(.lifecycle(.foreground))
    controller.flush()
    try await controller.enable()
    controller.record(.lifecycle(.background))
    controller.flush()
    try controller.revoke()
    await fulfillment(of: [uploadCalled], timeout: 0.05)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(queue.nextBatch())
  }

  @MainActor
  func testOptOutDuringInitialEnrollmentDiscardsItsResponse() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let enrollmentStarted = expectation(description: "Initial enrollment started")
    var response: CheckedContinuation<Void, Never>?
    let controller = DiagnosticsController(queue: queue, enroll: {
      await withCheckedContinuation { continuation in
        response = continuation
        enrollmentStarted.fulfill()
      }
      return try self.activeTrial()
    }) { _ in XCTFail("Uploaded after opting out"); return 202 }

    let enabling = Task { try await controller.enable() }
    await fulfillment(of: [enrollmentStarted], timeout: 1)
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertTrue(controller.isChecking)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertFalse(controller.record(.lifecycle(.foreground)))

    try controller.revoke()
    response?.resume()
    do {
      try await enabling.value
    } catch is CancellationError {}
    XCTAssertFalse(controller.isChecking)
    XCTAssertFalse(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(controller.consentGeneration)
    XCTAssertNil(queue.nextBatch())

    let relaunched = DiagnosticsController(queue: DiagnosticsQueue(directory: directory), enroll: {
      XCTFail("Enrollment attempted after relaunch with sharing off")
      return nil
    }) { _ in XCTFail("Uploaded after relaunch with sharing off"); return 202 }
    relaunched.setForeground(true)
    await Task.yield()
    XCTAssertFalse(relaunched.isOptedIn)
    XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
  }

  @MainActor
  func testOfflineRevocationCancelsInFlightUploadAndCannotTouchNewConsent() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let uploadStarted = expectation(description: "Offline upload began")
    let uploadCancelled = expectation(description: "In-flight upload task cancelled")
    var currentCode = firstCode
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial(code: currentCode) }) { _ in
      uploadStarted.fulfill()
      do {
        try await Task.sleep(for: .seconds(30))
        return 202
      } catch {
        uploadCancelled.fulfill()
        throw error
      }
    }
    try await controller.enable()
    controller.record(.lifecycle(.foreground))
    controller.flush()
    await fulfillment(of: [uploadStarted], timeout: 1)

    try controller.revoke()
    try await controller.enable()
    XCTAssertTrue(controller.isOptedIn)
    XCTAssertFalse(controller.isEnabled, "Revoked trial must stay off")
    XCTAssertNil(queue.nextBatch())
    XCTAssertNotNil(controller.resumeTime)
    try controller.revoke()
    currentCode = secondCode
    try await controller.enable()
    XCTAssertTrue(controller.isEnabled)
    controller.record(.lifecycle(.foreground))
    let reopted = try XCTUnwrap(queue.nextBatch())
    await fulfillment(of: [uploadCancelled], timeout: 1)
    XCTAssertEqual(queue.nextBatch(), reopted)
    try controller.revoke()
  }

  @MainActor
  func testAPassedResumeTimeGivesWayToTheReasonOfTheFailedCheck() async throws {
    let start = DiagnosticsTimestamp(wall: 1_800_000_000_000, monotonic: 1_000)
    var now = start
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let (ticks, advance) = AsyncStream<Void>.makeStream()
    defer { advance.finish() }
    var attempts = 0
    let controller = DiagnosticsController(queue: queue, enroll: {
      attempts += 1
      guard attempts < 3 else { throw URLError(.notConnectedToInternet) }
      return try self.activeTrial(at: start)
    }, sleepBeforeVerification: { delay in
      if attempts == 2 { XCTAssertEqual(delay, .seconds(60)) }
      for await _ in ticks { return }
    }) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable()
    try controller.revoke()
    try await controller.enable()
    XCTAssertEqual(controller.resumeTime, Date(timeIntervalSince1970: 1_800_000_060))
    XCTAssertEqual(controller.stopReason, .expired)

    now = .init(wall: start.wall + 60_000, monotonic: start.monotonic + 60_000)
    advance.yield(())
    await controller.waitForCurrentVerification()
    XCTAssertEqual(attempts, 3)
    XCTAssertEqual(controller.stopReason, .unavailable)
    XCTAssertNil(controller.resumeTime)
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

  func testRestoreIgnoresAnOutOfRangeWallClockAndKeepsTheNextBatch() throws {
    let queue = DiagnosticsQueue(directory: directory)
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    let first = try XCTUnwrap(queue.nextBatch())
    let url = directory.appendingPathComponent(first.id.uuidString.lowercased() + ".json")
    var body = try json(first)
    var clock = try XCTUnwrap(body["clock_sync"] as? [String: Any])
    clock["wall_ms"] = Int64.min
    body["clock_sync"] = clock
    try JSONSerialization.data(withJSONObject: body).write(to: url)
    queue.record(.lifecycle(.background))
    queue.seal()

    let restored = DiagnosticsQueue(directory: directory)
    let next = try XCTUnwrap(restored.nextBatch())
    XCTAssertEqual(try events(next).first?["seq"] as? Int, 2)
    XCTAssertTrue(restored.removeBatch(next.id))
    XCTAssertNil(restored.nextBatch())
  }

  func testSealedBatchExpires24HoursAfterTheFirstEvent() throws {
    let start: Int64 = 1_800_000_000_000
    var wall = start
    let queue = DiagnosticsQueue(directory: directory, clock: { .init(wall: wall, monotonic: wall) })
    try queue.enable(code: firstCode)
    queue.record(.lifecycle(.foreground))
    wall += 1_000
    queue.seal()
    XCTAssertTrue(queue.hasSealedBatch)

    wall = start + 86_399_999
    queue.pruneExpiredBatches()
    XCTAssertTrue(queue.hasSealedBatch)
    wall += 1
    queue.pruneExpiredBatches()
    XCTAssertFalse(queue.hasSealedBatch)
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
    let controller = DiagnosticsController(queue: queue, enroll: {
      DiagnosticsEnrollment(
        trial: try self.trial(), started: start, ended: start + 900_000, uploadUntil: start + 900_000,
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
    try await controller.enable()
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
    let controller = DiagnosticsController(queue: queue, enroll: {
      XCTAssertEqual(checking?.isChecking, true)
      XCTAssertEqual(checking?.record(detection), false)
      await Task.yield()
      return DiagnosticsEnrollment(
        trial: try self.trial(), started: start, ended: start + 900_000, uploadUntil: start + 900_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    checking = controller
    controller.refreshClock = { unexpected.fulfill() }
    try await controller.enable()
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
    let controller = DiagnosticsController(queue: queue, enroll: {
      DiagnosticsEnrollment(
        trial: try self.trial(), started: start, ended: start + 900_000, uploadUntil: start + 900_000,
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
    try await controller.enable()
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
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable()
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
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable()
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
    var currentCode = firstCode
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial(code: currentCode) }) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable()
    controller.recordLastDetection(displayID: "a", rpid: identity, timestamp: Date(), reason: .detection)
    controller.recordRadarProjection(["a"])
    XCTAssertEqual(try events(XCTUnwrap(queue.nextBatch())).last?["kind"] as? String, "radar_peer_rendered")
    try controller.revoke()
    controller.resetRadarAssociations()
    XCTAssertFalse(controller.isEnabled)
    XCTAssertNil(queue.nextBatch())

    currentCode = secondCode
    try await controller.enable()
    XCTAssertTrue(controller.isEnabled)
    controller.resetRadarAssociations()
    controller.recordRadarProjection([])
    XCTAssertNil(queue.nextBatch())
    try controller.revoke()
  }

  @MainActor
  func testVisiblePeerRotationClosesTheRenderedAliasAndOpensItsReplacement() async throws {
    let queue = DiagnosticsQueue(directory: directory)
    let controller = DiagnosticsController(queue: queue, enroll: { try self.activeTrial() }) { _ in 202 }
    controller.setForeground(true)
    try await controller.enable()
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
    let key = (0...31).map { String(format: "%02x", $0) }.joined()
    let trial = try trial("11111111-1111-4111-8111-111111111111." + key)
    let queue = DiagnosticsQueue(directory: directory, clock: { now })
    let controller = DiagnosticsController(queue: queue, enroll: {
      DiagnosticsEnrollment(
        trial: trial, started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
        sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
      )
    }) { _ in 202 }
    let rpid = "01" + (240...255).map { String(format: "%02x", $0) }.joined()
    let displayID = "synthetic-stable-display-id"
    controller.setForeground(true)
    try await controller.enable()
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
    // Refuse recursive deletion too, otherwise the parent removal bypasses
    // the fixture and the restart never encounters the revoked file.
    if failConsentRemoval && (url.lastPathComponent == "consent.json"
      || fileExists(atPath: url.appendingPathComponent("consent.json").path)) {
      throw CocoaError(.fileWriteNoPermission)
    }
    try super.removeItem(at: url)
  }
}
