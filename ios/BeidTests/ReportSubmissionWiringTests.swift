// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Combine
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

private func submissionEnabledBundle(in directory: URL) throws -> Bundle {
  let plist = ["CFBundlePackageType": "BNDL", "BeidReportSubmissionEnabled": "1"]
  let url = directory.appendingPathComponent("submission-enabled.bundle", isDirectory: true)
  try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
  try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
    .write(to: url.appendingPathComponent("Info.plist"))
  return try XCTUnwrap(Bundle(url: url))
}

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
    let fileURL = directory.appendingPathComponent("report-submissions.json")
    let store = ReportSubmissionStore(fileURL: fileURL)
    let runtime = try XCTUnwrap(ReportSubmissionRuntime.makeIfEnabled(
      hasViewedFirstUploadNotice: { true },
      bundle: try submissionEnabledBundle(in: directory),
      eventSigningCryptography: cryptography,
      definitionProvider: RegistryEventDefinitionContextProvider(lookup: { _, _, completion in completion(definition(), nil) }),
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

/// One of the three periods of an event, 15 minutes each and one right after
/// the other. Each has a definition, an operator and a receipt key of its own.
private struct DefinitionPeriod {
  let validFrom: Int64
  let validUntil: Int64
  let digestHex: String
  let receiptKeyHex: String
  let definition: VerifiedSubmissionDefinition

  init(_ number: Int, endpoint: String? = nil) throws {
    let start = Int64(windowStart) + Int64(number - 1) * 900
    let digest = String(repeating: "2\(number)", count: 32)
    let receiptKey = [
      "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
      "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
      "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    ][number - 1]
    let configuration = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionOperatorConfiguration(
        endpoint: endpoint ?? "https://operator-\(number).example",
        receiptPublicKeyHex: receiptKey,
        eventIdHex: String(repeating: "11", count: 32),
        eventDefinitionDigestHex: digest,
        validFrom: start,
        validUntil: start + 899,
        allowInsecureLoopbackForTests: true
      )
    )
    validFrom = start
    validUntil = start + 899
    digestHex = digest
    receiptKeyHex = receiptKey
    definition = VerifiedSubmissionDefinition(configuration: configuration)
  }
}

/// Answers like the registry: with the definition in force at the asked time.
@MainActor
private final class PeriodRegistry: EventDefinitionContextProvider {
  var periods: [DefinitionPeriod] = []
  /// Every question fails with this code while it is set.
  var failure: String?
  var holdsAnswers = false
  var askedTimes: [Int64] = []
  private var heldAnswers: [() -> Void] = []

  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    askedTimes.append(observedAt)
    heldAnswers.append { [self] in
      if let failure { return completion(nil, failure) }
      if let period = periods.first(where: { ($0.validFrom...$0.validUntil).contains(observedAt) }) {
        return completion(period.definition, nil)
      }
      completion(nil, periods.isEmpty ? "definition_not_found" : "definition_validity_mismatch")
    }
    if !holdsAnswers { releaseAnswers() }
  }

  func releaseAnswers() {
    let answers = heldAnswers
    heldAnswers.removeAll()
    answers.forEach { $0() }
  }
}

/// One phone over one folder. It sends nothing unless `sends` is set.
@MainActor
private final class DefinitionPhone {
  let time: WindowTestTime
  let registry: PeriodRegistry
  let fileURL: URL
  private(set) var store: ReportSubmissionStore
  private(set) var runtime: ReportSubmissionRuntime
  private let launch: @MainActor () throws -> (ReportSubmissionStore, ReportSubmissionRuntime)

  init(for testCase: XCTestCase, sends: Bool = false) throws {
    let directory = try makeReportProofLinkTestDirectory(for: testCase, named: "beid-window-definition")
    let bundle = try submissionEnabledBundle(in: directory)
    let submissionsURL = directory.appendingPathComponent("report-submissions.json")
    let testTime = WindowTestTime()
    let periodRegistry = PeriodRegistry()
    let launchApp: @MainActor () throws -> (ReportSubmissionStore, ReportSubmissionRuntime) = {
      let store = ReportSubmissionStore(fileURL: submissionsURL)
      let runtime = try XCTUnwrap(ReportSubmissionRuntime.makeIfEnabled(
        hasViewedFirstUploadNotice: { sends },
        bundle: bundle,
        eventSigningCryptography: TestSensingCryptography(),
        definitionProvider: periodRegistry,
        store: store,
        retryScheduler: testTime.scheduler,
        now: { testTime.scheduler.now },
        wallClock: { Date(timeIntervalSince1970: testTime.clock) },
        allowInsecureLoopbackForTests: true
      ))
      return (store, runtime)
    }
    time = testTime
    registry = periodRegistry
    fileURL = submissionsURL
    launch = launchApp
    (store, runtime) = try launchApp()
  }

  /// The app starts again: new objects over the same files.
  func restart() throws {
    runtime.stop()
    (store, runtime) = try launch()
  }

  @discardableResult
  func closeWindow(at closing: TimeInterval) -> UUID {
    time.offset = closing
    let id = UUID()
    runtime.captureAndQueueWindow(
      id: id,
      eventCode: "WINDOW-DEFINITION",
      eventIdHex: String(repeating: "11", count: 32),
      enin: firstEnin,
      peerRpids: ["01" + String(format: "%032x", 1)],
      reporterRpid: ownRpid,
      participantCommitment: nil,
      eventSigningPublicKey: TestSensingCryptography().eventSigningPublicKey(eventCode: "WINDOW-DEFINITION")
    )
    return id
  }

  /// One occasion at which unsent reports are retried.
  func retry(at clock: TimeInterval) async throws {
    time.offset = clock
    runtime.submitPending()
    try await settle()
  }

  func settle() async throws {
    let settled = try await SubmissionTestWait.until(timeout: SubmissionTestWait.hangGuard) {
      !runtime.isResolvingDefinitionsForTesting
    }
    XCTAssertTrue(settled)
  }

  /// Reads the stored files, and the time and the definition from the signed bytes.
  func assertSigned(
    _ id: UUID, closedAt: Int64, by period: DefinitionPeriod, file: StaticString = #filePath, line: UInt = #line
  ) throws {
    let record = try XCTUnwrap(ReportSubmissionStore(fileURL: fileURL).record(id: id), file: file, line: line)
    let stored = try XCTUnwrap(ExportedKotlinPackages.org.levarac.parallax.submission
      .restoreStoredObservation(signedBytesHex: record.signedObservationHex))
    let signed = try XCTUnwrap(ExportedKotlinPackages.org.levarac.parallax.submission
      .storedObservationDefinition(stored: stored))
    XCTAssertEqual(signed.observedAtEpochSeconds, closedAt, file: file, line: line)
    XCTAssertEqual(signed.eventDefinitionDigestHex, period.digestHex, file: file, line: line)
    XCTAssertEqual(record.eventDefinitionDigestHex, period.digestHex, file: file, line: line)
    XCTAssertEqual(record.endpoint, period.definition.configuration.submissionEndpoint, file: file, line: line)
    XCTAssertEqual(record.receiptPublicKeyHex, period.receiptKeyHex, file: file, line: line)
    let operatorId = domainDigest(
      "levarac:operator-id:v1", bytes: try XCTUnwrap(goldenData(fromHex: period.receiptKeyHex))
    )
    XCTAssertEqual(record.operatorIdHex, goldenHex(operatorId), file: file, line: line)
    XCTAssertEqual(record.validFrom, period.validFrom, file: file, line: line)
    XCTAssertEqual(record.validUntil, period.validUntil, file: file, line: line)
  }
}

/// beid#1120: a window is signed with the definition in force when it closed.
@MainActor
final class WindowDefinitionTests: XCTestCase {
  private func openWindow(
    _ phone: DefinitionPhone, checkpointStore: SelfProofCheckpointStore? = nil
  ) -> SensingCoordinator {
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, sensingCryptography: TestSensingCryptography(),
      selfProofCheckpointStore: checkpointStore, reportSubmissionRuntime: phone.runtime,
      eventJoinControl: RecordingEventJoinControl(),
      nearbyDiscoveryClock: { Int64(phone.time.clock * 1_000) },
      windowCloseScheduler: phone.time.scheduler
    )
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "WINDOW-DEFINITION", eventIdHex: String(repeating: "11", count: 32))
    hear(1, on: coordinator)
    return coordinator
  }

  private func hear(_ device: Int, on coordinator: SensingCoordinator) {
    coordinator.handleDetection(
      enin: firstEnin, rpid: "01" + String(format: "%032x", device),
      detectedDisplayId: DetectionFixture.displayId(device: device), reporterRpid: ownRpid
    )
  }

  func testSelfProofRetrySavesThePendingPeerAndTheTriggeringPeer() throws {
    let phone = try DefinitionPhone(for: self)
    let file = phone.fileURL.deletingLastPathComponent().appendingPathComponent("checkpoint.json")
    let store = SelfProofCheckpointStore(fileURL: file, retryInterval: 0)
    let live = openWindow(phone, checkpointStore: store)
    hear(2, on: live)
    hear(3, on: live)
    let checkpoint = try XCTUnwrap(store.checkpoint)
    let session = file.deletingPathExtension().appendingPathExtension("sessions")
      .appendingPathComponent(checkpoint.proofId.uuidString + ".json")
    try FileManager.default.removeItem(at: session)
    try FileManager.default.createDirectory(at: session, withIntermediateDirectories: false)
    store.save(checkpoint)
    XCTAssertTrue(store.isRetryDue)
    try FileManager.default.removeItem(at: session)
    hear(4, on: live)
    XCTAssertNil(store.lastSaveError)
    phone.time.advance(1)
    XCTAssertEqual(phone.store.loadWindows().first?.peerRpids, [
      "0100000000000000000000000000000001", "0100000000000000000000000000000002",
      "0100000000000000000000000000000003", "0100000000000000000000000000000004"
    ])
  }

  func testRelaunchBetweenWritesClosesOnlyTheLastDurablePeersOnce() async throws {
    let phone = try DefinitionPhone(for: self)
    var live: SensingCoordinator? = openWindow(phone)
    let id = try XCTUnwrap(live?.currentWindowIdForTesting)
    hear(2, on: try XCTUnwrap(live))
    hear(3, on: try XCTUnwrap(live))
    phone.time.advance(1)
    hear(4, on: try XCTUnwrap(live))
    live = nil
    try phone.restart()
    phone.runtime.submitPending()
    phone.time.advance(328)
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
    phone.time.advance(1)
    try await phone.settle()
    let capture = try XCTUnwrap(phone.store.pendingCaptures.first)
    XCTAssertEqual(capture.id, id)
    XCTAssertEqual(capture.finalizedAt, 1_800_000_330)
    XCTAssertEqual(capture.peerRpids, [
      "0100000000000000000000000000000001", "0100000000000000000000000000000002",
      "0100000000000000000000000000000003"
    ])
    try phone.restart()
    phone.runtime.submitPending()
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [id])
  }

  func testExpiredWindowUsesItsOwnPeriodAndStillWaitsForSendingPermission() async throws {
    let phone = try DefinitionPhone(for: self)
    let id = try XCTUnwrap(openWindow(phone).currentWindowIdForTesting)
    let period = try DefinitionPeriod(1)
    phone.registry.periods = [period]
    try phone.restart()
    var notices = 0
    phone.runtime.onFirstUploadNoticeRequired = { notices += 1 }
    try await phone.retry(at: windowStart + 1_200)
    try phone.assertSigned(id, closedAt: 1_800_000_330, by: period)
    XCTAssertEqual(phone.store.record(id: id)?.submissionState, .prepared)
    XCTAssertEqual(notices, 1)
  }

  func testDamagedWindowAndExcludedSiblingDoNotBlockAnotherWindow() throws {
    let phone = try DefinitionPhone(for: self)
    let damaged = try XCTUnwrap(openWindow(phone).currentWindowIdForTesting)
    try phone.restart()
    let excluded = try XCTUnwrap(openWindow(phone).currentWindowIdForTesting)
    try phone.store.addExclusion(ReportSubmissionExclusion(
      id: excluded, eventCode: "WINDOW-DEFINITION", eventIdHex: String(repeating: "11", count: 32),
      enin: firstEnin, peerCount: 1, reasonCode: "signing-key-changed", createdAt: Date()
    ))
    let folder = phone.fileURL.deletingPathExtension().appendingPathExtension("windows")
    let broken = folder.appendingPathComponent(damaged.uuidString + ".json")
    try Data([0xff]).write(to: broken)
    try phone.restart()
    let newest = try XCTUnwrap(openWindow(phone).currentWindowIdForTesting)
    try phone.restart()
    phone.time.offset = windowStart + 400
    phone.runtime.submitPending()
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [newest])
    XCTAssertEqual(phone.store.exclusions.map(\.id), [excluded])
    XCTAssertEqual(try Data(contentsOf: broken), Data([0xff]))
  }

  func testChangedSigningKeyExcludesTheRecoveredWindowBeforeLookup() throws {
    let phone = try DefinitionPhone(for: self)
    let id = try XCTUnwrap(openWindow(phone).currentWindowIdForTesting)
    let store = ReportSubmissionStore(fileURL: phone.fileURL)
    let runtime = try XCTUnwrap(ReportSubmissionRuntime.makeIfEnabled(
      hasViewedFirstUploadNotice: { true },
      bundle: try submissionEnabledBundle(in: phone.fileURL.deletingLastPathComponent()),
      eventSigningCryptography: DeterministicSensingCryptography(), definitionProvider: phone.registry,
      store: store, wallClock: { Date(timeIntervalSince1970: windowStart + 400) }
    ))
    runtime.submitPending()
    XCTAssertEqual(store.exclusions.map(\.id), [id])
    XCTAssertEqual(store.exclusions.first?.reasonCode, "signing-key-changed")
    XCTAssertTrue(phone.registry.askedTimes.isEmpty)
  }

  func testOpenWindowInheritsThePendingCapturesProtectionAndBackupSetting() throws {
    let phone = try DefinitionPhone(for: self)
    let live = openWindow(phone)
    let id = try XCTUnwrap(live.currentWindowIdForTesting)
    let base = phone.fileURL.deletingPathExtension()
    let file = base.appendingPathExtension("windows").appendingPathComponent(id.uuidString + ".json")
    let pending = base.appendingPathExtension("pending.json")
    let backup = try file.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup
    let protection = try FileManager.default.attributesOfItem(atPath: file.path)[.protectionKey] as? FileProtectionType
    live.checkpointOpenWindowForBackgrounding()
    XCTAssertEqual(try pending.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, backup)
    XCTAssertEqual(try FileManager.default.attributesOfItem(atPath: pending.path)[.protectionKey] as? FileProtectionType,
                   protection)
    XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
  }

  func testUnreadableQueueRetainsANewCloseAcrossRestart() throws {
    let phone = try DefinitionPhone(for: self)
    let pending = phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json")
    try Data([0xff]).write(to: pending)
    try phone.restart()
    let id = phone.closeWindow(at: windowStart + 100)
    XCTAssertEqual(try Data(contentsOf: pending), Data([0xff]))
    try FileManager.default.moveItem(at: pending, to: pending.appendingPathExtension("damaged"))
    try phone.restart()
    phone.runtime.submitPending()
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [id])
    XCTAssertEqual(phone.store.pendingCaptures.first?.finalizedAt, 1_800_000_100)
  }

  func testFailedCaptureKeepsTheOriginalClosingWhileAnotherWindowIsSaved() throws {
    let phone = try DefinitionPhone(for: self)
    let pending = phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json")
    try FileManager.default.createDirectory(at: pending, withIntermediateDirectories: false)
    let first = phone.closeWindow(at: windowStart + 330)
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
    phone.time.advance(10)
    try FileManager.default.removeItem(at: pending)
    let second = phone.closeWindow(at: windowStart + 630)
    XCTAssertNotNil(phone.store.pendingCaptures.first { $0.id == second })
    phone.time.advance(10)
    let captures = ReportSubmissionStore(fileURL: phone.fileURL).pendingCaptures
    let restored = try XCTUnwrap(captures.first { $0.id == first })
    XCTAssertEqual(restored.finalizedAt, 1_800_000_330)
    XCTAssertEqual(restored.peerRpids, ["0100000000000000000000000000000001"])
    XCTAssertEqual(Set(captures.map(\.id)), [first, second])
    XCTAssertEqual(captures.count, 2)
  }

  #if DEBUG
  func testManualRetryRestoresTheSaveAlertOnlyWhileTheWriteStillFails() async throws {
    let phone = try DefinitionPhone(for: self)
    let coordinator = makeIsolatedSensingCoordinator(for: self, reportSubmissionRuntime: phone.runtime)
    phone.store.beforeWriteForTesting = { throw CocoaError(.fileWriteOutOfSpace) }
    let id = phone.closeWindow(at: windowStart + 10)
    XCTAssertTrue(coordinator.windowSaveFailed)
    coordinator.retryWindowSaves()
    coordinator.windowSaveFailed = false // SwiftUI dismisses the button's alert.
    let shownAgain = try await SubmissionTestWait.until { coordinator.windowSaveFailed }
    XCTAssertTrue(shownAgain)
    phone.store.beforeWriteForTesting = nil
    coordinator.retryWindowSaves()
    coordinator.windowSaveFailed = false
    let saved = try await SubmissionTestWait.until { phone.store.pendingCaptures.contains { $0.id == id } }
    XCTAssertTrue(saved)
    XCTAssertFalse(coordinator.windowSaveFailed)
  }

  func testFullDiskRetainsTheFirstCloseEvenIfTheWindowClosesAgain() throws {
    let phone = try DefinitionPhone(for: self)
    let coordinator = makeIsolatedSensingCoordinator(for: self, reportSubmissionRuntime: phone.runtime)
    var changes = 0
    let subscription = coordinator.objectWillChange.sink { _ in changes += 1 }
    defer { subscription.cancel() }
    phone.store.beforeWriteForTesting = { throw CocoaError(.fileWriteOutOfSpace) }
    let id = phone.closeWindow(at: windowStart + 10)
    XCTAssertEqual(changes, 1)
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
    phone.store.beforeWriteForTesting = nil
    phone.time.offset += 5
    phone.runtime.captureAndQueueWindow(
      id: id, eventCode: "WINDOW-DEFINITION", eventIdHex: String(repeating: "11", count: 32),
      enin: firstEnin, peerRpids: ["01" + String(format: "%032x", 9)],
      reporterRpid: ownRpid, participantCommitment: nil,
      eventSigningPublicKey: TestSensingCryptography().eventSigningPublicKey(eventCode: "WINDOW-DEFINITION")
    )
    phone.time.advance(10)
    XCTAssertEqual(changes, 2)
    let durable = ReportSubmissionStore(fileURL: phone.fileURL)
    XCTAssertEqual(durable.pendingCaptures.map(\.id), [id])
    XCTAssertEqual(durable.pendingCaptures.first?.finalizedAt, 1_800_000_010)
    XCTAssertEqual(durable.pendingCaptures.first?.peerRpids, ["0100000000000000000000000000000001"])
  }
  #endif

  func testRepeatedWriteFailureStopsTheTimerButRetainsTheWindowForForeground() throws {
    let phone = try DefinitionPhone(for: self)
    let pending = phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json")
    try FileManager.default.createDirectory(at: pending, withIntermediateDirectories: false)
    let id = phone.closeWindow(at: windowStart + 330)
    phone.time.advance(100)
    XCTAssertEqual(phone.time.scheduler.entries.count, 3)
    try FileManager.default.removeItem(at: pending)
    phone.runtime.submitPendingOnNaturalTrigger()
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [id])
  }

  func testStoredSignatureMustFallInsideItsDefinitionBeforeRequestingUpload() async throws {
    let phone = try DefinitionPhone(for: self)
    let period = try DefinitionPeriod(1)
    phone.registry.periods = [period]
    phone.closeWindow(at: windowStart + 330)
    try await phone.settle()
    let original = try Data(contentsOf: phone.fileURL)
    let records = try XCTUnwrap(JSONSerialization.jsonObject(with: original) as? [[String: Any]])
    for lowerBound in [period.validUntil, nil, period.validFrom] {
      var edited = records
      edited[0]["validFrom"] = lowerBound
      if lowerBound == nil { edited[0]["validUntil"] = nil }
      try JSONSerialization.data(withJSONObject: edited).write(to: phone.fileURL)
      try phone.restart()
      var notices = 0
      phone.runtime.onFirstUploadNoticeRequired = { notices += 1 }
      phone.runtime.submitPending()
      let excluded = lowerBound == period.validUntil
      XCTAssertEqual(notices, excluded ? 0 : 1)
      XCTAssertEqual(phone.store.pendingRecords.count, excluded ? 0 : 1)
      XCTAssertEqual(phone.store.records.first?.terminalErrorCode, excluded ? "invalid_configuration" : nil)
    }
  }

  func testEachWindowIsSignedWithTheDefinitionOfThePeriodInWhichItClosed() async throws {
    let periods = try [DefinitionPeriod(1), DefinitionPeriod(2), DefinitionPeriod(3)]
    let phone = try DefinitionPhone(for: self)
    phone.registry.periods = periods

    let first = phone.closeWindow(at: windowStart + 330)
    try await phone.settle()
    let second = phone.closeWindow(at: windowStart + 930)
    try await phone.settle()
    // A new process does not know the second definition yet.
    try phone.restart()
    phone.registry.failure = "timeout"
    let third = phone.closeWindow(at: windowStart + 1_230)
    try await phone.settle()
    XCTAssertEqual(ReportSubmissionStore(fileURL: phone.fileURL).pendingCaptures.map(\.id), [third])

    try phone.restart()
    phone.registry.failure = nil
    try await phone.retry(at: windowStart + 1_860)

    try phone.assertSigned(first, closedAt: Int64(windowStart) + 330, by: periods[0])
    try phone.assertSigned(second, closedAt: Int64(windowStart) + 930, by: periods[1])
    try phone.assertSigned(third, closedAt: Int64(windowStart) + 1_230, by: periods[1])
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
  }

  /// The first window of a period asks. The second one is covered by the
  /// answer, so the test also covers both ends of a definition already known.
  func testTheFirstAndTheLastSecondBelongToAPeriodAndAFractionIsRoundedDown() async throws {
    let periods = try [DefinitionPeriod(1), DefinitionPeriod(2)]
    let phone = try DefinitionPhone(for: self)
    phone.registry.periods = periods

    let firstPeriodEnd = phone.closeWindow(at: windowStart + 899.9)
    try await phone.settle()
    let firstPeriodStart = phone.closeWindow(at: windowStart)
    try await phone.settle()
    let secondPeriodStart = phone.closeWindow(at: windowStart + 900)
    try await phone.settle()
    let secondPeriodEnd = phone.closeWindow(at: windowStart + 1_799.9)
    try await phone.settle()

    try phone.assertSigned(firstPeriodEnd, closedAt: periods[0].validUntil, by: periods[0])
    try phone.assertSigned(firstPeriodStart, closedAt: periods[0].validFrom, by: periods[0])
    try phone.assertSigned(secondPeriodStart, closedAt: periods[1].validFrom, by: periods[1])
    try phone.assertSigned(secondPeriodEnd, closedAt: periods[1].validUntil, by: periods[1])
    XCTAssertEqual(phone.registry.askedTimes, [periods[0].validUntil, periods[1].validFrom])
  }

  func testAWindowWithoutADefinitionIsKeptAndSentAfterALaterAnswerHasOne() async throws {
    let server = try StubOperatorServer(
      eventId: Data(repeating: 0x11, count: 32),
      signingPrivateKey: [UInt8](repeating: 0, count: 31) + [2],
      signingPublicKey: try XCTUnwrap(goldenData(fromHex: DefinitionPeriod(1).receiptKeyHex)),
      receiptAcceptedAt: UInt64(windowStart)
    )
    defer { server.stop() }
    let period = try DefinitionPeriod(1, endpoint: try await server.start().absoluteString)
    let phone = try DefinitionPhone(for: self, sends: true)
    phone.registry.periods = [try DefinitionPeriod(2)]

    let window = phone.closeWindow(at: windowStart + 330)
    try await phone.settle()
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [window])
    XCTAssertTrue(phone.store.records.isEmpty)
    XCTAssertEqual(server.postCount, 0)

    phone.registry.periods = [period]
    try await phone.retry(at: windowStart + 930)
    try await server.waitFor(postCount: 1)
    try await waitForSettledSubmissionState(
      .accepted, at: phone.fileURL, runtime: phone.runtime, server: server
    )

    try phone.assertSigned(window, closedAt: Int64(windowStart) + 330, by: period)
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
  }

  func testNoDefinitionIsFinalMoreThan24HoursAfterTheClosing() async throws {
    let day: TimeInterval = 86_400
    let phone = try DefinitionPhone(for: self)
    phone.registry.periods = [try DefinitionPeriod(2)]
    let window = phone.closeWindow(at: windowStart)
    try await phone.settle()

    try await phone.retry(at: windowStart + day)
    XCTAssertNil(phone.store.pendingCaptures.first?.definitionIsFinal, "24 hours exactly is not final")

    try phone.restart()
    phone.registry.failure = "timeout"
    try await phone.retry(at: windowStart + day + 1)
    XCTAssertNil(phone.store.pendingCaptures.first?.definitionIsFinal, "an unreachable registry is no answer")

    // Asked after 24 hours exactly. The app handles the answer a second later.
    phone.registry.failure = nil
    phone.registry.holdsAnswers = true
    phone.time.offset = windowStart + day
    phone.runtime.submitPending()
    phone.time.offset = windowStart + day + 1
    phone.registry.releaseAnswers()
    try await phone.settle()
    XCTAssertNil(phone.store.pendingCaptures.first?.definitionIsFinal, "the question was not late enough")

    phone.registry.holdsAnswers = false
    try phone.restart()
    try await phone.retry(at: windowStart + day + 1)
    XCTAssertEqual(phone.store.pendingCaptures.first?.definitionIsFinal, true)
    let questions = phone.registry.askedTimes.count

    phone.registry.periods = [try DefinitionPeriod(1)]
    try await phone.retry(at: windowStart + 2 * day)
    try phone.restart()
    try await phone.retry(at: windowStart + 2 * day)
    XCTAssertEqual(phone.registry.askedTimes.count, questions, "a final window is not asked for again")
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [window])
    XCTAssertTrue(phone.store.records.isEmpty)
  }

  func testAWindowWithoutADefinitionIsAskedForEveryTenMinutesThenEveryHourAndAtOnceAfterARestart() async throws {
    let phone = try DefinitionPhone(for: self)
    phone.registry.periods = [try DefinitionPeriod(2)]
    phone.closeWindow(at: windowStart)
    try await phone.settle()

    func questions(after seconds: TimeInterval) async throws -> Int {
      try await phone.retry(at: windowStart + seconds)
      return phone.registry.askedTimes.count
    }
    let beforeTenMinutes = try await questions(after: 599)
    let afterTenMinutes = try await questions(after: 600)
    XCTAssertEqual([beforeTenMinutes, afterTenMinutes], [1, 2])

    phone.registry.failure = "timeout"
    let failed = try await questions(after: 1_200)
    phone.registry.failure = nil
    let tooSoonAfterTheFailure = try await questions(after: 1_799)
    let afterTheFailure = try await questions(after: 1_800)
    XCTAssertEqual([failed, tooSoonAfterTheFailure, afterTheFailure], [3, 3, 4], "a failed question counts too")

    let beforeAnHour = try await questions(after: 5_399)
    let afterAnHour = try await questions(after: 5_400)
    XCTAssertEqual([beforeAnHour, afterAnHour], [4, 5])

    try phone.restart()
    let afterTheRestart = try await questions(after: 5_401)
    XCTAssertEqual(afterTheRestart, 6)
  }

  func testOneQuestionIsOpenAtATimeAndItsAnswerSignsEveryWindowOfThePeriod() async throws {
    let periods = try [DefinitionPeriod(1), DefinitionPeriod(2)]
    let phone = try DefinitionPhone(for: self)
    phone.registry.failure = "timeout"
    var windows: [UUID] = []
    for closing in [330.0, 630, 930] {
      windows.append(phone.closeWindow(at: windowStart + closing))
      try await phone.settle()
    }
    phone.registry.failure = nil
    phone.registry.periods = periods
    phone.registry.holdsAnswers = true
    phone.registry.askedTimes = []
    let start = Int64(windowStart)

    phone.runtime.submitPending()
    phone.runtime.submitPending()
    XCTAssertEqual(phone.registry.askedTimes, [start + 330])
    phone.registry.releaseAnswers()
    let askedForTheNextPeriod = try await SubmissionTestWait.until { phone.registry.askedTimes.count > 1 }
    XCTAssertTrue(askedForTheNextPeriod)
    XCTAssertEqual(phone.registry.askedTimes, [start + 330, start + 930])
    try phone.assertSigned(windows[0], closedAt: start + 330, by: periods[0])
    try phone.assertSigned(windows[1], closedAt: start + 630, by: periods[0])

    // A definition that is known signs without waiting for the open question.
    let late = phone.closeWindow(at: windowStart + 899)
    try phone.assertSigned(late, closedAt: start + 899, by: periods[0])

    phone.registry.releaseAnswers()
    try await phone.settle()
    try phone.assertSigned(windows[2], closedAt: start + 930, by: periods[1])
    XCTAssertEqual(phone.registry.askedTimes.count, 2)
  }

  func testAnUnreachableRegistryEndsTheRoundAndAnOccasionDuringTheQuestionStartsOneMore() async throws {
    let phone = try DefinitionPhone(for: self)
    phone.registry.failure = "timeout"
    for closing in [30.0, 330] {
      phone.closeWindow(at: windowStart + closing)
      try await phone.settle()
    }
    let start = Int64(windowStart)
    phone.registry.askedTimes = []
    phone.registry.holdsAnswers = true

    phone.runtime.submitPending()
    phone.closeWindow(at: windowStart + 630)
    phone.registry.holdsAnswers = false
    phone.registry.releaseAnswers()
    try await phone.settle()
    XCTAssertEqual(phone.registry.askedTimes, [start + 30, start + 30], "one more round, which ends as well")

    // Another window can need another file, so a failed download ends nothing.
    phone.registry.askedTimes = []
    phone.registry.failure = "definition_http_error"
    try await phone.retry(at: windowStart + 631)
    XCTAssertEqual(phone.registry.askedTimes, [start + 30, start + 330, start + 630])
    XCTAssertEqual(phone.store.pendingCaptures.count, 3)
  }

  func testARecoveredDefinitionRestoresTheUnsentNoticeEvenIfTheReportCannotBeSaved() async throws {
    let phone = try DefinitionPhone(for: self)
    phone.registry.periods = [try DefinitionPeriod(2)]
    let id = phone.closeWindow(at: windowStart)
    try await phone.settle()
    let later = Date() + BeidConfig.unsentNoticeGracePeriod + 1
    XCTAssertFalse(phone.store.hasRecordsWaitingToSend(at: later, isSessionActive: false))

    phone.registry.failure = "timeout"
    try await phone.retry(at: windowStart + 600)
    XCTAssertFalse(phone.store.hasRecordsWaitingToSend(at: later, isSessionActive: false))

    // Block only the signed record. The pending capture can still be updated.
    try FileManager.default.createDirectory(at: phone.fileURL, withIntermediateDirectories: false)
    phone.registry.failure = nil
    phone.registry.periods = [try DefinitionPeriod(1)]
    try await phone.retry(at: windowStart + 1_200)
    try FileManager.default.removeItem(at: phone.fileURL)
    try phone.restart()

    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [id])
    XCTAssertNil(phone.store.pendingCaptures.first?.definitionUnavailableCode)
    XCTAssertTrue(phone.store.hasRecordsWaitingToSend(at: later, isSessionActive: false))
  }

  func testOnlyAMissingPeriodTakesAWindowOutOfTheUnsentNotice() async throws {
    let phone = try DefinitionPhone(for: self)
    phone.closeWindow(at: windowStart)
    try await phone.settle()
    let later = Date() + BeidConfig.unsentNoticeGracePeriod + 1
    XCTAssertTrue(phone.store.hasRecordsWaitingToSend(at: later, isSessionActive: false))

    phone.registry.periods = [try DefinitionPeriod(2)]
    try await phone.retry(at: windowStart + 600)
    XCTAssertFalse(phone.store.hasRecordsWaitingToSend(at: later, isSessionActive: false))
  }
}

@MainActor
final class WindowSaveNoticeTests: XCTestCase {
  private struct Snapshot: Decodable {
    let openLaunchID: UUID?
    let saved: Set<UUID>
    let failed: Set<UUID>
  }

  private struct Row: Decodable {
    let windowSaves: Snapshot?
  }

  private func snapshot(_ store: ProofStore) throws -> Snapshot {
    let bytes = try JSONEncoder().encode(XCTUnwrap(store.proofs.first))
    return try XCTUnwrap(JSONDecoder().decode(Row.self, from: bytes).windowSaves)
  }

  private func detect(_ coordinator: SensingCoordinator, enin: Int, peer: Int) {
    coordinator.handleDetection(
      enin: enin, rpid: "01" + String(format: "%032x", peer + 1),
      detectedDisplayId: DetectionFixture.displayId(device: peer), reporterRpid: ownRpid
    )
  }

  private func start(
    _ phone: DefinitionPhone, proofs: ProofStore,
    cryptography: any SensingCryptography = TestSensingCryptography(), recording: Bool = true
  ) -> SensingCoordinator {
    let directory = phone.fileURL.deletingLastPathComponent()
    let coordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: SelfProofStore(fileURL: directory.appendingPathComponent("self.json")),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("summary.json")),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: cryptography, reportSubmissionRuntime: phone.runtime,
      reportProofLinkStore: ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json")),
      windowCloseScheduler: phone.time.scheduler, proofStore: proofs
    )
    coordinator.onProofCollected = { proofs.add($0) }
    guard recording else { return coordinator }
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "WINDOW-DEFINITION", eventIdHex: String(repeating: "11", count: 32))
    for peer in 0..<BeidConfig.eventConfirmThreshold {
      detect(coordinator, enin: firstEnin, peer: peer)
    }
    return coordinator
  }

  func testFirstWindowAndLaterWindowAreOpenOnDiskButBackgroundCloseAndStopAreNot() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let proofs = ProofStore(fileURL: url)
    let coordinator = start(phone, proofs: proofs)
    func restart() throws -> Snapshot { try snapshot(ProofStore(fileURL: url)) }

    let nextLaunch = UUID()
    func afterKill() -> [String] {
      let saved = ProofStore(fileURL: url).proofs.first?.windowSaves
      return WindowSaveNotice.messages(for: saved, launch: nextLaunch).map { String(localized: $0) }
    }
    let interrupted = ["Up to five minutes may be missing from the end of this recording."]
    XCTAssertTrue(WindowSaveNotice.messages(for: proofs.proofs.first?.windowSaves).isEmpty)
    XCTAssertNotNil(try restart().openLaunchID)
    XCTAssertEqual(afterKill(), interrupted)
    coordinator.checkpointOpenWindowForBackgrounding()
    XCTAssertNil(try restart().openLaunchID)
    XCTAssertTrue(afterKill().isEmpty)
    detect(coordinator, enin: firstEnin + 1, peer: 1)
    XCTAssertEqual(afterKill(), interrupted)
    XCTAssertNotNil(try restart().openLaunchID)
    _ = coordinator.stopSensing()
    // The test signer returns no self-proof. The retained checkpoint still
    // allows later signing and does not turn this normal Stop into a kill.
    let checkpoint = url.deletingLastPathComponent().appendingPathComponent("checkpoint.json")
    XCTAssertTrue(SelfProofCheckpointStore.hasCheckpointFiles(at: checkpoint))
    XCTAssertTrue(afterKill().isEmpty)
    let ended = try restart()
    XCTAssertNil(ended.openLaunchID)
    XCTAssertEqual(ended.saved.count, 2)
    XCTAssertTrue(ended.failed.isEmpty)
  }

  func testSavedAndFailedPluralsRemainSeparateAndAnInterruptionAddsNoFailure() {
    XCTAssertTrue(WindowSaveNotice.messages(for: nil).isEmpty)
    var saves = RecordingWindowSaves(openLaunchID: nil)
    let first = UUID()
    saves.record(first, saved: false)
    func messages() -> [String] {
      WindowSaveNotice.messages(for: saves).map { String(localized: $0) }
    }
    XCTAssertEqual(messages(), ["0 intervals saved.", "1 interval could not be saved."])
    saves.record(UUID(), saved: false)
    saves.record(UUID(), saved: true)
    XCTAssertEqual(messages(), ["1 interval saved.", "2 intervals could not be saved."])
    saves.record(first, saved: true)
    saves.openLaunchID = UUID()
    XCTAssertEqual(messages(), [
      "2 intervals saved.", "1 interval could not be saved.",
      "Up to five minutes may be missing from the end of this recording."
    ])
  }

  func testFailedRawCaptureIsNotSavedEvenIfTheLegacyReportWasWritten() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let coordinator = start(phone, proofs: ProofStore(fileURL: url))
    let id = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    _ = coordinator.stopSensing()
    let ended = try snapshot(ProofStore(fileURL: url))
    XCTAssertEqual(ended.failed, [id])
    XCTAssertTrue(ended.saved.isEmpty)
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
    XCTAssertTrue(phone.store.records.isEmpty)
    XCTAssertEqual(coordinator.availableRecordedWindowCount(forEventCode: "WINDOW-DEFINITION"), 0)
  }

  private func blockCaptures(_ phone: DefinitionPhone) throws {
    let pending = phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json")
    try FileManager.default.createDirectory(at: pending, withIntermediateDirectories: true)
  }

  func testBackgroundAndResumeInOneIntervalCountOnlyOnceAfterRelaunch() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let coordinator = start(phone, proofs: ProofStore(fileURL: url))
    let first = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    coordinator.checkpointOpenWindowForBackgrounding()
    try FileManager.default.removeItem(at: phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json"))
    detect(coordinator, enin: firstEnin, peer: 1)
    let second = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    coordinator.checkpointOpenWindowForBackgrounding()

    let resumed = try XCTUnwrap(ProofStore(fileURL: url).proofs.first?.windowSaves)
    XCTAssertEqual(resumed.failed, [first])
    XCTAssertEqual(resumed.saved, [second])
    // The devices in the first capture are gone, although the second one was saved.
    XCTAssertEqual(resumed.intervalCounts.saved, 0)
    XCTAssertEqual(resumed.intervalCounts.failed, 1)
    XCTAssertFalse(WindowSaveNotice.messages(for: resumed).isEmpty)
    XCTAssertEqual(coordinator.recordedWindowCount(forEventCode: "WINDOW-DEFINITION"), 0)
    XCTAssertEqual(coordinator.availableRecordedWindowCount(forEventCode: "WINDOW-DEFINITION"), 0)

    var retried = resumed
    retried.record(first, saved: true)
    XCTAssertEqual(retried.intervalCounts.saved, 1)
    XCTAssertTrue(WindowSaveNotice.messages(for: retried).isEmpty)
  }

  func testEventTotalCountsTwoSavedCapturesInOneIntervalOnce() throws {
    let phone = try DefinitionPhone(for: self)
    let proofs = ProofStore(fileURL: phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json"))
    let coordinator = start(phone, proofs: proofs)
    coordinator.checkpointOpenWindowForBackgrounding()
    detect(coordinator, enin: firstEnin, peer: 1)
    coordinator.checkpointOpenWindowForBackgrounding()

    let saves = try XCTUnwrap(proofs.proofs.first?.windowSaves)
    XCTAssertEqual(saves.saved.count, 2)
    XCTAssertEqual(saves.intervalCounts.saved, 1)
    XCTAssertEqual(coordinator.recordedWindowCount(forEventCode: "WINDOW-DEFINITION"), 1)
    XCTAssertEqual(coordinator.availableRecordedWindowCount(forEventCode: "WINDOW-DEFINITION"), 1)
  }

  func testEventTotalIncludesRawOnlyAndExcludesLegacyOnly() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let proofs = ProofStore(fileURL: url)
    let signer = FailingWindowSignatureCryptography(inner: TestSensingCryptography())
    let coordinator = start(phone, proofs: proofs, cryptography: signer)
    let failed = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    coordinator.checkpointOpenWindowForBackgrounding()
    try FileManager.default.removeItem(at: phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json"))
    detect(coordinator, enin: firstEnin + 1, peer: 1)
    let saved = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    signer.failsWindowSignature = true
    _ = coordinator.stopSensing()
    let ended = try snapshot(proofs)
    XCTAssertEqual(ended.failed, [failed])
    XCTAssertEqual(ended.saved, [saved])
    let code = try XCTUnwrap(proofs.proofs.first?.eventCode)
    XCTAssertEqual(coordinator.availableRecordedWindowCount(forEventCode: code), 1)
    XCTAssertEqual(coordinator.recordedWindowCount(forEventCode: code), 1)
  }

  func testRelaunchRepairsFailedCountAfterRetrySavedOnlyTheCapture() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    var blocked = false
    let proofs = ProofStore(fileURL: url, writeData: { data, destination in
      if blocked { throw CocoaError(.fileWriteOutOfSpace) }
      try data.write(to: destination, options: .atomic)
    })
    let signer = FailingWindowSignatureCryptography(inner: TestSensingCryptography())
    let coordinator = start(phone, proofs: proofs, cryptography: signer)
    let id = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    signer.failsWindowSignature = true
    coordinator.checkpointOpenWindowForBackgrounding()
    XCTAssertEqual(try snapshot(proofs).failed, [id])
    try FileManager.default.removeItem(at: phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json"))
    blocked = true
    signer.failsWindowSignature = false
    _ = coordinator.stopSensing()
    phone.time.advance(10)
    XCTAssertEqual(phone.store.pendingCaptures.map(\.id), [id])
    try phone.store.markCaptureDefinitionUnavailable(id: id, code: "definition_validity_mismatch")
    let restarted = ProofStore(fileURL: url)
    XCTAssertEqual(try snapshot(restarted).failed, [id])
    try phone.restart()
    XCTAssertEqual(phone.store.pendingCaptures.first?.id, id)
    _ = start(phone, proofs: restarted, recording: false)
    XCTAssertEqual(try snapshot(restarted).saved, [id])
    XCTAssertTrue(try snapshot(restarted).failed.isEmpty)
  }

  func testALaterSaveRepairsTheFailedCountWithoutARelaunch() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let proofs = ProofStore(fileURL: url)
    let coordinator = start(phone, proofs: proofs)
    let id = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    coordinator.checkpointOpenWindowForBackgrounding()
    XCTAssertEqual(try snapshot(proofs).failed, [id])
    try FileManager.default.removeItem(at: phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json"))
    phone.time.advance(10)
    XCTAssertEqual(try snapshot(proofs).saved, [id])
    XCTAssertTrue(try snapshot(proofs).failed.isEmpty)
    withExtendedLifetime(coordinator) {}
  }

  func testRelaunchRepairsTheFailedCountOfAWindowRecoveredFromItsOwnFile() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    let coordinator = start(phone, proofs: ProofStore(fileURL: url))
    let id = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    try blockCaptures(phone)
    coordinator.checkpointOpenWindowForBackgrounding()
    try FileManager.default.removeItem(at: phone.fileURL.deletingPathExtension().appendingPathExtension("pending.json"))
    let restarted = ProofStore(fileURL: url)
    XCTAssertEqual(try snapshot(restarted).failed, [id])
    try phone.restart()
    XCTAssertTrue(phone.store.pendingCaptures.isEmpty)
    let relaunched = start(phone, proofs: restarted, recording: false)
    phone.runtime.submitPending()
    XCTAssertEqual(try snapshot(restarted).saved, [id])
    XCTAssertTrue(try snapshot(restarted).failed.isEmpty)
    withExtendedLifetime(relaunched) {}
  }

  func testASecondWriteFailureKeepsTheCountInMemory() throws {
    let phone = try DefinitionPhone(for: self)
    let url = phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json")
    var blocked = false
    let proofs = ProofStore(fileURL: url, writeData: { data, destination in
      if blocked { throw CocoaError(.fileWriteOutOfSpace) }
      try data.write(to: destination, options: .atomic)
    })
    let coordinator = start(phone, proofs: proofs)
    try blockCaptures(phone)
    blocked = true
    coordinator.reset()
    let ended = try snapshot(proofs)
    XCTAssertNil(ended.openLaunchID)
    XCTAssertEqual(ended.failed.count, 1)
    XCTAssertNotNil(try snapshot(ProofStore(fileURL: url)).openLaunchID)
  }

  func testAWindowOutsideTheEventPeriodIsUnsentButNeverUnsaved() throws {
    let phone = try DefinitionPhone(for: self)
    let proofs = ProofStore(fileURL: phone.fileURL.deletingLastPathComponent().appendingPathComponent("proofs.json"))
    let coordinator = start(phone, proofs: proofs)
    let id = try XCTUnwrap(coordinator.currentWindowIdForTesting)
    coordinator.reset()
    try phone.store.markCaptureDefinitionUnavailable(id: id, code: "definition_validity_mismatch")
    let unsent = phone.store.pendingCaptures.filter { $0.definitionUnavailableCode != nil && phone.store.record(id: $0.id) == nil }
    XCTAssertEqual(unsent.map(\.id), [id])
    let ended = try snapshot(proofs)
    XCTAssertTrue(ended.failed.isEmpty)
    XCTAssertEqual(ended.saved, [id])
  }
}
