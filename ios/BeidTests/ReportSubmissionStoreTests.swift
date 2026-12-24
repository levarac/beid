// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

@MainActor
final class ReportSubmissionStoreTests: XCTestCase {
  func testWaitingNoticeUsesClockGraceAndHidesThroughoutActiveSession() throws {
    let directory = try makeIsolatedDirectory(named: "beid-waiting-notice")
    defer { try? FileManager.default.removeItem(at: directory) }
    let url = directory.appendingPathComponent("submissions.json")
    let store = ReportSubmissionStore(fileURL: url)
    var now = Date(timeIntervalSince1970: 123)
    let clock = { now }
    let record = makeRecord()
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    try store.add(record)
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    try store.markSubmitting(for: record.id)
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false), "Submitting is not failure")
    now += 60
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    now += 0.001
    XCTAssertTrue(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: true))
    XCTAssertTrue(ReportSubmissionStore(fileURL: url).hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    try store.storeReceipt(for: record.id, signedReceiptHex: "aabb")
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
  }

  func testFailedAttemptShowsImmediatelySurvivesReloadAndExcludesTerminalRecords() throws {
    let directory = try makeIsolatedDirectory(named: "beid-failed-notice")
    defer { try? FileManager.default.removeItem(at: directory) }
    let url = directory.appendingPathComponent("submissions.json")
    let store = ReportSubmissionStore(fileURL: url)
    let now = Date(timeIntervalSince1970: 124)
    let record = makeRecord()
    try store.add(record)
    try store.markSubmitting(for: record.id)
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: now, isSessionActive: false))
    try store.markRetryableSendFailure(for: record.id)
    XCTAssertTrue(store.hasRecordsWaitingToSend(at: now, isSessionActive: false))
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: now, isSessionActive: true))
    XCTAssertTrue(ReportSubmissionStore(fileURL: url).hasRecordsWaitingToSend(at: now, isSessionActive: false))
    try store.storeReceipt(for: record.id, signedReceiptHex: "aabb")
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: now, isSessionActive: false))
    let failed = makeRecord()
    try store.add(failed)
    try store.markRetryableSendFailure(for: failed.id)
    try store.markTerminalFailure(for: failed.id, code: "definition_validity_mismatch")
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: now + 300, isSessionActive: false))
  }

  func testPendingCaptureUsesTheSameGraceAndKeepsNoticeUntilAcceptance() throws {
    let directory = try makeIsolatedDirectory(named: "beid-pending-notice")
    defer { try? FileManager.default.removeItem(at: directory) }
    let store = ReportSubmissionStore(fileURL: directory.appendingPathComponent("submissions.json"))
    var now = Date(timeIntervalSince1970: 123)
    let clock = { now }
    let capture = ReportSubmissionCapture(
      id: UUID(), eventCode: "EXAMPLE", eventIdHex: nil, enin: 1,
      peerRpids: ["peer"], reporterRpid: "reporter", participantCommitment: nil, createdAt: clock())
    try store.addPendingCapture(capture)
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    now += 60
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    now += 0.001
    XCTAssertTrue(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: true))
    let record = makeRecord(id: capture.id)
    try store.add(record)
    try store.removePendingCapture(id: capture.id)
    XCTAssertTrue(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
    try store.storeReceipt(for: record.id, signedReceiptHex: "aabb")
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: clock(), isSessionActive: false))
  }

  func testCaptureWithUnresolvableDefinitionLeavesNoticeButTransientFailureKeepsIt() throws {
    let directory = try makeIsolatedDirectory(named: "beid-terminal-capture-notice")
    defer { try? FileManager.default.removeItem(at: directory) }
    let url = directory.appendingPathComponent("submissions.json")
    let store = ReportSubmissionStore(fileURL: url)
    let created = Date(timeIntervalSince1970: 123)
    let expired = ReportSubmissionCapture(
      id: UUID(), eventCode: "EXAMPLE", eventIdHex: nil, enin: 1,
      peerRpids: ["peer"], reporterRpid: "reporter", participantCommitment: nil, createdAt: created)
    let transient = ReportSubmissionCapture(
      id: UUID(), eventCode: "EXAMPLE", eventIdHex: nil, enin: 2,
      peerRpids: ["peer"], reporterRpid: "reporter", participantCommitment: nil, createdAt: created)
    try store.addPendingCapture(expired)
    try store.addPendingCapture(transient)
    let later = created + BeidConfig.unsentNoticeGracePeriod + 1
    XCTAssertTrue(store.hasRecordsWaitingToSend(at: later, isSessionActive: false))
    try store.markCaptureDefinitionUnavailable(id: expired.id, code: "definition_validity_mismatch")
    XCTAssertTrue(
      store.hasRecordsWaitingToSend(at: later, isSessionActive: false),
      "A capture whose lookup failed transiently still counts")
    try store.removePendingCapture(id: transient.id)
    XCTAssertFalse(store.hasRecordsWaitingToSend(at: later, isSessionActive: false))
    let reloaded = ReportSubmissionStore(fileURL: url)
    XCTAssertFalse(reloaded.hasRecordsWaitingToSend(at: later, isSessionActive: false))
    XCTAssertEqual(reloaded.pendingCaptures.map(\.id), [expired.id], "Saved evidence is kept")
  }

  func testACaptureFileFromBeforeTheFinalMarkLoadsAndTheMarkSurvivesAReload() throws {
    let directory = try makeIsolatedDirectory(named: "beid-final-capture")
    defer { try? FileManager.default.removeItem(at: directory) }
    let url = directory.appendingPathComponent("submissions.json")
    let created = Date(timeIntervalSince1970: 123)
    let capture = ReportSubmissionCapture(
      id: UUID(), eventCode: "EXAMPLE", eventIdHex: nil, enin: 1,
      peerRpids: ["peer"], reporterRpid: "reporter", participantCommitment: nil, createdAt: created)
    let olderFile = try JSONEncoder().encode([capture])
    XCTAssertFalse(String(decoding: olderFile, as: UTF8.self).contains("definitionIsFinal"))
    try olderFile.write(to: directory.appendingPathComponent("submissions.pending.json"))
    let store = ReportSubmissionStore(fileURL: url)
    XCTAssertEqual(store.pendingCaptures, [capture])

    try store.markCaptureDefinitionUnavailable(id: capture.id, code: nil, isFinal: true)

    let reloaded = ReportSubmissionStore(fileURL: url)
    XCTAssertEqual(reloaded.pendingCaptures.map(\.definitionIsFinal), [true])
    XCTAssertTrue(
      reloaded.hasRecordsWaitingToSend(
        at: created + BeidConfig.unsentNoticeGracePeriod + 1, isSessionActive: false),
      "The mark alone does not change the notice")
  }

  func testSavedRecordsPendingInputsAndAcceptedReceiptsStayDistinctAfterRestart() throws {
    let directory = try makeIsolatedDirectory(named: "beid-restart-states")
    defer { try? FileManager.default.removeItem(at: directory) }
    let proofURL = directory.appendingPathComponent("proofs.json")
    let submissionURL = directory.appendingPathComponent("submissions.json")
    let proof = Proof(eventName: "Example event", date: Date(), peersVerified: 2, eventCode: "EXAMPLE")
    XCTAssertTrue(ProofStore(fileURL: proofURL).add(proof))
    let prepared = makeRecord()
    let accepted = makeRecord()
    let pending = ReportSubmissionCapture(
      id: UUID(), eventCode: "EXAMPLE", eventIdHex: nil, enin: 1,
      peerRpids: ["example-peer"], reporterRpid: "example-reporter", participantCommitment: nil)
    let store = ReportSubmissionStore(fileURL: submissionURL)
    try store.add(prepared)
    try store.add(accepted)
    try store.storeReceipt(for: accepted.id, signedReceiptHex: String(repeating: "ab", count: 24))
    try store.addPendingCapture(pending)

    let reopened = ReportSubmissionStore(fileURL: submissionURL)
    XCTAssertEqual(ProofStore(fileURL: proofURL).proofs, [proof])
    XCTAssertEqual(reopened.record(id: prepared.id)?.submissionState, .prepared)
    XCTAssertNil(reopened.record(id: prepared.id)?.acceptanceReceiptHex)
    XCTAssertEqual(reopened.record(id: accepted.id)?.submissionState, .accepted)
    XCTAssertNotNil(reopened.record(id: accepted.id)?.acceptanceReceiptHex)
    XCTAssertEqual(reopened.pendingCaptures, [pending])
    XCTAssertNil(reopened.record(id: pending.id))
    XCTAssertFalse(reopened.pendingCaptures.contains { $0.id == accepted.id })
    // Pending inputs precede canonical signing. They are not a third-party
    // evidence package, and a stored acceptance receipt does not create one.
    XCTAssertEqual(reopened.records.count, 2)
  }
  func testEventDetailReadsOnlyMatchingDurableSubmissionRecords() throws {
    let directory = try makeIsolatedDirectory(named: "beid-event-detail-submissions")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let store = ReportSubmissionStore(fileURL: fileURL)
    let target = makeRecord()
    let other = ReportSubmissionRecord(
      id: UUID(), eventCode: "OTHER", endpoint: target.endpoint,
      receiptPublicKeyHex: target.receiptPublicKeyHex,
      eventIdHex: target.eventIdHex,
      eventDefinitionDigestHex: target.eventDefinitionDigestHex,
      validFrom: target.validFrom, validUntil: target.validUntil,
      signedObservationHex: target.signedObservationHex,
      observationDigestHex: target.observationDigestHex
    )
    try store.add(other)
    try store.add(target)

    guard case .success(let records) = ReportSubmissionStore(fileURL: fileURL)
      .eventRecords(forEventCode: " \(target.eventCode.lowercased()) ") else {
      return XCTFail("expected matching durable Event Detail records")
    }
    XCTAssertEqual(records.map(\.id), [target.id])
    XCTAssertEqual(records.first?.submissionState, .prepared)
    guard case .success(let missing) = store.eventRecords(forEventCode: "UNRELATED") else {
      return XCTFail("expected an empty result for an unrelated event")
    }
    XCTAssertTrue(missing.isEmpty)
  }

  func testEventDetailDoesNotTurnUnreadableSubmissionFileIntoNoReports() throws {
    let directory = try makeIsolatedDirectory(named: "beid-event-detail-submissions-unreadable")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    try Data("not-json".utf8).write(to: fileURL)

    XCTAssertEqual(
      ReportSubmissionStore(fileURL: fileURL).eventRecords(forEventCode: "EVENTA"),
      .failure(.unreadableStore)
    )
  }

  func testEventDetailDoesNotTurnInvalidStoredEventCodeIntoNoReports() throws {
    let directory = try makeIsolatedDirectory(named: "beid-event-detail-invalid-code")
    defer { try? FileManager.default.removeItem(at: directory) }
    let store = ReportSubmissionStore(
      fileURL: directory.appendingPathComponent("report-submissions.json")
    )

    XCTAssertEqual(
      store.eventRecords(forEventCode: "   "),
      .failure(.invalidEventCode)
    )
  }


  func testLabSocketTerminationDistinguishesExpectedSessionEndFromReceiveFailure() {
    XCTAssertEqual(
      LabSocketLifecycle.status(afterSnapshotDelivered: true, closeCode: .normalClosure),
      "session_ended"
    )
    XCTAssertEqual(
      LabSocketLifecycle.status(afterSnapshotDelivered: false, closeCode: .normalClosure),
      "socket_receive_failed"
    )
    XCTAssertEqual(
      LabSocketLifecycle.status(afterSnapshotDelivered: true, closeCode: .goingAway),
      "socket_receive_failed"
    )
    XCTAssertEqual(
      LabSocketLifecycle.status(afterSnapshotDelivered: true, closeCode: .abnormalClosure),
      "socket_receive_failed"
    )
  }

  func testLabRecordProjectionReadsPersistedRecordsWithoutSubmissionRuntime() throws {
    let directory = try makeIsolatedDirectory(named: "beid-lab-record-projection")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)
    try store.add(record)

    let projection = store.labRecordProjection()
    guard case .success(let metadata) = projection else {
      return XCTFail("expected persisted Lab metadata projection")
    }
    XCTAssertEqual(metadata.count, 1)
    XCTAssertEqual(metadata[0].windowId, record.id.uuidString.lowercased())
    XCTAssertEqual(metadata[0].eventId, record.eventIdHex)
    XCTAssertEqual(metadata[0].observationDigest, record.observationDigestHex)
    XCTAssertEqual(metadata[0].status, record.submissionState.rawValue)
    XCTAssertFalse(metadata[0].receiptStored)
  }

  func testLabRecordProjectionReportsUnreadableStore() throws {
    let directory = try makeIsolatedDirectory(named: "beid-lab-record-projection-invalid")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    try Data("not-json".utf8).write(to: fileURL)

    let projection = ReportSubmissionStore(fileURL: fileURL).labRecordProjection()
    XCTAssertEqual(projection, .failure(.unreadable))
  }

  func testLabTerminalErrorProjectionAllowsOnlyExistingCodes() {
    XCTAssertEqual(boundedLabTerminalError("timeout"), "timeout")
    XCTAssertNil(boundedLabTerminalError("raw_private_error_detail"))
    XCTAssertNil(boundedLabTerminalError(nil))
  }

  func testExclusionIsIdempotentRejectsConflictsAndSurvivesReload() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-exclusion")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let exclusion = ReportSubmissionExclusion(
      id: UUID(),
      eventCode: "EVENTA",
      eventIdHex: String(repeating: "11", count: 32),
      enin: 42,
      peerCount: 3,
      reasonCode: "legacy-count-only",
      createdAt: Date(timeIntervalSince1970: 123)
    )
    let store = ReportSubmissionStore(fileURL: fileURL)

    XCTAssertEqual(try store.addExclusion(exclusion), exclusion)
    XCTAssertEqual(try store.addExclusion(exclusion), exclusion)
    XCTAssertEqual(store.exclusions.count, 1)

    let conflicting = ReportSubmissionExclusion(
      id: exclusion.id,
      eventCode: exclusion.eventCode,
      eventIdHex: exclusion.eventIdHex,
      enin: exclusion.enin,
      peerCount: 4,
      reasonCode: exclusion.reasonCode,
      createdAt: exclusion.createdAt
    )
    XCTAssertThrowsError(try store.addExclusion(conflicting)) { error in
      guard case ReportSubmissionStoreError.conflictingExclusion = error else {
        return XCTFail("expected conflictingExclusion, got \(error)")
      }
    }

    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).exclusions, [exclusion])
  }

  func testExactObservationBytesAndVerifiedReceiptSurviveReload() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-store")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let windowId = UUID()
    let record = makeRecord(id: windowId)
    let store = ReportSubmissionStore(fileURL: fileURL)

    XCTAssertEqual(try store.add(record), record)
    let receiptHex = String(repeating: "ab", count: 24)
    let storedReceipt = try store.storeReceipt(
      for: windowId,
      signedReceiptHex: receiptHex
    )

    XCTAssertEqual(storedReceipt.acceptanceReceiptHex, receiptHex)
    let reloaded = ReportSubmissionStore(fileURL: fileURL)
    let restored = try XCTUnwrap(reloaded.record(id: windowId))
    XCTAssertEqual(restored.signedObservationHex, record.signedObservationHex)
    XCTAssertEqual(restored.observationDigestHex, record.observationDigestHex)
    XCTAssertEqual(restored.acceptanceReceiptHex, receiptHex)
    XCTAssertEqual(restored.submissionState, .accepted)
  }

  func testSubmissionStatePersistsPreparedSubmittingAcceptedAcrossReloads() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-state-machine")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)

    try store.add(record)
    XCTAssertEqual(store.record(id: record.id)?.submissionState, .prepared)

    let submitting = try store.markSubmitting(for: record.id)
    XCTAssertEqual(submitting.submissionState, .submitting)
    let reloadedSubmitting = try XCTUnwrap(
      ReportSubmissionStore(fileURL: fileURL).record(id: record.id)
    )
    XCTAssertEqual(reloadedSubmitting.submissionState, .submitting)

    let accepted = try store.storeReceipt(
      for: record.id,
      signedReceiptHex: String(repeating: "ab", count: 24)
    )
    XCTAssertEqual(accepted.submissionState, .accepted)
    XCTAssertTrue(ReportSubmissionStore(fileURL: fileURL).pendingRecords.isEmpty)
  }

  func testLegacyAcceptedRecordAndTimedRecordCanCoexistInOneQueue() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-delivery-time")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let legacy = makeRecord()
    let timed = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)
    let receiptHex = String(repeating: "ab", count: 24)
    for record in [legacy, timed] {
      try store.add(record)
      try store.storeReceipt(for: record.id, signedReceiptHex: receiptHex)
    }

    var rows = try XCTUnwrap(
      JSONSerialization.jsonObject(with: Data(contentsOf: fileURL)) as? [[String: Any]]
    )
    rows[0].removeValue(forKey: "sentAt")
    let sentAt = Date(timeIntervalSince1970: 1_800_000_000)
    rows[1]["sentAt"] = sentAt.timeIntervalSinceReferenceDate
    try JSONSerialization.data(withJSONObject: rows).write(to: fileURL)

    let reopened = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(reopened.records.map(\.id), [legacy.id, timed.id])
    XCTAssertEqual(reopened.records.map(\.submissionState), [.accepted, .accepted])
    XCTAssertEqual(reopened.records.map(\.acceptanceReceiptHex), [receiptHex, receiptHex])
    XCTAssertEqual(reopened.records.map(\.sentAt), [nil, sentAt])
    // A subsequent queue write must preserve the fields of both records.
    try reopened.add(makeRecord())
    let savedRows = try XCTUnwrap(
      JSONSerialization.jsonObject(with: Data(contentsOf: fileURL)) as? [[String: Any]]
    )
    XCTAssertNil(savedRows[0]["sentAt"])
    XCTAssertEqual(savedRows[1]["sentAt"] as? Double, sentAt.timeIntervalSinceReferenceDate)
  }

  func testDuplicateWindowAndReceiptWritesAreIdempotent() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-idempotent")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)

    XCTAssertEqual(try store.add(record), record)
    XCTAssertEqual(try store.add(record), record)
    let receiptHex = String(repeating: "cd", count: 24)
    let sentAt = Date(timeIntervalSince1970: 1_800_000_000)
    XCTAssertEqual(
      try store.storeReceipt(for: record.id, signedReceiptHex: receiptHex, sentAt: sentAt).acceptanceReceiptHex,
      receiptHex
    )
    XCTAssertEqual(
      try store.storeReceipt(
        for: record.id, signedReceiptHex: receiptHex, sentAt: sentAt.addingTimeInterval(60)
      ).acceptanceReceiptHex,
      receiptHex
    )
    XCTAssertEqual(store.records.count, 1)
    XCTAssertEqual(ReportSubmissionStore(fileURL: fileURL).record(id: record.id)?.sentAt, sentAt)
  }

  func testDifferentObservationBytesForOneWindowAreRejected() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-conflict")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)
    try store.add(record)

    XCTAssertThrowsError(
      try store.add(
        ReportSubmissionRecord(
          id: record.id,
          eventCode: record.eventCode,
          endpoint: record.endpoint,
          receiptPublicKeyHex: record.receiptPublicKeyHex,
          eventIdHex: record.eventIdHex,
          eventDefinitionDigestHex: record.eventDefinitionDigestHex,
          validFrom: record.validFrom,
          validUntil: record.validUntil,
          signedObservationHex: "bb",
          observationDigestHex: record.observationDigestHex,
          createdAt: record.createdAt
        )
      )
    ) { error in
      guard case ReportSubmissionStoreError.conflictingObservation = error else {
        return XCTFail("expected conflictingObservation, got \(error)")
      }
    }
  }

  func testTerminalFailureStopsFutureSubmissionAttempts() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-terminal")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let record = makeRecord()
    let store = ReportSubmissionStore(fileURL: fileURL)
    try store.add(record)

    XCTAssertEqual(
      try store.markTerminalFailure(for: record.id, code: "rejected").terminalErrorCode,
      "rejected"
    )
    XCTAssertTrue(store.pendingRecords.isEmpty)
    XCTAssertEqual(
      try store.markTerminalFailure(for: record.id, code: "rejected").terminalErrorCode,
      "rejected"
    )
    XCTAssertThrowsError(
      try store.storeReceipt(for: record.id, signedReceiptHex: String(repeating: "ef", count: 24))
    )
  }

  func testRawWindowCloseCaptureSurvivesReloadBeforeDefinitionResolution() throws {
    let directory = try makeIsolatedDirectory(named: "beid-report-submission-capture")
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let capture = ReportSubmissionCapture(
      id: UUID(),
      eventCode: "event-1",
      eventIdHex: String(repeating: "11", count: 32),
      enin: 7,
      peerRpids: ["peer-1", "peer-2"],
      reporterRpid: "01" + String(repeating: "aa", count: 16),
      participantCommitment: Data([1, 2, 3]),
      finalizedAt: 1_800_000_000
    )
    let store = ReportSubmissionStore(fileURL: fileURL)

    try store.addPendingCapture(capture)

    let reloaded = ReportSubmissionStore(fileURL: fileURL)
    XCTAssertEqual(reloaded.pendingCaptures, [capture])
    XCTAssertEqual(reloaded.pendingCaptures.first?.peerRpids, ["peer-1", "peer-2"])
    XCTAssertEqual(reloaded.pendingCaptures.first?.finalizedAt, 1_800_000_000)
  }

  private func makeRecord(id: UUID = UUID()) -> ReportSubmissionRecord {
    ReportSubmissionRecord(
      id: id,
      eventCode: "event-1",
      endpoint: "https://operator.example",
      receiptPublicKeyHex: "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
      eventIdHex: String(repeating: "11", count: 32),
      eventDefinitionDigestHex: String(repeating: "22", count: 32),
      validFrom: 1,
      validUntil: 2,
      signedObservationHex: "aabbcc",
      observationDigestHex: String(repeating: "33", count: 32),
      createdAt: Date(timeIntervalSince1970: 123)
    )
  }

  private func makeIsolatedDirectory(named name: String) throws -> URL {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("\(name)-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    return directory
  }
}
