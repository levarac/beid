// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import BeidSharedKit
import CryptoKit
import Foundation
import Network
import XCTest
@testable import Beid

@MainActor
private final class DeferredEventDefinitionContextProvider: EventDefinitionContextProvider {
  private let verified: VerifiedSubmissionDefinition
  private(set) var requestedEventIds: [String] = []
  private var completions: [(VerifiedSubmissionDefinition?, String?) -> Void] = []

  var pendingResolutionCount: Int { completions.count }

  init(configuration: ExportedKotlinPackages.org.levarac.parallax.submission
    .SubmissionOperatorConfiguration) {
    verified = VerifiedSubmissionDefinition(configuration: configuration)
  }

  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    requestedEventIds.append(eventIdHex)
    completions.append(completion)
  }

  func resolveAll() {
    let pending = completions
    completions.removeAll()
    pending.forEach { $0(verified, nil) }
  }
}

@MainActor
private final class RecordingRegistryLookup {
  private let verified: VerifiedSubmissionDefinition
  private(set) var requestedEventIds: [String] = []

  init(configuration: ExportedKotlinPackages.org.levarac.parallax.submission
    .SubmissionOperatorConfiguration) {
    verified = VerifiedSubmissionDefinition(configuration: configuration)
  }

  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    requestedEventIds.append(eventIdHex)
    DispatchQueue.main.async { [verified] in
      completion(verified, nil)
    }
  }
}

@MainActor
final class ReportSubmissionOperatorIntegrationTests: XCTestCase {
  func testStoredDefinitionEndpointWithQueryAndFragmentReachesTheSendingPermissionCheck() throws {
    let endpoint = try XCTUnwrap(URL(string: "https://operator.example:8443/v1/observations"))
    let directory = try makeIsolatedDirectory(named: "beid-restore-endpoint")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    _ = try seedPendingRecords(
      count: 1, endpoint: endpoint, fileURL: fileURL, endpointSuffix: "?mode=full#fragment"
    )
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      hasViewedFirstUploadNotice: { false }
    ))
    defer { runtime.stop() }
    var notices = 0
    runtime.onFirstUploadNoticeRequired = { notices += 1 }

    runtime.submitPending()
    XCTAssertEqual(notices, 1)
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0)
  }

  func testSavedReportDoesNotBeginSubmissionBeforeFirstUploadNotice() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      holdResponses: true
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-first-upload-notice")
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)[0]
    let suite = "beid-first-upload-\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    defer { defaults.removePersistentDomain(forName: suite) }
    let key = "firstUploadNotice.continued.v1_1"
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      hasViewedFirstUploadNotice: nil, markFirstUploadNoticeViewed: nil,
      noticeDefaults: defaults
    ))
    defer { runtime.stop() }
    var notices = 0
    runtime.onFirstUploadNoticeRequired = { notices += 1 }

    runtime.submitPending()

    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0, "no submission attempt before Continue")
    let saved = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    XCTAssertEqual(saved.id, record.id)
    XCTAssertEqual(saved.submissionState, .prepared, "the saved report must remain queued")
    XCTAssertEqual(saved.signedObservationHex, record.signedObservationHex)
    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertEqual(notices, 1)
    XCTAssertFalse(defaults.bool(forKey: key))

    runtime.continueAfterFirstUploadNotice()
    XCTAssertTrue(defaults.bool(forKey: key))
    try await server.waitFor(postCount: 1, whileSubmitting: runtime)
    XCTAssertEqual(server.postBodies.first, Data(hexEncoded: record.signedObservationHex))
    server.releaseResponses()
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: runtime, server: server)
    runtime.stop()

    let next = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL, creationOffset: 1)[0]
    let relaunched = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      hasViewedFirstUploadNotice: nil, markFirstUploadNoticeViewed: nil,
      noticeDefaults: defaults
    ))
    defer { relaunched.stop() }
    relaunched.submitPending()
    try await server.waitFor(postCount: 2, whileSubmitting: relaunched)
    XCTAssertEqual(server.postBodies.last, Data(hexEncoded: next.signedObservationHex))
    XCTAssertEqual(notices, 1)
  }

  func testWithdrawalWhileLookupIsPendingStopsRepostUntilPermissionReturns() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      holdResponses: true
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-withdraw-in-flight")
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)[0]
    _ = try ReportSubmissionStore(fileURL: fileURL).markSubmitting(for: record.id)
    let suite = "withdraw-\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    defer { defaults.removePersistentDomain(forName: suite) }
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      hasViewedFirstUploadNotice: nil, markFirstUploadNoticeViewed: nil, noticeDefaults: defaults
    ))
    defer { runtime.stop() }
    runtime.allowSendingAtJoin()
    try await server.waitFor(postCount: 0, getCount: 1, whileSubmitting: runtime)
    runtime.withdrawSendingPermission()
    XCTAssertFalse(runtime.hasSendingPermission)
    server.releaseResponses()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingRecords.first?.signedObservationHex,
                   record.signedObservationHex)
    runtime.submitPendingOnNaturalTrigger()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0)
    XCTAssertEqual(server.getCount, 1)
    runtime.allowSendingAtJoin()
    try await server.waitFor(postCount: 1, getCount: 2, whileSubmitting: runtime)
    XCTAssertEqual(server.postBodies.first, Data(hexEncoded: record.signedObservationHex))
  }

  func testLegacyRecordReachesOperatorAndExcludedSubmittingRecordOnlyChecksReceipt() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      terminalPostFailures: 1, terminalStatus: 422
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-stored-bounds")
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 2, endpoint: endpoint, fileURL: fileURL)
    _ = try ReportSubmissionStore(fileURL: fileURL).markSubmitting(for: records[1].id)
    var rows = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: fileURL)) as? [[String: Any]])
    for index in rows.indices {
      if rows[index]["id"] as? String == records[0].id.uuidString {
        rows[index]["validFrom"] = nil
        rows[index]["validUntil"] = nil
      } else {
        rows[index]["validUntil"] = 1_791_323_999
      }
    }
    try JSONSerialization.data(withJSONObject: rows).write(to: fileURL)
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    let store = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(server.postBodies, [try XCTUnwrap(Data(hexEncoded: records[0].signedObservationHex))])
    XCTAssertEqual(server.getCount, 1)
    XCTAssertEqual(store.records.first { $0.id == records[0].id }?.terminalErrorCode, "rejected")
    XCTAssertEqual(store.records.first { $0.id == records[1].id }?.terminalErrorCode, "invalid_configuration")
    XCTAssertTrue(store.pendingRecords.isEmpty)
  }

  func testSubmittingRecoveryWaitsForFirstUploadNotice() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      holdResponses: true
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-first-upload-recovery")
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)[0]
    _ = try ReportSubmissionStore(fileURL: fileURL).markSubmitting(for: record.id)
    var viewed = false
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      hasViewedFirstUploadNotice: { viewed }, markFirstUploadNoticeViewed: { viewed = true }
    ))
    defer { runtime.stop() }
    runtime.submitPendingOnNaturalTrigger()
    runtime.submitPending()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).records.first?.submissionState, .submitting)
    runtime.continueAfterFirstUploadNotice()
    try await server.waitFor(postCount: 0, getCount: 1, whileSubmitting: runtime)
    XCTAssertEqual(server.postCount, 0)
    server.releaseResponses()
    try await server.waitFor(postCount: 1, getCount: 1, whileSubmitting: runtime)
    XCTAssertEqual(server.postBodies.first, Data(hexEncoded: record.signedObservationHex))
  }

  func testDecliningLimitsTheNoticeToOnceAcrossWindowClosesInOneSensingSession() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-first-upload-sensing")
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let saved = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)[0]
    let cryptography = TestSensingCryptography()
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography, fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, hasViewedFirstUploadNotice: { false }
    ))
    let coordinator = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "verified-definition-event", eventIdHex: eventIdHex)
    let joined = try await SubmissionTestWait.until {
      coordinator.relayGateJoinedEventIdHexForTesting == self.eventIdHex
    }
    guard joined else { return XCTFail("sensing did not join") }

    var notices = 0
    func declineIfRequested() {
      if coordinator.firstUploadNoticeRequested {
        notices += 1
        coordinator.dismissFirstUploadNotice()
      }
    }
    declineIfRequested()
    for enin in [7, 8] {
      for index in 0..<BeidConfig.eventConfirmThreshold {
        coordinator.handleDetection(
          enin: enin, rpid: "01" + String(format: "%032x", index + 1),
          detectedDisplayId: DetectionFixture.displayId(device: index),
          reporterRpid: "01" + String(repeating: "aa", count: 16)
        )
      }
      guard case .recording = coordinator.phase else { return XCTFail("Expected active recording") }
      coordinator.checkpointOpenWindowForBackgrounding()
      declineIfRequested()
      coordinator.retryPendingSubmissionsOnForeground()
      declineIfRequested()
    }
    XCTAssertEqual(notices, 1, "Notice presentations per sensing session")
    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertTrue(scheduler.entries.isEmpty)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).record(id: saved.id), saved)

    _ = coordinator.stopSensing()
    XCTAssertFalse(coordinator.firstUploadNoticeRequested)
    coordinator.retryPendingSubmissionsOnForeground()
    XCTAssertTrue(coordinator.firstUploadNoticeRequested, "A later natural trigger may ask again")
  }

  func testSingleOriginRetriesAfterStoreWriteFailuresWithoutAnotherTrigger() async throws {
    for boundary in ["submitting", "receipt", "terminal"] {
      let server = try StubOperatorServer(
        eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
        signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
        holdResponses: boundary != "submitting",
        terminalPostFailures: boundary == "terminal" ? 2 : 0,
        terminalStatus: 400
      )
      defer { server.stop() }
      let endpoint = try await server.start()
      let directory = try makeIsolatedDirectory(named: "beid-single-origin-\(boundary)")
      defer { try? FileManager.default.removeItem(at: directory) }
      let fileURL = directory.appendingPathComponent("report-submissions.json")
      let backup = directory.appendingPathComponent("preserved.json")
      _ = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)
      let scheduler = ManualReportSubmissionRetryScheduler()
      let runtime = try XCTUnwrap(makeRuntime(
        endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
        cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
        retryScheduler: scheduler, now: { scheduler.now }
      ))
      defer { runtime.stop() }
      if boundary != "submitting" {
        runtime.submitPending()
        try await server.waitFor(postCount: 1, whileSubmitting: runtime)
      }
      try FileManager.default.moveItem(at: fileURL, to: backup)
      try FileManager.default.createDirectory(at: fileURL, withIntermediateDirectories: false)
      if boundary == "submitting" {
        runtime.submitPending()
      } else {
        server.releaseResponses()
      }
      try await waitForSubmissionIdle(runtime) { server.timeoutDiagnostics }
      XCTAssertEqual(scheduler.entries.map(\.deadline), [2], boundary)
      if boundary == "submitting" {
        scheduler.advance(by: 2)
        XCTAssertEqual(server.postCount, 0)
        XCTAssertEqual(scheduler.entries.map(\.deadline), [2, 6])
      }

      try FileManager.default.removeItem(at: fileURL)
      try FileManager.default.moveItem(at: backup, to: fileURL)
      scheduler.advance(by: boundary == "submitting" ? 4 : 2)
      try await waitForSubmissionIdle(runtime) { server.timeoutDiagnostics }
      let record = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
      if boundary == "terminal" {
        XCTAssertEqual(record.terminalErrorCode, "http_error")
      } else {
        XCTAssertEqual(record.submissionState, .accepted)
      }
      XCTAssertEqual(server.postCount, boundary == "terminal" ? 2 : 1)
      XCTAssertEqual(server.getCount, boundary == "submitting" ? 0 : 1)
      XCTAssertTrue(scheduler.entries.allSatisfy(\.cancelled))
    }
  }

  func testStoreWriteFailuresRearmAnotherOriginsPendingRetry() async throws {
    for boundary in ["submitting", "receipt", "terminal"] {
      let failing = try StubOperatorServer(
        eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
        signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
        transientPostFailures: 10_000
      )
      let other = try StubOperatorServer(
        eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
        signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
        holdResponses: boundary != "submitting",
        terminalPostFailures: boundary == "terminal" ? 10_000 : 0,
        terminalStatus: 400
      )
      defer { failing.stop(); other.stop() }
      let failedEndpoint = try await failing.start()
      let otherEndpoint = try await other.start()
      let directory = try makeIsolatedDirectory(named: "beid-store-write-\(boundary)")
      defer { try? FileManager.default.removeItem(at: directory) }
      let fileURL = directory.appendingPathComponent("report-submissions.json")
      let backupURL = directory.appendingPathComponent("preserved-submissions.json")
      _ = try seedPendingRecords(count: 1, endpoint: failedEndpoint, fileURL: fileURL)
      let next = try seedPendingRecords(count: 1, endpoint: otherEndpoint, fileURL: fileURL, creationOffset: 1)[0]
      let scheduler = ManualReportSubmissionRetryScheduler()
      let runtime = try XCTUnwrap(makeRuntime(
        endpoint: failedEndpoint, receiptPublicKeyHex: receiptKeyHex,
        cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
        retryScheduler: scheduler, now: { scheduler.now }
      ))
      defer { runtime.stop() }
      // Preserve the real durable file, then replace its destination with a
      // directory so the next atomic store write actually fails.
      let blockWrites = {
        try FileManager.default.moveItem(at: fileURL, to: backupURL)
        try FileManager.default.createDirectory(at: fileURL, withIntermediateDirectories: false)
      }
      var blocked = false
      if boundary == "submitting" {
        scheduler.onSchedule = {
          guard !blocked else { return }
          do { try blockWrites(); blocked = true }
          catch { XCTFail("could not set up store-write failure: \(error)") }
        }
      }
      runtime.submitPending()
      if boundary != "submitting" {
        try await other.waitFor(postCount: 1, whileSubmitting: runtime)
        try blockWrites()
        blocked = true
        other.releaseResponses()
      }
      let diagnostics = { "\(boundary): \(failing.timeoutDiagnostics); \(other.timeoutDiagnostics)" }
      try await waitForSubmissionIdle(runtime, diagnostics: diagnostics)
      XCTAssertTrue(blocked, diagnostics())
      scheduler.onSchedule = nil
      XCTAssertEqual(scheduler.entries.filter { !$0.cancelled }.count, 1,
                     "\(boundary) write failure must preserve the other origin's wakeup")
      XCTAssertEqual(scheduler.entries.last?.deadline, 2)
      try FileManager.default.removeItem(at: fileURL)
      try FileManager.default.moveItem(at: backupURL, to: fileURL)
      scheduler.advance(by: 2)
      try await waitForSubmissionIdle(runtime, diagnostics: diagnostics)
      let record = ReportSubmissionStore(fileURL: fileURL).records.first { $0.id == next.id }
      if boundary == "terminal" {
        XCTAssertEqual(record?.terminalErrorCode, "http_error", diagnostics())
      } else {
        XCTAssertEqual(record?.submissionState, .accepted, diagnostics())
      }
      XCTAssertEqual(failing.postCount, 2, "the other origin retried without an external trigger")
      XCTAssertEqual(other.postCount, boundary == "terminal" ? 2 : 1,
                     "a stored receipt is looked up rather than posted again")
      XCTAssertEqual(other.getCount, boundary == "submitting" ? 0 : 1)
    }
  }

  func testUnavailableOldestOperatorDoesNotBlockHealthyNewerOperator() async throws {
    let failing = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      transientPostFailures: 10_000
    )
    let healthy = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey
    )
    defer { failing.stop(); healthy.stop() }
    let failedEndpoint = try await failing.start()
    let healthyEndpoint = try await healthy.start()
    let directory = try makeIsolatedDirectory(named: "beid-independent-operators")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let oldest = try seedPendingRecords(count: 1, endpoint: failedEndpoint, fileURL: fileURL)[0]
    let newer = try seedPendingRecords(count: 1, endpoint: healthyEndpoint, fileURL: fileURL, creationOffset: 1)[0]
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: failedEndpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    let diagnostics = { "failing: \(failing.timeoutDiagnostics); healthy: \(healthy.timeoutDiagnostics)" }
    try await waitForSubmissionIdle(runtime, diagnostics: diagnostics)
    let store = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(store.records.first(where: { $0.id == newer.id })?.submissionState, .accepted, diagnostics())
    XCTAssertEqual(store.pendingRecords.map(\.id), [oldest.id])
    XCTAssertNil(store.pendingRecords.first?.terminalErrorCode)
    XCTAssertEqual(failing.postCount, 1)
    XCTAssertEqual(healthy.postCount, 1)
    XCTAssertEqual(scheduler.now, 0, "healthy work drains without advancing the failed operator's timer")
    XCTAssertEqual(scheduler.entries.filter { !$0.cancelled }.count, 1)
    XCTAssertEqual(scheduler.entries.last?.deadline, 2, "healthy success must not reset another operator's backoff")
  }

  func testNoResponseTransportFailurePreservesQueueAndRetriesAfterConnectivityReturns() async throws {
    let reservation = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey
    )
    let endpoint = try await reservation.start()
    try await reservation.stopAndWait()
    let directory = try makeIsolatedDirectory(named: "beid-offline-recovery")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 2, endpoint: endpoint, fileURL: fileURL)

    // A closed loopback port exercises the real URLSession/KMP mapping,
    // rather than manufacturing a SubmissionResult in the test.
    let client = ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionClient()
    defer { client.close() }
    let observation = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission
        .restoreStoredObservation(signedBytesHex: records[0].signedObservationHex)
    )
    let configuration = try makeConfiguration(endpoint: endpoint)
    let result = await withCheckedContinuation {
      (continuation: CheckedContinuation<ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult, Never>) in
      client.submit(observation: observation, configuration: configuration) {
        continuation.resume(returning: $0)
      }
    }
    XCTAssertFalse(result.isSuccess)
    XCTAssertEqual(result.statusCode, 0)
    XCTAssertEqual(result.errorCode, "http_error")
    XCTAssertFalse(result.isRetryable, "shared classification stays unchanged; iOS owns this recovery")

    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    try await waitForSubmissionIdle(runtime, diagnostics: { reservation.timeoutDiagnostics })
    let offline = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(offline.pendingRecords.count, 2, "offline must not terminally drain the queue")
    XCTAssertTrue(offline.records.allSatisfy { $0.terminalErrorCode == nil })
    XCTAssertEqual(offline.records.first(where: { $0.id == records[0].id })?.submissionState, .submitting)
    XCTAssertTrue(offline.records.first(where: { $0.id == records[0].id })?.hasFailedSendAttempt == true)
    XCTAssertTrue(offline.hasRecordsWaitingToSend(at: records[0].createdAt, isSessionActive: false))
    XCTAssertEqual(offline.records.first(where: { $0.id == records[1].id })?.submissionState, .prepared)
    let retry = try XCTUnwrap(scheduler.entries.first, "offline must arm the shared retry gate")
    XCTAssertEqual(retry.deadline, 2)

    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      port: XCTUnwrap(NWEndpoint.Port(rawValue: UInt16(try XCTUnwrap(endpoint.port))))
    )
    defer { server.stop() }
    let recoveredEndpoint = try await server.start()
    XCTAssertEqual(recoveredEndpoint, endpoint)
    scheduler.advance(by: 2)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    let savedRecords = ReportSubmissionStore(fileURL: fileURL).records
    XCTAssertEqual(savedRecords.map(\.submissionState), [.accepted, .accepted], server.diagnostics)
    XCTAssertEqual(server.postCount, 2)
    XCTAssertEqual(server.getCount, 1, "check the oldest uncertain POST before reposting")
    XCTAssertEqual(server.maximumInFlight, 1)
    XCTAssertEqual(server.postBodies, try records.map { try XCTUnwrap(Data(hexEncoded: $0.signedObservationHex)) })
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).records.allSatisfy { $0.acceptanceReceiptHex != nil })
  }

  func testGenuineHTTP422StopsOldestAndDrainsNextRecord() async throws {
    try await assertTerminalDrain(status: 422, errorCode: "rejected")
  }

  func testHTTP400WithHTTPErrorIsTerminalAndDrainsNextRecord() async throws {
    try await assertTerminalDrain(status: 400, errorCode: "http_error")
  }

  private func assertTerminalDrain(status: Int, errorCode: String) async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      terminalPostFailures: 1, terminalStatus: status
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-terminal-drain")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 2, endpoint: endpoint, fileURL: fileURL)
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    let store = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(store.records.first(where: { $0.id == records[1].id })?.submissionState, .accepted,
                   server.diagnostics)
    XCTAssertEqual(store.records.first(where: { $0.id == records[0].id })?.terminalErrorCode, errorCode)
    XCTAssertEqual(store.records.first(where: { $0.id == records[1].id })?.terminalErrorCode, nil)
    XCTAssertEqual(server.postCount, 2)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertEqual(server.maximumInFlight, 1)
    XCTAssertEqual(server.postBodies, try records.map { try XCTUnwrap(Data(hexEncoded: $0.signedObservationHex)) })
    XCTAssertTrue(scheduler.entries.isEmpty, "a genuine terminal HTTP response must not back off")
  }

  func testForegroundAndNextCaptureProbeOnceBeforeBackoffWithoutOverlappingRequests() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      transientPostFailures: 10
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-device-wide-natural-probes")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    _ = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    let coordinator = makeSubmissionCoordinator(cryptography: TestSensingCryptography(), runtime: runtime)
    defer { withExtendedLifetime(coordinator) {} }
    runtime.submitPending()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 1, server.diagnostics)
    XCTAssertEqual(scheduler.now, 0)
    server.holdNewResponses()
    coordinator.retryPendingSubmissionsOnForeground()
    coordinator.retryPendingSubmissionsOnForeground()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 1, "foreground may probe before the deadline")
    let firstRetry = try XCTUnwrap(scheduler.entries.first)
    XCTAssertTrue(firstRetry.cancelled)
    try await server.waitFor(postCount: 1, getCount: 1, whileSubmitting: runtime)
    server.releaseResponses()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 2, server.diagnostics)
    let secondRetry = try XCTUnwrap(scheduler.entries.dropFirst().first)
    server.holdNewResponses()
    runtime.captureAndQueueWindow(
      id: UUID(), eventCode: "device-wide-outage", eventIdHex: eventIdHex, enin: 13,
      peerRpids: ["01" + String(repeating: "bb", count: 16)],
      reporterRpid: "01" + String(repeating: "aa", count: 16), participantCommitment: nil,
      eventSigningPublicKey: TestSensingCryptography().eventSigningPublicKey(eventCode: "device-wide-outage")
    )
    runtime.submitPending()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 1, "next capture may probe the oldest record once")
    XCTAssertTrue(secondRetry.cancelled)
    // Release on the server queue before yielding to the new capture's
    // signing work; holding a real HTTP reply during that work can create
    // the client's intentional four-second transport timeout.
    server.releaseResponses()
    // Preparing the new capture is independent of the older in-flight probe.
    let captureQueued = try await SubmissionTestWait.until {
      ReportSubmissionStore(fileURL: fileURL).pendingRecords.count == 2
    }
    XCTAssertTrue(captureQueued, server.timeoutDiagnostics)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    try await server.waitFor(postCount: 2, getCount: 2, timeout: 0)
    XCTAssertEqual(scheduler.entries.count, 3, server.diagnostics)
    XCTAssertEqual(server.postCount, 3)
    XCTAssertEqual(server.getCount, 2)
    XCTAssertEqual(server.maximumInFlight, 1)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingRecords.count, 2)
    XCTAssertEqual(scheduler.entries.last?.deadline, 8, "natural probes advance rather than reset the shared backoff")
    scheduler.now = 4
    firstRetry.action()
    secondRetry.action()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0, "cancelled callbacks cannot launch duplicate probes")
  }

  func testTwelvePendingRecordsDoNotMultiplyOneHourOfOutageRetries() async throws {
    let one = try await attemptsDuringOneHourOfOutage(recordCount: 1)
    let twelve = try await attemptsDuringOneHourOfOutage(recordCount: 12)
    XCTAssertEqual(one.posts, 31)
    XCTAssertEqual(one.gets, 30)
    XCTAssertEqual(twelve.posts, one.posts, "one shared retry gate must cover every pending record")
    XCTAssertEqual(twelve.gets, one.gets)
    let two = try await attemptsDuringOneHourOfOutage(recordCount: 1, operatorCount: 2)
    XCTAssertEqual(two.posts, 2 * one.posts)
    XCTAssertEqual(two.gets, 2 * one.gets)
    for count in two.counts {
      XCTAssertEqual(count.posts, one.posts, "each origin progresses within its own bound")
      XCTAssertEqual(count.gets, one.gets)
    }

  }

  func testOperatorWaitSurvivesForegroundAndRelaunch() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      retryAfter: "90", transientPostFailures: 1
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-operator-wait")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    _ = try seedPendingRecords(count: 2, endpoint: endpoint, fileURL: fileURL)
    let scheduler = ManualReportSubmissionRetryScheduler()
    func launch() throws -> ReportSubmissionRuntime {
      try XCTUnwrap(makeRuntime(
        endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
        cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
        retryScheduler: scheduler, now: { scheduler.now },
        wallClock: { Date(timeIntervalSince1970: 1_800_000_000 + scheduler.now) }
      ))
    }
    let first = try launch()
    first.submitPending()
    try await waitForSubmissionIdle(first) { server.timeoutDiagnostics }
    XCTAssertEqual(scheduler.entries.last?.deadline, 90)
    first.submitPendingOnNaturalTrigger()
    XCTAssertEqual(first.activeSubmissionCountForTesting, 0)
    first.stop()
    scheduler.advance(by: 30)
    let restored = try launch()
    defer { restored.stop() }
    restored.submitPendingOnNaturalTrigger()
    XCTAssertEqual(restored.activeSubmissionCountForTesting, 0)
    XCTAssertEqual(scheduler.entries.last?.deadline, 90)
    scheduler.advance(by: 59)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertEqual(server.postCount, 1)
    scheduler.advance(by: 1)
    try await waitForSubmissionIdle(restored) { server.timeoutDiagnostics }
    XCTAssertEqual(server.getCount, 1)
    XCTAssertEqual(server.postCount, 3)
  }

  func testRestoringAWaitSavedAYearAheadDoesNotBlockSubmission() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-clock-correction")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 1, endpoint: endpoint, fileURL: fileURL)
    try ReportSubmissionStore(fileURL: fileURL).markRetryableSendFailure(
      for: records[0].id, retryAfterEpochMilliseconds: 1_831_536_090_000
    )
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now },
      wallClock: { Date(timeIntervalSince1970: 1_800_000_000) }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    try await waitForSubmissionIdle(runtime) { server.timeoutDiagnostics }
    XCTAssertEqual(server.postCount, 1)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).pendingRecords.isEmpty)
  }

  func testRepeatedFailuresGiveAnotherRecordATurnWithoutExtraRequests() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      transientPostFailures: 4
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-retry-order")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 2, endpoint: endpoint, fileURL: fileURL)
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    for delay in [2.0, 4, 8] {
      try await waitForSubmissionIdle(runtime) { server.timeoutDiagnostics }
      scheduler.advance(by: delay)
    }
    try await waitForSubmissionIdle(runtime) { server.timeoutDiagnostics }
    let bodies = try records.map { try XCTUnwrap(Data(hexEncoded: $0.signedObservationHex)) }
    XCTAssertEqual(server.postBodies, [bodies[0], bodies[0], bodies[0], bodies[1]])
    XCTAssertEqual(server.getCount, 3)
    XCTAssertEqual(server.maximumInFlight, 1)
  }

  func testRecoveryDrainsThreeRecordsOldestFirstWithOnlyOneInFlight() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey,
      transientPostFailures: 1,
      holdResponses: true
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-device-wide-recovery")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let records = try seedPendingRecords(count: 3, endpoint: endpoint, fileURL: fileURL)
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 1)
    runtime.submitPending()
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 1, "natural calls must not open another flight")
    try await server.waitFor(postCount: 1, whileSubmitting: runtime)
    XCTAssertEqual(server.postBodies.first, Data(hexEncoded: records[0].signedObservationHex))
    server.releaseResponses()
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertFalse(scheduler.entries.isEmpty, server.diagnostics)
    scheduler.advance(by: 2)
    // Three real signature verifications drain serially; their total
    // duration is independent of the retry deadline and HTTP timeout.
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    let states = ReportSubmissionStore(fileURL: fileURL).records.map(\.submissionState)
    XCTAssertTrue(states.allSatisfy { $0 == .accepted }, "\(server.diagnostics), states=\(states)")
    XCTAssertEqual(server.maximumInFlight, 1)
    XCTAssertEqual(server.postCount, 4)
    let expected = try ([records[0]] + records).map { try XCTUnwrap(Data(hexEncoded: $0.signedObservationHex)) }
    XCTAssertEqual(server.postBodies, expected, "the oldest failed record is retried before the serial drain")
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).records.count, 3)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).records.allSatisfy { $0.acceptanceReceiptHex != nil })

    // A lookup of the oldest observation must not return the last POST's receipt.
    let oldest = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first { $0.id == records[0].id })
    let receipt = try XCTUnwrap(oldest.acceptanceReceiptHex)
    let lookup = endpoint.appendingPathComponent("v1/observations/\(oldest.observationDigestHex)/acceptance")
    let (body, response) = try await URLSession.shared.data(from: lookup)
    XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
    XCTAssertEqual(body, try XCTUnwrap(Data(hexEncoded: receipt)))
  }

  private let eventIdHex = String(repeating: "11", count: 32)
  private let definitionDigestHex = String(repeating: "22", count: 32)
  private let receiptKeyHex = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
  private let receiptPrivateKey = [UInt8](repeating: 0, count: 31) + [2]
  private let receiptPublicKey = Data([0x02] + [
    0xc6, 0x04, 0x7f, 0x94, 0x41, 0xed, 0x7d, 0x6d,
    0x30, 0x45, 0x40, 0x6e, 0x95, 0xc0, 0x7c, 0xd8,
    0x5c, 0x77, 0x8e, 0x4b, 0x8c, 0xef, 0x3c, 0xa7,
    0xab, 0xac, 0x09, 0xb9, 0x5c, 0x70, 0x9e, 0xe5
  ])

  func testRetryableFailureRetriesAutomaticallyWithReceiptLookup() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey,
      transientPostFailures: 1,
      holdSuccessfulPostResponses: true
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-retry")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let scheduler = ManualReportSubmissionRetryScheduler()
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      retryScheduler: scheduler,
      now: { scheduler.now }
    ))
    let coordinator = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    try await driveOneRealWindow(coordinator: coordinator)
    try await server.waitFor(postCount: 1)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 1, "retryable HTTP 503 schedules an automatic retry; \(server.diagnostics)")
    let entry = try XCTUnwrap(scheduler.entries.first)

    XCTAssertEqual(entry.deadline, 2)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).records.first?.submissionState, .submitting)
    let failedStore = ReportSubmissionStore(fileURL: fileURL)
    let failedRecord = try XCTUnwrap(failedStore.records.first)
    XCTAssertTrue(failedStore.hasRecordsWaitingToSend(at: failedRecord.createdAt, isSessionActive: false))
    XCTAssertFalse(failedStore.hasRecordsWaitingToSend(at: failedRecord.createdAt, isSessionActive: true))
    runtime.submitPending()
    XCTAssertEqual(server.postCount, 1)
    XCTAssertEqual(server.getCount, 0)
    let retryStartedAt = Date()
    scheduler.advance(by: 2)
    runtime.submitPending()
    runtime.submitPending()
    entry.action()
    try await server.waitFor(postCount: 2, getCount: 1)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).records.first?.submissionState, .submitting)
    let responseReleasedAt = Date()
    server.releaseResponses()
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: runtime, server: server)
    try await server.waitFor(postCount: 2, getCount: 1, timeout: 0)
    XCTAssertEqual(server.postCount, 2, server.diagnostics)
    XCTAssertEqual(server.getCount, 1, server.diagnostics)
    XCTAssertEqual(server.postBodies[0], server.postBodies[1], "retry must reuse the exact signed bytes")
    XCTAssertTrue(scheduler.entries.allSatisfy(\.cancelled))
    struct StoredDeliveryTime: Decodable { let sentAt: Date? }
    let stored = try JSONDecoder().decode([StoredDeliveryTime].self, from: Data(contentsOf: fileURL))
    let sentAt = try XCTUnwrap(stored.first?.sentAt, "The accepted retry has an observed send time")
    XCTAssertGreaterThanOrEqual(sentAt, retryStartedAt, "The failed first POST must not supply the time")
    XCTAssertLessThanOrEqual(sentAt, responseReleasedAt, "A delayed receipt must not supply the time")
  }

  func testDelayedPreparationStillSchedulesRetryAndStoresReceipt() async throws {
    let server = try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
      transientPostFailures: 1
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-delayed-submission-preparation")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let provider = DeferredEventDefinitionContextProvider(configuration: try makeConfiguration(endpoint: endpoint))
    let scheduler = ManualReportSubmissionRetryScheduler()
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography, fileURL: fileURL, enabled: true,
      provider: provider, retryScheduler: scheduler, now: { scheduler.now }
    ))
    defer { runtime.stop() }
    let coordinator = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    defer { withExtendedLifetime(coordinator) {} }
    try await driveOneRealWindow(coordinator: coordinator)
    XCTAssertFalse(provider.requestedEventIds.isEmpty)
    XCTAssertEqual(provider.pendingResolutionCount, 1)
    // Preparation has no wall-time deadline in the runtime. Hold its real
    // definition boundary while advancing the already-injected clock, then
    // release it explicitly instead of queuing a twelve-second wall timer.
    scheduler.advance(by: 12)
    XCTAssertEqual(scheduler.now, 12)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingCaptures.count, 1)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).records.isEmpty)
    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0)
    XCTAssertTrue(scheduler.entries.isEmpty)
    provider.resolveAll()
    XCTAssertEqual(provider.pendingResolutionCount, 0)
    do { try await server.waitFor(postCount: 1) }
    catch {
      XCTFail("delayed preparation: \(error); \(server.timeoutDiagnostics)")
      throw error
    }
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 1, "retry remains scheduled after delayed preparation; \(server.diagnostics)")
    let retry = try XCTUnwrap(scheduler.entries.last)
    XCTAssertEqual(retry.deadline - scheduler.now, 2, "backoff starts after delayed preparation and the failed POST")
    // Deliver the callback long after its deadline as well: late scheduling
    // must still drain, look up the receipt, and reuse the original bytes.
    scheduler.advance(by: 200)
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: runtime, server: server)
    try await server.waitFor(postCount: 2, getCount: 1, timeout: 0)
    XCTAssertEqual(server.postBodies[0], server.postBodies[1])
    XCTAssertEqual(server.postCount, 2)
    XCTAssertEqual(server.getCount, 1)
    XCTAssertEqual(runtime.activeSubmissionCountForTesting, 0)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).pendingCaptures.isEmpty)
    XCTAssertTrue(scheduler.entries.allSatisfy(\.cancelled))
  }

  func testRetryableOutageBeyondSixAttemptsEventuallyStoresReceiptWithoutResigning() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey,
      transientPostFailures: 6
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-long-outage")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let scheduler = ManualReportSubmissionRetryScheduler()
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      retryScheduler: scheduler,
      now: { scheduler.now }
    ))
    defer { runtime.stop() }
    let coordinator = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    for (index, delay) in [0.0, 2.0, 4.0, 8.0, 16.0, 32.0].enumerated() {
      let scheduledCount = scheduler.entries.count
      if index == 0 {
        try await driveOneRealWindow(coordinator: coordinator)
        try await server.waitFor(postCount: 1)
      } else {
        scheduler.advance(by: delay)
      }
      try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
      try await server.waitFor(postCount: index + 1, timeout: 0)
      XCTAssertEqual(scheduler.entries.count, scheduledCount + 1,
                     "retry remains scheduled after failure \(index + 1); \(server.diagnostics)")
    }
    let pending = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).pendingRecords.first)
    XCTAssertEqual(pending.submissionState, .submitting)
    XCTAssertNil(pending.terminalErrorCode)
    scheduler.advance(by: 64)
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: runtime, server: server)
    let accepted = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    XCTAssertEqual(accepted.signedObservationHex, pending.signedObservationHex)
    XCTAssertTrue(server.postBodies.allSatisfy { $0 == server.postBodies.first })
    XCTAssertEqual(server.postCount, 7, server.diagnostics)
    XCTAssertEqual(server.getCount, 6, "every retry must look up the receipt before reposting")
    XCTAssertNotNil(accepted.acceptanceReceiptHex)
    XCTAssertTrue(scheduler.entries.allSatisfy(\.cancelled))
  }

  func testCoordinatorReleaseInvalidatesQueuedRuntimeRetryBeforeItCanSend() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey,
      transientPostFailures: 1
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-teardown")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let scheduler = ManualReportSubmissionRetryScheduler()
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      retryScheduler: scheduler,
      now: { scheduler.now }
    ))
    var coordinator: SensingCoordinator? = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    try await driveOneRealWindow(coordinator: XCTUnwrap(coordinator))
    try await server.waitFor(postCount: 1)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 1, "retry pending before coordinator release; \(server.diagnostics)")
    let entry = try XCTUnwrap(scheduler.entries.first)
    weak var releasedCoordinator = coordinator
    coordinator = nil
    XCTAssertNil(releasedCoordinator)
    XCTAssertTrue(entry.cancelled, "coordinator release must cancel the timer before yielding")
    scheduler.now = 2
    entry.action()
    runtime.submitPending()
    // Yield only after attempting the stale callback, so delayed cleanup
    // cannot make a racy teardown pass by running before the assertion.
    await Task.yield()
    XCTAssertEqual(server.postCount, 1, server.diagnostics)
    XCTAssertEqual(server.getCount, 0, server.diagnostics)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingRecords.first?.submissionState, .submitting)
  }

  func testStoppingRuntimeCancelsRetryAndPreservesThePendingCapture() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey,
      transientPostFailures: 1
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-stop")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let scheduler = ManualReportSubmissionRetryScheduler()
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      retryScheduler: scheduler,
      now: { scheduler.now }
    ))
    let coordinator = makeSubmissionCoordinator(cryptography: cryptography, runtime: runtime)
    try await driveOneRealWindow(coordinator: coordinator)
    try await server.waitFor(postCount: 1)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })
    XCTAssertEqual(scheduler.entries.count, 1, "retry is pending before runtime stop; \(server.diagnostics)")
    let entry = try XCTUnwrap(scheduler.entries.first)

    runtime.stop()
    XCTAssertTrue(entry.cancelled)
    scheduler.advance(by: 2)
    entry.action()
    runtime.submitPending()
    XCTAssertEqual(server.postCount, 1, server.diagnostics)
    XCTAssertEqual(server.getCount, 0, server.diagnostics)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingRecords.first?.submissionState, .submitting)
    XCTAssertNil(ReportSubmissionStore(fileURL: fileURL).records.first?.terminalErrorCode)
  }

  func testNormalRuntimeWindowCloseSubmitsAndStoresVerifiedReceipt() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-normal")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true
    ))

    let coordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: runtime
    )
    try await driveOneRealWindow(coordinator: coordinator)

    try await server.waitFor(postCount: 1)
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: runtime, server: server)
    let record = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    let postedBody = try XCTUnwrap(server.postBodies.first)
    XCTAssertEqual(record.submissionState, .accepted)
    XCTAssertNotNil(record.acceptanceReceiptHex)
    XCTAssertNil(record.terminalErrorCode)
    XCTAssertFalse(record.signedObservationHex.isEmpty)
    XCTAssertEqual(postedBody, try XCTUnwrap(Data(hexEncoded: record.signedObservationHex)))
  }

  func testRegistryLookupUsesTheCanonicalEventIdForTheJoinedEvent() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-canonical-id")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let configuration = try makeConfiguration(endpoint: endpoint)
    let lookup = RecordingRegistryLookup(configuration: configuration)
    let provider = RegistryEventDefinitionContextProvider(lookup: lookup.resolve)
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      provider: provider
    ))
    let coordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: runtime
    )

    try await driveOneRealWindow(coordinator: coordinator, eventIdHex: eventIdHex)

    try await server.waitFor(postCount: 1)
    XCTAssertEqual(lookup.requestedEventIds, [eventIdHex])
    XCTAssertEqual(
      ReportSubmissionStore(fileURL: fileURL).records.first?.eventIdHex,
      eventIdHex
    )
  }

  func testWindowCloseCaptureSurvivesResolutionGapAndCompletesAfterRelaunch() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-capture-relaunch")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let configuration = try makeConfiguration(endpoint: endpoint)
    let firstProvider = DeferredEventDefinitionContextProvider(configuration: configuration)
    let firstRuntime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      provider: firstProvider
    ))
    let firstCoordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: firstRuntime
    )

    try await driveOneRealWindow(coordinator: firstCoordinator, eventIdHex: eventIdHex)

    let capture = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).pendingCaptures.first)
    XCTAssertEqual(firstProvider.requestedEventIds, [eventIdHex])
    XCTAssertEqual(capture.eventIdHex, eventIdHex)
    XCTAssertEqual(capture.enin, 7)
    XCTAssertFalse(capture.peerRpids.isEmpty)
    XCTAssertNotNil(capture.reporterRpid)

    let relaunchedProvider = DeferredEventDefinitionContextProvider(configuration: configuration)
    let relaunchedRuntime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true,
      provider: relaunchedProvider
    ))
    let relaunchedCoordinator = SensingCoordinator(
      loadingFromDirectory: directory,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: relaunchedRuntime
    )
    // The relaunched app's owner must remain alive until the receipt is
    // durable; releasing it intentionally cancels submission callbacks.
    defer { withExtendedLifetime(relaunchedCoordinator) {} }
    await relaunchedCoordinator.waitForLedgerLoadToFinish()

    XCTAssertEqual(relaunchedCoordinator.phase, .idle)
    XCTAssertEqual(relaunchedProvider.requestedEventIds, [eventIdHex])

    relaunchedProvider.resolveAll()
    try await server.waitFor(postCount: 1)
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: relaunchedRuntime, server: server)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).pendingCaptures.isEmpty)
  }

  func testFlagOffLeavesTheRealCoordinatorPathWithoutASubmission() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-off")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let runtime = try makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: false
    )
    XCTAssertNil(runtime)

    let coordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: runtime
    )
    try await driveOneRealWindow(coordinator: coordinator)
    try await Task.sleep(nanoseconds: 100_000_000)

    XCTAssertEqual(server.postCount, 0)
    XCTAssertEqual(server.getCount, 0)
    XCTAssertFalse(FileManager.default.fileExists(atPath: fileURL.path))
  }

  func testEnabledButUnconfiguredRuntimeDoesNotCreateOrTouchTheQueue() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-unconfigured")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")

    let runtime = try makeRuntime(
      endpoint: try XCTUnwrap(URL(string: "http://127.0.0.1:8080")),
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(),
      fileURL: fileURL,
      enabled: true,
      useDefaultProvider: false
    )

    XCTAssertNil(runtime)
    XCTAssertFalse(FileManager.default.fileExists(atPath: fileURL.path))
  }

  #if DEBUG
  func testCrashAfterAcceptBeforeStoreLooksUpBeforePostingAgain() async throws {
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: receiptPrivateKey,
      signingPublicKey: receiptPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-crash")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let firstRuntime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true
    ))
    firstRuntime.receiptPersistenceGate = { false }

    let firstCoordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: firstRuntime
    )
    try await driveOneRealWindow(coordinator: firstCoordinator)
    try await server.waitFor(postCount: 1)

    // Quiesce the first process at the crash boundary before opening a
    // second store/client over the same durable queue.
    try await waitForSubmissionIdle(firstRuntime, diagnostics: { server.timeoutDiagnostics })
    firstRuntime.stop()
    let crashedRecord = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    let postedBody = try XCTUnwrap(server.postBodies.first)
    XCTAssertEqual(crashedRecord.submissionState, .submitting)
    XCTAssertNil(crashedRecord.acceptanceReceiptHex)
    XCTAssertEqual(postedBody, try XCTUnwrap(Data(hexEncoded: crashedRecord.signedObservationHex)))

    let relaunchedRuntime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true
    ))
    let relaunchedCoordinator = SensingCoordinator(
      loadingFromDirectory: directory,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: relaunchedRuntime
    )
    defer { withExtendedLifetime(relaunchedCoordinator) {} }
    await relaunchedCoordinator.waitForLedgerLoadToFinish()

    XCTAssertEqual(relaunchedCoordinator.phase, .idle)
    try await waitForSettledSubmissionState(.accepted, at: fileURL, runtime: relaunchedRuntime, server: server)
    try await server.waitFor(postCount: 1, getCount: 1, timeout: 0)
    let restored = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    XCTAssertEqual(restored.submissionState, .accepted)
    XCTAssertNotNil(restored.acceptanceReceiptHex)
    XCTAssertNil(restored.sentAt, "Receipt recovery cannot establish the original POST time")
    XCTAssertEqual(server.postCount, 1, "relaunch lookup must prevent a duplicate POST")
  }
  #endif

  func testReceiptSignedByKeyOutsideVerifiedDefinitionIsRejected() async throws {
    let wrongPrivateKey = [UInt8](repeating: 0, count: 31) + [3]
    let wrongPublicKey = Data([
      0x02, 0xf9, 0x30, 0x8a, 0x01, 0x92, 0x58, 0xc3, 0x10, 0x49, 0x34,
      0x4f, 0x85, 0xf8, 0x9d, 0x52, 0x29, 0xb5, 0x31, 0xc8, 0x45, 0x83,
      0x6f, 0x99, 0xb0, 0x86, 0x01, 0xf1, 0x13, 0xbc, 0xe0, 0x36, 0xf9
    ])
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(Data(hexEncoded: eventIdHex)),
      signingPrivateKey: wrongPrivateKey,
      signingPublicKey: wrongPublicKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-wrong-key")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let cryptography = TestSensingCryptography()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint,
      receiptPublicKeyHex: receiptKeyHex,
      cryptography: cryptography,
      fileURL: fileURL,
      enabled: true
    ))

    let coordinator = makeSubmissionCoordinator(
      cryptography: cryptography,
      runtime: runtime
    )
    try await driveOneRealWindow(coordinator: coordinator)
    try await server.waitFor(postCount: 1)
    try await waitForSubmissionIdle(runtime, diagnostics: { server.timeoutDiagnostics })

    let record = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).records.first)
    XCTAssertNil(record.acceptanceReceiptHex)
    XCTAssertEqual(record.terminalErrorCode, "protocol_error", server.diagnostics)
    XCTAssertNotEqual(record.submissionState, .accepted)
  }

  func testRealSignedWindowGetsVerifiedReceiptFromReferenceOperator() async throws {
    let environment = ProcessInfo.processInfo.environment
    guard environment["BEID_RUN_OPERATOR_SUBMISSION_TEST"] == "1" else {
      throw XCTSkip("set BEID_RUN_OPERATOR_SUBMISSION_TEST=1 to run the local operator integration")
    }

    let endpoint = try requiredEnvironment("BEID_OPERATOR_SUBMISSION_ENDPOINT", from: environment)
    let receiptPublicKey = try requiredEnvironment("BEID_OPERATOR_RECEIPT_PUBLIC_KEY", from: environment)
    let eventId = try requiredEnvironment("BEID_EVENT_ID", from: environment)
    let definitionDigest = try requiredEnvironment("BEID_EVENT_DEFINITION_DIGEST", from: environment)
    let configuration = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission
        .createSubmissionOperatorConfiguration(
          endpoint: endpoint,
          receiptPublicKeyHex: receiptPublicKey,
          eventIdHex: eventId,
          eventDefinitionDigestHex: definitionDigest,
          validFrom: nil,
          validUntil: nil,
          allowInsecureLoopbackForTests: true
        )
    )

    let eventCode = "operator-integration-\(UUID().uuidString)"
    let cryptography = BarnardSensingCryptography()
    let reporterRpid = "01" + String(repeating: "aa", count: 16)
    let observedRpid = "01" + String(repeating: "bb", count: 16)
    let evidence = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.observation
        .createMutualSensingWindowEvidence(
          idHex: UUID().hexString,
          eventIdHex: eventId,
          eventDefinitionDigestHex: definitionDigest,
          observerHex: try cryptography.eventSigningPublicKey(eventCode: eventCode).hexString,
          finalizedAt: Date().timeIntervalSince1970,
          reporterRpidHex: reporterRpid,
          enin: 1,
          observedRpidHexes: [observedRpid],
          rpidClaimHex: nil,
          participantCommitmentHex: nil,
          legacyPeerCount: nil
        )
    )
    let preparation = ExportedKotlinPackages.org.levarac.parallax.observation
      .prepareMutualSensingObservation(evidence: evidence)
    let eligible = try XCTUnwrap(
      preparation as?
        ExportedKotlinPackages.org.levarac.parallax.observation.ObservationPreparationResult.Eligible
    )
    let signature = try cryptography.signWindowReport(
      eventCode: eventCode,
      bytes: Data(bytesFromKotlinByteArray: eligible.prepared.signatureStructure.toByteArray())
    )
    let signed = eligible.prepared.signWithCompactSignatureHex(
      rHex: signature.r.hexString,
      sHex: signature.s.hexString
    )
    let stored = ExportedKotlinPackages.org.levarac.parallax.submission
      .storeSignedObservation(signed: signed)
    let client = ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionClient()
    defer { client.close() }

    let result = await withCheckedContinuation {
      (continuation: CheckedContinuation<ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult, Never>) in
      client.submit(observation: stored, configuration: configuration) { result in
        continuation.resume(returning: result)
      }
    }

    XCTAssertTrue(result.isSuccess, result.errorMessage ?? "reference operator did not accept the Observation")
    XCTAssertNotNil(result.receipt)
    XCTAssertEqual(result.statusCode, 201, "the test submits a fresh Observation, not an idempotent retry")
  }

  private func makeRuntime(
    endpoint: URL,
    receiptPublicKeyHex: String,
    cryptography: any SensingCryptography,
    fileURL: URL,
    enabled: Bool,
    provider: (any EventDefinitionContextProvider)? = nil,
    useDefaultProvider: Bool = true,
    retryScheduler: (any ReportSubmissionRetryScheduler)? = nil,
    now: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
    wallClock: @escaping () -> Date = { Date() },
    retryJitter: @escaping () -> Double = { 1 },
    hasViewedFirstUploadNotice: (() -> Bool)? = { true },
    markFirstUploadNoticeViewed: (() -> Void)? = {},
    noticeDefaults: UserDefaults = .standard
  ) throws -> ReportSubmissionRuntime? {
    let configuration = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission
        .createSubmissionOperatorConfiguration(
          endpoint: endpoint.absoluteString,
          receiptPublicKeyHex: receiptPublicKeyHex,
          eventIdHex: eventIdHex,
          eventDefinitionDigestHex: definitionDigestHex,
          validFrom: 0,
          validUntil: 4_102_444_800,
          allowInsecureLoopbackForTests: true
        ),
      "endpoint=\(endpoint.absoluteString)"
    )
    let resolvedProvider: (any EventDefinitionContextProvider)?
    if let provider {
      resolvedProvider = provider
    } else if useDefaultProvider {
      resolvedProvider = StaticEventDefinitionContextProvider(configuration: configuration)
    } else {
      resolvedProvider = nil
    }
    let bundleDirectory = try makeIsolatedDirectory(named: "beid-report-submission-bundle")
    let plist: [String: Any] = [
      "CFBundleIdentifier": "org.levarac.beid.tests.\(UUID().uuidString)",
      "CFBundlePackageType": "BNDL",
      "BeidReportSubmissionEnabled": enabled ? "1" : "0"
    ]
    let plistData = try PropertyListSerialization.data(
      fromPropertyList: plist,
      format: .xml,
      options: 0
    )
    try plistData.write(to: bundleDirectory.appendingPathComponent("Info.plist"))
    let bundle = try XCTUnwrap(Bundle(url: bundleDirectory))
    return ReportSubmissionRuntime.makeIfEnabled(
      hasViewedFirstUploadNotice: hasViewedFirstUploadNotice,
      bundle: bundle,
      eventSigningCryptography: cryptography,
      definitionProvider: resolvedProvider,
      fileURL: fileURL,
      retryScheduler: retryScheduler,
      now: now,
      wallClock: wallClock,
      retryJitter: retryJitter,
      markFirstUploadNoticeViewed: markFirstUploadNoticeViewed,
      noticeDefaults: noticeDefaults,
      allowInsecureLoopbackForTests: true
    )
  }

  private func driveOneRealWindow(
    coordinator: SensingCoordinator,
    eventIdHex: String? = nil
  ) async throws {
    coordinator.useDemoEventMode = false
    let joinedForTest = eventIdHex != nil
    defer {
      if joinedForTest {
        coordinator.leaveEvent()
      }
    }
    if let eventIdHex {
      XCTAssertTrue(
        coordinator.joinEvent(
          "verified-definition-event",
          canonicalEventIdHex: eventIdHex
        )
      )
      coordinator.startSensing()
    } else {
      coordinator.startSensing(
        eventCode: "verified-definition-event",
        eventIdHex: self.eventIdHex
      )
    }
    let expectedEventId = eventIdHex ?? self.eventIdHex
    let settled = try await SubmissionTestWait.until(timeout: SubmissionTestWait.hangGuard) {
      coordinator.relayGateJoinedEventIdHexForTesting != nil || coordinator.phase == .idle
    }
    guard settled, coordinator.relayGateJoinedEventIdHexForTesting == expectedEventId else {
      throw StubOperatorError.joinedStateTimedOut(
        expected: expectedEventId,
        actual: coordinator.relayGateJoinedEventIdHexForTesting,
        refusal: String(describing: coordinator.joinRefusal)
      )
    }
    let reporterRpid = "01" + String(repeating: "aa", count: 16)
    for index in 0..<BeidConfig.eventConfirmThreshold {
      let rpid = "01" + String(format: "%032x", index + 1)
      coordinator.handleDetection(
        enin: 7,
        rpid: rpid,
        detectedDisplayId: DetectionFixture.displayId(device: index),
        reporterRpid: reporterRpid
      )
    }
    _ = coordinator.stopSensing()
  }

  /// A coordinator whose join gate can actually admit.
  ///
  /// These tests drive `handleDetection` directly, so what they need from
  /// `startSensing` is a real session — not the Simulator's answer about a
  /// radio it does not have. Until beid#473 they got one **by accident**: the
  /// Simulator refuses the permission grant, and `startSensing` left its
  /// optimistic `.sensing` phase in place anyway, so the session existed
  /// because of a defect. Fixing that defect broke all five of these tests at
  /// once, which is how the dependency was found — they had been exercising
  /// the submission pipeline from a state the app could not legitimately
  /// reach on that platform.
  ///
  /// Now the grant is granted and the registry admits, both explicitly, so
  /// the session these tests run in is one the gate actually allowed.
  @MainActor
  private func makeSubmissionCoordinator(
    cryptography: any SensingCryptography,
    runtime: (any WindowReportSubmissionRuntimeProtocol)?
  ) -> SensingCoordinator {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(
      FakeEventJoinRegistry.admittingResolution(eventIdHex: eventIdHex)
    )
    return makeIsolatedSensingCoordinator(
      for: self,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: runtime,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
  }

  private func makeConfiguration(
    endpoint: URL
  ) throws -> ExportedKotlinPackages.org.levarac.parallax.submission
    .SubmissionOperatorConfiguration {
    try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission
        .createSubmissionOperatorConfiguration(
          endpoint: endpoint.absoluteString,
          receiptPublicKeyHex: receiptKeyHex,
          eventIdHex: eventIdHex,
          eventDefinitionDigestHex: definitionDigestHex,
          validFrom: 0,
          validUntil: 4_102_444_800,
          allowInsecureLoopbackForTests: true
        )
    )
  }

  private func attemptsDuringOneHourOfOutage(recordCount: Int, operatorCount: Int = 1) async throws -> (posts: Int, gets: Int, counts: [(posts: Int, gets: Int)]) {
    let servers = try (0..<operatorCount).map { _ in
      try StubOperatorServer(
        eventId: XCTUnwrap(Data(hexEncoded: eventIdHex)),
        signingPrivateKey: receiptPrivateKey, signingPublicKey: receiptPublicKey,
        transientPostFailures: 10_000
      )
    }
    defer { servers.forEach { $0.stop() } }
    var endpoints: [URL] = []
    for server in servers { endpoints.append(try await server.start()) }
    let endpoint = try XCTUnwrap(endpoints.first)
    let directory = try makeIsolatedDirectory(named: "beid-device-wide-outage")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    for (index, endpoint) in endpoints.enumerated() {
      _ = try seedPendingRecords(count: recordCount, endpoint: endpoint, fileURL: fileURL,
                                creationOffset: index * recordCount)
    }
    let scheduler = ManualReportSubmissionRetryScheduler()
    let runtime = try XCTUnwrap(makeRuntime(
      endpoint: endpoint, receiptPublicKeyHex: receiptKeyHex,
      cryptography: TestSensingCryptography(), fileURL: fileURL, enabled: true,
      retryScheduler: scheduler, now: { scheduler.now }, retryJitter: { 0 }
    ))
    defer { runtime.stop() }
    runtime.submitPending()
    let diagnostics = { servers.map(\.timeoutDiagnostics).joined(separator: "; ") }
    try await waitForSubmissionIdle(runtime, diagnostics: diagnostics)
    _ = try XCTUnwrap(scheduler.entries.first, diagnostics())
    while let next = scheduler.entries.filter({ !$0.cancelled }).map(\.deadline).min(), next <= 3_600 {
      let scheduledCount = scheduler.entries.count
      scheduler.advance(by: next - scheduler.now)
      try await waitForSubmissionIdle(runtime, diagnostics: diagnostics)
      _ = try XCTUnwrap(scheduler.entries.dropFirst(scheduledCount).first, diagnostics())
    }
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).pendingRecords.count, recordCount * operatorCount)
    let counts = servers.map { (posts: $0.postCount, gets: $0.getCount) }
    return (counts.reduce(0) { $0 + $1.posts }, counts.reduce(0) { $0 + $1.gets }, counts)
  }

  /// Signed Observations seeded by `seedPendingRecords`, keyed by every input
  /// that goes into them. Signing goes through the shared module's
  /// `signWithCompactSignatureHex`, which verifies the signature with the
  /// shared secp256k1 code before it returns; that verification is the
  /// setup's whole cost, and its result for the same inputs never changes.
  /// The seeded records are setup, not the subject: every test still drives
  /// the runtime, the operator and receipt verification for real.
  private static var seededObservations: [String: (signedHex: String, digestHex: String)] = [:]

  private func seedPendingRecords(
    count: Int, endpoint: URL, fileURL: URL, creationOffset: Int = 0, endpointSuffix: String = ""
  ) throws -> [ReportSubmissionRecord] {
    let cryptography = TestSensingCryptography()
    let configuration = try makeConfiguration(endpoint: endpoint)
    let records = try (0..<count).map { index in
      // Distinct for every (index, creationOffset) a test seeds, and stable
      // across tests so the signed bytes can be reused.
      let id = try XCTUnwrap(UUID(uuidString: String(format: "5EED0000-0000-4000-8000-%06X%06X", creationOffset, index)))
      let eventCode = "device-wide-outage"
      let observerHex = try cryptography.eventSigningPublicKey(eventCode: eventCode).hexString
      let key = [id.uuidString, eventCode, eventIdHex, definitionDigestHex, observerHex, String(index)].joined(separator: "|")
      let observation: (signedHex: String, digestHex: String)
      if let cached = Self.seededObservations[key] {
        observation = cached
      } else {
        let evidence = try XCTUnwrap(
          ExportedKotlinPackages.org.levarac.parallax.observation.createMutualSensingWindowEvidence(
            idHex: id.hexString, eventIdHex: eventIdHex, eventDefinitionDigestHex: definitionDigestHex,
            observerHex: observerHex,
            finalizedAt: 1_791_324_000 + Double(index),
            reporterRpidHex: "01" + String(repeating: "aa", count: 16),
            enin: Int64(index + 1), observedRpidHexes: ["01" + String(repeating: "bb", count: 16)],
            rpidClaimHex: nil, participantCommitmentHex: nil, legacyPeerCount: nil
          )
        )
        let eligible = try XCTUnwrap(
          ExportedKotlinPackages.org.levarac.parallax.observation.prepareMutualSensingObservation(evidence: evidence)
            as? ExportedKotlinPackages.org.levarac.parallax.observation.ObservationPreparationResult.Eligible
        )
        let signature = try cryptography.signWindowReport(
          eventCode: eventCode,
          bytes: Data(bytesFromKotlinByteArray: eligible.prepared.signatureStructure.toByteArray())
        )
        let stored = ExportedKotlinPackages.org.levarac.parallax.submission.storeSignedObservation(
          signed: eligible.prepared.signWithCompactSignatureHex(rHex: signature.r.hexString, sHex: signature.s.hexString)
        )
        let seeded = (
          signedHex: Data(bytesFromKotlinByteArray: stored.signedBytes.toByteArray()).hexString,
          digestHex: Data(bytesFromKotlinByteArray: stored.observationDigest.toByteArray()).hexString
        )
        Self.seededObservations[key] = seeded
        observation = seeded
      }
      return ReportSubmissionRecord(
        id: id, eventCode: eventCode, endpoint: endpoint.absoluteString + endpointSuffix,
        receiptPublicKeyHex: receiptKeyHex,
        eventIdHex: eventIdHex, eventDefinitionDigestHex: definitionDigestHex, validFrom: 0, validUntil: 4_102_444_800,
        signedObservationHex: observation.signedHex,
        observationDigestHex: observation.digestHex,
        operatorIdHex: Data(bytesFromKotlinByteArray: configuration.operatorId.toByteArray()).hexString,
        createdAt: Date(timeIntervalSince1970: 1_791_324_000 + Double(index + creationOffset))
      )
    }
    let store = ReportSubmissionStore(fileURL: fileURL)
    // Durable storage order can differ from creation order after resolution.
    for record in records.reversed() { try store.add(record) }
    return records
  }

  private func waitForSubmissionIdle(
    _ runtime: ReportSubmissionRuntime,
    diagnostics: () -> String
  ) async throws {
    let settled = try await SubmissionTestWait.until(timeout: SubmissionTestWait.hangGuard) {
      runtime.activeSubmissionCountForTesting == 0
    }
    if settled { return }
    XCTFail("runtime did not reach the expected durable/idle state: \(diagnostics())")
    throw StubOperatorError.submissionStateTimedOut(expected: "durable/idle", diagnostics: diagnostics())
  }

  private func requiredEnvironment(
    _ name: String,
    from environment: [String: String]
  ) throws -> String {
    guard let value = environment[name], !value.isEmpty else {
      throw XCTSkip("set \(name) for the local operator integration")
    }
    return value
  }

  private func makeIsolatedDirectory(named name: String) throws -> URL {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("\(name)-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    addTeardownBlock {
      try? FileManager.default.removeItem(at: directory)
    }
    return directory
  }
}

private extension Data {
  init(bytesFromKotlinByteArray bytes: ExportedKotlinPackages.kotlin.ByteArray) {
    self.init((0..<Int(bytes.size)).map { index in
      UInt8(bitPattern: bytes[Int32(index)])
    })
  }

  init?(hexEncoded value: String) {
    let source = value.removingPrefix("0x")
    guard source.count.isMultiple(of: 2) else { return nil }
    var bytes: [UInt8] = []
    bytes.reserveCapacity(source.count / 2)
    var index = source.startIndex
    while index < source.endIndex {
      let next = source.index(index, offsetBy: 2)
      guard let byte = UInt8(source[index..<next], radix: 16) else { return nil }
      bytes.append(byte)
      index = next
    }
    self.init(bytes)
  }

  var hexString: String {
    map { String(format: "%02x", $0) }.joined()
  }
}

private extension String {
  func removingPrefix(_ prefix: String) -> String {
    hasPrefix(prefix) ? String(dropFirst(prefix.count)) : self
  }
}

private extension UUID {
  var hexString: String {
    var copy = self
    return withUnsafeBytes(of: &copy) { Data($0).hexString }
  }
}

/// Exercise the timeout text through the real iOS transport, including a
/// deliberately silent client, a different operator, and a closed port.
@MainActor
final class StubOperatorDiagnosticsTests: XCTestCase {
  private let receiptKeyHex = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"

  func testTimeoutNamesClientThatNeverAttemptsARequest() async throws {
    let server = try makeServer()
    defer { server.stop() }
    let endpoint = try await server.start()
    let message = try await timeoutMessage(server)
    assertCase("never-attempted", in: message, server: server)
    assertListener(endpoint, state: "ready", in: message)
    XCTAssertTrue(message.contains("firstAttempt=never"), message)
  }

  func testTimeoutNamesAttemptToDifferentURLAndItsHTTPOutcome() async throws {
    let server = try makeServer()
    let other = try makeServer(transientPostFailures: 1)
    defer { server.stop(); other.stop() }
    let endpoint = try await server.start()
    let otherEndpoint = try await other.start()
    let result = try await submit(to: otherEndpoint)
    XCTAssertEqual(result.statusCode, 503)
    let message = try await timeoutMessage(server)
    assertCase("attempted-different-url", in: message, server: server)
    assertListener(endpoint, state: "ready", in: message)
    XCTAssertTrue(message.contains("url=\(otherEndpoint.absoluteString)/v1/observations"), message)
    XCTAssertTrue(message.contains("HTTP=503"), message)
    XCTAssertFalse(message.contains("firstAttempt=never"), message)
  }

  func testTimeoutNamesFailedConnectionToRightURLAndNativeError() async throws {
    let server = try makeServer()
    let endpoint = try await server.start()
    try await server.stopAndWait()
    let result = try await submit(to: endpoint)
    XCTAssertEqual(result.statusCode, 0)
    let message = try await timeoutMessage(server)
    assertCase("attempted-right-url-failed", in: message, server: server)
    assertListener(endpoint, state: "cancelled", in: message)
    XCTAssertTrue(message.contains("url=\(endpoint.absoluteString)/v1/observations"), message)
    XCTAssertTrue(message.contains("error=NSURLErrorDomain/"), message)
  }

  func testTimeoutNamesConnectedClientStillWaitingForResponse() async throws {
    let server = try makeServer(holdResponses: true)
    defer { server.stop() }
    let endpoint = try await server.start()
    let client = ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionClient()
    defer { client.close() }
    client.submit(observation: try observation(), configuration: try configuration(endpoint)) { _ in }
    try await server.waitFor(postCount: 1)
    let message = try await timeoutMessage(server, expectedPosts: 2)
    assertCase("connected-but-slow", in: message, server: server)
    assertListener(endpoint, state: "ready", in: message)
    XCTAssertTrue(message.contains("outcome=pending"), message)
  }

  func testStateTimeoutIncludesCompletedHTTPStatusAndSameTimeline() async throws {
    let server = try makeServer()
    defer { server.stop() }
    let endpoint = try await server.start()
    let result = try await submit(to: endpoint)
    XCTAssertTrue(result.isSuccess)
    let message = try await timeoutMessage(server, expectedPosts: 2)
    assertCase("connected-but-slow", in: message, server: server)
    assertListener(endpoint, state: "ready", in: message)
    XCTAssertTrue(message.contains("HTTP=201"), message)
    XCTAssertTrue(message.contains("phase=completed"), message)
  }

  private func makeServer(
    transientPostFailures: Int = 0, holdResponses: Bool = false
  ) throws -> StubOperatorServer {
    try StubOperatorServer(
      eventId: XCTUnwrap(Data(hexEncoded: ReportSubmissionGoldenScenario.eventIdHex)),
      signingPrivateKey: [UInt8](repeating: 0, count: 31) + [2],
      signingPublicKey: XCTUnwrap(Data(hexEncoded: receiptKeyHex)),
      transientPostFailures: transientPostFailures, holdResponses: holdResponses
    )
  }

  private func observation() throws -> ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1 {
    try XCTUnwrap(ExportedKotlinPackages.org.levarac.parallax.submission.restoreStoredObservation(
      signedBytesHex: ReportSubmissionGoldenScenario.goldenSignedObservationHex
    ))
  }

  private func configuration(_ endpoint: URL) throws
    -> ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration {
    try XCTUnwrap(ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionOperatorConfiguration(
      endpoint: endpoint.absoluteString, receiptPublicKeyHex: receiptKeyHex,
      eventIdHex: ReportSubmissionGoldenScenario.eventIdHex,
      eventDefinitionDigestHex: ReportSubmissionGoldenScenario.definitionDigestHex,
      validFrom: nil, validUntil: nil, allowInsecureLoopbackForTests: true
    ))
  }

  private func submit(to endpoint: URL) async throws
    -> ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult {
    let client = ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionClient()
    defer { client.close() }
    let stored = try observation()
    let config = try configuration(endpoint)
    return await withCheckedContinuation { continuation in
      client.submit(observation: stored, configuration: config) { continuation.resume(returning: $0) }
    }
  }

  private func timeoutMessage(_ server: StubOperatorServer, expectedPosts: Int = 1) async throws -> String {
    do {
      try await server.waitFor(postCount: expectedPosts, timeout: 0)
      XCTFail("the deliberately unmet request count must time out")
      return ""
    } catch let error as StubOperatorError {
      let message = error.description
      XCTAssertTrue(message.hasPrefix("stub operator request timeout:"), message)
      return message
    }
  }

  private func assertCase(_ name: String, in message: String, server: StubOperatorServer) {
    XCTAssertTrue(message.contains("case=\(name)"), message)
    let stateMessage = StubOperatorError.submissionStateTimedOut(
      expected: "ACCEPTED", diagnostics: server.diagnostics
    ).description
    XCTAssertTrue(stateMessage.contains("case=\(name)"), stateMessage)
    XCTAssertTrue(stateMessage.contains("ready@+"), stateMessage)
  }

  private func assertListener(_ endpoint: URL, state: String, in message: String) {
    XCTAssertTrue(message.contains("listenerURL=\(endpoint.absoluteString)"), message)
    XCTAssertTrue(message.contains("readyPort=\(endpoint.port!)"), message)
    XCTAssertTrue(message.contains("listenerEndpoint="), message)
    XCTAssertTrue(message.contains("listenerPort="), message)
    XCTAssertTrue(message.contains("listenerState=\(state)"), message)
    XCTAssertTrue(message.contains("ready@+"), message)
    XCTAssertTrue(message.contains("timeout@+"), message)
  }
}
