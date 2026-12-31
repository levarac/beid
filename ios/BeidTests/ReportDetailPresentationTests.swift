// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class ReportDetailPresentationTests: XCTestCase {
  func testRecordLadderAlwaysHasFourRungsAndOnlyReceiptsAdvanceDelivery() {
    let pending = RecordSendingLadderPresentation(
      hasSelfProof: true, records: [record(state: .submitting)], hasSendingPermission: false
    )
    XCTAssertEqual(pending.rungs.map(\.number), [1, 2, 3, 4])
    XCTAssertEqual(pending.rungs.map(\.title), [
      "ON THIS DEVICE", "DELIVERY TO EVENT OPERATOR", "OPERATOR RECEIPT", "THIRD-PARTY RESULT"
    ])
    XCTAssertEqual(pending.rungs.map(\.reached), [true, false, false, false])
    XCTAssertEqual(pending.localStatus, "Signed and kept on this device")
    XCTAssertEqual(pending.deliveryStatus, "Waiting for permission to send")
    XCTAssertEqual(RecordSendingLadderPresentation.noReceiptStatus, "No receipt yet")

    for incomplete in [
      record(state: .prepared), record(state: .accepted),
      record(state: .accepted, receipt: "ab", terminalError: "local-error")
    ] {
      XCTAssertEqual(
        RecordSendingLadderPresentation(hasSelfProof: false, records: [incomplete]).rungs.map(\.reached),
        [true, false, false, false]
      )
    }
    let accepted = RecordSendingLadderPresentation(
      hasSelfProof: true, records: [
        record(state: .accepted, receipt: "ab"),
        record(id: UUID(), endpoint: "https://example.invalid/another-path", state: .accepted, receipt: "cd")
      ]
    )
    XCTAssertEqual(accepted.rungs.map(\.reached), [true, true, true, false])
    XCTAssertEqual(accepted.rungs[1].title, "DELIVERED TO https://example.invalid:443")
    XCTAssertNil(accepted.deliveryStatus)
  }

  func testRecordLadderUsesNeutralDeliveryHeadingForMultipleOrigins() {
    let mixedOrigins = RecordSendingLadderPresentation(hasSelfProof: false, records: [
      record(state: .accepted, receipt: "ab"),
      record(id: UUID(), endpoint: "https://another.invalid/observations", state: .accepted, receipt: "cd")
    ])
    XCTAssertEqual(mixedOrigins.rungs[1].title, "DELIVERY TO EVENT OPERATOR")
    XCTAssertEqual(mixedOrigins.rungs.map(\.reached), [true, true, true, false])
  }

  func testRecordLadderDoesNotNameAnOriginWhenOneReceiptHasNoKnownOrigin() {
    let unavailableOrigin = RecordSendingLadderPresentation(hasSelfProof: true, records: [
      record(state: .accepted, receipt: "ab"),
      record(id: UUID(), endpoint: "https://", state: .accepted, receipt: "cd")
    ])
    XCTAssertEqual(unavailableOrigin.rungs[1].title, "DELIVERY TO EVENT OPERATOR")
  }

  func testUnsavedRecordWithStoppedReportsDoesNotClaimLocalStorage() {
    let stopped = record(state: .prepared, terminalError: "local-error")
    let ladder = RecordSendingLadderPresentation(hasSelfProof: false, records: [stopped], isStored: false)
    XCTAssertEqual(ladder.rungs[0].title, "Not saved")
    XCTAssertEqual(ladder.deliveryStatus, "Submission stopped for 1 report")
  }

  func testRecordLadderDoesNotCallAnUnsavedRecordKept() {
    for hasSelfProof in [false, true] {
      let unsaved = RecordSendingLadderPresentation(hasSelfProof: hasSelfProof, records: [], isStored: false)
      XCTAssertNil(unsaved.localStatus)
      XCTAssertFalse(unsaved.rungs[0].reached)
    }
  }

  func testRecordLadderShowsLocalSigningStatusAndWaitsOnlyForEligibleReports() {
    let waiting = record(state: .prepared)
    let stopped = record(state: .prepared, terminalError: "local-error")
    let unsigned = RecordSendingLadderPresentation(hasSelfProof: false, records: [waiting])
    let incomplete = RecordSendingLadderPresentation(
      hasSelfProof: false, records: [stopped], signingDidNotComplete: true, hasSendingPermission: false
    )
    XCTAssertEqual(unsigned.localStatus, "Kept on this device, not signed")
    XCTAssertNil(unsigned.deliveryStatus)
    XCTAssertEqual(incomplete.localStatus, "Kept on this device. Signing didn't complete.")
    XCTAssertEqual(
      incomplete.deliveryStatus,
      "Submission stopped for 1 report. Your Record is kept on this device. This app can't resend stopped reports."
    )
    XCTAssertTrue(incomplete.additionalDeliveryStatuses.isEmpty)
  }

  func testRecordLadderShowsTerminallyStoppedReportCount() {
    let stopped = record(id: UUID(), state: .submitting, terminalError: "local-error")
    let presentation = RecordSendingLadderPresentation(hasSelfProof: true, records: [
      record(state: .accepted, receipt: "ab"),
      stopped,
      record(id: UUID(), state: .prepared)
    ])

    XCTAssertEqual(
      presentation.deliveryStatus,
      "Submission stopped for 1 of 3 reports. Your Record is kept on this device. This app can't resend stopped reports."
    )
    XCTAssertEqual(
      RecordSendingLadderPresentation.stoppedReportCount(records: [stopped, stopped]), 1,
      "A grouped report ID must be counted once."
    )
    XCTAssertEqual(
      RecordSendingLadderPresentation.stoppedReportMarker(records: [stopped, stopped]),
      "Submission stopped for 1 report"
    )

    let secondStopped = record(id: UUID(), state: .submitting, terminalError: "local-error")
    let multipleStopped = RecordSendingLadderPresentation(hasSelfProof: true, records: [
      record(state: .accepted, receipt: "ab"), stopped, secondStopped,
      record(id: UUID(), state: .prepared)
    ])
    XCTAssertEqual(
      multipleStopped.deliveryStatus,
      "Submission stopped for 2 of 4 reports. Your Record is kept on this device. This app can't resend stopped reports."
    )
    XCTAssertNil(RecordSendingLadderPresentation.stoppedReportCount(records: nil))
    XCTAssertNil(RecordSendingLadderPresentation.stoppedReportMarker(records: []))
  }

  func testRecordLadderKeepsPermissionAndStoppedStatusesTogether() {
    let stopped = record(id: UUID(), state: .submitting, terminalError: "local-error")
    let presentation = RecordSendingLadderPresentation(hasSelfProof: true, records: [
      record(state: .accepted, receipt: "ab"), stopped, record(id: UUID(), state: .prepared)
    ], hasSendingPermission: false)

    XCTAssertEqual(presentation.deliveryStatus, "Waiting for permission to send")
    XCTAssertEqual(
      presentation.additionalDeliveryStatuses,
      ["Submission stopped for 1 of 3 reports. Your Record is kept on this device. This app can't resend stopped reports."]
    )
  }

  func testSingleStoppedReportUsesSingularDetailAndMarker() {
    let stopped = record(state: .prepared, terminalError: "local-error")
    let presentation = RecordSendingLadderPresentation(hasSelfProof: false, records: [stopped])

    XCTAssertEqual(
      presentation.deliveryStatus,
      "Submission stopped for 1 report. Your Record is kept on this device. This app can't resend stopped reports."
    )
    XCTAssertEqual(
      RecordSendingLadderPresentation.stoppedReportMarker(records: [stopped]),
      "Submission stopped for 1 report"
    )
  }

  func testRecordLadderKeepsPartialAndUnavailableDeliveryPending() {
    let partial = RecordSendingLadderPresentation(hasSelfProof: false, records: [
      record(state: .accepted, receipt: "ab"), record(id: UUID(), state: .accepted)
    ])
    XCTAssertEqual(partial.rungs[0].title, "ON THIS DEVICE")
    XCTAssertEqual(partial.rungs[1].title, "DELIVERY TO EVENT OPERATOR")
    XCTAssertEqual(partial.rungs.map(\.reached), [true, false, false, false])
    for records in [nil, []] as [[ReportSubmissionRecord]?] {
      let missing = RecordSendingLadderPresentation(hasSelfProof: false, records: records)
      XCTAssertEqual(missing.rungs.count, 4)
      XCTAssertEqual(missing.rungs.map(\.reached), [true, false, false, false])
    }
  }

  func testExcludedWindowsUseAReasonNeutralLabel() {
    XCTAssertEqual(ReportDetailPresentation.excludedWindowLabel, "Not submittable")
  }

  func testSubmittingDoesNotClaimSentOrAccepted() {
    let presentation = ReportDetailPresentation(record: record(state: .submitting))
    XCTAssertEqual(presentation.caption, "SUBMISSION IN PROGRESS")
    XCTAssertEqual(presentation.delivery, "DELIVERY UNCONFIRMED")
    XCTAssertEqual(presentation.receipt, "RECEIPT UNAVAILABLE")
    XCTAssertFalse(presentation.showsPreparedAt)
  }

  func testPreparedTimeIsOnlyShownForPreparation() {
    let presentation = ReportDetailPresentation(record: record(state: .prepared))
    XCTAssertEqual(presentation.caption, "PREPARED ON THIS DEVICE")
    XCTAssertEqual(presentation.delivery, "NOT SENT")
    XCTAssertTrue(presentation.showsPreparedAt)
  }

  func testAcceptedFlagWithoutReceiptDoesNotClaimAcceptance() {
    let presentation = ReportDetailPresentation(record: record(state: .accepted))
    XCTAssertEqual(presentation.delivery, "STATUS UNAVAILABLE")
    XCTAssertEqual(presentation.receipt, "STATUS UNAVAILABLE")
  }

  func testStoredReceiptIsTheAcceptanceEvidence() {
    // This in-memory value exercises display mapping only; no receipt is
    // seeded into a screenshot fixture or sent over the network.
    let presentation = ReportDetailPresentation(record: record(state: .accepted, receipt: "ab"))
    XCTAssertEqual(presentation.delivery, "ACCEPTED BY OPERATOR")
    XCTAssertEqual(presentation.receipt, "STORED")
  }

  func testDeliveryTimeIsShownOnlyForAnAcceptedReportWithAReceiptThatDidNotStop() throws {
    let sentAt = Date(timeIntervalSince1970: 1_774_487_280.25)
    let shown = sentAt.formatted(date: .abbreviated, time: .shortened)
    for state in [ReportSubmissionState.prepared, .submitting, .accepted] {
      for receipt in [nil, "ab"] {
        for terminalError in [nil, "local-error"] {
          let report = record(state: state, receipt: receipt, terminalError: terminalError)
          let expected = state == .accepted && receipt != nil && terminalError == nil ? shown : "NOT YET AVAILABLE"
          XCTAssertEqual(
            ReportDetailPresentation.deliveryTime(for: try withSendTime(sentAt, report)), expected,
            "\(state), receipt \(receipt ?? "none"), error \(terminalError ?? "none")"
          )
          XCTAssertEqual(ReportDetailPresentation.deliveryTime(for: report), "NOT YET AVAILABLE")
        }
      }
    }
  }

  func testTerminalFailureDoesNotClaimOperatorRejection() {
    let presentation = ReportDetailPresentation(
      record: record(state: .submitting, terminalError: "local-error")
    )
    XCTAssertEqual(presentation.caption, "SUBMISSION STOPPED")
    XCTAssertEqual(presentation.delivery, "DELIVERY UNCONFIRMED")
  }

  func testMixedWindowsDoNotBorrowAnotherWindowsReceipt() {
    let records = [
      record(id: UUID(uuidString: "00000000-0000-4000-8000-000000000001"), state: .accepted, receipt: "ab"),
      record(id: UUID(uuidString: "00000000-0000-4000-8000-000000000002"), state: .prepared),
      record(id: UUID(uuidString: "00000000-0000-4000-8000-000000000003"), state: .accepted)
    ]
    let progress = ReportProgressPresentation(records: records)
    XCTAssertEqual(progress.summary, "1 OF 3 RECEIVED")
    XCTAssertEqual(progress.receivedCount, 1)
    XCTAssertEqual(ReportProgressPresentation(records: [records[1]]).summary, "PREPARED ON THIS DEVICE")
    XCTAssertEqual(ReportProgressPresentation(records: [records[2]]).summary, "STATUS UNAVAILABLE")
    XCTAssertEqual(ReportProgressPresentation(records: []).summary, "NO REPORTS LINKED TO THIS SESSION")
  }

  func testStoppedWindowDoesNotContributeReceiptSuccess() {
    let stopped = record(state: .accepted, receipt: "ab", terminalError: "local-error")
    XCTAssertEqual(ReportProgressPresentation(records: [stopped]).receivedCount, 0)
    XCTAssertEqual(ReportProgressPresentation(records: [stopped]).summary, "SUBMISSION STOPPED")
  }

  func testWindowSelectionKeepsEveryKnownReportAndItsOwnServerReceipt() {
    let first = record(
      id: UUID(uuidString: "00000000-0000-4000-8000-000000000001"),
      endpoint: "https://first.example.invalid/observations", state: .accepted, receipt: "ab"
    )
    let second = record(
      id: UUID(uuidString: "00000000-0000-4000-8000-000000000002"),
      endpoint: "https://second.example.invalid/observations", state: .prepared
    )
    let third = record(id: UUID(uuidString: "00000000-0000-4000-8000-000000000003"), state: .accepted)
    let unknown = record(id: UUID(uuidString: "00000000-0000-4000-8000-000000000004"), state: .submitting)
    let reports = [first, second, third, unknown].enumerated().map { LinkedReport(ordinal: $0.offset + 1, record: $0.element) }
    let indices = [first.id: Int64(7), second.id: 7, third.id: 9]
    let selected = WindowReportSelection.reports(reports, at: 7) { indices[$0] }
    XCTAssertEqual(selected.map(\.record.id), [first.id, second.id])
    XCTAssertEqual(selected.map(\.record.endpoint), [first.endpoint, second.endpoint])
    XCTAssertEqual(ReportDetailPresentation(record: selected[0].record).receipt, "STORED")
    XCTAssertEqual(ReportDetailPresentation(record: selected[1].record).delivery, "NOT SENT")
    let other = WindowReportSelection.reports(reports, at: 9) { indices[$0] }
    XCTAssertEqual(other.map(\.record.id), [third.id])
    XCTAssertEqual(ReportDetailPresentation(record: other[0].record).receipt, "STATUS UNAVAILABLE")
    XCTAssertTrue(WindowReportSelection.reports(reports, at: 8) { indices[$0] }.isEmpty)
  }

  /// Only the store sets the send time, so this goes through the stored format.
  private func withSendTime(_ sentAt: Date, _ record: ReportSubmissionRecord) throws -> ReportSubmissionRecord {
    var row = try XCTUnwrap(
      JSONSerialization.jsonObject(with: JSONEncoder().encode(record)) as? [String: Any]
    )
    row["sentAt"] = sentAt.timeIntervalSinceReferenceDate
    let timed = try JSONDecoder().decode(
      ReportSubmissionRecord.self, from: JSONSerialization.data(withJSONObject: row)
    )
    XCTAssertEqual(timed.sentAt, sentAt)
    return timed
  }

  private func record(
    id: UUID? = nil,
    endpoint: String = "https://example.invalid/observations",
    state: ReportSubmissionState,
    receipt: String? = nil,
    terminalError: String? = nil
  ) -> ReportSubmissionRecord {
    ReportSubmissionRecord(
      id: id ?? UUID(uuidString: "00000000-0000-4000-8000-000000000641")!,
      eventCode: "ETHTOKYO2026",
      endpoint: endpoint,
      receiptPublicKeyHex: String(repeating: "a", count: 64),
      eventIdHex: nil,
      eventDefinitionDigestHex: nil,
      validFrom: nil,
      validUntil: nil,
      signedObservationHex: "d28440a04040",
      observationDigestHex: String(repeating: "b", count: 64),
      submissionState: state,
      acceptanceReceiptHex: receipt,
      terminalErrorCode: terminalError,
      createdAt: Date(timeIntervalSince1970: 1_774_486_920)
    )
  }
}
