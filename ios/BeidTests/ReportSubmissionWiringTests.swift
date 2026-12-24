// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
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

private let windowStart: TimeInterval = 1_800_000_000
private let firstEnin = 6_000_000
private let ownRpid = "01" + String(repeating: "aa", count: 16)

/// The time of a test. `advance` lets time pass and runs the timers that are
/// due. Setting `offset` changes the phone's clock without letting time pass.
@MainActor
private final class WindowTestTime {
  let scheduler = ManualReportSubmissionRetryScheduler()
  var offset = windowStart
  var clock: TimeInterval { offset + scheduler.now }

  func advance(_ seconds: Int) {
    for _ in 0..<seconds { scheduler.advance(by: 1) }
  }
}

/// beid#1121: a window closes 30 seconds after its five minutes, also when
/// nothing more is sensed.
///
/// Every test starts at `windowStart`, the "18:00" of the issue, so the first
/// window ends 300 seconds later and closes after 330.
@MainActor
final class WindowCloseTimerTests: XCTestCase {
  private func operatorServer(acceptingAt time: TimeInterval) throws -> StubOperatorServer {
    try StubOperatorServer(
      eventId: Data(repeating: 0x11, count: 32),
      signingPrivateKey: [UInt8](repeating: 0, count: 31) + [2],
      signingPublicKey: Data([0x02] + [
        0xc6, 0x04, 0x7f, 0x94, 0x41, 0xed, 0x7d, 0x6d,
        0x30, 0x45, 0x40, 0x6e, 0x95, 0xc0, 0x7c, 0xd8,
        0x5c, 0x77, 0x8e, 0x4b, 0x8c, 0xef, 0x3c, 0xa7,
        0xab, 0xac, 0x09, 0xb9, 0x5c, 0x70, 0x9e, 0xe5
      ]),
      // The client refuses a receipt from outside the event.
      receiptAcceptedAt: UInt64(time)
    )
  }

  /// Valid from 17:00 to 18:30.
  private func operatorConfiguration(
    at endpoint: URL
  ) throws -> ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration {
    try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionOperatorConfiguration(
        endpoint: endpoint.absoluteString,
        receiptPublicKeyHex: "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
        eventIdHex: String(repeating: "11", count: 32),
        eventDefinitionDigestHex: String(repeating: "22", count: 32),
        validFrom: Int64(windowStart) - 3_600,
        validUntil: Int64(windowStart) + 1_800,
        allowInsecureLoopbackForTests: true
      )
    )
  }

  /// The issue's example. Its event ends at 18:30, and the app stays open
  /// without sensing anyone.
  func testAWindowClosesShortlyAfterItsEndWithoutAnotherDetectionAndIsSent() async throws {
    let closing = windowStart + 330
    let server = try operatorServer(acceptingAt: closing)
    defer { server.stop() }
    let endpoint = try await server.start()
    let configuration = try operatorConfiguration(at: endpoint)
    let time = WindowTestTime()
    let session = try startSession(
      time: time,
      cryptography: TestSensingCryptography(),
      // Like the registry, this knows a definition only during the event.
      definition: {
        time.clock <= windowStart + 1_800 ? VerifiedSubmissionDefinition(configuration: configuration) : nil
      }
    )

    time.advance(60)
    detect(session.coordinator)
    time.advance(269)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty, "18:05:29 is too early")
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [closing])
    try await server.waitFor(postCount: 1)
    try await waitForSettledSubmissionState(
      .accepted, at: session.fileURL, runtime: session.runtime, server: server
    )
    let record = try XCTUnwrap(ReportSubmissionStore(fileURL: session.fileURL).records.first)
    let sent = try XCTUnwrap(server.postBodies.first)
    XCTAssertEqual(server.postCount, 1)
    XCTAssertEqual(sent.map { String(format: "%02x", $0) }.joined(), record.signedObservationHex)
    // Key 6 of the Observation, up to key 7.
    let signedTime = Data([TestCbor.uint(6), TestCbor.uint(UInt64(closing)), TestCbor.uint(7)].joined())
    XCTAssertNotNil(sent.range(of: signedTime), "the signed closing time must be 18:05:30")
    // Keys 1 and 2 of its payload.
    let signedDefinition = Data([
      TestCbor.uint(1), TestCbor.bytes(Data(repeating: 0x22, count: 32)),
      TestCbor.uint(2), TestCbor.uint(UInt64(firstEnin))
    ].joined())
    XCTAssertNotNil(sent.range(of: signedDefinition), "the window must name the definition valid at its closing")
    XCTAssertEqual(record.validUntil, Int64(windowStart) + 1_800)
  }

  func testAWindowWithoutThisPhonesOwnIdIsLeftForALaterDetectionAndThenCloses() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator, reporterRpid: nil)
    let window = try XCTUnwrap(session.coordinator.currentWindowIdForTesting)

    time.advance(340)
    XCTAssertEqual(session.coordinator.currentWindowIdForTesting, window)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    XCTAssertTrue(session.store.exclusions.isEmpty)

    detect(session.coordinator, device: 1)
    time.advance(29)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.advance(1)

    let capture = try XCTUnwrap(session.store.pendingCaptures.first)
    XCTAssertEqual(capture.id, window)
    XCTAssertEqual(capture.peerRpids, [rpid(0), rpid(1)], "nothing sensed before may be dropped")
    XCTAssertEqual(capture.finalizedAt, windowStart + 430)
    XCTAssertNil(session.coordinator.currentWindowIdForTesting)
  }

  func testAnOwnIdThatArrivesInTimeDoesNotDelayTheClosing() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator, reporterRpid: nil)
    time.advance(260)
    detect(session.coordinator, device: 1)

    time.advance(9)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 330])
  }

  /// The shared rule, as on Android: exactly at the closing time is too late for it.
  func testAnOwnIdThatArrivesExactlyAtTheClosingTimeMovesTheClosingByThirtySeconds() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator, reporterRpid: nil)
    time.advance(270)
    detect(session.coordinator, device: 1)

    time.advance(29)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 360])
  }

  /// A window is reported only once the session records.
  func testAWindowBeforeRecordingIsLeftForALaterDetectionAndThenCloses() throws {
    useThreePeerRecordingThreshold()
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)

    time.advance(340)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)

    detect(session.coordinator, device: 1)
    detect(session.coordinator, device: 2)
    time.advance(30)

    XCTAssertEqual(session.store.pendingCaptures.map(\.peerRpids), [[rpid(0), rpid(1), rpid(2)]])
  }

  func testAClockSetBackBeforeTheTimerRunsMovesTheClosing() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    time.offset -= 100

    time.advance(270)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty, "the clock shows a time before the end of the window")
    time.advance(99)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 330])
  }

  /// A suspended app looks the same to the timer: the clock went on and the
  /// wait did not.
  func testAClockSetForwardPastTheClosingTimeClosesTheWindowWithinThirtySeconds() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    time.offset += 300

    time.advance(29)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.advance(1)

    XCTAssertEqual(
      session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 390], "the closing time must be the actual one"
    )
  }

  func testADetectionAfterTheClosingStartsASecondWindowThatClosesThirtySecondsLater() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    time.advance(270)
    XCTAssertEqual(session.store.pendingCaptures.count, 1)

    time.advance(10)
    detect(session.coordinator, device: 1)
    time.advance(29)
    XCTAssertEqual(session.store.pendingCaptures.count, 1)
    time.advance(1)

    let captures = session.store.pendingCaptures
    XCTAssertEqual(captures.map(\.enin), [firstEnin, firstEnin])
    XCTAssertEqual(captures.map(\.peerRpids), [[rpid(0)], [rpid(1)]])
    XCTAssertEqual(captures.map(\.finalizedAt), [windowStart + 330, windowStart + 370])
  }

  /// The closing keeps the window for another try at the signature. The late
  /// detection must neither get lost nor change what was captured.
  func testADetectionAfterAClosingWithoutSignatureStartsASecondWindow() throws {
    let time = WindowTestTime()
    let cryptography = FailingWindowSignatureCryptography()
    let session = try startSession(time: time, cryptography: cryptography)
    cryptography.failsWindowSignature = true
    time.advance(60)
    detect(session.coordinator)
    time.advance(270)
    XCTAssertEqual(session.store.pendingCaptures.count, 1)
    XCTAssertTrue(cryptography.signedWindowPayloads.isEmpty)

    cryptography.failsWindowSignature = false
    time.advance(10)
    detect(session.coordinator, device: 1)
    XCTAssertEqual(cryptography.signedWindowPayloads.count, 1, "the first window gets its signature now")
    time.advance(30)

    let captures = session.store.pendingCaptures
    XCTAssertEqual(captures.map(\.peerRpids), [[rpid(0)], [rpid(1)]])
    XCTAssertEqual(captures.map(\.finalizedAt), [windowStart + 330, windowStart + 370])
    XCTAssertEqual(cryptography.signedWindowPayloads.count, 2)
  }

  /// The late detection repeats the closing for its signature. The report
  /// goes out then, still with the time of the first closing.
  func testAWindowThatIsSignedLaterIsSentWithItsFirstClosingTime() async throws {
    let server = try operatorServer(acceptingAt: windowStart + 340)
    defer { server.stop() }
    let configuration = try operatorConfiguration(at: try await server.start())
    let time = WindowTestTime()
    let cryptography = FailingWindowSignatureCryptography(inner: TestSensingCryptography())
    let session = try startSession(
      time: time, cryptography: cryptography,
      definition: { VerifiedSubmissionDefinition(configuration: configuration) }
    )
    cryptography.failsWindowSignature = true
    time.advance(60)
    detect(session.coordinator)
    time.advance(270)
    // The report is signed after the closing returned. The key comes back only
    // when both signatures have failed.
    let bothFailed = try await SubmissionTestWait.until { cryptography.failedWindowSignatures == 2 }
    XCTAssertTrue(bothFailed)
    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 330])
    XCTAssertTrue(session.store.records.isEmpty)

    cryptography.failsWindowSignature = false
    time.advance(10)
    detect(session.coordinator, device: 1)

    try await server.waitFor(postCount: 1)
    try await waitForSettledSubmissionState(
      .accepted, at: session.fileURL, runtime: session.runtime, server: server
    )
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    let sent = try XCTUnwrap(server.postBodies.first)
    let signedTime = Data([TestCbor.uint(6), TestCbor.uint(UInt64(windowStart) + 330), TestCbor.uint(7)].joined())
    XCTAssertNotNil(sent.range(of: signedTime))
  }

  func testTheTimerOfAWindowTheNextOneReplacedDoesNothing() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    time.advance(250)
    detect(session.coordinator, enin: firstEnin + 1)
    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 310])

    time.advance(319)
    XCTAssertEqual(session.store.pendingCaptures.count, 1, "the next window closes at its own time")
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 310, windowStart + 630])
  }

  func testTheTimerOfAStoppedSessionDoesNotTouchTheNextOne() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    time.advance(250)
    session.coordinator.stopSensing()
    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 310])

    startSensing(session.coordinator)
    detect(session.coordinator, enin: firstEnin + 1)
    time.advance(319)
    XCTAssertEqual(session.store.pendingCaptures.count, 1)
    time.advance(1)
    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 310, windowStart + 630])

    session.coordinator.stopSensing()
    XCTAssertEqual(session.store.pendingCaptures.count, 2, "the stop must not close the window again")
  }

  func testTheBackgroundClosesTheWindowAndALaterDetectionThereGetsItsOwnTimer() throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    time.advance(60)
    detect(session.coordinator)
    session.coordinator.checkpointOpenWindowForBackgrounding()
    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 60])

    time.advance(60)
    detect(session.coordinator, device: 1)
    time.advance(209)
    XCTAssertEqual(session.store.pendingCaptures.count, 1)
    time.advance(1)

    XCTAssertEqual(session.store.pendingCaptures.map(\.finalizedAt), [windowStart + 60, windowStart + 330])
  }

  func testTheDemoStartsNoTimerAndClosesNoWindow() async throws {
    let time = WindowTestTime()
    let session = try startSession(time: time)
    session.coordinator.stopSensing()
    session.coordinator.useDemoEventMode = true
    session.coordinator.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await session.coordinator.waitForDemoSequenceToFinish()
    guard case .recording = session.coordinator.phase else {
      return XCTFail("expected .recording, got \(session.coordinator.phase)")
    }

    XCTAssertTrue(time.scheduler.entries.isEmpty)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
  }

  /// Shows only that the app's own timer runs at all, with 10 milliseconds
  /// left to wait. The tests above check when a window closes.
  func testTheAppsOwnTimerClosesAWindow() async throws {
    let time = WindowTestTime()
    let session = try startSession(time: time, usesAppTimer: true)
    time.offset = windowStart + 329.99
    detect(session.coordinator)
    XCTAssertTrue(session.store.pendingCaptures.isEmpty)
    time.offset = windowStart + 330

    let closed = try await SubmissionTestWait.until { !session.store.pendingCaptures.isEmpty }

    XCTAssertTrue(closed)
  }

  private struct Session {
    let coordinator: SensingCoordinator
    let runtime: ReportSubmissionRuntime
    let store: ReportSubmissionStore
    let fileURL: URL
  }

  /// Without a `definition`, a closed window stays in `store.pendingCaptures`.
  private func startSession(
    time: WindowTestTime,
    cryptography: any SensingCryptography = DeterministicSensingCryptography(),
    usesAppTimer: Bool = false,
    definition: @escaping () -> VerifiedSubmissionDefinition? = { nil }
  ) throws -> Session {
    let directory = try makeReportProofLinkTestDirectory(for: self, named: "beid-window-close-timer")
    let plist = ["CFBundlePackageType": "BNDL", "BeidReportSubmissionEnabled": "1"]
    let bundleURL = directory.appendingPathComponent("submission-enabled.bundle", isDirectory: true)
    try FileManager.default.createDirectory(at: bundleURL, withIntermediateDirectories: true)
    try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
      .write(to: bundleURL.appendingPathComponent("Info.plist"))
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let store = ReportSubmissionStore(fileURL: fileURL)
    let runtime = try XCTUnwrap(ReportSubmissionRuntime.makeIfEnabled(
      hasViewedFirstUploadNotice: { true },
      bundle: try XCTUnwrap(Bundle(url: bundleURL)),
      eventSigningCryptography: cryptography,
      definitionProvider: RegistryEventDefinitionContextProvider(lookup: { _, completion in completion(definition()) }),
      store: store,
      wallClock: { Date(timeIntervalSince1970: time.clock) },
      allowInsecureLoopbackForTests: true
    ))
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: runtime,
      eventJoinControl: RecordingEventJoinControl(),
      nearbyDiscoveryClock: { Int64((time.clock * 1_000).rounded()) },
      windowCloseScheduler: usesAppTimer ? nil : time.scheduler
    )
    coordinator.useDemoEventMode = false
    startSensing(coordinator)
    return Session(coordinator: coordinator, runtime: runtime, store: store, fileURL: fileURL)
  }

  private func startSensing(_ coordinator: SensingCoordinator) {
    coordinator.startSensing(eventCode: "TEST-WINDOW-TIMER", eventIdHex: String(repeating: "11", count: 32))
  }

  private func detect(
    _ coordinator: SensingCoordinator,
    enin: Int = firstEnin,
    device: Int = 0,
    reporterRpid: String? = ownRpid
  ) {
    coordinator.handleDetection(
      enin: enin,
      rpid: rpid(device),
      detectedDisplayId: DetectionFixture.displayId(device: device),
      reporterRpid: reporterRpid
    )
  }

  private func rpid(_ device: Int) -> String {
    "01" + String(format: "%032x", device + 1)
  }
}
