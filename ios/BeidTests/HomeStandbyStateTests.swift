// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Combine
import XCTest
@testable import Beid

final class HomeStandbyStateTests: XCTestCase {
  func testFallbackUsesTheThirtySecondBoundary() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    XCTAssertEqual(state.codeEntryStyle(at: 129), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 130), .PRIMARY)
  }

  func testCandidateArrivalCancelsAndRemovalRestartsTheInterval() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    state.update(isEnabled: true, hasJoinableCandidates: true, now: 129)
    XCTAssertEqual(state.codeEntryStyle(at: 200), .HIDDEN)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 300)
    XCTAssertEqual(state.codeEntryStyle(at: 329), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 330), .PRIMARY)
  }

  func testLeavingHomeOrPausingDiscoveryDiscardsTheInterval() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    state.update(isEnabled: false, hasJoinableCandidates: false, now: 129)
    XCTAssertEqual(state.codeEntryStyle(at: 500), .HIDDEN)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 600)
    XCTAssertEqual(state.codeEntryStyle(at: 629), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 630), .PRIMARY)
  }

  func testRepeatedUpdatesDoNotRestartAnUninterruptedInterval() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 115)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 129)
    XCTAssertEqual(state.codeEntryStyle(at: 130), .PRIMARY)
    XCTAssertEqual(state.elapsed(at: 130), 30)
  }

  func testOnlyUnjoinableCandidatesStillOfferCodeEntryAtThirtySeconds() {
    var state = HomeStandbyState()
    // A nearby event is visible but its JOIN control is disabled, so the
    // caller reports no joinable candidate and the timer keeps running.
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 115)
    XCTAssertEqual(state.codeEntryStyle(at: 129), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 130), .PRIMARY)
  }

  func testNoCandidatesOffersCodeEntryAtThirtySeconds() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 0)
    XCTAssertEqual(state.codeEntryStyle(at: 0), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 29), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 30), .PRIMARY)
  }

  func testJoinableCandidateKeepsCodeEntryHidden() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: true, now: 0)
    XCTAssertEqual(state.codeEntryStyle(at: 30), .HIDDEN)
    XCTAssertEqual(state.codeEntryStyle(at: 300), .HIDDEN)
  }

  func testUnjoinableCandidateBecomingJoinableResetsTheTimer() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 100)
    state.update(isEnabled: true, hasJoinableCandidates: true, now: 125)
    XCTAssertEqual(state.codeEntryStyle(at: 200), .HIDDEN)
    XCTAssertNil(state.listeningStartedAt)
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 210)
    XCTAssertEqual(state.codeEntryStyle(at: 239), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 240), .PRIMARY)
  }

  func testNoFallbackBeforeDiscoveryBeginsOrWhileCandidatesExist() {
    var state = HomeStandbyState()
    XCTAssertEqual(state.codeEntryStyle(at: 300), .HIDDEN)
    state.update(isEnabled: true, hasJoinableCandidates: true, now: 100)
    XCTAssertEqual(state.codeEntryStyle(at: 300), .HIDDEN)
    XCTAssertEqual(state.elapsed(at: 300), 0)
  }
}

@MainActor
final class HomeStandbyLifecycleTests: XCTestCase {
  func testExplicitStopBeforeDetectionBlocksDiscoveryAcrossForegroundAndTabs() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = true
    sensing.startSensing()
    let app = makeApp(sensing: sensing)
    app.requestScanClose()
    XCTAssertEqual(sensing.phase, .idle)
    sensing.useDemoEventMode = false
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: false)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.selectedHomeTab = .records
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.selectedHomeTab = .now
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 0)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
  }

  func testExplicitStopCancelsAPendingDiscoveryRestart() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    await deliverScanState(true, through: engine, to: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: false)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.requestScanClose()
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    await deliverScanState(false, through: engine, to: sensing)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1, "A late stop callback must not restart explicit stopped discovery")
    XCTAssertNil(app.homeStandby.listeningStartedAt)
  }

  func testAdvertisingOffAfterExplicitStopDoesNotRestartDiscovery() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = true
    sensing.startSensing()
    await deliverAdvertisingState(true, through: engine, to: sensing)
    let app = makeApp(sensing: sensing)
    app.requestScanClose()
    sensing.useDemoEventMode = false
    // Stop reached idle while the radio still reports advertising.
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(app.homeDiscoveryHeldAfterStop)
    await deliverAdvertisingState(false, through: engine, to: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(app.homeDiscoveryHeldAfterStop, "A late advertising-off report must not release the hold")
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 0)
  }

  func testLookForEventsReleasesTheGateAndSearchStartsAgain() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = true
    sensing.startSensing()
    let app = makeApp(sensing: sensing)
    app.requestScanClose()
    sensing.useDemoEventMode = false
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(app.homeDiscoveryHeldAfterStop)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    app.lookForEvents()
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeDiscoveryHeldAfterStop)
    XCTAssertTrue(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1)
  }

  func testStartingASessionEndsTheStoppedState() {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = true
    sensing.startSensing()
    let app = makeApp(sensing: sensing)
    app.requestScanClose()
    XCTAssertTrue(app.homeDiscoveryHeldAfterStop)
    app.startScan()
    XCTAssertFalse(app.homeDiscoveryHeldAfterStop)
  }

  func testVisibleIdleHomeStartsOnlyDiscoveryAndLeavingStopsItsScan() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertEqual(engine.joinAndStartContexts.count, 0)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertNotNil(app.homeStandby.listeningStartedAt)
    app.updateHomeStandby(isVisible: false, isSceneActive: true)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 1)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
  }

  func testBackgroundAndTabSwitchingPauseAndRestartDiscovery() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: false)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 1)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.selectedHomeTab = .records
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 2)
    app.selectedHomeTab = .now
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 3)
  }

  func testPendingStopAcknowledgementRestartsReenabledHomeDiscovery() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    await deliverScanState(true, through: engine, to: sensing)

    app.updateHomeStandby(isVisible: false, isSceneActive: true)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 1)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(app.homeStandbyDiscoveryActive)
    XCTAssertTrue(sensing.isScanning, "The previous scan still awaits its stop acknowledgement")
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1, "Restart waits for the stopped callback")

    await deliverScanState(false, through: engine, to: sensing)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 2, "The stop acknowledgement must release the deferred start")
    await deliverScanState(true, through: engine, to: sensing)
    XCTAssertTrue(sensing.isScanning)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertFalse(engine.didJoin)
  }

  func testDisablingAgainCancelsADeferredHomeDiscoveryRestart() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    await deliverScanState(true, through: engine, to: sensing)

    app.updateHomeStandby(isVisible: false, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.updateHomeStandby(isVisible: true, isSceneActive: false)
    await deliverScanState(false, through: engine, to: sensing)

    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
    XCTAssertFalse(sensing.isScanning)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1, "A stopped callback cannot restart background discovery")
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 1)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertFalse(engine.didJoin)
  }

  func testReturningFromScanWithoutStoppingResumesStandbyAfterScanEnds() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    await deliverScanState(true, through: engine, to: sensing)

    app.scanPresented = true
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 1)

    // Returning by navigation does not set the explicit Stop hold.
    app.scanPresented = false
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeDiscoveryHeldAfterStop)
    XCTAssertTrue(app.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1)

    await deliverScanState(false, through: engine, to: sensing)

    XCTAssertEqual(engine.startDiscoveryScanCallCount, 2)
    XCTAssertNotNil(app.homeStandby.listeningStartedAt)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
  }

  func testAccountAndCodeEntrySuspendEmptyDiscovery() {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.accountSheetPresented = true
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    app.accountSheetPresented = false
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    app.homeEventCodeSheetPresented = true
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertEqual(engine.stopDiscoveryScanCallCount, 2)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
  }

  func testDemoStandbyWaitsForAnExplicitJoin() {
    let sensing = makeIsolatedSensingCoordinator(for: self)
    sensing.useDemoEventMode = true
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(sensing.homeDemoEventAvailable)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertNil(sensing.currentProofID)
    XCTAssertFalse(app.scanPresented)
    XCTAssertEqual(app.homeStandby.codeEntryStyle(at: app.homeStandbyNow + 60), .HIDDEN)
    app.joinDemoEventFromHome()
    XCTAssertTrue(app.scanPresented)
    XCTAssertNotEqual(sensing.phase, .idle)
    _ = sensing.reset()
  }

  func testReturningHomePreservesAnAlreadyStartedSession() {
    let sensing = makeIsolatedSensingCoordinator(for: self)
    sensing.useDemoEventMode = true
    sensing.startSensing()
    let activePhase = sensing.phase
    let app = makeApp(sensing: sensing)
    app.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertEqual(sensing.phase, activePhase)
    XCTAssertFalse(app.homeStandbyDiscoveryActive)
    XCTAssertNil(app.homeStandby.listeningStartedAt)
    _ = sensing.reset()
  }

  func testHomeCodeEntryStartsTheSelectedEventThroughTheExistingGate() async {
    let engine = RecordingEventJoinControl()
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let app = makeApp(sensing: sensing)
    app.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: String(repeating: "aa", count: 32), errorCode: nil)
    }
    app.homeEventCodeSheetPresented = true
    let outcome = await app.joinEventFromHomeResolvingCanonicalId(code: "sample-event")
    XCTAssertEqual(outcome, .completed(nil))
    XCTAssertFalse(app.homeEventCodeSheetPresented)
    XCTAssertTrue(app.scanPresented)
    XCTAssertEqual(sensing.phase, .sensing)
    XCTAssertEqual(engine.joinAndStartContexts.count, 0, "permission and registration still gate admission")
    _ = sensing.reset()
  }

  func testSensingScreenShowsListeningStateOnlyAfterJoining() {
    let sensing = makeIsolatedSensingCoordinator(for: self)
    sensing.useDemoEventMode = true
    XCTAssertFalse(SensingView(sensing: sensing).isListeningAfterJoin, "before JOIN the screen still asks for it")
    sensing.startSensing()
    XCTAssertEqual(sensing.phase, .sensing)
    XCTAssertTrue(SensingView(sensing: sensing).isListeningAfterJoin)
    _ = sensing.reset()
  }

  private func deliverScanState(
    _ isScanning: Bool,
    through engine: RecordingEventJoinControl,
    to sensing: SensingCoordinator
  ) async {
    let delivered = expectation(description: "The engine reports scanning=\(isScanning)")
    let observation = sensing.$isScanning.dropFirst().prefix(1).sink { _ in delivered.fulfill() }
    engine.emitState(isScanning: isScanning)
    await fulfillment(of: [delivered], timeout: 1)
    observation.cancel()
    XCTAssertEqual(sensing.isScanning, isScanning)
  }

  private func deliverAdvertisingState(
    _ isAdvertising: Bool,
    through engine: RecordingEventJoinControl,
    to sensing: SensingCoordinator
  ) async {
    let delivered = expectation(description: "The engine reports advertising=\(isAdvertising)")
    let observation = sensing.$isAdvertising.dropFirst().prefix(1).sink { _ in delivered.fulfill() }
    engine.emitState(isScanning: false, isAdvertising: isAdvertising)
    await fulfillment(of: [delivered], timeout: 1)
    observation.cancel()
    XCTAssertEqual(sensing.isAdvertising, isAdvertising)
  }

  private func makeApp(sensing: SensingCoordinator) -> AppCoordinator {
    let defaults = UserDefaults(suiteName: "HomeStandbyLifecycleTests.\(UUID().uuidString)")!
    let app = AppCoordinator(sensingCoordinator: sensing, registryClient: nil, userDefaults: defaults)
    app.screen = .home
    return app
  }
}

@MainActor
final class ActiveSessionControlsTests: XCTestCase {
  private let event = EventSession(id: "TEST-CONTROLS", name: "Test Controls Event", venue: nil)

  func testBluetoothSettingsResetsOnlyWhenNoEventSessionIsActive() {
    typealias App = AppCoordinator
    XCTAssertTrue(App.shouldResetSensing(beforeOpeningBluetoothSettingsIn: .idle, joinedEventCode: nil))
    XCTAssertTrue(App.shouldResetSensing(beforeOpeningBluetoothSettingsIn: .sensing, joinedEventCode: nil))
    XCTAssertFalse(App.shouldResetSensing(beforeOpeningBluetoothSettingsIn: .sensing, joinedEventCode: "code"))
    XCTAssertFalse(App.shouldResetSensing(beforeOpeningBluetoothSettingsIn: .eventFound(event), joinedEventCode: "code"))
    XCTAssertFalse(App.shouldResetSensing(
      beforeOpeningBluetoothSettingsIn: .recording(event: event, peersVerified: 1), joinedEventCode: "code"))
    XCTAssertFalse(App.shouldResetSensing(
      beforeOpeningBluetoothSettingsIn: .signalLost(event: event, peersVerified: 1), joinedEventCode: "code"))
  }

  func testStopControlShowsWhenJoinedEvenBeforeTheFirstPhoneIsHeard() {
    XCTAssertFalse(ScanFlowView.showsStopControl(phase: .idle, joinedEventCode: nil))
    XCTAssertFalse(ScanFlowView.showsStopControl(phase: .idle, joinedEventCode: "code"))
    XCTAssertFalse(ScanFlowView.showsStopControl(phase: .sensing, joinedEventCode: nil))
    XCTAssertTrue(ScanFlowView.showsStopControl(phase: .sensing, joinedEventCode: "code"))
    XCTAssertTrue(ScanFlowView.showsStopControl(phase: .eventFound(event), joinedEventCode: nil))
    XCTAssertTrue(ScanFlowView.showsStopControl(phase: .recording(event: event, peersVerified: 1), joinedEventCode: nil))
    XCTAssertTrue(ScanFlowView.showsStopControl(phase: .signalLost(event: event, peersVerified: 1), joinedEventCode: nil))
  }
}
