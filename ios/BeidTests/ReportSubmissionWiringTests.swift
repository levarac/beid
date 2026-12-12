// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

@MainActor
private final class ReportSubmissionRuntimeSpy: WindowReportSubmissionRuntimeProtocol {
  struct Capture {
    let id: UUID
    let eventCode: String
    let eventIdHex: String?
    let enin: Int
    let peerRpids: Set<String>
    let reporterRpid: String?
    let participantCommitment: Data?
    let eventSigningPublicKey: Data?
  }

  var captures: [Capture] = []
  var submitPendingCallCount = 0
  var onFirstUploadNoticeRequired: (() -> Void)?
  var continueAfterFirstUploadNoticeCount = 0
  func continueAfterFirstUploadNotice() { continueAfterFirstUploadNoticeCount += 1 }
  var onStop: (() -> Void)?
  private(set) var isStopped = false

  func stop() {
    isStopped = true
    onStop?()
  }

  func captureAndQueueWindow(
    id: UUID,
    eventCode: String,
    eventIdHex: String?,
    enin: Int,
    peerRpids: Set<String>,
    reporterRpid: String?,
    participantCommitment: Data?,
    eventSigningPublicKey: Data?
  ) {
    captures.append(
      Capture(
        id: id,
        eventCode: eventCode,
        eventIdHex: eventIdHex,
        enin: enin,
        peerRpids: peerRpids,
        reporterRpid: reporterRpid,
        participantCommitment: participantCommitment,
        eventSigningPublicKey: eventSigningPublicKey
      )
    )
  }

  func submitPending() {
    submitPendingCallCount += 1
  }

  var submissionStateByEventCode: [String: ReportSubmissionState] = [:]
  var excludedCountByEventCode: [String: Int] = [:]

  func submissionState(forEventCode eventCode: String) -> ReportSubmissionState? {
    submissionStateByEventCode[eventCode]
  }

  func excludedWindowCount(forEventCode eventCode: String) -> Int {
    excludedCountByEventCode[eventCode, default: 0]
  }
}

@MainActor
final class ReportSubmissionWiringTests: XCTestCase {
  func testFirstUploadNoticeIsForwardedAndOnlyContinueAdvancesRuntime() {
    let runtime = ReportSubmissionRuntimeSpy()
    let coordinator = makeIsolatedSensingCoordinator(for: self, reportSubmissionRuntime: runtime)
    runtime.onFirstUploadNoticeRequired?()
    XCTAssertTrue(coordinator.firstUploadNoticeRequested)
    coordinator.dismissFirstUploadNotice()
    XCTAssertFalse(coordinator.firstUploadNoticeRequested)
    XCTAssertEqual(runtime.continueAfterFirstUploadNoticeCount, 0)
    runtime.onFirstUploadNoticeRequired?()
    coordinator.continueAfterFirstUploadNotice()
    XCTAssertFalse(coordinator.firstUploadNoticeRequested)
    XCTAssertEqual(runtime.continueAfterFirstUploadNoticeCount, 1)
    let disabled = makeIsolatedSensingCoordinator(for: self)
    XCTAssertFalse(disabled.firstUploadNoticeRequested)
  }

  func testReturningToForegroundRetriesPendingSubmissionsWithoutStartingSensing() {
    let runtime = ReportSubmissionRuntimeSpy()
    let coordinator = makeIsolatedSensingCoordinator(for: self, reportSubmissionRuntime: runtime)
    coordinator.retryPendingSubmissionsOnForeground()
    XCTAssertEqual(runtime.submitPendingCallCount, 1)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertTrue(runtime.captures.isEmpty)
  }

  func testCoordinatorTeardownStopsRuntimeBeforeAnAlreadyQueuedRetryCanRun() async {
    let runtime = ReportSubmissionRuntimeSpy()
    var coordinator: SensingCoordinator? = makeIsolatedSensingCoordinator(
      for: self, reportSubmissionRuntime: runtime
    )
    await coordinator?.waitForLedgerLoadToFinish()
    let scheduler = ManualReportSubmissionRetryScheduler()
    var submissionEffects = 0
    _ = scheduler.schedule(after: 0) {
      if !runtime.isStopped { submissionEffects += 1 }
    }
    weak var releasedCoordinator = coordinator
    coordinator = nil
    XCTAssertNil(releasedCoordinator)
    // Deliver a callback already queued on MainActor without yielding to
    // the coordinator's asynchronously scheduled cleanup first.
    scheduler.entries[0].action()
    XCTAssertTrue(runtime.isStopped, "teardown must invalidate submission callbacks synchronously")
    XCTAssertEqual(submissionEffects, 0, "a retry must not take effect after its owner is released")
  }

  func testCoordinatorTeardownStopsItsSubmissionRuntime() async {
    let runtime = ReportSubmissionRuntimeSpy()
    let stopped = expectation(description: "coordinator teardown stops submission retries")
    runtime.onStop = { stopped.fulfill() }
    var coordinator: SensingCoordinator? = makeIsolatedSensingCoordinator(
      for: self, reportSubmissionRuntime: runtime
    )
    await coordinator?.waitForLedgerLoadToFinish()
    weak var releasedCoordinator = coordinator
    coordinator = nil
    XCTAssertNil(releasedCoordinator)
    await fulfillment(of: [stopped], timeout: 1)
  }

  func testCoordinatorForwardsExclusionCountAndKeepsDisabledRuntimeUnavailable() {
    let runtime = ReportSubmissionRuntimeSpy()
    runtime.excludedCountByEventCode["EVENTA"] = 2
    let enabled = makeIsolatedSensingCoordinator(for: self, reportSubmissionRuntime: runtime)
    let disabled = makeIsolatedSensingCoordinator(for: self)

    XCTAssertEqual(enabled.excludedWindowCount(forEventCode: "EVENTA"), 2)
    XCTAssertNil(disabled.excludedWindowCount(forEventCode: "EVENTA"))
  }

  func testWindowCloseCapturesLosslessInputsOnceAcrossForegroundAndBackgroundTriggers() {
    let runtime = ReportSubmissionRuntimeSpy()
    let cryptography = DeterministicSensingCryptography()
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: runtime
    )
    coordinator.useDemoEventMode = false
    let canonicalEventIdHex = String(repeating: "ab", count: 32)
    coordinator.startSensing(
      eventCode: "TEST-REPORT-SUBMISSION-WIRING",
      eventIdHex: canonicalEventIdHex
    )

    let threshold = BeidConfig.eventConfirmThreshold
    let reporterRpid = "01" + String(repeating: "aa", count: 16)
    var expectedPeerRpids = Set<String>()
    for index in 0..<threshold {
      let rpid = "peer-\(index)"
      expectedPeerRpids.insert(rpid)
      coordinator.handleDetection(
        enin: 7,
        rpid: rpid,
        detectedDisplayId: DetectionFixture.displayId(device: index),
        reporterRpid: reporterRpid
      )
    }

    guard case .recording = coordinator.phase else {
      XCTFail("expected .recording phase, got \(coordinator.phase)")
      return
    }

    coordinator.checkpointOpenWindowForBackgrounding()
    _ = coordinator.stopSensing()
    coordinator.reset()

    XCTAssertEqual(runtime.captures.count, 1)
    XCTAssertEqual(runtime.captures.first?.eventIdHex, canonicalEventIdHex)
    XCTAssertFalse(runtime.captures.first?.eventCode.isEmpty ?? true)
    XCTAssertEqual(runtime.captures.first?.enin, 7)
    XCTAssertEqual(runtime.captures.first?.peerRpids, expectedPeerRpids)
    XCTAssertEqual(runtime.captures.first?.reporterRpid, reporterRpid)
    XCTAssertEqual(runtime.captures.first?.eventSigningPublicKey, cryptography.eventSigningPublicKeyResult)
    XCTAssertEqual(
      runtime.submitPendingCallCount,
      4,
      "start, the background checkpoint, stop, and reset must each retry pending submissions once"
    )
  }

  func testColdLaunchSubmitsPendingOnceWithoutStartingSensing() async throws {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent(
        "beid-report-submission-cold-launch-\(UUID().uuidString)",
        isDirectory: true
      )
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }

    let runtime = ReportSubmissionRuntimeSpy()
    let coordinator = SensingCoordinator(
      loadingFromDirectory: directory,
      sensingCryptography: DeterministicSensingCryptography(),
      reportSubmissionRuntime: runtime
    )

    await coordinator.waitForLedgerLoadToFinish()

    XCTAssertFalse(coordinator.isLedgerLoading)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertTrue(runtime.captures.isEmpty)
    XCTAssertEqual(
      runtime.submitPendingCallCount,
      1,
      "cold launch must retry persisted submissions once before sensing starts"
    )
  }

  func testLegacyCountOnlyWindowPassesNoReporterRpidToSubmissionBoundary() {
    let runtime = ReportSubmissionRuntimeSpy()
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      reportSubmissionRuntime: runtime
    )
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "TEST-REPORT-SUBMISSION-LEGACY")

    for index in 0..<BeidConfig.eventConfirmThreshold {
      coordinator.handleDetection(
        enin: 3,
        rpid: "peer-\(index)",
        detectedDisplayId: DetectionFixture.displayId(device: index)
      )
    }
    coordinator.reset()

    XCTAssertEqual(runtime.captures.count, 1)
    XCTAssertNil(runtime.captures.first?.reporterRpid)
  }
}
