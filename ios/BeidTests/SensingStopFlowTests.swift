// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
import os
@testable import Beid

@MainActor
final class SensingStopFlowTests: XCTestCase {
  func testClosingRefusedScanClearsRefusalBeforeAnotherJoin() {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    let app = makeCoordinator(sensingCoordinator: sensing)
    app.scanPresented = true
    sensing.applyJoinGateDecision(.refuse(.registryReadFailed, "Lookup failed"))
    XCTAssertEqual(sensing.joinRefusal, .registryReadFailed)
    XCTAssertNotNil(sensing.joinRefusalReasonKey)

    app.finishScan()

    XCTAssertFalse(app.scanPresented)
    XCTAssertNil(sensing.joinRefusal)
    XCTAssertNil(sensing.joinRefusalReasonKey)
  }

  func testConfirmedStopDoesNotRestartDiscoveryAfterReturningToNow() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let app = makeCoordinator(sensingCoordinator: sensing)
    app.screen = .home
    await reachRecording(app)
    app.requestScanClose()
    app.confirmStopSensing()
    app.doneWithSealedRecord()
    sensing.useDemoEventMode = false
    let startsAfterStop = engine.startDiscoveryScanCallCount
    app.selectedHomeTab = .now
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: false)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.selectedHomeTab = .records
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.selectedHomeTab = .now
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, startsAfterStop)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
  }

  func testOwnedStopAlertWaitsForItsScanRouteToDisappear() async throws {
    for mode in [StopOutcomeUITestFixture.Mode.signingError, .saveFailureWithEndpoints] {
      let fixture = StopOutcomeUITestFixture(mode: mode)
      let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
      await fixture.prepare()
      app.scanPresented = true
      let routeID = app.scanRouteID
      app.requestScanClose()
      app.confirmStopSensing()

      let failure = try XCTUnwrap(fixture.sensingCoordinator.eventSigningKeyFailure)
      XCTAssertFalse(app.scanPresented, "Request the normal native pop")
      XCTAssertFalse(app.canPresentRootEventSigningKeyFailure, "A requested pop is not a completed route departure")
      XCTAssertNil(app.stopOutcome)
      XCTAssertNil(app.sealedSnapshot)

      let artifacts = try fixtureArtifacts(fixture)
      let writes = fixture.recordWriteCount
      let signatures = fixture.signingCallCount
      app.confirmStopSensing()
      app.scanRouteDidDisappear(UUID())
      XCTAssertFalse(app.canPresentRootEventSigningKeyFailure, "Another route cannot release this explanation")
      XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, failure)

      app.scanRouteDidDisappear(routeID)

      XCTAssertTrue(app.canPresentRootEventSigningKeyFailure)
      XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, failure, "Handoff must not acknowledge the notice")
      app.scanRouteDidDisappear(routeID)
      fixture.sensingCoordinator.dismissEventSigningKeyFailure()
      app.confirmStopSensing()
      XCTAssertFalse(app.scanPresented)
      XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
      XCTAssertNil(app.stopOutcome)
      XCTAssertEqual(fixture.recordWriteCount, writes)
      XCTAssertEqual(fixture.signingCallCount, signatures)
      XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
    }
  }

  func testReopeningScanCancelsStopAlertHandoffWithoutSuppressingLaterNotices() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .signingError)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let oldRouteID = app.scanRouteID
    app.requestScanClose()
    app.confirmStopSensing()
    XCTAssertFalse(app.canPresentRootEventSigningKeyFailure)

    app.scanPresented = true // Cancel/replace the requested pop before its lifecycle callback.
    XCTAssertNotEqual(app.scanRouteID, oldRouteID)
    app.scanRouteDidDisappear(oldRouteID)
    XCTAssertTrue(app.scanPresented)
    XCTAssertFalse(app.canPresentRootEventSigningKeyFailure, "The scan remains the normal presenter")
    XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, .unavailable)
    app.scanPresented = false // A later ordinary Back must not inherit the cancelled STOP wait.
    XCTAssertTrue(app.canPresentRootEventSigningKeyFailure)
    XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, .unavailable)
  }

  func testOldScanDepartureCannotCompleteNewerStopAlertHandoff() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .saveFailureWithEndpoints)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let oldRouteID = app.scanRouteID
    app.requestScanClose()
    app.confirmStopSensing()
    XCTAssertFalse(app.canPresentRootEventSigningKeyFailure)
    fixture.sensingCoordinator.dismissEventSigningKeyFailure()

    await fixture.prepare()
    app.scanPresented = true
    let newRouteID = app.scanRouteID
    XCTAssertNotEqual(newRouteID, oldRouteID)
    app.confirmStopSensing()
    XCTAssertTrue(app.scanPresented, "The consumed STOP cannot reroute the newer participation")
    app.requestScanClose()
    app.confirmStopSensing()
    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    let signatures = fixture.signingCallCount
    app.scanRouteDidDisappear(oldRouteID)
    XCTAssertFalse(app.canPresentRootEventSigningKeyFailure)
    XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure?.title, "Record not saved")
    app.scanRouteDidDisappear(newRouteID)
    XCTAssertTrue(app.canPresentRootEventSigningKeyFailure)
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(fixture.signingCallCount, signatures)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testStopWithoutCurrentExplanationDoesNotAcquireAlertHandoff() async throws {
    for mode in [StopOutcomeUITestFixture.Mode.nilSignature, .detecting, .saveFailure] {
      let fixture = StopOutcomeUITestFixture(mode: mode)
      let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
      await fixture.prepare()
      app.scanPresented = true
      app.requestScanClose()
      app.confirmStopSensing()
      XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
      if mode == .saveFailure {
        XCTAssertNotNil(app.stopOutcome)
        XCTAssertTrue(app.scanPresented)
        app.dismissStopOutcome()
      }
      XCTAssertFalse(app.scanPresented)
      XCTAssertTrue(app.canPresentRootEventSigningKeyFailure, "Only an owned STOP explanation needs the handoff")
    }
  }

  func testCurrentRealWindowSigningFailureKeepsSoleExplanationAfterDurableSelfProof() throws {
    let signer = StopWindowSigner(fails: true)
    let fixture = try makeNoticeBoundaryFixture(windowSigner: signer)
    let proofID = try prepareRealWindowRecording(fixture)
    let windowID = try XCTUnwrap(fixture.sensing.currentWindowIdForTesting)
    var capturesAfterSelfProof = 0
    fixture.runtime.onNextCapture = { _ in
      XCTAssertNotNil(fixture.selfProofStore.durableRecord(forProofId: proofID))
      XCTAssertEqual(fixture.sensing.currentWindowIdForTesting, windowID)
      XCTAssertTrue(signer.attempts.isEmpty, "Capture still precedes legacy WINDOW signing")
      capturesAfterSelfProof += 1
    }
    fixture.app.requestScanClose()
    XCTAssertNotNil(fixture.app.stopConfirmSnapshot)
    let before = try fixture.effects()

    fixture.app.confirmStopSensing()

    XCTAssertEqual(capturesAfterSelfProof, 1)
    XCTAssertEqual(fixture.runtime.captures, before.captures + 1)
    XCTAssertEqual(signer.attempts.count, 1, "A real open window must reach the WINDOW signer")
    XCTAssertEqual(signer.attempts.first?.eventCode, "STOP-REAL-WINDOW")
    XCTAssertFalse(try XCTUnwrap(signer.attempts.first?.bytes).isEmpty)
    XCTAssertEqual(signer.throwsCount, 1, "Only WINDOW signing throws; self-proof signing succeeds")
    try assertDurableRealWindowRecord(fixture, proofID: proofID)
    XCTAssertTrue(WindowReportStore(fileURL: fixture.directory.appendingPathComponent("windows.json")).reports.isEmpty)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .unavailable)
    XCTAssertNil(fixture.sensing.ownerKeyOperationFailure)
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertNil(fixture.sensing.currentWindowIdForTesting)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, before.engineStops + 1)
    XCTAssertNil(fixture.app.sealedSnapshot, "The current WINDOW failure is the sole current explanation")
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertFalse(fixture.app.scanPresented)
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .unavailable)
    XCTAssertEqual(try fixture.effects(), stopped)
    fixture.sensing.dismissEventSigningKeyFailure()
    fixture.app.confirmStopSensing()
    fixture.sensing.dismissEventSigningKeyFailure()
    fixture.app.dismissStopOutcome()
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertEqual(try fixture.effects(), stopped, "Repeats and acknowledgements must not sign, retry, write or delete")
  }

  func testSuccessfulRealWindowStillSealsWithUnrelatedSynchronousCaptureNotice() throws {
    let signer = StopWindowSigner(fails: false)
    let fixture = try makeNoticeBoundaryFixture(windowSigner: signer)
    let proofID = try prepareRealWindowRecording(fixture)
    let windowID = try XCTUnwrap(fixture.sensing.currentWindowIdForTesting)
    var capturesAfterSelfProof = 0
    fixture.runtime.onNextCapture = { runtime in
      XCTAssertNotNil(fixture.selfProofStore.durableRecord(forProofId: proofID))
      XCTAssertEqual(fixture.sensing.currentWindowIdForTesting, windowID)
      XCTAssertTrue(signer.attempts.isEmpty)
      capturesAfterSelfProof += 1
      // Synchronous timing inside the current close does not establish ownership.
      runtime.onSigningKeyChange?("EARLIER-SESSION", .keyChanged)
    }
    fixture.app.requestScanClose()
    XCTAssertNotNil(fixture.app.stopConfirmSnapshot)
    let before = try fixture.effects()

    fixture.app.confirmStopSensing()

    XCTAssertEqual(capturesAfterSelfProof, 1)
    XCTAssertEqual(fixture.runtime.captures, before.captures + 1)
    XCTAssertEqual(signer.attempts.count, 1)
    XCTAssertEqual(signer.attempts.first?.eventCode, "STOP-REAL-WINDOW")
    XCTAssertFalse(try XCTUnwrap(signer.attempts.first?.bytes).isEmpty)
    XCTAssertEqual(signer.throwsCount, 0)
    try assertDurableRealWindowRecord(fixture, proofID: proofID)
    let reports = WindowReportStore(fileURL: fixture.directory.appendingPathComponent("windows.json")).reports
    XCTAssertEqual(reports.count, 1, "The positive control must durably close the real window")
    XCTAssertEqual(reports.first?.id, windowID)
    XCTAssertEqual(reports.first?.enin, 7)
    XCTAssertEqual(reports.first?.signatureV, signer.base.windowReportSignatureResult.v)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .changed)
    XCTAssertEqual(fixture.sensing.eventSigningKeyNoticeEventCode, "EARLIER-SESSION")
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertNil(fixture.sensing.currentWindowIdForTesting)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, before.engineStops + 1)
    XCTAssertEqual(fixture.app.sealedSnapshot?.recordID, proofID)
    XCTAssertTrue(fixture.app.scanPresented)
    XCTAssertNil(fixture.app.stopOutcome)
    let sealedAt = fixture.app.sealedSnapshot?.sealedAt
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(try fixture.effects(), stopped)
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertEqual(fixture.runtime.acknowledgedEvents, ["EARLIER-SESSION"])
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertEqual(fixture.app.sealedSnapshot?.recordID, proofID)
    XCTAssertEqual(fixture.app.sealedSnapshot?.sealedAt, sealedAt)
    let acknowledged = try fixture.effects()
    fixture.app.confirmStopSensing()
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertEqual(try fixture.effects(), acknowledged)
  }

  private func registeredFixture(signer: StopWindowSigner? = nil) async throws -> StopNoticeBoundaryFixture {
    let fixture = try makeNoticeBoundaryFixture(windowSigner: signer, registered: true)
    fixture.app.screen = .home
    fixture.sensing.useDemoEventMode = false
    fixture.engine.permissionOutcome = .granted
    let eventID = "0x" + String(repeating: "a", count: 64)
    fixture.registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: eventID, nowEpochSeconds: fixture.clock.last - 86_400
    ))
    fixture.sensing.joinEvent("ethtokyo2026", canonicalEventIdHex: eventID)
    fixture.sensing.startSensing()
    for _ in 0..<100 where !fixture.engine.didJoin { try await Task.sleep(for: .milliseconds(10)) }
    XCTAssertTrue(fixture.engine.didJoin)
    return fixture
  }

  func testPeriodTimerStopsInSilenceAndExplainsTheEmptyResultOnNow() async throws {
    let fixture = try await registeredFixture()
    fixture.app.selectedHomeTab = .records
    fixture.registry.answer = .holds
    fixture.clock.millis = fixture.clock.last * 1_000 + 999
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertTrue(fixture.registry.isHoldingRead)
    XCTAssertEqual(fixture.sensing.phase, .sensing)
    fixture.clock.millis += 1
    for _ in 0..<100 where fixture.sensing.phase != .idle { try await Task.sleep(for: .milliseconds(10)) }
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertEqual(fixture.app.selectedHomeTab, .now)
    XCTAssertTrue(fixture.app.periodEndedWithoutRecord)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertNil(fixture.app.stoppedSessionRecordID)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(fixture.engine.leaveJoinedEventCallCount, 1)
    XCTAssertEqual(try fixture.effects().recordWrites, 0)
    fixture.app.lookForEvents()
    XCTAssertFalse(fixture.app.periodEndedWithoutRecord)
  }

  func testExpiryStopsRelayAndDrainsTheLastCallbackDeliveredByRadioShutdown() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    XCTAssertNotNil(fixture.relay.verifier)
    fixture.engine.onStopAutomaticOperation = { [weak fixture] in
      guard let fixture else { return XCTFail("Fixture released before radio shutdown") }
      XCTAssertNil(fixture.relay.verifier)
      XCTAssertNil(fixture.sensing.relayGateJoinedEventIdHexForTesting)
      fixture.sensing.enqueueRadioDetection { sensing in
        let enin = Int(last / 300)
        sensing.receiveRadioDetection(
          enin: enin, rpid: DetectionFixture.rotatingRpid(device: 0, enin: enin),
          detectedDisplayId: DetectionFixture.displayId(device: 0),
          reporterRpid: nil, rssi: -50, observedAt: Date(timeIntervalSince1970: Double(last))
        )
      }
    }
    fixture.clock.millis = (last + 1) * 1_000
    fixture.sensing.reconcileRecordingPeriod()
    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertTrue(saved.periodEnded)
    XCTAssertEqual(saved.firstSightingAt, saved.sealedAt)
    XCTAssertEqual(saved.detectedDeviceCount, 1)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testOnlyAConfirmedStopIsReportedAsConfirmed() async throws {
    let trial = try XCTUnwrap(DiagnosticsTrial(
      runID: "11111111-1111-4111-8111-111111111111", keyHex: String(repeating: "ab", count: 32)
    ))
    for periodEnds in [true, false] {
      let fixture = try await registeredFixture()
      let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
      defer { try? FileManager.default.removeItem(at: directory) }
      let queue = DiagnosticsQueue(directory: directory)
      let diagnostics = DiagnosticsController(queue: queue, enroll: {
        let now = DiagnosticsTimestamp.now()
        return DiagnosticsEnrollment(
          trial: trial, started: now.wall - 60_000, ended: now.wall + 60_000, uploadUntil: now.wall + 120_000,
          sample: .init(sampledAt: now, offset: 0, uncertainty: 0)
        )
      }) { _ in 202 }
      try await diagnostics.enable()
      fixture.sensing.diagnostics = diagnostics
      fixture.detect(at: fixture.clock.last - 3_840, device: 0)
      fixture.app.requestScanClose()
      if periodEnds {
        fixture.clock.millis = (fixture.clock.last + 1) * 1_000
        fixture.sensing.reconcileRecordingPeriod()
      } else {
        fixture.app.confirmStopSensing()
      }
      XCTAssertEqual(try XCTUnwrap(fixture.app.sealedSnapshot).periodEnded, periodEnds)
      let report = String(decoding: try XCTUnwrap(queue.nextBatch()).body, as: UTF8.self)
      XCTAssertTrue(report.contains("stop_requested"))
      XCTAssertEqual(report.contains("stop_confirmed"), !periodEnds)
      try diagnostics.revoke()
    }
  }

  func testBackgroundCheckpointIncludesTheQueuedPeerInTheOpenWindow() async throws {
    let fixture = try await registeredFixture()
    let now = fixture.clock.millis / 1_000
    fixture.detect(at: now, device: 0)
    let window = try XCTUnwrap(fixture.sensing.currentWindowIdForTesting)
    fixture.enqueueDetection(at: now, device: 1)

    // Stay on the main actor so the scheduled delivery cannot run before the save.
    fixture.sensing.checkpointOpenWindowForBackgrounding()

    let reports = WindowReportStore(fileURL: fixture.directory.appendingPathComponent("windows.json")).reports
    XCTAssertEqual(reports.map(\.id), [window])
    XCTAssertEqual(reports.first?.peerCount, 2)
    XCTAssertEqual(fixture.runtime.captures, 1)
    XCTAssertEqual(fixture.runtime.capturedPeers.count, 2)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 0)
    await Task.yield()
    XCTAssertNil(fixture.sensing.currentWindowIdForTesting)
  }

  func testBackgroundCheckpointAtExpiryIncludesOnlyInPeriodSamples() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    fixture.enqueueDetection(at: last, device: 0)
    fixture.enqueueDetection(at: last + 1, device: 1)
    fixture.clock.millis = (last + 1) * 1_000

    fixture.sensing.checkpointOpenWindowForBackgrounding()

    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertTrue(saved.periodEnded)
    XCTAssertEqual(saved.detectedDeviceCount, 1)
    XCTAssertEqual(saved.sealedAt, Date(timeIntervalSince1970: Double(last)))
    XCTAssertEqual(fixture.runtime.captures, 1)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testManualStopDrainsQueuedSamplesAndOnlyTheSavedRangeUsesTheEarliestTimestamp() async throws {
    let fixture = try await registeredFixture()
    let start = fixture.clock.last - 86_400
    fixture.clock.millis = (start + 4_000) * 1_000
    fixture.detect(at: start + 60, device: 0)
    fixture.detect(at: start, device: 0)
    XCTAssertEqual(fixture.sensing.firstSightingAt, Date(timeIntervalSince1970: Double(start + 60)))
    fixture.app.requestScanClose()
    let end = start + 3_840
    fixture.sensing.enqueueRadioDetection { sensing in
      let enin = Int(end / 300)
      sensing.receiveRadioDetection(
        enin: enin, rpid: DetectionFixture.rotatingRpid(device: 1, enin: enin),
        detectedDisplayId: DetectionFixture.displayId(device: 1), reporterRpid: nil,
        rssi: -60, observedAt: Date(timeIntervalSince1970: Double(end))
      )
    }
    fixture.app.confirmStopSensing()
    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertFalse(saved.periodEnded)
    XCTAssertEqual(saved.detectedDeviceCount, 2)
    XCTAssertEqual(saved.firstSightingAt, Date(timeIntervalSince1970: Double(start)))
    XCTAssertEqual(saved.sealedAt, Date(timeIntervalSince1970: Double(end)))
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testImmediateStopDoesNotCreateARecordFromTheFirstDetectionDuringShutdown() async throws {
    let fixture = try await registeredFixture()
    let now = fixture.clock.millis / 1_000
    XCTAssertEqual(fixture.sensing.phase, .sensing)
    fixture.engine.onStopAutomaticOperation = { [weak fixture] in
      fixture?.sensing.enqueueRadioDetection { sensing in
        let enin = Int(now / 300)
        sensing.receiveRadioDetection(
          enin: enin, rpid: DetectionFixture.rotatingRpid(device: 0, enin: enin),
          detectedDisplayId: DetectionFixture.displayId(device: 0), reporterRpid: nil,
          rssi: -60, observedAt: Date(timeIntervalSince1970: Double(now))
        )
      }
    }
    fixture.app.requestScanClose()
    await Task.yield()
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertNil(fixture.app.stopConfirmSnapshot)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertNil(fixture.app.stoppedSessionRecordID)
    XCTAssertEqual(try fixture.effects().recordWrites, 0)
    XCTAssertTrue(fixture.proofStore.proofs.isEmpty)
  }

  func testConfirmedManualStopIncludesDetectionsDeliveredByRadioShutdown() async throws {
    let fixture = try await registeredFixture()
    let end = fixture.clock.last - 600
    fixture.clock.millis = end * 1_000
    fixture.detect(at: end - 30, device: 0)
    fixture.app.requestScanClose()
    fixture.engine.onStopAutomaticOperation = { [weak fixture] in
      fixture?.sensing.enqueueRadioDetection { sensing in
        let enin = Int(end / 300)
        sensing.receiveRadioDetection(
          enin: enin, rpid: DetectionFixture.rotatingRpid(device: 1, enin: enin),
          detectedDisplayId: DetectionFixture.displayId(device: 1), reporterRpid: nil,
          rssi: -60, observedAt: Date(timeIntervalSince1970: Double(end))
        )
      }
    }
    fixture.app.confirmStopSensing()
    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertFalse(saved.periodEnded)
    XCTAssertEqual(saved.detectedDeviceCount, 2)
    XCTAssertEqual(saved.sealedAt, Date(timeIntervalSince1970: Double(end)))
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testShortExtensionSchedulesAnotherReadBeforeItsOwnEnd() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    let eventID = "0x" + String(repeating: "a", count: 64)
    let initialReads = fixture.registry.requestedEventIdHexes.count
    // The first scheduled read extends coverage by two minutes. Its own
    // five-minute check would already be in the past.
    fixture.clock.millis = (last - 60) * 1_000
    fixture.registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: eventID, nowEpochSeconds: last + 120 - 86_400
    ))
    fixture.sensing.reconcileRecordingPeriod(onWake: false)
    fixture.sensing.reconcileRecordingPeriod(onWake: false)
    XCTAssertEqual(fixture.registry.requestedEventIdHexes.count, initialReads + 1)
    fixture.registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: eventID, nowEpochSeconds: last + 240 - 86_400
    ))
    fixture.clock.millis = (last + 60) * 1_000
    fixture.sensing.reconcileRecordingPeriod(onWake: false)
    XCTAssertEqual(fixture.registry.requestedEventIdHexes.count, initialReads + 2)
    fixture.clock.millis = (last + 121) * 1_000
    fixture.sensing.reconcileRecordingPeriod(onWake: false)
    XCTAssertEqual(fixture.sensing.phase, .sensing)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 0)
  }

  func testRefreshRetainsAnExtensionDeliveredWhileReplacingThePreviousRequest() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    let registry = fixture.registry
    registry.answer = .holds
    fixture.clock.millis = last * 1_000
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertTrue(registry.isHoldingRead)
    registry.onCancel = { [weak registry] in
      registry?.answerHeldRead(with: FakeEventJoinRegistry.admittingResolution(
        eventIdHex: "0x" + String(repeating: "a", count: 64), nowEpochSeconds: last
      ))
    }
    registry.answer = .readFails(errorCode: nil)
    fixture.sensing.reconcileRecordingPeriod()
    registry.onCancel = nil
    XCTAssertFalse(registry.isHoldingRead)
    fixture.clock.millis += 1_000
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertEqual(fixture.sensing.phase, .sensing)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 0)
  }

  func testExtensionReceivedInTimeSurvivesAMainActorDelayPastExpiry() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    fixture.registry.answer = .holds
    fixture.clock.millis = last * 1_000 + 999
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertTrue(fixture.registry.isHoldingRead)
    fixture.registry.answerHeldRead(with: FakeEventJoinRegistry.admittingResolution(
      eventIdHex: "0x" + String(repeating: "a", count: 64), nowEpochSeconds: last
    ))
    // Advance without yielding to the queued UI update.
    fixture.clock.millis += 1
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertEqual(fixture.sensing.phase, .sensing)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 0)
    fixture.clock.millis = (last + 86_401) * 1_000
    fixture.sensing.reconcileRecordingPeriod()
    XCTAssertTrue(fixture.app.periodEndedWithoutRecord)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testWakeBeforeRadioCallbacksDrainsAllInPeriodSamplesAndRejectsTheNextSecond() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    for (instant, device) in [(last - 90, 0), (last, 1), (last + 1, 2)] {
      fixture.sensing.enqueueRadioDetection { sensing in
        let enin = Int(instant / 300)
        sensing.receiveRadioDetection(
          enin: enin, rpid: DetectionFixture.rotatingRpid(device: device, enin: enin),
          detectedDisplayId: DetectionFixture.displayId(device: device),
          reporterRpid: nil, rssi: -60, observedAt: Date(timeIntervalSince1970: Double(instant))
        )
      }
    }
    // No suspension above: the foreground callback beats every queued hop.
    fixture.clock.millis = (last + 60) * 1_000
    fixture.sensing.reconcileRecordingPeriod()
    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertTrue(saved.periodEnded)
    XCTAssertEqual(saved.detectedDeviceCount, 2)
    XCTAssertEqual(saved.firstSightingAt, Date(timeIntervalSince1970: Double(last - 90)))
    XCTAssertEqual(saved.sealedAt, Date(timeIntervalSince1970: Double(last)))
    await Task.yield()
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(fixture.engine.leaveJoinedEventCallCount, 1)
  }

  func testDelayedInPeriodDetectionIsCountedBeforeClosingAndPendingStopCannotRepeatIt() async throws {
    let fixture = try await registeredFixture()
    let last = fixture.clock.last
    fixture.detect(at: last - 3_840, device: 0)
    fixture.app.requestScanClose()
    XCTAssertNotNil(fixture.app.stopConfirmSnapshot)
    fixture.clock.millis = (last + 1) * 1_000
    fixture.detect(at: last, device: 0)
    let saved = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertTrue(saved.periodEnded)
    XCTAssertNil(fixture.app.stopConfirmSnapshot)
    XCTAssertEqual(saved.detectedDeviceCount, 1)
    XCTAssertEqual(saved.firstSightingAt, Date(timeIntervalSince1970: Double(last - 3_840)))
    XCTAssertEqual(saved.sealedAt, Date(timeIntervalSince1970: Double(last)))
    XCTAssertTrue(fixture.app.scanPresented)
    XCTAssertEqual(fixture.sensing.phase, .idle)
    let effects = try fixture.effects()
    XCTAssertEqual(effects.engineStops, 1)
    fixture.app.confirmStopSensing()
    fixture.sensing.reconcileRecordingPeriod()
    fixture.detect(at: last + 1, device: 1)
    XCTAssertEqual(try fixture.effects(), effects)
    XCTAssertEqual(fixture.app.sealedSnapshot?.detectedDeviceCount, 1)
  }

  func testStopAtExpiryKeepsTheExistingErrorInsteadOfShowingSuccess() async throws {
    let fixture = try await registeredFixture(signer: StopWindowSigner(fails: true))
    fixture.detect(at: fixture.clock.last - 100, device: 0)
    fixture.app.requestScanClose()
    fixture.clock.millis = (fixture.clock.last + 1) * 1_000
    fixture.app.confirmStopSensing()
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertFalse(fixture.app.periodEndedWithoutRecord)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .unavailable)
    XCTAssertEqual(fixture.windowSigner?.throwsCount, 1)
    XCTAssertEqual(fixture.engine.stopAutomaticOperationCallCount, 1)
  }

  func testSavedRangeEndsAtTheLastDetectionEvenForARepeatedDevice() throws {
    let fixture = try makeNoticeBoundaryFixture()
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    let end = start.addingTimeInterval(1_526)
    _ = try prepareRealWindowRecording(fixture)
    for instant in [start, end, start.addingTimeInterval(900)] {
      fixture.sensing.handleDetection(
        enin: 7, rpid: DetectionFixture.rotatingRpid(device: 0, enin: 7),
        detectedDisplayId: DetectionFixture.displayId(device: 0), observedAt: instant
      )
    }
    fixture.app.requestScanClose()
    fixture.app.confirmStopSensing()
    let snapshot = try XCTUnwrap(fixture.app.sealedSnapshot)
    XCTAssertEqual(snapshot.firstSightingAt, start)
    XCTAssertEqual(snapshot.sealedAt, end)
  }

  private func prepareRealWindowRecording(_ fixture: StopNoticeBoundaryFixture) throws -> UUID {
    fixture.sensing.useDemoEventMode = false
    // The existing engine fake never answers permissions. Synthetic detections
    // exercise the real native window path without starting a radio or registry request.
    fixture.sensing.startSensing(eventCode: "STOP-REAL-WINDOW")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      fixture.sensing.handleDetection(
        enin: 7, rpid: DetectionFixture.rotatingRpid(device: index, enin: 7),
        detectedDisplayId: DetectionFixture.displayId(device: index)
      )
    }
    guard case .recording = fixture.sensing.phase else {
      XCTFail("Synthetic BLE detections must establish a real recording")
      throw CocoaError(.coderValueNotFound)
    }
    let proofID = try XCTUnwrap(fixture.sensing.currentProofID)
    XCTAssertNotNil(fixture.sensing.currentWindowIdForTesting)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNil(fixture.selfProofStore.durableRecord(forProofId: proofID))
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertNil(fixture.sensing.ownerKeyOperationFailure)
    XCTAssertEqual(fixture.engine.requestJoinPermissionsCallCount, 1)
    XCTAssertTrue(fixture.engine.joinedCodes.isEmpty)
    fixture.app.scanPresented = true
    return proofID
  }

  private func assertDurableRealWindowRecord(_ fixture: StopNoticeBoundaryFixture, proofID: UUID) throws {
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNotNil(ProofStore(fileURL: fixture.directory.appendingPathComponent("proofs.json")).proof(withId: proofID))
    let selfProof = try XCTUnwrap(fixture.selfProofStore.durableRecord(forProofId: proofID))
    XCTAssertEqual(selfProof.eninStart, 7)
    XCTAssertEqual(selfProof.eninEnd, 7)
    XCTAssertEqual(selfProof.signatureV, fixture.crypto.selfProofSignatureResult?.v)
    XCTAssertEqual(
      SelfProofStore(fileURL: fixture.directory.appendingPathComponent("self-proofs.json"))
        .durableRecord(forProofId: proofID)?.id, selfProof.id
    )
    XCTAssertEqual(fixture.crypto.calls.filter { if case .signSelfProof = $0 { return true }; return false }.count, 1)
  }

  func testSynchronousEarlierNoticeCannotHideCurrentMissingRecordOutcome() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    let proofID = try await prepareNoticeRecording(fixture, withWindowEndpoints: false)
    fixture.app.requestScanClose()
    let sessionID = try XCTUnwrap(fixture.app.stopConfirmSnapshot?.event.sessionID)
    fixture.proofStore.resetForUITesting()
    fixture.runtime.onNextSubmit = { runtime in runtime.onEventSigningKeyFailure?(.unavailable) }
    let submits = fixture.runtime.submits

    fixture.app.confirmStopSensing()

    XCTAssertEqual(fixture.runtime.submits, submits + 1, "The unrelated notice is published inside STOP")
    XCTAssertEqual(fixture.sensing.phase, .idle)
    XCTAssertNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .unavailable)
    let outcome = try XCTUnwrap(fixture.app.stopOutcome)
    XCTAssertEqual(outcome.sessionID, sessionID)
    XCTAssertTrue(fixture.app.scanPresented, "The actionable outcome must remain behind the unrelated alert")
    XCTAssertNil(fixture.app.sealedSnapshot)
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(try fixture.effects(), stopped)
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertEqual(fixture.app.stopOutcome, outcome, "Acknowledging the root notice must expose this outcome")
    XCTAssertTrue(fixture.app.scanPresented)
    fixture.app.dismissStopOutcome()
    XCTAssertFalse(fixture.app.scanPresented)
    XCTAssertEqual(fixture.app.selectedHomeTab, .now)
    let acknowledged = try fixture.effects()
    fixture.app.confirmStopSensing()
    fixture.app.dismissStopOutcome()
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertEqual(try fixture.effects(), acknowledged, "Consumed acknowledgements must not retry or write")
  }

  func testSynchronousEarlierNoticeCannotHideCurrentSealedRecord() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    let proofID = try await prepareNoticeRecording(fixture)
    fixture.app.requestScanClose()
    fixture.runtime.onNextSubmit = { runtime in runtime.onSigningKeyChange?("EARLIER-SESSION", .keyChanged) }
    let submits = fixture.runtime.submits

    fixture.app.confirmStopSensing()

    XCTAssertEqual(fixture.runtime.submits, submits + 1)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .changed)
    XCTAssertEqual(fixture.sensing.eventSigningKeyNoticeEventCode, "EARLIER-SESSION")
    XCTAssertEqual(fixture.app.sealedSnapshot?.recordID, proofID)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNotNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertTrue(fixture.app.scanPresented)
    XCTAssertNil(fixture.app.stopOutcome)
    let sealed = fixture.app.sealedSnapshot
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(try fixture.effects(), stopped)
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertEqual(fixture.runtime.acknowledgedEvents, ["EARLIER-SESSION"])
    XCTAssertEqual(fixture.app.sealedSnapshot?.recordID, sealed?.recordID)
    XCTAssertEqual(fixture.app.sealedSnapshot?.sealedAt, sealed?.sealedAt)
    let acknowledged = try fixture.effects()
    fixture.app.confirmStopSensing()
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertEqual(try fixture.effects(), acknowledged)
    fixture.app.doneWithSealedRecord()
    XCTAssertFalse(fixture.app.scanPresented)
    XCTAssertEqual(fixture.app.selectedHomeTab, .now)
    XCTAssertEqual(fixture.app.stoppedSessionRecordID, proofID)
    XCTAssertEqual(try fixture.effects(), acknowledged)
  }

  func testPreexistingSameEventNoticeDoesNotExplainLaterSessionAndConsumptionDoesNotLeak() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    let proofID = try await prepareNoticeRecording(fixture, withWindowEndpoints: false)
    // The notice belongs to an earlier session using the SAME event code.
    // Event-code equality cannot establish finalization ownership.
    fixture.runtime.onSigningKeyChange?(EventSession.demoSample.id, .keyChanged)
    fixture.app.requestScanClose()
    fixture.proofStore.resetForUITesting()

    fixture.app.confirmStopSensing()

    XCTAssertNil(fixture.proofStore.proof(withId: proofID))
    let first = try XCTUnwrap(fixture.app.stopOutcome)
    XCTAssertEqual(fixture.sensing.eventSigningKeyNoticeEventCode, EventSession.demoSample.id)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .changed)
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertEqual(fixture.app.stopOutcome, first)
    fixture.app.dismissStopOutcome()
    let nextProofID = try await prepareNoticeRecording(fixture)
    fixture.app.confirmStopSensing() // No new confirmation: the old one is consumed.
    XCTAssertEqual(fixture.sensing.currentProofID, nextProofID)
    XCTAssertNil(fixture.app.stopOutcome)
    fixture.app.requestScanClose()
    XCTAssertNotEqual(fixture.app.stopConfirmSnapshot?.event.sessionID, first.sessionID)
    fixture.app.confirmStopSensing()
    XCTAssertEqual(fixture.app.sealedSnapshot?.recordID, nextProofID)
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertNil(fixture.app.stopOutcome)
  }

  func testCurrentPersistenceFailureRemainsSoleOutcomeBehindSynchronousEarlierNotice() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    _ = try await prepareNoticeRecording(fixture)
    fixture.app.requestScanClose()
    fixture.proofStore.resetForUITesting()
    fixture.runtime.onEventSigningKeyFailure?(.discardFailed)
    fixture.runtime.onNextSubmit = { runtime in runtime.onSigningKeyChange?("EARLIER-SESSION", .keyChanged) }

    fixture.app.confirmStopSensing()

    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .changed)
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertFalse(fixture.app.scanPresented)
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(try fixture.effects(), stopped)
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure?.title, "Record not saved",
                   "The current finalization's existing explanation survives the earlier notice")
    fixture.sensing.dismissEventSigningKeyFailure()
    let acknowledged = try fixture.effects()
    fixture.app.confirmStopSensing()
    fixture.sensing.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertEqual(try fixture.effects(), acknowledged)
  }

  func testCurrentOwnerFailureRemainsSoleOutcomeWithSynchronousEarlierNotice() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    let proofID = try await prepareNoticeRecording(fixture)
    fixture.crypto.selfProofError = OwnerKeyOperationError.storage(.readFailed(-42))
    fixture.app.requestScanClose()
    fixture.runtime.onNextSubmit = { runtime in runtime.onEventSigningKeyFailure?(.unavailable) }

    fixture.app.confirmStopSensing()

    XCTAssertEqual(fixture.sensing.ownerKeyOperationFailure, .unavailable)
    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, .unavailable)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertFalse(fixture.app.scanPresented)
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    fixture.sensing.dismissEventSigningKeyFailure()
    fixture.sensing.dismissEventSigningKeyFailure()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(fixture.sensing.ownerKeyOperationFailure, .unavailable)
    XCTAssertNil(fixture.sensing.eventSigningKeyFailure)
    XCTAssertNil(fixture.app.stopOutcome)
    XCTAssertEqual(try fixture.effects(), stopped)
  }

  func testCurrentFinalizationFailureStillExplainsStopWhenNoticeValueAlreadyMatches() async throws {
    let fixture = try makeNoticeBoundaryFixture()
    _ = try prepareRealWindowRecording(fixture)
    fixture.proofStore.resetForUITesting()
    fixture.sensing.handleDetection(
      enin: 8, rpid: DetectionFixture.rotatingRpid(device: 0, enin: 8),
      detectedDisplayId: DetectionFixture.displayId(device: 0)
    )
    let failure = try XCTUnwrap(fixture.sensing.eventSigningKeyFailure)
    XCTAssertEqual(failure.title, "Record not saved")
    fixture.app.requestScanClose()

    fixture.app.confirmStopSensing()

    XCTAssertEqual(fixture.sensing.eventSigningKeyFailure, failure)
    XCTAssertNil(fixture.app.stopOutcome, "An unchanged enum value does not mean no current failure occurred")
    XCTAssertNil(fixture.app.sealedSnapshot)
    XCTAssertFalse(fixture.app.scanPresented)
    let stopped = try fixture.effects()
    fixture.app.confirmStopSensing()
    XCTAssertEqual(try fixture.effects(), stopped)
  }

  private func makeNoticeBoundaryFixture(
    windowSigner: StopWindowSigner? = nil, registered: Bool = false
  ) throws -> StopNoticeBoundaryFixture {
    let fixture = try StopNoticeBoundaryFixture(windowSigner: windowSigner, registered: registered)
    addTeardownBlock { @MainActor in
      fixture.runtime.onNextCapture = nil
      fixture.runtime.onNextSubmit = nil
      _ = fixture.sensing.reset() // Cancels any unfinished demo task, including on timeout.
      fixture.defaults.removePersistentDomain(forName: fixture.defaultsName)
      try FileManager.default.removeItem(at: fixture.directory)
    }
    return fixture
  }

  private func prepareNoticeRecording(
    _ fixture: StopNoticeBoundaryFixture, withWindowEndpoints: Bool = true
  ) async throws -> UUID {
    let sample = EventSession.demoSample
    let event = EventSession(id: sample.id, name: sample.name, venue: sample.venue)
    let scenario = withWindowEndpoints ? DemoScenario.appReviewGolden.replacingEvent(event) : DemoScenario(
      identifier: "stopNoticeBeforeWindow", event: event,
      steps: DemoScenario.appReviewGolden.steps.filter { $0 != .advanceDemoWindow }
    )
    let settled = expectation(description: "Zero-delay STOP boundary setup settles")
    if withWindowEndpoints {
      fixture.sensing.runDemoSequence(demoEvent: event, stepDelayNanos: 0)
    } else {
      fixture.sensing.runDemoScenario(scenario, stepDelayNanos: 0, stopWhenPhaseReaches: .recording)
    }
    let waiter = Task { @MainActor in
      await fixture.sensing.waitForDemoScenarioPreviewToSettle()
      if !Task.isCancelled { settled.fulfill() }
    }
    defer { waiter.cancel() }
    await fulfillment(of: [settled], timeout: 2)
    fixture.app.scanPresented = true
    let proofID = try XCTUnwrap(fixture.sensing.currentProofID)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    return proofID
  }

  func testStopPresentationRequiresADurableMatchingRecordAndGivesAlertsPriority() {
    let attemptedID = UUID()
    let otherID = UUID()
    for signatureID in [nil, attemptedID, otherID] {
      XCTAssertEqual(AppCoordinator.stopPresentation(
        attemptedRecordID: attemptedID, signedRecordID: signatureID,
        storedRecordID: nil, hasExplainingAlert: false
      ), .noRecordSaved, "Nil or mismatched signing output cannot hide a missing durable Record")
      XCTAssertEqual(AppCoordinator.stopPresentation(
        attemptedRecordID: attemptedID, signedRecordID: signatureID,
        storedRecordID: otherID, hasExplainingAlert: false
      ), .noRecordSaved)
      XCTAssertEqual(AppCoordinator.stopPresentation(
        attemptedRecordID: attemptedID, signedRecordID: signatureID,
        storedRecordID: attemptedID, hasExplainingAlert: false
      ), signatureID == attemptedID ? .sealed : .dismiss)
      for storedID in [nil, attemptedID, otherID] {
        XCTAssertEqual(AppCoordinator.stopPresentation(
          attemptedRecordID: attemptedID, signedRecordID: signatureID,
          storedRecordID: storedID, hasExplainingAlert: true
        ), .dismiss, "An existing STOP failure alert is the only explanation")
      }
    }
    XCTAssertEqual(AppCoordinator.stopPresentation(
      attemptedRecordID: nil, signedRecordID: nil, storedRecordID: nil, hasExplainingAlert: false
    ), .dismiss, "Detecting without observations is normal cancellation")
  }

  func testLaterIndependentSessionGetsItsOwnOutcomeWithoutReusingConsumedConfirmation() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .saveFailure)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    app.requestScanClose()
    app.confirmStopSensing()
    let first = try XCTUnwrap(app.stopOutcome)
    app.dismissStopOutcome()
    await fixture.prepare()
    app.scanPresented = true
    let newProofID = try XCTUnwrap(fixture.proofID)
    app.confirmStopSensing()
    XCTAssertEqual(fixture.sensingCoordinator.currentProofID, newProofID)
    XCTAssertNil(app.stopOutcome, "An old confirmation cannot stop the next live session")
    app.requestScanClose()
    let nextSessionID = try XCTUnwrap(app.stopConfirmSnapshot?.event.sessionID)
    app.confirmStopSensing()
    let second = try XCTUnwrap(app.stopOutcome)
    XCTAssertNotEqual(second, first)
    XCTAssertEqual(second.sessionID, nextSessionID)
    XCTAssertNotEqual(second.sessionID, first.sessionID)
    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    app.confirmStopSensing()
    XCTAssertEqual(app.stopOutcome, second)
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testDetectingConfirmationCannotStopDifferentSessionUsingTheSameEventCode() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .detecting)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    app.requestScanClose()
    let oldSessionID = try XCTUnwrap(app.stopConfirmSnapshot?.event.sessionID)
    await fixture.prepare()
    let livePhase = fixture.sensingCoordinator.phase
    let artifacts = try fixtureArtifacts(fixture)
    app.confirmStopSensing()
    XCTAssertEqual(fixture.sensingCoordinator.phase, livePhase)
    XCTAssertTrue(app.scanPresented)
    XCTAssertNil(app.stopConfirmSnapshot)
    XCTAssertNil(app.stopOutcome)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
    app.requestScanClose()
    XCTAssertNotEqual(app.stopConfirmSnapshot?.event.sessionID, oldSessionID)
    app.confirmStopSensing()
    XCTAssertEqual(fixture.sensingCoordinator.phase, .idle)
    XCTAssertNil(app.stopOutcome)
  }

  func testMissingStoredRecordWithoutWindowEndpointsExplainsNoRecordAfterAttempt() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .nilSignature)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    let scenario = DemoScenario(
      identifier: "stopMissingRecordBeforeWindow", event: .demoSample,
      steps: DemoScenario.appReviewGolden.steps.filter { $0 != .advanceDemoWindow }
    )
    fixture.sensingCoordinator.runDemoScenario(scenario, stepDelayNanos: 0, stopWhenPhaseReaches: .recording)
    await fixture.sensingCoordinator.waitForDemoScenarioPreviewToSettle()
    let proofID = try XCTUnwrap(fixture.sensingCoordinator.currentProofID)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    app.scanPresented = true
    app.requestScanClose()
    fixture.proofStore.resetForUITesting() // Isolated test input: the durable parent disappears.
    app.confirmStopSensing()
    XCTAssertEqual(fixture.sensingCoordinator.phase, .idle)
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(fixture.sensingCoordinator.ownerKeyOperationFailure)
    XCTAssertNotNil(app.stopOutcome)
    XCTAssertNil(app.sealedSnapshot)
    XCTAssertNil(app.stoppedSessionRecordID, "No stored Record means Now says so")

    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    app.confirmStopSensing()
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testStopOutcomeFixtureRequiresUITestGateAndKnownMode() {
    XCTAssertNil(StopOutcomeUITestFixture.selectedMode(arguments: ["-beid-stop-outcome-fixture", "save-failure"]))
    XCTAssertNil(StopOutcomeUITestFixture.selectedMode(arguments: ["-beid-ui-test", "-beid-stop-outcome-fixture"]))
    XCTAssertNil(StopOutcomeUITestFixture.selectedMode(arguments: ["-beid-ui-test", "-beid-stop-outcome-fixture", "unknown"]))
    XCTAssertEqual(StopOutcomeUITestFixture.selectedMode(
      arguments: ["-beid-ui-test", "-beid-stop-outcome-fixture", "save-failure"]
    ), .saveFailure)
  }

  func testSaveFailureUIFixtureHasNoDurableRecordAndRetainsFinalizationArtifacts() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .saveFailure)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let proofID = try XCTUnwrap(fixture.proofID)
    XCTAssertNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNotNil(fixture.proofStore.lastPersistenceError)
    XCTAssertNil(fixture.checkpointStore.checkpoint, "First recording precedes demo ENIN advancement")
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(fixture.sensingCoordinator.ownerKeyOperationFailure)

    app.requestScanClose()
    XCTAssertNotNil(app.stopConfirmSnapshot, "A failed save must still offer STOP confirmation")
    app.confirmStopSensing()

    XCTAssertEqual(fixture.sensingCoordinator.phase, .idle)
    XCTAssertNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNotNil(fixture.proofStore.lastPersistenceError)
    XCTAssertNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertNotNil(fixture.sensingCoordinator.sessionAggregateSnapshot(forProofId: proofID))
    let aggregateURL = fixture.directory.appendingPathComponent("aggregate.json")
    let aggregateBytes = try Data(contentsOf: aggregateURL)
    XCTAssertNil(app.sealedSnapshot)

    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(fixture.sensingCoordinator.ownerKeyOperationFailure)
    let outcome = try XCTUnwrap(app.stopOutcome)
    let writes = fixture.recordWriteCount
    let artifacts = try fixtureArtifacts(fixture)
    app.confirmStopSensing()
    XCTAssertEqual(app.stopOutcome, outcome, "Repeated confirmation cannot replace the existing outcome")
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
    XCTAssertEqual(fixture.signingCallCount, 0, "Missing endpoints must not manufacture signing inputs")
    XCTAssertEqual(try Data(contentsOf: aggregateURL), aggregateBytes)
    app.dismissStopOutcome()
    app.confirmStopSensing()
    XCTAssertNil(app.stopOutcome, "Acknowledgement cannot trigger a second outcome")
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testNilSignatureUIFixtureRetainsUnsignedRecordAndCheckpointWithoutAnAlert() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .nilSignature)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let proofID = try XCTUnwrap(fixture.proofID)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    let recordURL = fixture.directory.appendingPathComponent("proofs.json")
    let recordBytes = try Data(contentsOf: recordURL)
    XCTAssertNil(fixture.checkpointStore.checkpoint, "Demo checkpoints only at finalization")

    app.requestScanClose()
    app.confirmStopSensing()
    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    app.confirmStopSensing()

    XCTAssertEqual(fixture.sensingCoordinator.phase, .idle)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertEqual(try Data(contentsOf: recordURL), recordBytes)
    XCTAssertNotNil(ProofStore(fileURL: recordURL).proof(withId: proofID), "Reload must find the durable Record")
    XCTAssertNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertEqual(fixture.checkpointStore.checkpoint?.proofId, proofID)
    XCTAssertEqual(SelfProofCheckpointStore(
      fileURL: fixture.directory.appendingPathComponent("checkpoint.json")
    ).checkpoint?.proofId, proofID)
    XCTAssertNotNil(fixture.sensingCoordinator.sessionAggregateSnapshot(forProofId: proofID))
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(fixture.sensingCoordinator.ownerKeyOperationFailure)
    XCTAssertNil(app.sealedSnapshot)

    XCTAssertEqual(fixture.signingCallCount, 1)
    XCTAssertNil(app.stopOutcome, "A durable unsigned Record needs no new outcome")
    XCTAssertEqual(app.stoppedSessionRecordID, proofID, "Now must report the saved unsigned Record, not a missing one")
    XCTAssertTrue(app.homeDiscoveryHeldAfterStop)
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testSaveFailureWithEndpointsAlreadyRaisesPersistenceAlert() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .saveFailureWithEndpoints)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let proofID = try XCTUnwrap(fixture.proofID)
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)

    app.requestScanClose()
    app.confirmStopSensing()

    let failure = try XCTUnwrap(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertEqual(failure.title, "Record not saved")
    XCTAssertEqual(failure.message, "Your Record could not be saved for this session. Return to Now to join again.")
    XCTAssertNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNotNil(fixture.selfProofStore.record(forProofId: proofID), "Preserve independently saved signature bytes")
    XCTAssertNotNil(fixture.sensingCoordinator.sessionAggregateSnapshot(forProofId: proofID))
    XCTAssertNil(app.sealedSnapshot)

    XCTAssertNil(app.stopOutcome)
    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    let signatures = fixture.signingCallCount
    app.confirmStopSensing()
    XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, failure)
    XCTAssertEqual(fixture.signingCallCount, signatures)
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts, "Preserve signed and unsigned files byte for byte")
    fixture.sensingCoordinator.dismissEventSigningKeyFailure()
    app.confirmStopSensing()
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(app.stopOutcome)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testSigningErrorUIFixtureUsesExistingAlertAndRetainsUnsignedArtifacts() async throws {
    let fixture = StopOutcomeUITestFixture(mode: .signingError)
    let app = makeCoordinator(sensingCoordinator: fixture.sensingCoordinator, proofStore: fixture.proofStore)
    await fixture.prepare()
    app.scanPresented = true
    let proofID = try XCTUnwrap(fixture.proofID)
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure, "Fault is armed after setup")

    app.requestScanClose()
    app.confirmStopSensing()
    let artifacts = try fixtureArtifacts(fixture)
    let writes = fixture.recordWriteCount
    app.confirmStopSensing()

    XCTAssertEqual(fixture.sensingCoordinator.eventSigningKeyFailure, .unavailable)
    XCTAssertNil(fixture.sensingCoordinator.ownerKeyOperationFailure)
    XCTAssertNotNil(fixture.proofStore.proof(withId: proofID))
    XCTAssertNil(fixture.selfProofStore.record(forProofId: proofID))
    XCTAssertEqual(fixture.checkpointStore.checkpoint?.proofId, proofID)
    XCTAssertNil(app.sealedSnapshot)

    XCTAssertNil(app.stopOutcome)
    fixture.sensingCoordinator.dismissEventSigningKeyFailure()
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    app.confirmStopSensing()
    XCTAssertNil(fixture.sensingCoordinator.eventSigningKeyFailure)
    XCTAssertNil(app.stopOutcome)
    XCTAssertEqual(fixture.recordWriteCount, writes)
    XCTAssertEqual(try fixtureArtifacts(fixture), artifacts)
  }

  func testStopAfterFailedProofSaveEndsSensingWithoutClaimingASavedRecord() async throws {
    let proofURL = FileManager.default.temporaryDirectory
      .appendingPathComponent("sensing-stop-unsaved-\(UUID().uuidString).json")
    let proofStore = ProofStore(fileURL: proofURL,
                                writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing, proofStore: proofStore)
    await reachRecording(coordinator)
    let proofID = try XCTUnwrap(sensing.currentProofID)
    XCTAssertNil(proofStore.proof(withId: proofID))
    XCTAssertNotNil(proofStore.lastPersistenceError)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)

    coordinator.requestScanClose()
    coordinator.confirmStopSensing()

    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertNil(sensing.currentProofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertTrue(coordinator.scanPresented, "Keep the no-Record outcome reachable until acknowledged")
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertNotNil(proofStore.lastPersistenceError, "stopping must preserve the save failure")
    XCTAssertNotNil(coordinator.stopOutcome)
    XCTAssertNil(coordinator.stoppedSessionRecordID)
  }

  func testPrejoinStopBypassesConfirmationAndEndsParticipantTransport() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    coordinator.scanPresented = true

    coordinator.requestScanClose()

    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
  }

  func testHomePrejoinStopStopsAutomaticTransportWithoutConfirmation() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)

    coordinator.requestHomeStopSensing()

    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
  }

  func testKeepSensingPreservesTheLiveProofAndDoesNotFinalize() async {
    let coordinator = makeCoordinator()
    await reachRecording(coordinator)
    let proofID = coordinator.sensingCoordinator.currentProofID

    coordinator.requestScanClose()
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.copy, SensingStopConfirmCopy(hasRecord: true))
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.proofID, proofID)
    coordinator.keepSensing()

    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)
    XCTAssertEqual(coordinator.sensingCoordinator.currentProofID, proofID)
    XCTAssertTrue(coordinator.scanPresented)
    guard case .recording = coordinator.sensingCoordinator.phase else {
      return XCTFail("KEEP SENSING must leave recording live")
    }
    _ = coordinator.sensingCoordinator.reset()
  }

  func testStopFinalizesOnceThenDoneReturnsToNowWithoutResaving() async throws {
    let engine = RecordingEventJoinControl()
    let cryptography = DeterministicSensingCryptography()
    let sensing = makeIsolatedSensingCoordinator(for: self, sensingCryptography: cryptography, eventJoinControl: engine)
    let file = FileManager.default.temporaryDirectory.appendingPathComponent("done-proof-\(UUID()).json")
    defer { try? FileManager.default.removeItem(at: file) }
    var writes = 0
    let store = ProofStore(fileURL: file, writeData: { data, url in
      writes += 1
      try data.write(to: url, options: .atomic)
    })
    let coordinator = makeCoordinator(sensingCoordinator: sensing, proofStore: store)
    await reachRecording(coordinator)
    let proofID = coordinator.sensingCoordinator.currentProofID

    // A stop requested from Now must use the same confirmation.
    coordinator.scanPresented = false
    coordinator.requestScanClose()
    XCTAssertTrue(coordinator.scanPresented)
    coordinator.confirmStopSensing()

    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(coordinator.sealedSnapshot?.recordID, proofID)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    let sealedAt = coordinator.sealedSnapshot?.sealedAt
    let storedProof = try XCTUnwrap(proofID.flatMap { coordinator.proofStore.proof(withId: $0) })
    coordinator.confirmStopSensing()
    XCTAssertEqual(coordinator.sealedSnapshot?.sealedAt, sealedAt)
    let writesAfterStop = writes
    let callsAfterStop = cryptography.calls

    coordinator.doneWithSealedRecord()

    XCTAssertFalse(coordinator.scanPresented, "Done dismisses the only completion screen")
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertEqual(coordinator.sealedSnapshot?.recordID, storedProof.id)
    XCTAssertEqual(coordinator.proofStore.proof(withId: storedProof.id)?.id, storedProof.id)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)

    coordinator.doneWithSealedRecord()
    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertGreaterThan(writesAfterStop, 0)
    XCTAssertEqual(writes, writesAfterStop, "Done must leave the saved Record untouched")
    XCTAssertEqual(cryptography.calls, callsAfterStop, "Done must not sign again")
  }

  func testDoneReturnsToNowWhenTheSealedRecordWasRemoved() async throws {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    coordinator.requestScanClose()
    coordinator.confirmStopSensing()
    let id = try XCTUnwrap(coordinator.sealedSnapshot?.recordID)
    XCTAssertNotNil(coordinator.proofStore.proof(withId: id))
    coordinator.proofStore.resetForUITesting()

    coordinator.doneWithSealedRecord()

    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertNil(coordinator.stoppedSessionRecordID)
    XCTAssertNil(coordinator.sealedSnapshot)
    XCTAssertNil(coordinator.proofStore.proof(withId: id))
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
  }

  func testHomeStopWithStoredProofCannotBypass05eAndStopsTransportAfterConfirmation() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    guard let proofID = coordinator.sensingCoordinator.currentProofID else {
      return XCTFail("recording must create a Proof")
    }
    XCTAssertNotNil(coordinator.proofStore.proof(withId: proofID))
    coordinator.scanPresented = false

    coordinator.requestHomeStopSensing()
    coordinator.requestHomeStopSensing()

    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.proofID, proofID)
    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertEqual(coordinator.sensingCoordinator.currentProofID, proofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)

    coordinator.confirmStopSensing()
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(coordinator.sealedSnapshot?.recordID, proofID)
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    coordinator.doneWithSealedRecord()
    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertEqual(coordinator.stoppedSessionRecordID, proofID)
  }

  func testKeepSensingAfterHomeStopStillRequiresExplicitStopLater() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    guard let proofID = coordinator.sensingCoordinator.currentProofID else {
      return XCTFail("recording must create a Proof")
    }
    coordinator.scanPresented = false

    coordinator.requestHomeStopSensing()
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.proofID, proofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)
    coordinator.keepSensing()

    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertEqual(coordinator.sensingCoordinator.currentProofID, proofID)
    coordinator.requestScanClose()
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.proofID, proofID)
    coordinator.confirmStopSensing()

    XCTAssertEqual(coordinator.sealedSnapshot?.recordID, proofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
  }

  func testStaleProofIDCannotFinalizeOrShowSealed() async {
    let coordinator = makeCoordinator()
    await reachRecording(coordinator)
    coordinator.requestScanClose()

    _ = coordinator.sensingCoordinator.reset()
    coordinator.confirmStopSensing()

    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.stopOutcome)
  }

  func testNewProofWhileConfirmationIsOpenReturnsToItsLiveScan() async {
    let coordinator = makeCoordinator()
    await reachRecording(coordinator)
    let oldProofID = coordinator.sensingCoordinator.currentProofID
    coordinator.requestScanClose()

    coordinator.sensingCoordinator.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await coordinator.sensingCoordinator.waitForDemoSequenceToFinish()
    XCTAssertNotEqual(coordinator.sensingCoordinator.currentProofID, oldProofID)
    coordinator.confirmStopSensing()

    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)

    guard case .recording = coordinator.sensingCoordinator.phase else {
      return XCTFail("a newer Proof must remain live")
    }
    XCTAssertNil(coordinator.stopOutcome, "Stale confirmation is not a failed attempt in the new session")
    _ = coordinator.sensingCoordinator.reset()
  }

  func testConfirmedStopEndsSensingWhenTheStoredProofDisappears() async {
    let coordinator = makeCoordinator()
    await reachRecording(coordinator)
    coordinator.requestScanClose()
    coordinator.proofStore.resetForUITesting()

    coordinator.confirmStopSensing()

    XCTAssertFalse(coordinator.scanPresented, "The existing persistence alert explains this missing Record")
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertNil(coordinator.sensingCoordinator.currentProofID)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertEqual(coordinator.sensingCoordinator.eventSigningKeyFailure?.title, "Record not saved")
    XCTAssertNil(coordinator.stopOutcome)
  }

  func testSealedSnapshotUsesObservationsReceivedWhileConfirmationWasOpen() async {
    let coordinator = makeCoordinator()
    coordinator.scanPresented = true
    coordinator.sensingCoordinator.runDemoSequence(
      demoEvent: .demoSample,
      stepDelayNanos: 100_000_000
    )
    for _ in 0..<100 where coordinator.sensingCoordinator.currentProofID == nil {
      try? await Task.sleep(nanoseconds: 10_000_000)
    }
    guard coordinator.sensingCoordinator.currentProofID != nil else {
      return XCTFail("Demo did not create a Proof")
    }

    coordinator.requestScanClose()
    XCTAssertNotNil(coordinator.stopConfirmSnapshot)
    let earlierCount = coordinator.sensingCoordinator.devicesVerified
    await coordinator.sensingCoordinator.waitForDemoSequenceToFinish()
    let laterCount = coordinator.sensingCoordinator.devicesVerified
    XCTAssertGreaterThan(laterCount, earlierCount)

    coordinator.confirmStopSensing()
    XCTAssertEqual(coordinator.sealedSnapshot?.detectedDeviceCount, laterCount)
    XCTAssertEqual(
      coordinator.sealedSnapshot?.aggregate?.deviceCount,
      Int32(laterCount)
    )
  }

  func testBackPreservesRecordingWithoutFinalizationOrStoppingTransport() async {
    let engine = RecordingEventJoinControl()
    let crypto = DeterministicSensingCryptography()
    let sensing = makeIsolatedSensingCoordinator(for: self, sensingCryptography: crypto, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    let proofID = sensing.currentProofID

    coordinator.scanPresented = false
    coordinator.updateHomeStandby(isVisible: true, isSceneActive: true)

    XCTAssertEqual(sensing.currentProofID, proofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)
    XCTAssertNil(coordinator.stopConfirmSnapshot)
    XCTAssertNil(coordinator.sealedSnapshot)
    XCTAssertFalse(crypto.calls.contains { if case .signSelfProof = $0 { return true }; return false })
    _ = sensing.reset()
  }

  func testScanRouteDisappearanceDuringRecordingAndConfirmationDoesNotFinalize() async throws {
    let engine = RecordingEventJoinControl()
    let crypto = DeterministicSensingCryptography()
    let sensing = makeIsolatedSensingCoordinator(for: self, sensingCryptography: crypto, eventJoinControl: engine)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    let proofID = try XCTUnwrap(sensing.currentProofID)
    let phase = sensing.phase
    let routeID = coordinator.scanRouteID
    let calls = crypto.calls

    // A view departure is not a session-end command, even while a Stop
    // confirmation is presented or after a native Back has popped the route.
    coordinator.scanRouteDidDisappear(routeID)
    coordinator.requestScanClose()
    let confirmation = try XCTUnwrap(coordinator.stopConfirmSnapshot)
    coordinator.scanRouteDidDisappear(routeID)
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.proofID, confirmation.proofID)
    XCTAssertEqual(coordinator.stopConfirmSnapshot?.event, confirmation.event)
    coordinator.scanPresented = false
    coordinator.scanRouteDidDisappear(routeID)
    XCTAssertEqual(sensing.currentProofID, proofID)
    XCTAssertEqual(sensing.phase, phase)
    XCTAssertEqual(crypto.calls, calls)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)

    coordinator.confirmStopSensing()
    coordinator.scanRouteDidDisappear(routeID)
    coordinator.confirmStopSensing()
    let signatures = crypto.calls.filter { if case .signSelfProof = $0 { return true }; return false }
    XCTAssertEqual(signatures.count, 1)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(sensing.selfProofRecord(forProofId: proofID)?.proofId, proofID)
  }

  func testNilSelfProofDoesNotClaimRecordWasSaved() async {
    let crypto = DeterministicSensingCryptography(selfProofSignature: nil)
    let sensing = makeIsolatedSensingCoordinator(for: self, sensingCryptography: crypto)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)

    coordinator.requestScanClose()
    coordinator.confirmStopSensing()

    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertFalse(coordinator.scanPresented)
  }

  func testFailedSelfProofDoesNotClaimRecordWasSaved() async {
    let crypto = DeterministicSensingCryptography()
    let sensing = makeIsolatedSensingCoordinator(for: self, sensingCryptography: crypto)
    let coordinator = makeCoordinator(sensingCoordinator: sensing)
    await reachRecording(coordinator)
    crypto.selfProofError = OwnerKeyOperationError.storage(.readFailed(-42))

    coordinator.requestScanClose()
    coordinator.confirmStopSensing()

    XCTAssertNil(coordinator.sealedSnapshot)

    XCTAssertEqual(sensing.ownerKeyOperationFailure, .unavailable, "The real signing throw already has a root alert")
    XCTAssertNil(sensing.eventSigningKeyFailure, "Do not manufacture a second signing alert")
    XCTAssertNil(coordinator.stopOutcome, "The existing owner-key alert is the sole explanation")
    let signingCalls = crypto.calls
    coordinator.confirmStopSensing()
    XCTAssertEqual(crypto.calls, signingCalls, "Repeated confirmation cannot retry an owner-key operation")
    XCTAssertEqual(sensing.ownerKeyOperationFailure, .unavailable)
    XCTAssertNil(coordinator.stopOutcome)
  }

  func testStopDuringDetectingRequiresConfirmationAndKeepPreservesSession() async {
    useThreePeerRecordingThreshold()
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let app = makeCoordinator(sensingCoordinator: sensing)
    app.scanPresented = true
    sensing.runDemoScenario(.appReviewGolden, stepDelayNanos: 0, stopWhenPhaseReaches: .eventFound)
    await sensing.waitForDemoScenarioPreviewToSettle()
    let phase = sensing.phase
    let count = sensing.devicesVerified
    XCTAssertNil(sensing.currentProofID)

    app.requestScanClose()
    XCTAssertNotNil(app.stopConfirmSnapshot)
    app.keepSensing()

    XCTAssertNil(app.stopConfirmSnapshot)
    XCTAssertEqual(sensing.phase, phase)
    XCTAssertEqual(sensing.devicesVerified, count)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)
    XCTAssertTrue(app.scanPresented)
    _ = sensing.reset()
  }

  func testConfirmedStopDuringDetectingEndsParticipationWithoutSavedClaim() async {
    useThreePeerRecordingThreshold()
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    let app = makeCoordinator(sensingCoordinator: sensing)
    app.scanPresented = true
    sensing.runDemoScenario(.appReviewGolden, stepDelayNanos: 0, stopWhenPhaseReaches: .eventFound)
    await sensing.waitForDemoScenarioPreviewToSettle()

    app.requestScanClose()
    XCTAssertEqual(app.stopConfirmSnapshot?.copy, SensingStopConfirmCopy(hasRecord: false))
    XCTAssertNotNil(app.stopConfirmSnapshot)
    app.confirmStopSensing()

    XCTAssertNil(app.stopConfirmSnapshot)
    XCTAssertNil(app.sealedSnapshot)

    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertFalse(app.scanPresented)
    XCTAssertNil(app.stopOutcome)
  }

  private func fixtureArtifacts(_ fixture: StopOutcomeUITestFixture) throws -> [String: Data] {
    try stopArtifacts(in: fixture.directory)
  }

  private func makeCoordinator(sensingCoordinator: SensingCoordinator? = nil,
                               proofStore: ProofStore? = nil) -> AppCoordinator {
    let identifier = UUID().uuidString
    let fileURL = FileManager.default.temporaryDirectory
      .appendingPathComponent("sensing-stop-\(identifier).json")
    let defaults = UserDefaults(suiteName: "sensing-stop-\(identifier)")!
    return AppCoordinator(
      proofStore: proofStore ?? ProofStore(fileURL: fileURL),
      sensingCoordinator: sensingCoordinator,
      registryClient: nil,
      userDefaults: defaults
    )
  }

  private func reachRecording(_ coordinator: AppCoordinator) async {
    coordinator.scanPresented = true
    coordinator.sensingCoordinator.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await coordinator.sensingCoordinator.waitForDemoSequenceToFinish()
    XCTAssertNotNil(coordinator.sensingCoordinator.currentProofID)
  }
}

private func stopArtifacts(in directory: URL) throws -> [String: Data] {
  var artifacts: [String: Data] = [:]
  let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isDirectoryKey])
  for file in files {
    if try file.resourceValues(forKeys: [.isDirectoryKey]).isDirectory == true {
      artifacts.merge(try stopArtifacts(in: file)) { _, new in new }
    } else {
      artifacts[file.path] = try Data(contentsOf: file)
    }
  }
  return artifacts
}

/// Existing native protocol only: the tests run the real STOP boundary and
/// publish an earlier notice synchronously from its existing submitPending call.
@MainActor
private final class StopNoticeRuntime: WindowReportSubmissionRuntimeProtocol {
  var onEventSigningKeyFailure: ((EventSigningKeyFailure) -> Void)?
  var onSigningKeyChange: ((String, EventSigningDiscardReason) -> Void)?
  var onNextCapture: ((StopNoticeRuntime) -> Void)?
  var onNextSubmit: ((StopNoticeRuntime) -> Void)?
  private(set) var submits = 0
  private(set) var captures = 0
  private(set) var capturedPeers: Set<String> = []
  private(set) var acknowledgedEvents: [String] = []

  func captureAndQueueWindow(
    id: UUID, eventCode: String, eventIdHex: String?, enin: Int, peerRpids: Set<String>,
    reporterRpid: String?, participantCommitment: Data?, eventSigningPublicKey: Data?
  ) {
    captures += 1
    capturedPeers = peerRpids
    let callback = onNextCapture
    onNextCapture = nil
    callback?(self)
  }

  func submitPending() {
    submits += 1
    let callback = onNextSubmit
    onNextSubmit = nil
    callback?(self)
  }

  func acknowledgeSigningKeyChanges(forEventCode eventCode: String) throws { acknowledgedEvents.append(eventCode) }
  func submissionState(forEventCode eventCode: String) -> ReportSubmissionState? { nil }
  func excludedWindowCount(forEventCode eventCode: String) -> Int { 0 }
}

@MainActor
private final class StopNoticeBoundaryFixture {
  struct Effects: Equatable {
    let files: [String: Data]
    let cryptoCalls: [DeterministicSensingCryptography.Call]
    let windowSignAttempts: [StopWindowSigner.Attempt]
    let windowSignThrows: Int
    let recordWrites: Int
    let submits: Int
    let captures: Int
    let acknowledgements: [String]
    let engineStops: Int
  }
  private final class WriteCounter { var count = 0 }
  let directory: URL
  let defaultsName: String
  let defaults: UserDefaults
  let runtime: StopNoticeRuntime
  let crypto: DeterministicSensingCryptography
  let windowSigner: StopWindowSigner?
  let engine: RecordingEventJoinControl
  let proofStore: ProofStore
  let selfProofStore: SelfProofStore
  let sensing: SensingCoordinator
  let app: AppCoordinator
  private let writes: WriteCounter

  final class Clock: Sendable {
    let last: Int64 = 1_800_086_400
    private let value = OSAllocatedUnfairLock<Int64>(initialState: 1_800_000_000_000)
    var millis: Int64 {
      get { value.withLock { $0 } }
      set { value.withLock { $0 = newValue } }
    }
  }
  let clock = Clock()
  let registry = FakeEventJoinRegistry()
  let relay = RecordingParticipantRelayControl()

  func enqueueDetection(at second: Int64, device: Int) {
    sensing.enqueueRadioDetection { sensing in
      let enin = Int(second / 300)
      sensing.receiveRadioDetection(
        enin: enin, rpid: DetectionFixture.rotatingRpid(device: device, enin: enin),
        detectedDisplayId: DetectionFixture.displayId(device: device),
        reporterRpid: "reporter", rssi: -60, observedAt: Date(timeIntervalSince1970: Double(second))
      )
    }
  }

  func detect(at second: Int64, device: Int) {
    let enin = Int(second / 300)
    sensing.handleDetection(
      enin: enin, rpid: DetectionFixture.rotatingRpid(device: device, enin: enin),
      detectedDisplayId: DetectionFixture.displayId(device: device),
      observedAt: Date(timeIntervalSince1970: Double(second))
    )
  }

  init(windowSigner: StopWindowSigner? = nil, registered: Bool = false) throws {
    let defaultsName = "stop-notice-\(UUID().uuidString)"
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(defaultsName, isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let defaults = try XCTUnwrap(UserDefaults(suiteName: defaultsName))
    let counter = WriteCounter()
    let runtime = StopNoticeRuntime()
    let crypto = windowSigner?.base ?? DeterministicSensingCryptography()
    let signing: any SensingCryptography
    if let windowSigner { signing = windowSigner } else { signing = crypto }
    let engine = RecordingEventJoinControl()
    let proofStore = ProofStore(fileURL: directory.appendingPathComponent("proofs.json"), writeData: { data, url in
      counter.count += 1
      try data.write(to: url, options: .atomic)
    })
    let selfProofStore = SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json"))
    let sensing = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: selfProofStore,
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("aggregate.json")),
      sigilPresenceStore: SigilPresenceStore(fileURL: directory.appendingPathComponent("presence.json")),
      unsentWindowLedgerRuntime: nil, sensingCryptography: signing, reportSubmissionRuntime: runtime,
      ownerKeyRestorationAcknowledgementDefaults: defaults,
      nearbyDiscoveryClock: { [clock] in registered ? clock.millis : Int64(Date().timeIntervalSince1970 * 1_000) },
      eventJoinControl: engine, eventJoinRegistry: registered ? registry : nil,
      participantRelayControl: relay, proofStore: proofStore
    )
    app = AppCoordinator(
      proofStore: proofStore, sensingCoordinator: sensing,
      reportSubmissionStore: ReportSubmissionStore(fileURL: directory.appendingPathComponent("reports.json")),
      reportProofLinkStore: ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json")),
      registryClient: nil, userDefaults: defaults
    )
    self.directory = directory
    self.defaultsName = defaultsName
    self.defaults = defaults
    self.runtime = runtime
    self.crypto = crypto
    self.windowSigner = windowSigner
    self.engine = engine
    self.proofStore = proofStore
    self.selfProofStore = selfProofStore
    self.sensing = sensing
    self.writes = counter
  }

  func effects() throws -> Effects {
    return Effects(
      files: try stopArtifacts(in: directory),
      cryptoCalls: crypto.calls, windowSignAttempts: windowSigner?.attempts ?? [],
      windowSignThrows: windowSigner?.throwsCount ?? 0,
      recordWrites: writes.count, submits: runtime.submits, captures: runtime.captures,
      acknowledgements: runtime.acknowledgedEvents, engineStops: engine.stopAutomaticOperationCallCount
    )
  }
}

private func stopArtifacts(in directory: URL) throws -> [String: Data] {
  // A stop can leave an attachment directory next to the Record. Compare
  // every file, including the picture, across subsequent UI actions.
  var files: [String: Data] = [:]
  for path in try FileManager.default.subpathsOfDirectory(atPath: directory.path) {
    let item = directory.appendingPathComponent(path)
    if try item.resourceValues(forKeys: [.isDirectoryKey]).isDirectory == true {
      files[path + "/"] = Data()
    } else {
      files[path] = try Data(contentsOf: item)
    }
  }
  return files
}

/// Selectively fails only the legacy WINDOW operation; all self-proof and key
/// operations use the existing deterministic facade, never a real signer.
private final class StopWindowSigner: SensingCryptography {
  struct Attempt: Equatable {
    let eventCode: String
    let bytes: Data
  }
  private enum Failure: Error { case windowOnly }
  let base = DeterministicSensingCryptography()
  let fails: Bool
  private(set) var attempts: [Attempt] = []
  private(set) var throwsCount = 0

  init(fails: Bool) { self.fails = fails }

  func eventSigningPublicKey(eventCode: String) -> Data { base.eventSigningPublicKey(eventCode: eventCode) }
  func ownerPublicKey() throws -> Data { try base.ownerPublicKey() }

  func signWindowReport(eventCode: String, bytes: Data) throws -> SensingRecoverableSignature {
    attempts.append(Attempt(eventCode: eventCode, bytes: bytes))
    if fails {
      throwsCount += 1
      throw Failure.windowOnly
    }
    return base.signWindowReport(eventCode: eventCode, bytes: bytes)
  }

  func signSelfProof(
    eventIdHash: Data, eventSigningPublicKey: Data, eninStart: UInt64, eninEnd: UInt64
  ) throws -> SensingRecoverableSignature? {
    try base.signSelfProof(
      eventIdHash: eventIdHash, eventSigningPublicKey: eventSigningPublicKey, eninStart: eninStart, eninEnd: eninEnd
    )
  }

  func signWalletAcknowledgement(walletAddress: Data, walletSignature: Data) throws -> SensingRecoverableSignature? {
    try base.signWalletAcknowledgement(walletAddress: walletAddress, walletSignature: walletSignature)
  }
}
