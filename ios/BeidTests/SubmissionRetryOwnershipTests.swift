// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import XCTest
@testable import Beid

/// Shared code owns the resend attempt count, the wait and the classification
/// of a failed send. A native copy of any of them, even an equivalent one, must
/// turn one of these tests red.
///
/// `ReportSubmissionOperatorIntegrationTests` pins the outcome of each kind of
/// failure through `ReportSubmissionRuntime` and the HTTP client, with literals:
/// - retryable (HTTP 503), kept with a retry scheduled:
///   `testRetryableFailureRetriesAutomaticallyWithReceiptLookup`
/// - no response (status 0, `http_error`), kept with a retry scheduled:
///   `testNoResponseTransportFailurePreservesQueueAndRetriesAfterConnectivityReturns`
/// - status 0 with another error (`protocol_error`), terminal:
///   `testReceiptSignedByKeyOutsideVerifiedDefinitionIsRejected`
/// - refused by the operator (HTTP 422, and HTTP 400 with `http_error`), terminal:
///   `testGenuineHTTP422StopsOldestAndDrainsNextRecord`,
///   `testHTTP400WithHTTPErrorIsTerminalAndDrainsNextRecord`
@MainActor
final class SubmissionRetryOwnershipTests: XCTestCase {
  private let runtimePath = "Beid/Sensing/ReportSubmissionRuntime.swift"

  func testRetryControllerTakesItsAttemptCountAndWaitFromShared() throws {
    let source = try SharedOwnershipSource(runtimePath)
    XCTAssertEqual(
      try source.declaration("func beginAttempt(operatorOrigin: String"),
      try SharedOwnershipSource.normalized("""
        func beginAttempt(operatorOrigin: String = "default", allowEarlyProbe: Bool = false) -> Bool {
          guard canBeginAttempt(operatorOrigin: operatorOrigin, allowEarlyProbe: allowEarlyProbe) else { return false }
          var state = operators[operatorOrigin] ?? OperatorRetry()
          cancelScheduledRetry()
          state.deadline = nil
          state.attempt = ExportedKotlinPackages.org.levarac.parallax.submission.nextSubmissionRetryAttempt(
            previousAttempt: state.attempt
          )
          operators[operatorOrigin] = state
          return true
        }
        """)
    )
    XCTAssertEqual(
      try source.declaration("func retry(operatorOrigin: String"),
      try SharedOwnershipSource.normalized("""
        func retry(operatorOrigin: String = "default", action: @escaping @MainActor () -> Void) {
          guard !isStopped, var state = operators[operatorOrigin], state.attempt > 0 else { return }
          let delay = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryDelaySeconds(
            attempt: state.attempt,
            jitterUnit: jitter()
          )
          state.deadline = now() + delay
          operators[operatorOrigin] = state
          retryAction = action
          schedulePendingRetry()
        }
        """)
    )
    for remnant in ["pow(", "maximumBackoffAttempt", "maximumDelay", "backoff"] {
      XCTAssertEqual(source.occurrences(of: remnant), 0, "\(remnant) belongs to shared code")
    }
  }

  func testQueueUsesSharedRoundsAndOperatorDeadlines() throws {
    let source = try SharedOwnershipSource(runtimePath)
    let selection = try source.declaration("private func submitPending(allowEarlyProbe:")
    XCTAssertTrue(selection.contains(try SharedOwnershipSource.normalized("""
      let left = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryRound(
        failedAttempts: failedAttempts[$0.id] ?? 0
      )
      let right = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryRound(
        failedAttempts: failedAttempts[$1.id] ?? 0
      )
      if left != right { return left < right }
      """)))
    XCTAssertEqual(
      try source.declaration("var wakeup: TimeInterval?"),
      try SharedOwnershipSource.normalized("""
        var wakeup: TimeInterval? {
          deadline.map {
            ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryDeadline(
              localDeadline: $0, operatorDeadline: operatorDeadline
            )
          }
        }
        """)
    )
    XCTAssertTrue(try source.declaration("func schedulePendingRetry()").contains(#"operators.values.compactMap(\.wakeup).min()"#))
    XCTAssertEqual(source.occurrences(of: "submissionRetryAfterEpochMilliseconds("), 1)
  }

  func testFailedSendIsClassifiedOnlyByShared() throws {
    let source = try SharedOwnershipSource(runtimePath)
    let body = try source.declaration("private func finishFailedSubmission(")
    let decision = try SharedOwnershipSource.normalized("""
      let disposition = ExportedKotlinPackages.org.levarac.parallax.submission.failedSubmissionDisposition(
        isRetryable: result.isRetryable,
        statusCode: result.statusCode,
        errorCode: result.errorCode
      )
      if disposition == .RETRY {
      """)
    XCTAssertEqual(body.components(separatedBy: decision).count, 2, "the shared decision must select the branch")
    XCTAssertEqual(source.occurrences(of: "failedSubmissionDisposition("), 1)
    // Each input is read once, to be passed on. Another read is a native rule.
    XCTAssertEqual(source.occurrences(of: "result.isRetryable"), 1)
    XCTAssertEqual(body.components(separatedBy: "result.statusCode").count, 2)
    XCTAssertEqual(
      body.components(separatedBy: "result.errorCode").count, 3,
      "one read for the decision and one for the stored terminal code"
    )
    XCTAssertFalse(body.contains("http_error"))
  }

  /// `finishFailedSubmission` stops sending for everything except `RETRY`, so
  /// a case added in Kotlin needs a decision there and an entry here.
  func testEverySharedDispositionIsMapped() {
    typealias Disposition = ExportedKotlinPackages.org.levarac.parallax.submission.FailedSubmissionDisposition
    let mapped: [Disposition] = [.RETRY, .TERMINAL]
    XCTAssertEqual(Disposition.allCases.count, mapped.count)
    for disposition in Disposition.allCases {
      XCTAssertTrue(mapped.contains { $0 == disposition }, "Missing mapping for \(disposition)")
    }
  }

  /// Pins the two places that keep and show a send time to the shared rules.
  func testSendTimeIsKeptAndShownByTheSharedRules() throws {
    let runtime = try SharedOwnershipSource(runtimePath)
    let post = try runtime.declaration("private func post(")
    XCTAssertTrue(post.contains(try SharedOwnershipSource.normalized("""
      let establishesSendTime = ExportedKotlinPackages.org.levarac.parallax.submission.submissionEstablishesSendTime(result: result)
      self.persistAcceptedReceipt(receipt, for: record, sentAt: establishesSendTime ? postSentAt : nil)
      """)))
    XCTAssertFalse(post.contains("statusCode"), "the status belongs to shared code")
    XCTAssertEqual(runtime.occurrences(of: "postSentAt"), 2, "one clock reading and one use")

    let screen = try SharedOwnershipSource("Beid/Views/ReportDetailView.swift")
    XCTAssertEqual(
      try screen.declaration("static func deliveryTime(for record"),
      try SharedOwnershipSource.normalized("""
        static func deliveryTime(for record: ReportSubmissionRecord) -> String {
          guard let sentAt = record.sentAt,
                ExportedKotlinPackages.org.levarac.parallax.submission.isSubmissionSendTimeShown(
                  isStopped: record.isTerminal,
                  isAccepted: record.submissionState == .accepted,
                  hasStoredReceipt: record.isReceiptStored
                ) else {
            return String(localized: "NOT YET AVAILABLE")
          }
          return sentAt.formatted(date: .abbreviated, time: .shortened)
        }
        """)
    )
  }

  func testScheduledWaitsAreTheSharedWaits() {
    let disposition = ExportedKotlinPackages.org.levarac.parallax.submission.failedSubmissionDisposition(
      isRetryable: true, statusCode: 503, errorCode: "server_error"
    )
    XCTAssertEqual(
      ObjectIdentifier(type(of: disposition)),
      ObjectIdentifier(ExportedKotlinPackages.org.levarac.parallax.submission.FailedSubmissionDisposition.self)
    )

    for jitterUnit in [0, 0.123456789, 0.5, 1.0.nextDown, 1] {
      let scheduler = ManualReportSubmissionRetryScheduler()
      // A clock fixed at zero keeps the scheduled deadline equal to the wait.
      let controller = ReportSubmissionRetryController(scheduler: scheduler, now: { 0 }, jitter: { jitterUnit })
      var attempt: Int32 = 0
      for _ in 1...12 {
        XCTAssertTrue(controller.beginAttempt(allowEarlyProbe: true))
        controller.retry {}
        attempt = ExportedKotlinPackages.org.levarac.parallax.submission.nextSubmissionRetryAttempt(
          previousAttempt: attempt
        )
        let sharedWait = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryDelaySeconds(
          attempt: attempt, jitterUnit: jitterUnit
        )
        XCTAssertEqual(
          scheduler.entries.last?.deadline.bitPattern, sharedWait.bitPattern,
          "attempt \(attempt), jitter \(jitterUnit)"
        )
      }
    }
  }
}
