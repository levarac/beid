#if DEBUG
// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

/// The ten scenarios `docs/venue-serving-contract.md` requires the consumer to
/// exercise, driven against the REAL `VenueSignedServingViewModel` and the
/// scripted ports — never a happy-path fake of this suite's own.
@MainActor
final class VenueSignedServingViewModelTests: XCTestCase {
  private var ports: ScriptedVenuePorts!
  private var acquisition: StubVenueArtifactAcquisition!
  private var store: VenuePublicArtifactStore!
  private var expiry: FakeVenueExpiryScheduler!
  private var fixture: VenueServingContractFixture!
  private var now: Int64!
  private var clockReading: VenueClockReading!
  private var renewal: FakeVenueExpiryScheduler!
  private var diagnostics: RecordingVenueRefreshDiagnostics!

  override func setUp() async throws {
    try await super.setUp()
    ports = ScriptedVenuePorts()
    acquisition = StubVenueArtifactAcquisition()
    store = makeTemporaryArtifactStore()
    expiry = FakeVenueExpiryScheduler()
    renewal = FakeVenueExpiryScheduler()
    diagnostics = RecordingVenueRefreshDiagnostics()
    fixture = try VenueServingContractFixture.load()
    now = VenueServingContractFixture.currentUnixSeconds
    clockReading = .available(unixSeconds: VenueServingContractFixture.currentUnixSeconds)
  }

  private func makeViewModel(
    clock: (() -> VenueClockReading)? = nil,
    requiresStartConfirmation: Bool = false,
    idleTimer: (any VenueIdleTimer)? = nil
  ) -> VenueSignedServingViewModel {
    VenueSignedServingViewModel(
      verifier: ports,
      broadcasting: ports,
      acquisition: acquisition,
      store: store,
      clock: clock ?? { [unowned self] in self.clockReading },
      expiry: expiry,
      renewal: renewal,
      diagnostics: diagnostics,
      requiresStartConfirmation: requiresStartConfirmation,
      idleTimer: idleTimer
    )
  }

  private func rejection(_ reason: VenueServingBlock) throws -> VenueServingRejection {
    switch reason {
    case .notStarted:
      return try XCTUnwrap(VenueServingRejection(reason: .notStarted, recheckAtUnixSeconds: now + 60))
    case .clockUnavailable, .expired, .noCurrentEnvelope, .envelopeRejected,
         .staleDefinition, .registryUnavailable:
      return try XCTUnwrap(VenueServingRejection(reason: reason))
    }
  }

  /// Drives a full supply through to whatever the scripted replies produce.
  private func supply(_ viewModel: VenueSignedServingViewModel) async {
    acquisition.replies = [.artifact(fixture.artifact)]
    await viewModel.supply(
      bundleSource: URL(string: "https://venue.example/bundle")!,
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )
  }

  private var installCalls: [ScriptedVenuePorts.Call] {
    ports.calls.filter {
      if case .installing = $0 { return true }
      return false
    }
  }

  private final class ScriptedIdleTimer: VenueIdleTimer {
    private(set) var writes: [Bool] = []
    var isIdleTimerDisabled: Bool {
      didSet { writes.append(isIdleTimerDisabled) }
    }

    init(isIdleTimerDisabled: Bool = false) {
      self.isIdleTimerDisabled = isIdleTimerDisabled
    }
  }

  private func checkPackWithIdleTimer(_ timer: ScriptedIdleTimer) async -> VenueSignedServingViewModel {
    seedStoredArtifact()
    let model = makeViewModel(requiresStartConfirmation: true, idleTimer: timer)
    model.beginSession(isForeground: true)
    model.setScreenActive(true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await model.restoreFromStorage()
    return model
  }

  func testIdleTimerChangesOnlyAfterExplicitStartAndRestoresOnStop() async throws {
    let timer = ScriptedIdleTimer()
    let model = await checkPackWithIdleTimer(timer)
    guard case .ready = model.status else { return XCTFail("expected a checked pack") }
    XCTAssertTrue(timer.writes.isEmpty)

    await model.startBroadcasting()
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .waitingForBluetooth)))
    model.setScreenActive(true)
    XCTAssertEqual(timer.writes, [true])
    XCTAssertNotNil(ports.installedPermit)

    model.stop()
    XCTAssertEqual(timer.writes, [true, false])
    XCTAssertNil(ports.installedPermit)
  }

  func testIdleTimerPreservesPreviouslyDisabledSettingAndRechecksItOnNextVisit() async {
    let timer = ScriptedIdleTimer(isIdleTimerDisabled: true)
    let model = await checkPackWithIdleTimer(timer)

    await model.startBroadcasting()
    model.endSession()
    XCTAssertTrue(timer.isIdleTimerDisabled)
    XCTAssertTrue(timer.writes.isEmpty)
    XCTAssertNil(ports.installedPermit)

    // Another feature releases its own setting before the next visit.
    timer.isIdleTimerDisabled = false
    model.beginSession(isForeground: true)
    model.setScreenActive(true)
    XCTAssertFalse(timer.isIdleTimerDisabled)
    XCTAssertNil(ports.installedPermit)

    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await model.restoreFromStorage()
    await model.startBroadcasting()
    XCTAssertTrue(timer.isIdleTimerDisabled)
    model.endSession()
    XCTAssertEqual(timer.writes, [false, true, false])
  }

  func testIdleTimerRestoresOnBackgroundAndReacquiresForNewForegroundPermit() async {
    let timer = ScriptedIdleTimer()
    let model = await checkPackWithIdleTimer(timer)
    await model.startBroadcasting()
    XCTAssertTrue(timer.isIdleTimerDisabled)

    model.sceneDidEnterBackground()
    XCTAssertFalse(timer.isIdleTimerDisabled)
    XCTAssertNil(ports.installedPermit)

    model.setScreenActive(true)
    XCTAssertFalse(timer.isIdleTimerDisabled)
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await model.sceneWillEnterForeground()
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertEqual(timer.writes, [true, false, true])
    model.endSession()
    XCTAssertEqual(timer.writes, [true, false, true, false])
  }

  func testIdleTimerRestoresWhenNotActiveWithoutChangingManualLockRadioPath() async {
    let timer = ScriptedIdleTimer()
    let model = await checkPackWithIdleTimer(timer)
    await model.startBroadcasting()
    model.setScreenActive(false)

    XCTAssertEqual(timer.writes, [true, false])
    XCTAssertNotNil(ports.installedPermit, "the existing background transition owns the radio")
    model.sceneDidEnterBackground()
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(timer.writes, [true, false], "background must release at most once")
  }

  func testIdleTimerRestoresWhenRadioReportsFailure() async throws {
    let timer = ScriptedIdleTimer()
    let model = await checkPackWithIdleTimer(timer)
    await model.startBroadcasting()
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .advertiseFailed)))

    XCTAssertEqual(model.status, .radioRefused(.advertiseFailed))
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(timer.writes, [true, false])
  }

  func testIdleTimerRestoresWhenCurrentPermitExpires() async throws {
    let timer = ScriptedIdleTimer()
    let model = await checkPackWithIdleTimer(timer)
    await model.startBroadcasting()
    clockReading = .available(unixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds)
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]

    await expiry.fireAndWait()
    XCTAssertEqual(model.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(timer.writes, [true, false])
  }

  // beid#589: injected deadlines, no sleeping and no network.
  func testSavedPackShortcutAfterCloseChecksOnceOnlyAfterReopening() async {
    seedStoredArtifact()
    let model = makeViewModel(requiresStartConfirmation: true)
    model.beginSession(isForeground: true)
    model.endSession()
    let callsBeforeShortcut = ports.calls
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    model.requestSavedPackCheckOnOpen()
    await model.checkSavedPackOnOpen()
    XCTAssertEqual(ports.calls, callsBeforeShortcut)

    model.beginSession(isForeground: true)
    await model.checkSavedPackOnOpen()
    let callsAfterCheck = ports.calls
    let imports = callsAfterCheck.filter { call in
      if case .importing = call { return true }
      return false
    }
    XCTAssertEqual(imports.count, 1)
    guard case .ready = model.status else { return XCTFail("the reopened screen must show Ready") }

    await model.checkSavedPackOnOpen()
    XCTAssertEqual(ports.calls, callsAfterCheck)
  }

  func testReopeningWhileWaitingForBluetoothDoesNotClearRadio() async throws {
    let model = makeViewModel(requiresStartConfirmation: true)
    model.beginSession(isForeground: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    await model.startBroadcasting()
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .waitingForBluetooth)))
    let installed = try XCTUnwrap(ports.installedPermit)
    let clears = ports.calls.filter { $0 == .clearing }.count

    model.requestSavedPackCheckOnOpen()
    model.beginSession(isForeground: true)
    await model.checkSavedPackOnOpen()

    XCTAssertEqual(ports.calls.filter { $0 == .clearing }.count, clears)
    XCTAssertTrue(ports.installedPermit === installed)
    XCTAssertEqual(model.radio.state, .waitingForBluetooth)
    guard case .serving = model.status else { return XCTFail("reentry must preserve the current request") }
  }

  func testCheckingStoredPackToReadyInstallsNoRadioPayload() async {
    seedStoredArtifact()
    let model = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    model.beginSession(isForeground: true)
    await model.performPackAction()

    guard case .ready = model.status else { return XCTFail("the saved pack must become Ready") }
    XCTAssertEqual(model.loadedIdentity, fixture.identity)
    XCTAssertTrue(installCalls.isEmpty)
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(model.radio.state, .stopped)
  }

  func testValidPackIsReadyWithIdentityBeforeExplicitStart() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    XCTAssertEqual(viewModel.status, .ready(displayName: VenueServingContractFixture.displayName,
                                           stopAtUnixSeconds: now + 300))
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 900)
    XCTAssertTrue(installCalls.isEmpty)
    XCTAssertEqual(viewModel.radio.state, .stopped)
  }

  func testExplicitStartUsesCheckedPackWithoutOriginalDeviceOrNetwork() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    // No acquisition or verification replies remain: any network-dependent start fails the test.
    let calls = ports.calls.count
    await viewModel.startBroadcasting()
    XCTAssertEqual(acquisition.requestedSources.count, 1)
    XCTAssertEqual(ports.calls.count, calls + 1)
    XCTAssertEqual(installCalls.count, 1)
    XCTAssertEqual(viewModel.status, .serving(displayName: VenueServingContractFixture.displayName,
                                             stopAtUnixSeconds: now + 300))
  }

  func testExplicitStartAfterPreparedPermitEndsCannotInstallExpiredBytes() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.blocked(try rejection(.expired)))]
    await supply(viewModel)
    clockReading = .available(unixSeconds: now + 300)
    await viewModel.startBroadcasting()
    XCTAssertTrue(installCalls.isEmpty)
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
  }

  func testForegroundingPreparedPackStillRequiresExplicitStart() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    viewModel.sceneDidEnterBackground()
    await viewModel.sceneWillEnterForeground()
    XCTAssertTrue(installCalls.isEmpty)
    guard case .ready = viewModel.status else { return XCTFail("a foreground return cannot count as Start") }
  }

  // A started broadcast that nobody stopped survives a registry that cannot be reached.

  /// Starts a broadcast whose later checks answer with `next`.
  private func startBroadcast(
    then next: [ScriptedVenuePorts.Reply<VenueServingDecision>], idleTimer: (any VenueIdleTimer)? = nil
  ) async -> VenueSignedServingViewModel {
    let viewModel = makeViewModel(requiresStartConfirmation: true, idleTimer: idleTimer)
    viewModel.beginSession(isForeground: true)
    viewModel.setScreenActive(true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))] + next
    await supply(viewModel)
    await viewModel.startBroadcasting()
    XCTAssertNotNil(ports.installedPermit, "control: the broadcast runs")
    return viewModel
  }

  /// The permit of the five minutes after the fixture's own.
  private func nextPermit(of pack: VenueImportedBundle? = nil) -> VenueServePermit {
    VenueServingContractTestFactory.permit(
      identity: pack?.identity ?? fixture.identity, container: fixture.container,
      displayName: VenueServingContractFixture.displayName,
      payloadDigestHex: VenueServingContractFixture.payloadDigestHex,
      currentEnin: VenueServingContractFixture.currentEnin + 1,
      startAtUnixSeconds: now + 300, stopAtUnixSeconds: now + 600)
  }

  /// The same event in a newer pack, which can be told from the old one.
  private func newerPack() -> VenueImportedBundle {
    VenueImportedBundle(
      identity: VenueArtifactIdentity(
        eventIdHex: fixture.identity.eventIdHex, definitionSequence: fixture.identity.definitionSequence,
        bundleDigestHex: String(repeating: fixture.identity.bundleDigestHex.hasPrefix("a") ? "b" : "a", count: 64)),
      publicArtifact: fixture.artifact, broadcastUntilUnixSeconds: now + 900)
  }

  /// The pack passes once for the fetch and once for the broadcast.
  private func answerWithNewerPack() {
    ports.importReplies = [.immediate(.imported(newerPack()))]
    ports.evaluationReplies = [
      .immediate(.permitted(nextPermit(of: newerPack()))), .immediate(.permitted(nextPermit(of: newerPack())))]
  }

  private var lastCheckedIdentity: VenueArtifactIdentity? {
    for case .evaluating(_, let identity, _) in ports.calls.reversed() { return identity }
    return nil
  }

  /// Every check of the pack, whatever happened to the radio meanwhile.
  private var evaluationCount: Int {
    ports.calls.filter { if case .evaluating = $0 { return true } else { return false } }.count
  }

  func testUnreachableRegistryAtThePermitEndIsCheckedUntilItAnswersAndTheBroadcastContinues() async throws {
    let unreachable = try rejection(.registryUnavailable)
    let viewModel = await startBroadcast(then: [
      .immediate(.blocked(unreachable)), .immediate(.blocked(unreachable)), .immediate(.permitted(nextPermit()))])

    for elapsed: Int64 in [300, 330] {
      clockReading = .available(unixSeconds: now + elapsed)
      await expiry.fireAndWait()
      XCTAssertNil(ports.installedPermit, "nothing is broadcast without a passed check")
      XCTAssertEqual(viewModel.status, .blocked(unreachable))
      XCTAssertTrue(viewModel.isInterrupted)
      XCTAssertEqual(expiry.scheduledStopAt, now + elapsed + 30)
      XCTAssertTrue(expiry.isScheduled)
    }

    clockReading = .available(unixSeconds: now + 360)
    await expiry.fireAndWait()
    XCTAssertEqual(ports.installedPermit?.stopAtUnixSeconds, now + 600)
    guard case .serving = viewModel.status else { return XCTFail("expected the broadcast to continue") }
    XCTAssertFalse(viewModel.isInterrupted)
  }

  func testUnreachableRegistryAfterAForegroundReturnIsCheckedAgain() async throws {
    let unreachable = try rejection(.registryUnavailable)
    let viewModel = await startBroadcast(then: [
      .immediate(.blocked(unreachable)), .immediate(.permitted(fixture.permit()))])
    viewModel.sceneDidEnterBackground()
    await viewModel.sceneWillEnterForeground()
    XCTAssertEqual(viewModel.status, .blocked(unreachable))
    XCTAssertTrue(viewModel.isInterrupted)

    await expiry.fireAndWait()
    XCTAssertNotNil(ports.installedPermit)
  }

  func testCheckAgainWhileWaitingForTheRegistryContinuesTheBroadcast() async throws {
    let viewModel = await startBroadcast(then: [
      .immediate(.blocked(try rejection(.registryUnavailable))), .immediate(.permitted(fixture.permit()))])
    await expiry.fireAndWait()

    await viewModel.performPackAction()
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertFalse(viewModel.isInterrupted)
  }

  /// Before any failure: the check at the end of a permit and the one after a return.
  func testTheFirstCheckOfAStartedBroadcastCanBeStoppedAndKeepsTheScreenAwake() async throws {
    for returns in [false, true] {
      ports = ScriptedVenuePorts()
      expiry = FakeVenueExpiryScheduler()
      let timer = ScriptedIdleTimer()
      let viewModel = await startBroadcast(then: [.deferred], idleTimer: timer)
      let fire = try XCTUnwrap(expiry.takeQueuedFire())
      if returns { viewModel.sceneDidEnterBackground() }
      viewModel.setScreenActive(true)
      let recorded = ports.calls.count + (returns ? 2 : 3)
      let check = Task { if returns { await viewModel.sceneWillEnterForeground() } else { await fire() } }
      await ports.waitForCallCount(recorded)
      XCTAssertFalse(ports.pendingEvaluationIDs.isEmpty, "control: the check is running")
      XCTAssertTrue(viewModel.isInterrupted, "Stop broadcasting is on the screen")
      XCTAssertTrue(timer.isIdleTimerDisabled)
      XCTAssertEqual(timer.writes, returns ? [true, false, true] : [true])

      viewModel.stop()
      ports.completeEvaluation(id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .permitted(fixture.permit()))
      await check.value
      XCTAssertNil(ports.installedPermit)
      XCTAssertFalse(timer.isIdleTimerDisabled)
    }
  }

  func testAnOldCheckDoesNotEndTheFetchOfANewerPackAfterAReturn() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [
      .immediate(.imported(renewalReceipt(until: now + 310))), .immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [
      .immediate(.permitted(fixture.permit())), .deferred, .immediate(.blocked(try rejection(.expired))),
      .immediate(.permitted(nextPermit())), .immediate(.permitted(nextPermit()))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    let recorded = ports.calls.count + 2
    let oldCheck = Task { await viewModel.refresh() }
    await ports.waitForCallCount(recorded)
    let oldID = try XCTUnwrap(ports.pendingEvaluationIDs.first)

    clockReading = .available(unixSeconds: now + 320)
    acquisition.replies = [.deferred]
    let fetches = acquisition.requestedSources.count + 1
    viewModel.sceneDidEnterBackground()
    let newCheck = Task { await viewModel.sceneWillEnterForeground() }
    await acquisition.waitForAcquisitionCount(fetches)
    ports.completeEvaluation(id: oldID, with: .blocked(try rejection(.registryUnavailable)))
    await oldCheck.value
    XCTAssertEqual(acquisition.requestedSources.count, fetches, "the old check fetches nothing")

    acquisition.completeAcquisition(id: try XCTUnwrap(acquisition.pendingAcquisitionIDs.first), with: fixture.artifact)
    await newCheck.value
    XCTAssertEqual(ports.installedPermit?.stopAtUnixSeconds, now + 600)
  }

  func testRegistryChecksEndWhenThePackIsRefused() async throws {
    let refused = try rejection(.envelopeRejected)
    let viewModel = await startBroadcast(then: [
      .immediate(.blocked(try rejection(.registryUnavailable))), .immediate(.blocked(refused))])
    await expiry.fireAndWait()
    await expiry.fireAndWait()
    XCTAssertEqual(viewModel.status, .blocked(refused))
    XCTAssertFalse(viewModel.isInterrupted)
    XCTAssertFalse(expiry.isScheduled)
  }

  func testRegistryChecksEndWithThePack() async throws {
    let unreachable = try rejection(.registryUnavailable)
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 310)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.blocked(unreachable))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertTrue(viewModel.isInterrupted)
    XCTAssertEqual(expiry.scheduledStopAt, now + 310, "the waiting ends with the pack, not at the next 30 seconds")

    acquisition.replies = [.failure(.timedOut)]
    clockReading = .available(unixSeconds: now + 310)
    await expiry.fireAndWait()
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertFalse(viewModel.isInterrupted)
    XCTAssertFalse(expiry.isScheduled)
  }

  func testWaitingLastsWhileAnAnswerThatCameTooLateIsCheckedAgain() async throws {
    let viewModel = await startBroadcast(then: [
      .immediate(.blocked(try rejection(.registryUnavailable))), .immediate(.permitted(fixture.permit())), .deferred])
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    clockReading = .available(unixSeconds: now + 330)
    let fire = try XCTUnwrap(expiry.takeQueuedFire())
    // Two clears, the check that returns the ended permit, and the check after it.
    let recorded = ports.calls.count + 4
    let check = Task { await fire() }
    await ports.waitForCallCount(recorded)
    XCTAssertTrue(viewModel.isInterrupted, "Stop broadcasting stays on the screen during the second check")

    ports.completeEvaluation(id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .permitted(nextPermit()))
    await check.value
    XCTAssertEqual(ports.installedPermit?.stopAtUnixSeconds, now + 600)
    XCTAssertFalse(viewModel.isInterrupted)
  }

  // Every state of an interrupted broadcast against every event that can reach it.

  private enum Interrupted: CaseIterable { case checking, fetching, fetchingAfterCheck, waitingForRegistry, waitingForPermit }

  /// `running` is the check or fetch that has no result yet.
  private func interrupt(
    _ state: Interrupted, idleTimer: ScriptedIdleTimer, packEndsAfter: Int64? = nil
  ) async throws -> (viewModel: VenueSignedServingViewModel, running: Task<Void, Never>?) {
    ports = ScriptedVenuePorts()
    acquisition = StubVenueArtifactAcquisition()
    store = makeTemporaryArtifactStore()
    expiry = FakeVenueExpiryScheduler()
    renewal = FakeVenueExpiryScheduler()
    clockReading = .available(unixSeconds: now)
    let viewModel = makeViewModel(requiresStartConfirmation: true, idleTimer: idleTimer)
    viewModel.beginSession(isForeground: true)
    viewModel.setScreenActive(true)
    let packEnd = now + (packEndsAfter ?? (state == .fetching ? 310 : 900))
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: packEnd)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    XCTAssertNotNil(ports.installedPermit, "control: the broadcast runs")
    XCTAssertTrue(renewal.isScheduled, "control: the fetch of a newer pack is planned")

    clockReading = .available(unixSeconds: now + (state == .fetching ? 310 : 300))
    let fire = try XCTUnwrap(expiry.takeQueuedFire())
    var running: Task<Void, Never>?
    switch state {
    case .checking:
      ports.evaluationReplies = [.deferred]
      // The ended permit and the new check each clear the radio first.
      let recorded = ports.calls.count + 3
      running = Task { await fire() }
      await ports.waitForCallCount(recorded)
      XCTAssertEqual(ports.pendingEvaluationIDs.count, 1, "control: a check runs")
    case .fetching, .fetchingAfterCheck:
      if state == .fetchingAfterCheck { ports.evaluationReplies = [.immediate(.blocked(try rejection(.staleDefinition)))] }
      acquisition.replies = [.deferred]
      let requested = acquisition.requestedSources.count + 1
      running = Task { await fire() }
      await acquisition.waitForAcquisitionCount(requested)
      XCTAssertTrue(viewModel.isRefreshing, "control: a fetch runs")
    case .waitingForRegistry:
      ports.evaluationReplies = [.immediate(.blocked(try rejection(.registryUnavailable)))]
      await fire()
    case .waitingForPermit:
      let later = try XCTUnwrap(VenueServingRejection(reason: .notStarted, recheckAtUnixSeconds: now + 305))
      ports.evaluationReplies = [.immediate(.blocked(later))]
      await fire()
      XCTAssertEqual(expiry.scheduledStopAt, now + 305)
    }
    XCTAssertNil(ports.installedPermit, "\(state)")
    XCTAssertTrue(viewModel.isInterrupted, "\(state): Stop broadcasting is on the screen")
    XCTAssertEqual(viewModel.isRechecking, running != nil, "\(state)")
    XCTAssertEqual(expiry.isScheduled, running == nil, "\(state): either a check runs or the next one is planned")
    XCTAssertFalse(renewal.isScheduled, "\(state): no fetch starts beside the check")
    XCTAssertEqual(idleTimer.writes, [true], "\(state): the screen stays awake without a gap")
    return (viewModel, running)
  }

  /// Delivers what the abandoned check or fetch was waiting for.
  private func deliverLateResults(to running: Task<Void, Never>?) async {
    for id in ports.pendingEvaluationIDs { ports.completeEvaluation(id: id, with: .permitted(nextPermit())) }
    for id in acquisition.pendingAcquisitionIDs { acquisition.completeAcquisition(id: id, with: fixture.artifact) }
    await running?.value
  }

  private func assertServing(
    _ viewModel: VenueSignedServingViewModel, _ state: Interrupted, newerPack isNewer: Bool = false, line: UInt = #line
  ) {
    let identity = isNewer ? newerPack().identity : fixture.identity
    XCTAssertEqual(ports.installedPermit?.identity, identity, "\(state)", line: line)
    XCTAssertEqual(lastCheckedIdentity, identity, "\(state)", line: line)
    XCTAssertTrue(ports.evaluationReplies.isEmpty, "\(state): a planned answer was not asked for", line: line)
    guard case .serving = viewModel.status else {
      return XCTFail("\(state): expected the broadcast to continue, got \(viewModel.status)", line: line)
    }
    XCTAssertEqual(ports.installedPermit?.stopAtUnixSeconds, now + 600, "\(state)", line: line)
    XCTAssertFalse(viewModel.isInterrupted, "\(state)", line: line)
    XCTAssertFalse(viewModel.isRechecking, "\(state)", line: line)
    XCTAssertTrue(renewal.isScheduled, "\(state): the fetch of a newer pack is planned again", line: line)
  }

  func testStopEndsEveryInterruptedState() async throws {
    for state in Interrupted.allCases {
      let timer = ScriptedIdleTimer()
      let (viewModel, running) = try await interrupt(state, idleTimer: timer)
      let queued = expiry.takeQueuedFire()
      let checks = evaluationCount

      viewModel.stop()
      XCTAssertFalse(viewModel.isInterrupted, "\(state)")
      XCTAssertFalse(timer.isIdleTimerDisabled, "\(state)")
      await deliverLateResults(to: running)
      await queued?()
      viewModel.sceneDidEnterBackground()
      await viewModel.sceneWillEnterForeground()
      await viewModel.systemClockDidChange()
      XCTAssertEqual(evaluationCount, checks, "\(state): a stopped broadcast is not checked again")
      XCTAssertFalse(expiry.isScheduled, "\(state)")
      XCTAssertNil(ports.installedPermit, "\(state)")
      XCTAssertEqual(viewModel.status, .idle, "\(state)")
    }
  }

  func testAnotherPackReplacesEveryInterruptedStateAndNeedsStart() async throws {
    for state in Interrupted.allCases {
      let timer = ScriptedIdleTimer()
      let (viewModel, running) = try await interrupt(state, idleTimer: timer)
      ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 900)))]
      ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
      await supply(viewModel)
      await deliverLateResults(to: running)
      guard case .ready = viewModel.status else { return XCTFail("\(state): got \(viewModel.status)") }
      XCTAssertNil(ports.installedPermit, "\(state)")
      XCTAssertFalse(viewModel.isInterrupted, "\(state)")
      XCTAssertFalse(timer.isIdleTimerDisabled, "\(state)")
    }
  }

  func testBackgroundPausesEveryInterruptedStateAndAReturnChecksAtOnce() async throws {
    for state in Interrupted.allCases {
      let timer = ScriptedIdleTimer()
      let (viewModel, running) = try await interrupt(state, idleTimer: timer)
      viewModel.sceneDidEnterBackground()
      XCTAssertFalse(viewModel.isInterrupted, "\(state)")
      XCTAssertFalse(expiry.isScheduled, "\(state)")
      XCTAssertFalse(timer.isIdleTimerDisabled, "\(state)")

      viewModel.setScreenActive(true)
      let needsPack = try scriptReturn(from: state)
      await viewModel.sceneWillEnterForeground()
      assertServing(viewModel, state, newerPack: needsPack)
      XCTAssertTrue(timer.isIdleTimerDisabled, "\(state)")

      let calls = ports.calls
      await deliverLateResults(to: running)
      assertServing(viewModel, state, newerPack: needsPack)
      XCTAssertEqual(ports.calls, calls, "\(state): the old check has no say any more")
    }
  }

  /// A pack that is over or outdated is refused again and fetched again.
  private func scriptReturn(from state: Interrupted) throws -> Bool {
    guard state == .fetching || state == .fetchingAfterCheck else {
      ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
      return false
    }
    acquisition.replies = [.artifact(fixture.artifact)]
    answerWithNewerPack()
    let refused = try rejection(state == .fetching ? .expired : .staleDefinition)
    ports.evaluationReplies.insert(.immediate(.blocked(refused)), at: 0)
    return true
  }

  func testAClockChangeChecksEveryInterruptedStateAgain() async throws {
    for state in Interrupted.allCases {
      let (viewModel, running) = try await interrupt(state, idleTimer: ScriptedIdleTimer())
      let needsPack = try scriptReturn(from: state)
      await viewModel.systemClockDidChange()
      if state == .checking {
        XCTAssertTrue(viewModel.isInterrupted)
        let old = try XCTUnwrap(ports.pendingEvaluationIDs.first)
        ports.completeEvaluation(id: old, with: .blocked(try rejection(.envelopeRejected)))
        await running?.value
      }
      assertServing(viewModel, state, newerPack: needsPack)

      let calls = ports.calls
      await deliverLateResults(to: running)
      XCTAssertEqual(ports.calls, calls, "\(state): the old fetch has no say any more")
      assertServing(viewModel, state, newerPack: needsPack)
    }
  }

  func testTheClockThatChangesDuringBothAnswersLeavesTheNextCheckPlanned() async throws {
    let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer())
    ports.evaluationReplies = [.deferred]
    await viewModel.systemClockDidChange()
    let recorded = ports.calls.count + 1
    ports.completeEvaluation(
      id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .blocked(try rejection(.registryUnavailable)))
    await ports.waitForCallCount(recorded)
    await viewModel.systemClockDidChange()
    ports.completeEvaluation(id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .permitted(nextPermit()))
    await running?.value
    XCTAssertNil(ports.installedPermit, "an answer for the old clock is not used")
    XCTAssertTrue(viewModel.isInterrupted)
    XCTAssertEqual(expiry.scheduledStopAt, now + 330)

    ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
    clockReading = .available(unixSeconds: now + 330)
    await expiry.fireAndWait()
    assertServing(viewModel, .waitingForRegistry)
  }

  func testAReturnThatNeverReachedTheBackgroundLeavesARunningCheckAlone() async throws {
    let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer())
    let calls = ports.calls
    await viewModel.sceneWillEnterForeground()
    XCTAssertEqual(ports.calls, calls)
    await deliverLateResults(to: running)
    assertServing(viewModel, .checking)
  }

  func testCheckAgainThatFailsKeepsWaitingAndTheStartedBroadcast() async throws {
    for state in [Interrupted.waitingForRegistry, .waitingForPermit] {
      let (viewModel, _) = try await interrupt(state, idleTimer: ScriptedIdleTimer())
      clockReading = .available(unixSeconds: now + 304)
      ports.evaluationReplies = [.immediate(.blocked(try rejection(.registryUnavailable)))]
      await viewModel.performPackAction()
      XCTAssertTrue(viewModel.isInterrupted, "\(state)")
      XCTAssertEqual(expiry.scheduledStopAt, now + 334, "\(state)")

      clockReading = .available(unixSeconds: now + 305)
      ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
      await viewModel.performPackAction()
      assertServing(viewModel, state)
    }
  }

  func testAFailedCheckAfterARefusalIsNotRepeated() async throws {
    for byClock in [false, true] {
      let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer())
      ports.completeEvaluation(
        id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .blocked(try rejection(.envelopeRejected)))
      await running?.value
      XCTAssertFalse(viewModel.isInterrupted)

      let unreachable = try rejection(.registryUnavailable)
      ports.evaluationReplies = [.immediate(.blocked(unreachable))]
      if byClock {
        await viewModel.systemClockDidChange()
      } else {
        viewModel.sceneDidEnterBackground()
        await viewModel.sceneWillEnterForeground()
      }
      XCTAssertEqual(viewModel.status, .blocked(unreachable))
      XCTAssertFalse(viewModel.isInterrupted, "the broadcast had ended")
      XCTAssertFalse(expiry.isScheduled)
    }
  }

  func testAPermitThatStartsLaterContinuesTheBroadcastByTimeOrByCheckAgain() async throws {
    for byHand in [false, true] {
      let (viewModel, _) = try await interrupt(.waitingForPermit, idleTimer: ScriptedIdleTimer())
      clockReading = .available(unixSeconds: now + 305)
      ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
      if byHand { await viewModel.performPackAction() } else { await expiry.fireAndWait() }
      assertServing(viewModel, .waitingForPermit)
    }
  }

  func testAFetchThatFailsEndsTheInterruption() async throws {
    let timer = ScriptedIdleTimer()
    let (viewModel, running) = try await interrupt(.fetching, idleTimer: timer)
    acquisition.failAcquisition(id: try XCTUnwrap(acquisition.pendingAcquisitionIDs.first), with: .timedOut)
    await running?.value
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertFalse(viewModel.isInterrupted)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertEqual(timer.writes, [true, false])
  }

  func testANewerPackContinuesTheBroadcastFromEveryFetch() async throws {
    for state in [Interrupted.fetching, .fetchingAfterCheck] {
      let timer = ScriptedIdleTimer()
      let (viewModel, running) = try await interrupt(state, idleTimer: timer)
      answerWithNewerPack()
      await deliverLateResults(to: running)
      assertServing(viewModel, state, newerPack: true)
      XCTAssertEqual(timer.writes, [true], "\(state)")
    }
  }

  func testAFailedCheckWithoutAClockIsRepeatedAfterThirtySeconds() async throws {
    let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer())
    clockReading = .unavailable
    ports.completeEvaluation(
      id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .blocked(try rejection(.registryUnavailable)))
    await running?.value
    XCTAssertTrue(viewModel.isInterrupted)
    XCTAssertTrue(expiry.isScheduled)
    XCTAssertEqual(try XCTUnwrap(expiry.scheduledStopAt) - XCTUnwrap(expiry.scheduledNow), 30)

    clockReading = .available(unixSeconds: now + 305)
    ports.evaluationReplies = [.immediate(.permitted(nextPermit()))]
    await expiry.fireAndWait()
    assertServing(viewModel, .checking)
  }

  func testAPackThatEndsDuringAFailedCheckIsReplacedByANewerOneOrEndsTheInterruption() async throws {
    for fetchFails in [false, true] {
      let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer(), packEndsAfter: 310)
      clockReading = .available(unixSeconds: now + 320)
      let fetches = acquisition.requestedSources.count
      acquisition.replies = [fetchFails ? .failure(.timedOut) : .artifact(fixture.artifact)]
      if !fetchFails { answerWithNewerPack() }
      ports.completeEvaluation(
        id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .blocked(try rejection(.registryUnavailable)))
      await running?.value
      XCTAssertEqual(acquisition.requestedSources.count, fetches + 1, "one fetch of a newer pack")
      if fetchFails {
        XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
        XCTAssertFalse(viewModel.isInterrupted)
        XCTAssertFalse(expiry.isScheduled)
      } else {
        assertServing(viewModel, .checking, newerPack: true)
      }
    }
  }

  func testAFetchThatRunsWhenThePermitEndsIsDroppedAndPlannedAgain() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.permitted(nextPermit()))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    acquisition.replies = [.deferred]
    let requested = acquisition.requestedSources.count + 1
    let fire = try XCTUnwrap(renewal.takeQueuedFire())
    let fetch = Task { await fire() }
    await acquisition.waitForAcquisitionCount(requested)

    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    assertServing(viewModel, .checking)
    XCTAssertFalse(viewModel.isRefreshing)
    let calls = ports.calls
    await deliverLateResults(to: fetch)
    XCTAssertEqual(ports.calls, calls)
    assertServing(viewModel, .checking)
  }

  func testClockRollbackResumesBroadcastAtTheFirstCompleteEnin() async throws {
    let waiting = try XCTUnwrap(VenueServingRejection(reason: .notStarted, recheckAtUnixSeconds: 1_800_000_000))
    let viewModel = await startBroadcast(then: [.immediate(.blocked(waiting)), .immediate(.permitted(fixture.permit()))])

    clockReading = .available(unixSeconds: 1_799_999_750)
    await viewModel.systemClockDidChange()
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.status, .blocked(waiting))
    XCTAssertTrue(viewModel.isInterrupted)
    XCTAssertEqual(expiry.scheduledStopAt, 1_800_000_000)

    clockReading = .available(unixSeconds: 1_800_000_000)
    await expiry.fireAndWait()
    XCTAssertEqual(ports.installedPermit?.startAtUnixSeconds, 1_800_000_000)
    XCTAssertFalse(viewModel.isInterrupted)
  }

  func testWaitingForTheFirstAnnouncementShowsWhyAndWhen() throws {
    let screen = try SharedOwnershipSource("Beid/Views/VenueSignedServingView.swift")
    let problem = try screen.declaration("var statusProblem:")
    XCTAssertTrue(problem.contains(
      "case .blocked(let rejection) where rejection.reason == .notStarted: " +
        #"return (title: "This event has not started yet.", message: message(for: rejection))"#
    ))
    let message = try screen.declaration("func message(for rejection: VenueServingRejection)")
    XCTAssertTrue(message.contains("venue.broadcast.starts-at"))
    XCTAssertTrue(message.contains("venue.broadcast.continues-at"))
  }

  func testRecheckTimerUsesTheSharedWait() throws {
    let source = try SharedOwnershipSource("Beid/Sensing/VenueSignedServingViewModel.swift")
    let timer = try source.declaration("func scheduleRecheckIfNeeded(")
    XCTAssertTrue(timer.contains("guard let wait = ExportedKotlinPackages.org.levarac.parallax.venue.venueRecheckWaitSeconds("))
    XCTAssertTrue(timer.contains("expiry.schedule(stopAtUnixSeconds: start + wait, now: start)"))
    XCTAssertFalse(source.code.contains("registryRecheckSeconds"))
    XCTAssertFalse(timer.contains("max("))
    XCTAssertFalse(timer.contains("min("))
  }

  func testAStartTimeThatPassesDuringTheCheckIsCheckedAgain() async throws {
    let (viewModel, running) = try await interrupt(.checking, idleTimer: ScriptedIdleTimer())
    let passed = try XCTUnwrap(VenueServingRejection(reason: .notStarted, recheckAtUnixSeconds: now + 299))
    ports.completeEvaluation(id: try XCTUnwrap(ports.pendingEvaluationIDs.first), with: .blocked(passed))
    await running?.value
    XCTAssertTrue(viewModel.isInterrupted)
    XCTAssertEqual(expiry.scheduledStopAt, now + 301)
  }

  /// The planned fetch is due at the moment a check begins.
  func testAFetchThatIsDueWhenACheckBeginsDoesNotRunBesideIt() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 45)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .deferred]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    XCTAssertEqual(renewal.scheduledStopAt, now, "control: the pack ends within a minute, so the fetch is due at once")
    let due = try XCTUnwrap(renewal.takeQueuedFire())
    let recorded = ports.calls.count + 2
    let check = Task { await viewModel.systemClockDidChange() }
    await ports.waitForCallCount(recorded)
    let fetches = acquisition.requestedSources.count

    await due()
    XCTAssertEqual(acquisition.requestedSources.count, fetches)
    XCTAssertFalse(viewModel.isRefreshing)
    viewModel.stop()
    await deliverLateResults(to: check)
  }

  func testACancelledTimerThatWasDueAtOnceDoesNotFire() async {
    let timer = VenueExpiryTimer()
    var fired = false
    timer.schedule(stopAtUnixSeconds: 10, now: 10) { fired = true }
    timer.cancel()
    for _ in 0..<10 { await Task.yield() }
    XCTAssertFalse(fired)
  }

  func testUnreachableRegistryBeforeStartPlansNoCheck() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.registryUnavailable)))]
    await supply(viewModel)
    XCTAssertFalse(viewModel.isInterrupted)
    XCTAssertFalse(expiry.isScheduled)
  }

  func testOrganizerReportsHopFromCheckedPermitAndClearsItOnStop() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    let relayed = VenueServingContractTestFactory.permit(
      identity: fixture.identity, container: fixture.container, displayName: "Relayed fixture",
      payloadDigestHex: "fixture", currentEnin: 6_000_000,
      startAtUnixSeconds: now, stopAtUnixSeconds: now + 300, relayHopCount: 1)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(relayed))]
    await supply(viewModel)
    XCTAssertEqual(viewModel.relayHopCount, 1)
    await viewModel.startBroadcasting()
    XCTAssertEqual(viewModel.relayHopCount, 1)
    viewModel.stop()
    XCTAssertNil(viewModel.relayHopCount)
  }

  func testUnavailableBatteryNeverBecomesAFabricatedPercentage() {
    XCTAssertNil(VenueSignedServingView.batteryPercent(for: -1))
    XCTAssertNil(VenueSignedServingView.batteryPercent(for: .nan))
    XCTAssertNil(VenueSignedServingView.batteryPercent(for: 1.1))
    XCTAssertEqual(VenueSignedServingView.batteryPercent(for: 0), 0)
    XCTAssertEqual(VenueSignedServingView.batteryPercent(for: 0.78), 78)
    XCTAssertEqual(VenueSignedServingView.batteryPercent(for: 1), 100)
  }

  private func renewalReceipt(until: Int64) -> VenueImportedBundle {
    VenueImportedBundle(identity: fixture.identity, publicArtifact: fixture.artifact,
                        broadcastUntilUnixSeconds: until)
  }

  func testManualUpdateLoadsValidatedNewPackWithoutClearingCurrentBroadcast() async throws {
    let viewModel = makeViewModel()
    let old = renewalReceipt(until: now + 300)
    let newIdentity = VenueArtifactIdentity(
      eventIdHex: fixture.identity.eventIdHex,
      definitionSequence: fixture.identity.definitionSequence,
      bundleDigestHex: String(repeating: fixture.identity.bundleDigestHex.hasPrefix("a") ? "b" : "a", count: 64)
    )
    let updated = VenueImportedBundle(
      identity: newIdentity, publicArtifact: fixture.artifact, broadcastUntilUnixSeconds: now + 900
    )
    ports.importReplies = [.immediate(.imported(old)), .immediate(.imported(updated))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    let installed = try XCTUnwrap(ports.installedPermit)
    let clears = ports.calls.filter { $0 == .clearing }.count
    acquisition.replies = [.artifact(fixture.artifact)]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await viewModel.performPackAction()

    XCTAssertEqual(acquisition.requestedSources.count, 2)
    XCTAssertEqual(ports.calls.filter { $0 == .clearing }.count, clears)
    XCTAssertTrue(ports.installedPermit === installed)
    XCTAssertEqual(viewModel.loadedIdentity, newIdentity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 900)
    XCTAssertFalse(viewModel.noNewerPack)
  }

  func testManualUpdateReportsSameDigestAndKeepsExistingPack() async throws {
    let viewModel = makeViewModel()
    let old = renewalReceipt(until: now + 300)
    let sameDigest = renewalReceipt(until: now + 900)
    ports.importReplies = [.immediate(.imported(old)), .immediate(.imported(sameDigest))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    let installed = try XCTUnwrap(ports.installedPermit)
    acquisition.replies = [.artifact(fixture.artifact)]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await viewModel.performPackAction()

    XCTAssertEqual(acquisition.requestedSources.count, 2)
    XCTAssertTrue(ports.installedPermit === installed)
    XCTAssertTrue(viewModel.noNewerPack)
    XCTAssertNil(viewModel.refreshFailure)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
  }

  func testManualUpdateFailureKeepsCurrentBroadcastUntilItsExpiry() async throws {
    let viewModel = makeViewModel()
    let old = renewalReceipt(until: now + 300)
    ports.importReplies = [.immediate(.imported(old))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    let installed = try XCTUnwrap(ports.installedPermit)
    let clears = ports.calls.filter { $0 == .clearing }.count
    acquisition.replies = [.failure(.transportFailure)]

    await viewModel.performPackAction()

    XCTAssertEqual(viewModel.refreshFailure, .acquisition(.transportFailure))
    XCTAssertEqual(ports.calls.filter { $0 == .clearing }.count, clears)
    XCTAssertTrue(ports.installedPermit === installed)
    XCTAssertEqual(expiry.scheduledStopAt, now + 300)
  }

  func testLeaseRefreshBeforeEndKeepsValidRadioAndExtendsChainedEnd() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))),
                           .immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    XCTAssertEqual(renewal.scheduledStopAt, now + 240)
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    acquisition.replies = [.artifact(fixture.artifact)]
    clockReading = .available(unixSeconds: now + 240)
    let clears = ports.calls.filter { $0 == .clearing }.count
    await renewal.fireAndWait()
    XCTAssertEqual(acquisition.requestedSources.count, 2)
    XCTAssertEqual(acquisition.requestedSources.last?.handoff, URL(string: "https://venue.example/handoff"))
    XCTAssertEqual(ports.calls.filter { $0 == .clearing }.count, clears)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 900)
    XCTAssertEqual(
      viewModel.status,
      .serving(displayName: VenueServingContractFixture.displayName, stopAtUnixSeconds: now + 300),
      "the visible serving deadline remains the currently permitted lease, not the receipt's chained end"
    )
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertNil(viewModel.refreshFailure)
  }

  func testFailedEarlyRefetchKeepsValidEnvelopeAndItsRealEnd() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    let installed = try XCTUnwrap(ports.installedPermit)
    XCTAssertEqual(expiry.scheduledStopAt, now + 300)
    // Installing bytes does not confirm radio success. Script the SDK's
    // request update explicitly; this still does not claim confirmed advertising.
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .advertisingRequested)))
    acquisition.replies = [.failure(.transportFailure)]
    clockReading = .available(unixSeconds: now + 240)
    await renewal.fireAndWait()
    XCTAssertEqual(viewModel.refreshFailure, .acquisition(.transportFailure))
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertTrue(ports.installedPermit === installed)
    XCTAssertEqual(expiry.scheduledStopAt, now + 300)
    XCTAssertEqual(viewModel.radio.state, .advertisingRequested)
  }

  func testFailedRefetchAtLastLeaseEndStopsBeforeAwaitingNetwork() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())),
                               .immediate(.blocked(try rejection(.expired)))]
    await supply(viewModel)
    acquisition.replies = [.deferred]
    clockReading = .available(unixSeconds: now + 300)
    let fire = try XCTUnwrap(expiry.takeQueuedFire())
    let task = Task { await fire() }
    await acquisition.waitForAcquisitionCount(2)
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.radio.state, .stopped)
    acquisition.failAcquisition(id: 1, with: .timedOut)
    await task.value
    XCTAssertEqual(viewModel.refreshFailure, .acquisition(.timedOut))
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit)
  }

  func testRefetchAtLeaseEndContinuesWithFreshlyVerifiedLease() async throws {
    let viewModel = makeViewModel()
    let identity = VenueArtifactIdentity(eventIdHex: fixture.identity.eventIdHex, definitionSequence: 2,
                                         bundleDigestHex: String(repeating: "bb", count: 32))
    let renewed = VenueImportedBundle(identity: identity, publicArtifact: fixture.artifact,
                                     broadcastUntilUnixSeconds: now + 900)
    let replacement = VenueServingContractTestFactory.permit(
      identity: identity, container: fixture.container, displayName: "Renewed event",
      payloadDigestHex: "renewed", currentEnin: 6_000_001,
      startAtUnixSeconds: now + 300, stopAtUnixSeconds: now + 600)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))),
                           .immediate(.imported(renewed))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.permitted(replacement))]
    await supply(viewModel)
    acquisition.replies = [.artifact(fixture.artifact)]
    ports.evaluationReplies = [.immediate(.permitted(replacement)), .immediate(.permitted(replacement))]
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertTrue(ports.installedPermit === replacement)
    XCTAssertEqual(viewModel.loadedIdentity, identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 900)
    XCTAssertEqual(
      viewModel.status,
      .serving(displayName: "Renewed event", stopAtUnixSeconds: now + 600),
      "the replacement permit, rather than its longer receipt chain, owns the serving deadline"
    )
    XCTAssertEqual(expiry.scheduledStopAt, now + 600)
  }

  /// beid#589: a failed scheduled refetch, the stop at the chain's end and a
  /// manual re-Supply from the same Bundle/Handoff pair that adopts the
  /// organizer's newer pack. The diagnostics hold the two failures and the
  /// stop, and recovery adds nothing.
  func testFailedRefreshStopsAtExpiryAndManualResupplyFromSamePairAdoptsNewerPack() async throws {
    let viewModel = makeViewModel()
    let identity = VenueArtifactIdentity(eventIdHex: fixture.identity.eventIdHex, definitionSequence: 2,
                                         bundleDigestHex: String(repeating: "bb", count: 32))
    let newer = VenueImportedBundle(identity: identity, publicArtifact: fixture.artifact,
                                   broadcastUntilUnixSeconds: now + 900)
    let replacement = VenueServingContractTestFactory.permit(
      identity: identity, container: fixture.container, displayName: "Republished event",
      payloadDigestHex: "republished", currentEnin: 6_000_001,
      startAtUnixSeconds: now + 300, stopAtUnixSeconds: now + 600)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)

    acquisition.replies = [.failure(.transportFailure)]
    await renewal.fireAndWait()
    XCTAssertEqual(viewModel.refreshFailure, .acquisition(.transportFailure))
    XCTAssertNotNil(ports.installedPermit, "a failed early refetch keeps the valid lease")

    acquisition.replies = [.failure(.timedOut)]
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit)

    ports.importReplies = [.immediate(.imported(newer))]
    ports.evaluationReplies = [.immediate(.permitted(replacement))]
    await supply(viewModel)
    XCTAssertTrue(ports.installedPermit === replacement)
    XCTAssertEqual(viewModel.status, .serving(displayName: "Republished event", stopAtUnixSeconds: now + 600))
    XCTAssertEqual(viewModel.loadedIdentity, identity)
    XCTAssertNil(viewModel.refreshFailure)
    XCTAssertEqual(Set(acquisition.requestedSources.map { $0.bundle.absoluteString }), ["https://venue.example/bundle"])
    XCTAssertEqual(Set(acquisition.requestedSources.map { $0.handoff?.absoluteString }), ["https://venue.example/handoff"])
    XCTAssertEqual(acquisition.requestedSources.count, 4)
    XCTAssertEqual(diagnostics.records, [
      .refreshFailed(trigger: .scheduled, stage: .acquisition, category: "transportFailure"),
      .stoppedAtExpiry(chainEnded: true, hasRefreshSource: true),
      .refreshFailed(trigger: .expiry, stage: .acquisition, category: "timedOut"),
    ])
  }

  /// A permit prepared but never started had nothing on the radio, so its
  /// deadline is not logged as a stop, and the next lease is still not
  /// installed without Start.
  func testPreparedPermitExpiringWithoutStartRecordsNoStop() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    guard case .ready = viewModel.status else { return XCTFail("a valid load waits for Start: \(viewModel.status)") }
    XCTAssertNil(ports.installedPermit)

    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit)
    XCTAssertTrue(installCalls.isEmpty, "nothing was ever installed")
    XCTAssertEqual(acquisition.requestedSources.count, 1, "the next lease is evaluated without a fetch")
    XCTAssertEqual(diagnostics.records, [])
  }

  /// The logged values are fixed names. A failure category is the raw value
  /// of a closed enum, never a message, URL or byte string.
  func testRefreshDiagnosticsUseOnlyFixedStageAndCategoryNames() {
    XCTAssertEqual(VenueRefreshFailure.noUpdateSource.diagnosticStage, .source)
    XCTAssertEqual(VenueRefreshFailure.noUpdateSource.diagnosticCategory, "noUpdateSource")
    XCTAssertEqual(VenueRefreshFailure.anotherEvent.diagnosticStage, .eventMatch)
    XCTAssertEqual(VenueRefreshFailure.anotherEvent.diagnosticCategory, "anotherEvent")
    for failure in VenueAcquisitionFailure.allCases {
      XCTAssertEqual(VenueRefreshFailure.acquisition(failure).diagnosticStage, .acquisition)
      XCTAssertEqual(VenueRefreshFailure.acquisition(failure).diagnosticCategory, failure.rawValue)
    }
    for failure in VenueImportFailure.allCases {
      XCTAssertEqual(VenueRefreshFailure.rejected(failure).diagnosticStage, .importing)
      XCTAssertEqual(VenueRefreshFailure.rejected(failure).diagnosticCategory, failure.rawValue)
    }
    for block in VenueServingBlock.allCases {
      XCTAssertEqual(VenueRefreshFailure.blocked(block).diagnosticStage, .evaluation)
      XCTAssertEqual(VenueRefreshFailure.blocked(block).diagnosticCategory, block.rawValue)
    }
    XCTAssertEqual(VenueRefreshStage.allCases.map(\.rawValue),
                   ["source", "acquisition", "import", "event_match", "evaluation"])
  }

  func testStoppedWorkflowCannotAcceptLateRefetchAndManualResupplyStillWorks() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))),
                           .immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    acquisition.replies = [.deferred]
    let fire = try XCTUnwrap(renewal.takeQueuedFire())
    let task = Task { await fire() }
    await acquisition.waitForAcquisitionCount(2)
    viewModel.stop()
    acquisition.completeAcquisition(id: 1, with: fixture.artifact)
    await task.value
    XCTAssertEqual(viewModel.status, .idle)
    XCTAssertNil(ports.installedPermit)
    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertNil(viewModel.refreshFailure)
  }

  func testRefetchRejectsAnotherEventWithoutReplacingValidLoadedPack() async throws {
    let viewModel = makeViewModel()
    let otherIdentity = VenueArtifactIdentity(eventIdHex: String(repeating: "ab", count: 32),
                                              definitionSequence: 1, bundleDigestHex: "other")
    let other = VenueImportedBundle(identity: otherIdentity, publicArtifact: fixture.artifact,
                                    broadcastUntilUnixSeconds: now + 900)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))), .immediate(.imported(other))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    acquisition.replies = [.artifact(fixture.artifact)]
    await renewal.fireAndWait()
    XCTAssertEqual(viewModel.refreshFailure, .anotherEvent)
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertEqual(installCalls.count, 1)
  }

  func testFailedReplacementSignatureRetainsValidCurrentEnvelopeUntilItsEnd() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))), .immediate(.rejected(.definitionRejected))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    acquisition.replies = [.artifact(fixture.artifact)]
    await renewal.fireAndWait()
    XCTAssertEqual(viewModel.refreshFailure, .rejected(.definitionRejected))
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertNotNil(ports.installedPermit)
  }

  func testReplacementWithoutCurrentEnvelopeCannotAdvertiseAGapAsContinuousCoverage() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))),
                           .immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())),
                               .immediate(.blocked(try rejection(.noCurrentEnvelope)))]
    await supply(viewModel)
    acquisition.replies = [.artifact(fixture.artifact)]
    await renewal.fireAndWait()
    XCTAssertEqual(viewModel.refreshFailure, .blocked(.noCurrentEnvelope))
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertNotNil(ports.installedPermit)
  }

  func testZeroCurrentEnvelopesStopsAndLeavesNoExpiryLoop() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())),
                               .immediate(.blocked(try rejection(.noCurrentEnvelope)))]
    await supply(viewModel)
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.noCurrentEnvelope)))
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.radio.state, .stopped)
    XCTAssertFalse(expiry.isScheduled)
  }

  func testManualResupplyAfterRefreshFailureRequiresConfirmationAgain() async throws {
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))),
                           .immediate(.imported(renewalReceipt(until: now + 900)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    acquisition.replies = [.failure(.transportFailure)]
    await renewal.fireAndWait()
    XCTAssertNotNil(viewModel.refreshFailure)
    await supply(viewModel)
    XCTAssertNil(viewModel.refreshFailure)
    guard case .ready = viewModel.status else { return XCTFail("manual replacement requires Start again") }
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(installCalls.count, 1)
    await viewModel.startBroadcasting()
    XCTAssertEqual(installCalls.count, 2)
  }

  func testStoredRefreshSourceRoundTripsAndOldRecordsStillDecode() throws {
    let source = VenueRefreshSource.paired(bundle: URL(string: "https://venue.example/bundle")!,
                                           handoff: URL(string: "https://venue.example/handoff")!)
    let record = VenuePublicArtifactRecord(bundleBytes: fixture.artifact.bundleBytes,
      handoffBytes: fixture.artifact.handoffBytes, sourceDescription: "venue.example", storedAt: Date(), refreshSource: source)
    let bytes = try JSONEncoder().encode(record)
    XCTAssertEqual(try JSONDecoder().decode(VenuePublicArtifactRecord.self, from: bytes).refreshSource, source)
    var legacy = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
    legacy.removeValue(forKey: "refreshSource")
    let restored = try JSONDecoder().decode(VenuePublicArtifactRecord.self, from: JSONSerialization.data(withJSONObject: legacy))
    XCTAssertNil(restored.refreshSource)
    XCTAssertEqual(restored.artifact, fixture.artifact)
  }

  func testRestoredPersistedPairedSourceRenewsAtLastLeaseEnd() async throws {
    let fileURL = FileManager.default.temporaryDirectory.appendingPathComponent("venue-renewal-\(UUID().uuidString).json")
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let source = VenueRefreshSource.paired(bundle: URL(string: "https://persisted.example/new-bundle")!,
                                          handoff: URL(string: "https://persisted.example/new-handoff")!)
    let record = VenuePublicArtifactRecord(bundleBytes: fixture.artifact.bundleBytes,
      handoffBytes: fixture.artifact.handoffBytes, sourceDescription: "persisted.example", storedAt: Date(), refreshSource: source)
    let writer = VenuePublicArtifactStore(fileURL: fileURL)
    writer.store(record)
    XCTAssertNil(writer.persistenceWriteFailure)
    store = VenuePublicArtifactStore(fileURL: fileURL)
    XCTAssertEqual(store.record, record, "restore must read a new store instance from disk")
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    let identity = VenueArtifactIdentity(eventIdHex: fixture.identity.eventIdHex, definitionSequence: 2,
                                         bundleDigestHex: String(repeating: "bb", count: 32))
    let renewed = VenueImportedBundle(identity: identity, publicArtifact: replacementArtifact,
                                     broadcastUntilUnixSeconds: now + 900)
    let replacement = VenueServingContractTestFactory.permit(
      identity: identity, container: fixture.container, displayName: "Restored source renewal",
      payloadDigestHex: "renewed", currentEnin: 6_000_001,
      startAtUnixSeconds: now + 300, stopAtUnixSeconds: now + 600)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300))), .immediate(.imported(renewed))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())),
                               .immediate(.permitted(replacement)), .immediate(.permitted(replacement))]
    await viewModel.restoreFromStorage()
    XCTAssertTrue(acquisition.requestedSources.isEmpty)
    XCTAssertTrue(installCalls.isEmpty, "a restored pack still requires explicit Start")
    await viewModel.startBroadcasting()
    acquisition.replies = [.artifact(replacementArtifact)]
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertEqual(acquisition.requestedSources.count, 1)
    XCTAssertEqual(acquisition.requestedSources.first?.bundle, URL(string: "https://persisted.example/new-bundle"))
    XCTAssertEqual(acquisition.requestedSources.first?.handoff, URL(string: "https://persisted.example/new-handoff"))
    XCTAssertEqual(viewModel.loadedIdentity, identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 900)
    XCTAssertEqual(
      viewModel.status,
      .serving(displayName: "Restored source renewal", stopAtUnixSeconds: now + 600)
    )
    XCTAssertTrue(ports.installedPermit === replacement)
    XCTAssertEqual(expiry.scheduledStopAt, now + 600)
    XCTAssertNil(viewModel.refreshFailure)
    XCTAssertEqual(store.record?.artifact, replacementArtifact)
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: fileURL).record?.refreshSource, source)
    viewModel.stop()
  }

  func testStoppedWorkflowDiscardsDeferredRenewalImport() async throws {
    try await assertLateRenewalIsDiscarded(at: .importing, background: false)
  }

  func testStoppedWorkflowDiscardsDeferredRenewalEvaluation() async throws {
    try await assertLateRenewalIsDiscarded(at: .evaluating, background: false)
  }

  func testBackgroundedWorkflowDiscardsDeferredRenewalImport() async throws {
    for foregroundBeforeResult in [false, true] {
      try await assertLateRenewalIsDiscarded(at: .importing, background: true, foregroundBeforeResult: foregroundBeforeResult)
    }
  }

  func testBackgroundedWorkflowDiscardsDeferredRenewalEvaluation() async throws {
    for foregroundBeforeResult in [false, true] {
      try await assertLateRenewalIsDiscarded(at: .evaluating, background: true, foregroundBeforeResult: foregroundBeforeResult)
    }
  }

  func testForegroundAfterLateRenewalImportReevaluatesOriginalPermit() async throws {
    try await assertForegroundAfterLateRenewalIsReevaluated(at: .importing)
  }

  func testForegroundAfterLateRenewalEvaluationReevaluatesOriginalPermit() async throws {
    try await assertForegroundAfterLateRenewalIsReevaluated(at: .evaluating)
  }

  private func assertForegroundAfterLateRenewalIsReevaluated(at stage: RenewalPendingStage) async throws {
    resetOwnershipHarness()
    let fileURL = temporaryStoreURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }
    store = VenuePublicArtifactStore(fileURL: fileURL)

    let viewModel = makeViewModel(requiresStartConfirmation: true)
    let currentPermit = fixture.permit()
    let renewedIdentity = VenueArtifactIdentity(
      eventIdHex: fixture.identity.eventIdHex,
      definitionSequence: fixture.identity.definitionSequence,
      bundleDigestHex: String(repeating: "c", count: 64)
    )
    let latePermit = VenueServingContractTestFactory.permit(
      identity: renewedIdentity, container: fixture.container, displayName: "Late renewal",
      payloadDigestHex: "late", currentEnin: 6_000_001,
      startAtUnixSeconds: now, stopAtUnixSeconds: now + 1_200)
    let renewed = VenueImportedBundle(
      identity: renewedIdentity, publicArtifact: replacementArtifact,
      broadcastUntilUnixSeconds: now + 1_500
    )

    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300)))]
    ports.evaluationReplies = [.immediate(.permitted(currentPermit))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    XCTAssertTrue(ports.installedPermit === currentPermit)
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
    XCTAssertEqual(viewModel.status, .serving(displayName: currentPermit.displayName,
                                               stopAtUnixSeconds: currentPermit.stopAtUnixSeconds))

    let stored = try XCTUnwrap(VenuePublicArtifactStore(fileURL: fileURL).record)
    let bundleSource = URL(string: "https://venue.example/bundle")!
    let handoffSource = URL(string: "https://venue.example/handoff")!
    XCTAssertEqual(stored.artifact, fixture.artifact)
    XCTAssertEqual(stored.refreshSource, .paired(bundle: bundleSource, handoff: handoffSource))

    acquisition.replies = [.artifact(replacementArtifact)]
    ports.importReplies = stage == .importing
      ? [.deferred]
      : [.immediate(.imported(renewed))]
    ports.evaluationReplies = [.deferred]
    clockReading = .available(unixSeconds: now + 240)
    let callCount = ports.calls.count
    let fire = try XCTUnwrap(renewal.takeQueuedFire())
    let renewalTask = Task { await fire() }
    await ports.waitForCallCount(callCount + (stage == .importing ? 1 : 2))
    let pendingID = try XCTUnwrap(stage == .importing
      ? ports.pendingImportIDs.first
      : ports.pendingEvaluationIDs.first)

    viewModel.sceneDidEnterBackground()
    XCTAssertEqual(viewModel.status, .idle)
    XCTAssertEqual(viewModel.radio.state, .stopped)
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)

    let callsBeforeLateResult = ports.calls
    if stage == .importing {
      XCTAssertTrue(ports.completeImport(id: pendingID, with: .imported(renewed)))
    } else {
      XCTAssertTrue(ports.completeEvaluation(id: pendingID, with: .permitted(latePermit)))
    }
    await renewalTask.value

    XCTAssertEqual(ports.calls, callsBeforeLateResult,
                   "the late result must not evaluate, install, or clear after cancellation")
    XCTAssertEqual(viewModel.status, .idle, "the late result must not authorize broadcasting")
    XCTAssertEqual(viewModel.radio.state, .stopped)
    XCTAssertNil(ports.installedPermit, "the renewal permit must not be installed in the background")
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: fileURL).record, stored,
                   "late renewal must preserve the durable artifact and paired refresh source")

    let callsBeforeForeground = ports.calls.count
    let previousRequestIDs = ports.calls.compactMap { call -> Int? in
      switch call {
      case .importing(let id, _, _), .evaluating(let id, _, _): return id
      case .installing, .clearing: return nil
      }
    }
    let expectedForegroundEvaluationID = try XCTUnwrap(previousRequestIDs.last) + 1
    let foregroundPermit = fixture.permit()
    ports.evaluationReplies = [.immediate(.permitted(foregroundPermit))]
    await viewModel.sceneWillEnterForeground()

    XCTAssertEqual(
      Array(ports.calls.dropFirst(callsBeforeForeground)),
      [
        .clearing,
        .evaluating(id: expectedForegroundEvaluationID, identity: fixture.identity,
                    clock: .available(unixSeconds: now + 240)),
        .installing(container: foregroundPermit.container,
                    stopAtUnixSeconds: foregroundPermit.stopAtUnixSeconds),
      ],
      "foreground return must evaluate the original selection before installing its current permit"
    )
    XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 300)
    XCTAssertEqual(viewModel.status, .serving(displayName: foregroundPermit.displayName,
                                               stopAtUnixSeconds: foregroundPermit.stopAtUnixSeconds))
    XCTAssertEqual(foregroundPermit.identity, currentPermit.identity)
    XCTAssertEqual(foregroundPermit.stopAtUnixSeconds, currentPermit.stopAtUnixSeconds)
    XCTAssertFalse(foregroundPermit === currentPermit,
                   "foreground must authorize a newly returned permit, not the old object")
    XCTAssertTrue(ports.installedPermit === foregroundPermit,
                  "only the fresh permit for the original identity may authorize broadcasting")
    XCTAssertEqual(expiry.scheduledStopAt, foregroundPermit.stopAtUnixSeconds)
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: fileURL).record, stored)
    viewModel.stop()
  }

  private enum RenewalPendingStage { case importing, evaluating }

  private func assertLateRenewalIsDiscarded(
    at stage: RenewalPendingStage, background: Bool, foregroundBeforeResult: Bool = false
  ) async throws {
    resetOwnershipHarness()
    renewal = FakeVenueExpiryScheduler()
    let viewModel = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 300)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(viewModel)
    await viewModel.startBroadcasting()
    XCTAssertNotNil(ports.installedPermit)
    let stored = try XCTUnwrap(store.record)
    let identity = VenueArtifactIdentity(eventIdHex: fixture.identity.eventIdHex, definitionSequence: 2,
                                         bundleDigestHex: String(repeating: "bb", count: 32))
    let renewed = VenueImportedBundle(identity: identity, publicArtifact: replacementArtifact,
                                     broadcastUntilUnixSeconds: now + 900)
    let replacement = VenueServingContractTestFactory.permit(
      identity: identity, container: fixture.container, displayName: "Late renewal",
      payloadDigestHex: "late", currentEnin: 6_000_000,
      startAtUnixSeconds: now, stopAtUnixSeconds: now + 600)
    acquisition.replies = [.artifact(replacementArtifact)]
    ports.importReplies = stage == .importing ? [.deferred] : [.immediate(.imported(renewed))]
    ports.evaluationReplies = [.deferred]
    clockReading = .available(unixSeconds: now + 240)
    let callCount = ports.calls.count
    let fire = try XCTUnwrap(renewal.takeQueuedFire())
    let task = Task { await fire() }
    await ports.waitForCallCount(callCount + (stage == .importing ? 1 : 2))
    let pendingID = try XCTUnwrap(stage == .importing ? ports.pendingImportIDs.first : ports.pendingEvaluationIDs.first)
    if background { viewModel.sceneDidEnterBackground() }
    else { viewModel.stop() }
    XCTAssertEqual(viewModel.status, .idle)
    XCTAssertEqual(viewModel.radio.state, .stopped)
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertFalse(renewal.isScheduled)
    XCTAssertFalse(viewModel.isRefreshing)
    XCTAssertEqual(viewModel.loadedIdentity, background ? fixture.identity : nil)
    if foregroundBeforeResult {
      // A new foreground evaluation may resume the old checked selection;
      // the cancelled renewal must not replace it even when eligible again.
      ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
      await viewModel.sceneWillEnterForeground()
      XCTAssertEqual(viewModel.loadedIdentity, fixture.identity)
      XCTAssertEqual(ports.installedPermit?.identity, fixture.identity)
    }
    let callsBeforeResult = ports.calls.count
    let statusBeforeResult = viewModel.status
    let permitBeforeResult = ports.installedPermit
    let expiryBeforeResult = expiry.isScheduled
    let renewalBeforeResult = renewal.isScheduled
    // Keep a valid reply available so an incorrect late import cannot hide
    // behind an unrelated unscripted-evaluation failure.
    ports.evaluationReplies = [.immediate(.permitted(replacement))]
    if stage == .importing {
      XCTAssertTrue(ports.completeImport(id: pendingID, with: .imported(renewed)))
    } else {
      XCTAssertTrue(ports.completeEvaluation(id: pendingID, with: .permitted(replacement)))
    }
    await task.value
    XCTAssertEqual(ports.calls.count, callsBeforeResult, "late renewal must not evaluate or install")
    XCTAssertEqual(viewModel.status, statusBeforeResult)
    XCTAssertTrue(ports.installedPermit === permitBeforeResult)
    XCTAssertEqual(viewModel.loadedIdentity, background ? fixture.identity : nil)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, background ? now + 300 : nil)
    XCTAssertEqual(store.record, stored, "late renewal must not persist its replacement")
    XCTAssertEqual(expiry.isScheduled, expiryBeforeResult)
    XCTAssertEqual(renewal.isScheduled, renewalBeforeResult)
    XCTAssertFalse(viewModel.isRefreshing)
    XCTAssertNil(viewModel.refreshFailure)
    viewModel.stop()
  }

  func testLeaseSwitchRefetchesWhenRegistryHasReplacedLoadedDefinition() async throws {
    let viewModel = makeViewModel()
    let replacement = VenueServingContractTestFactory.permit(
      identity: fixture.identity, container: fixture.container, displayName: "Updated event",
      payloadDigestHex: "updated", currentEnin: 6_000_001,
      startAtUnixSeconds: now + 300, stopAtUnixSeconds: now + 600)
    ports.importReplies = [.immediate(.imported(renewalReceipt(until: now + 900))),
                           .immediate(.imported(renewalReceipt(until: now + 1_200)))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())),
      .immediate(.blocked(try rejection(.staleDefinition))),
      .immediate(.permitted(replacement)), .immediate(.permitted(replacement))]
    await supply(viewModel)
    acquisition.replies = [.artifact(fixture.artifact)]
    clockReading = .available(unixSeconds: now + 300)
    await expiry.fireAndWait()
    XCTAssertEqual(acquisition.requestedSources.count, 2)
    XCTAssertTrue(ports.installedPermit === replacement)
    XCTAssertEqual(viewModel.broadcastUntilUnixSeconds, now + 1_200)
  }

  // MARK: - Scenario 1 — every import rejection

  func testEveryImportRejectionIsSurfacedAndNothingIsInstalled() async throws {
    for failure in VenueImportFailure.allCases {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      let viewModel = makeViewModel()
      ports.importReplies = [.immediate(.rejected(failure))]

      await supply(viewModel)

      XCTAssertEqual(viewModel.status, .importRejected(failure))
      XCTAssertTrue(installCalls.isEmpty, "a rejected import must never install: \(failure)")
      XCTAssertNil(ports.installedPermit)
    }
  }

  // MARK: - Scenario 2 — identity imported but not evaluated

  func testImportedIdentityAloneNeverInstallsOrClaimsReady() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.deferred]

    acquisition.replies = [.artifact(fixture.artifact)]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/bundle")!,
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )
    }
    // Import recorded, then evaluation recorded and left hanging.
    await ports.waitForCallCount(3)

    // Identity is verified and evaluation is outstanding. Nothing may be on
    // the air, and nothing may present a name — a receipt has none.
    XCTAssertEqual(viewModel.status, .evaluating(fixture.identity))
    XCTAssertTrue(installCalls.isEmpty)
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.radio.state, .stopped)

    task.cancel()
    ports.completeEvaluation(id: 1, with: .blocked(try rejection(.noCurrentEnvelope)))
    _ = await task.value
  }

  // MARK: - Scenario 3 — a delayed result belonging to a superseded request

  func testDelayedImportCompletingAfterANewerRequestNeverInstalls() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.deferred, .immediate(.rejected(.definitionRejected))]

    acquisition.replies = [.artifact(fixture.artifact), .artifact(fixture.artifact)]
    let first = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/one")!,
        handoffSource: URL(string: "https://venue.example/one-handoff")!,
        sourceDescription: "one"
      )
    }
    await ports.waitForCallCount(2)

    // A newer request supersedes the first while it is still in flight.
    await viewModel.supply(
      bundleSource: URL(string: "https://venue.example/two")!,
      handoffSource: URL(string: "https://venue.example/two-handoff")!,
      sourceDescription: "two"
    )
    XCTAssertEqual(viewModel.status, .importRejected(.definitionRejected))

    // The superseded completion arrives late, carrying a valid permit-worthy
    // import. It must be discarded rather than installed.
    ports.completeImport(id: 0, with: .imported(fixture.imported()))
    _ = await first.value

    XCTAssertEqual(viewModel.status, .importRejected(.definitionRejected))
    XCTAssertTrue(installCalls.isEmpty)
  }

  // MARK: - Scenario 4 — every serving rejection

  func testEveryServingRejectionIsSurfacedAndNothingIsInstalled() async throws {
    for reason in VenueServingBlock.allCases {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      let viewModel = makeViewModel()
      let blocked = try rejection(reason)
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.blocked(blocked))]

      await supply(viewModel)

      XCTAssertEqual(viewModel.status, .blocked(blocked))
      XCTAssertTrue(installCalls.isEmpty, "a blocked evaluation must never install: \(reason)")
      if reason == .notStarted {
        // beid#530: `.notStarted` is the one rejection that names its own
        // wake-up instant, and it must arm a timer for it -- otherwise a
        // device holding a not-yet-started pack never re-evaluates on its
        // own once blocked.
        XCTAssertEqual(
          expiry.scheduledStopAt, blocked.recheckAtUnixSeconds,
          "notStarted must arm its own recheck: \(reason)"
        )
        XCTAssertEqual(expiry.scheduledNow, now)
      } else {
        XCTAssertFalse(expiry.isScheduled, "a blocked evaluation must not arm a deadline: \(reason)")
      }
    }
  }

  // MARK: - beid#530 — expired permit during evaluation, and notStarted's recheck

  /// Proves the need for the `now < permit.stopAtUnixSeconds` guard in
  /// `install(_:imported:generation:)` (beid#530) by reverting that method to
  /// its pre-fix body against this exact test; see the PR body for the
  /// captured RED output.
  func testPermitThatExpiredDuringEvaluationIsNeverInstalled() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.deferred, .immediate(.blocked(try rejection(.expired)))]

    acquisition.replies = [.artifact(fixture.artifact)]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/bundle")!,
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )
    }
    // supply()'s own invalidate() clears first, then import, then the first
    // (deferred) evaluation is recorded -- three calls, not two.
    await ports.waitForCallCount(3)

    // The clock advances to exactly the permit's exclusive deadline while
    // evaluation is still outstanding, so the permit is stale the instant
    // its result arrives.
    clockReading = .available(unixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds)
    // Request id 1, not 0: importBundle's own (immediate) call already
    // consumed id 0 from the ports' shared counter, exactly as
    // testImportedIdentityAloneNeverInstallsOrClaimsReady's completeEvaluation(id: 1, ...)
    // already establishes above.
    ports.completeEvaluation(id: 1, with: .permitted(fixture.permit()))
    await task.value

    XCTAssertTrue(
      installCalls.isEmpty,
      "a permit that expired during evaluation must never reach installAndStart"
    )
    XCTAssertNil(ports.installedPermit)
    // install() re-ran evaluate with the fresh clock reading rather than
    // installing, and the second scripted reply is what that re-run consumed.
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
  }

  func testPermitThatExpiresDuringInstallIsClearedBeforeServing() async throws {
    var clockReads = 0
    let viewModel = makeViewModel(clock: {
      clockReads += 1
      return .available(unixSeconds: clockReads <= 2
        ? VenueServingContractFixture.exclusiveStopUnixSeconds - 1
        : VenueServingContractFixture.exclusiveStopUnixSeconds)
    })
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    XCTAssertGreaterThanOrEqual(clockReads, 3)
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
  }

  func testExpiryTimerUsesThePostInstallClockReading() async throws {
    var clockReads = 0
    let postInstallNow = VenueServingContractFixture.exclusiveStopUnixSeconds - 1
    let viewModel = makeViewModel(clock: {
      clockReads += 1
      return .available(unixSeconds: clockReads <= 2
        ? postInstallNow - 1
        : postInstallNow)
    })
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    XCTAssertEqual(viewModel.status, .serving(
      displayName: VenueServingContractFixture.displayName,
      stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
    ))
    XCTAssertEqual(expiry.scheduledNow, postInstallNow)
  }

  // MARK: - An asynchronous radio failure after a successful install

  private var clearCalls: [ScriptedVenuePorts.Call] {
    ports.calls.filter {
      if case .clearing = $0 { return true }
      return false
    }
  }

  func testOnlyTheCurrentRadioFailureEndsAReinstalledPermit() async throws {
    let model = makeViewModel()
    let permit = fixture.permit()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(permit)), .immediate(.permitted(permit))]
    await supply(model)
    XCTAssertTrue(ports.installedPermit === permit)
    let previous = try XCTUnwrap(ports.onState)

    // The same permit can be installed twice, with two different radios.
    await model.refresh()
    XCTAssertEqual(installCalls.count, 2)
    let current = try XCTUnwrap(ports.onState)
    let failure = try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .advertiseFailed))
    let clears = clearCalls.count
    previous(failure)
    guard case .serving = model.status else { return XCTFail("The replacement must keep serving") }
    XCTAssertNotEqual(model.radio.state, .failed)
    XCTAssertTrue(ports.installedPermit === permit)
    XCTAssertTrue(expiry.isScheduled)
    XCTAssertEqual(clearCalls.count, clears)

    current(failure)
    XCTAssertEqual(model.status, .radioRefused(.advertiseFailed))
    XCTAssertEqual(model.radio, failure)
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertEqual(clearCalls.count, clears + 1)
  }

  func testLateRadioFailurePreservesStopAndVerificationRefusal() async throws {
    let model = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported())), .immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit())), .immediate(.blocked(try rejection(.expired)))]
    await supply(model)
    XCTAssertNotNil(ports.installedPermit)
    let previous = try XCTUnwrap(ports.onState)
    let failure = try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .advertiseFailed))

    model.stop()
    previous(failure)
    XCTAssertEqual(model.status, .idle)
    await supply(model)
    previous(failure)
    XCTAssertEqual(model.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
  }

  /// A radio that dies AFTER a successful install must stop the serving
  /// state, not leave the screen claiming to serve.
  ///
  /// The constructor's `onState` handler used to be one statement --
  /// `self?.radio = update` -- which never looked at `update.state`. So an
  /// asynchronous `bluetoothUnavailable`/`advertiseFailed`/`gattServiceFailed`
  /// left `status` on `.serving`, the expiry timer armed and the container
  /// installed, while nothing was on the air.
  ///
  /// That display is a safety control, not a convenience: beid#531 was decided
  /// to ship WITHOUT an operator confirmation gate on the basis that the
  /// operator can see what is being broadcast. A control that can report
  /// serving while the radio is dead is not one.
  ///
  /// Reverting the handler to that single statement turns this RED; see the PR
  /// body for the captured output.
  func testAsynchronousRadioFailureAfterInstallStopsServingRatherThanClaimingIt() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    // Precondition. Without it every assertion below could pass simply
    // because nothing ever reached the radio.
    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      )
    )
    XCTAssertTrue(expiry.isScheduled)
    XCTAssertNotNil(ports.installedPermit)
    let clearsBeforeFailure = clearCalls.count

    // The radio dies with no request in flight and nothing thrown: just an
    // SDK callback arriving on a view model that believes it is serving.
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .advertiseFailed)))

    XCTAssertEqual(viewModel.status, .radioRefused(.advertiseFailed))
    XCTAssertEqual(viewModel.radio, VenueRadioUpdate(state: .failed, failure: .advertiseFailed))
    // Asserting the status alone would pass while the deadline stayed armed
    // and the container stayed live, which is most of the defect.
    XCTAssertFalse(expiry.isScheduled, "a dead radio must not leave the permit's deadline armed")
    XCTAssertGreaterThan(
      clearCalls.count, clearsBeforeFailure,
      "the container must be cleared, not left installed under a failed radio"
    )
    XCTAssertNil(ports.installedPermit)

    // A radio failure is not an operator stop. A later foreground return must
    // still be able to retry, so `wantsServing` has to survive this.
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]
    await viewModel.sceneWillEnterForeground()
    XCTAssertEqual(
      viewModel.status, .blocked(try rejection(.expired)),
      "a radio failure must not be sticky like an explicit stop: the operator can still retry"
    )
  }

  /// A radio failure arriving SYNCHRONOUSLY, from inside `installAndStart`,
  /// must take the failure path rather than being stepped over.
  ///
  /// This is the ordinary Bluetooth-off path, not a corner. `installAndStart`
  /// returns normally when the radio is unavailable — `startAdvertise()`
  /// cannot throw and the envelope configuration validates structure only —
  /// while `startAdvertiseInternal` reports the constraint inline, with no
  /// dispatch. So the handler runs while `install` is still between its call
  /// and its `status = .serving`.
  ///
  /// The first version of this fix guarded on `case .serving`, which is not
  /// yet true at that instant, so the failure was dropped and `.serving` was
  /// then set anyway. Worse, it worked on the FIRST failure and not on any
  /// retry: `peripheralManagerDidUpdateState` emits nothing when state settles
  /// to `.poweredOff` with nothing advertising, so the first advertise sees
  /// `.unknown` and produces no constraint (the asynchronous path, which the
  /// earlier fix handled), while every advertise after that produces the
  /// synchronous one.
  ///
  /// Reverting `install` and `handleRadioUpdate` to that previous version —
  /// no `isInstalling`/`pendingInstallFailure`, `guard case .serving` alone —
  /// turns this RED; see the PR body for the captured output.
  func testRadioFailureArrivingDuringInstallIsNotSteppedOverBySettingServing() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    ports.nextSynchronousStateDuringInstall =
      try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable))

    await supply(viewModel)

    XCTAssertEqual(viewModel.status, .radioRefused(.bluetoothUnavailable))
    XCTAssertEqual(viewModel.radio, VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable))
    // The same four faces the asynchronous test asserts. Status alone would
    // pass while the deadline stayed armed and the container stayed live.
    XCTAssertFalse(expiry.isScheduled, "a radio that failed during install must not leave a deadline armed")
    XCTAssertNil(ports.installedPermit)
    let installIndex = try XCTUnwrap(
      ports.calls.firstIndex {
        if case .installing = $0 { return true }
        return false
      }
    )
    XCTAssertTrue(
      ports.calls[installIndex...].contains {
        if case .clearing = $0 { return true }
        return false
      },
      "the container must be cleared AFTER the install that failed, not left live"
    )
  }

  /// A `.failed` update arriving when nothing is being served is recorded on
  /// `radio` but must not rewrite `status`.
  ///
  /// The handler is long-lived and fires outside any request, so a late
  /// failure can arrive after an operator stop or onto a blocked screen.
  /// Letting it overwrite `status` there would replace a verification verdict,
  /// or a deliberate idle state, with a stale effect failure.
  func testRadioFailureArrivingWhileNothingIsServingLeavesTheStatusAlone() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]

    await supply(viewModel)
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))

    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable)))

    XCTAssertEqual(
      viewModel.status, .blocked(try rejection(.expired)),
      "a radio failure must not overwrite a verification verdict the verifier actually issued"
    )
    // The radio's own state is still reported: it is a fact about the radio.
    XCTAssertEqual(viewModel.radio, VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable))
  }

  // MARK: - A failed replacement fetch must not resume the replaced event

  private var importCalls: [ScriptedVenuePorts.Call] {
    ports.calls.filter {
      if case .importing = $0 { return true }
      return false
    }
  }

  /// After the operator points at a new source and the fetch fails, the device
  /// must do NOTHING on its own — not quietly resume the event they were
  /// replacing.
  ///
  /// `supply` sets `wantsServing = true` and `receipt = nil` before acquiring.
  /// Its catch branches reported the failure but left the intent standing, and
  /// the store still held the OLD bundle. So the next foreground return passed
  /// its `wantsServing` guard, `refresh` found no receipt and fell through to
  /// `restoreFromStorage`, and the previous event went back on the air. The
  /// operator's last visible signal was an error; the device's next autonomous
  /// act was to broadcast the thing that error was about.
  ///
  /// The replies scripted below are deliberately the ones that SUCCEED. Under
  /// the previous version this test does not fail on an unscripted call — it
  /// fails by actually installing and serving the replaced event, which is the
  /// harm stated as output.
  ///
  /// Reverting the two catch branches in `supply` to their previous bodies
  /// turns this RED; see the PR body for the captured output.
  func testFailedReplacementFetchDoesNotLetTheNextForegroundResumeTheReplacedEvent() async throws {
    // A previous event's bundle is already stored, as it would be after a
    // successful supply in an earlier session.
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    // The operator points at a replacement and the fetch fails.
    acquisition.replies = [.failure(.transportFailure)]
    await viewModel.supply(
      bundleSource: URL(string: "https://replacement.example/bundle")!,
      handoffSource: URL(string: "https://replacement.example/handoff")!,
      sourceDescription: "replacement.example"
    )
    XCTAssertEqual(viewModel.status, .acquisitionFailed(.transportFailure))
    let importsBeforeForeground = importCalls.count

    // Drive the real sequence rather than inspecting the flag: asserting
    // `wantsServing` is false would keep passing if the guard later moved.
    await viewModel.sceneWillEnterForeground()

    XCTAssertEqual(
      importCalls.count, importsBeforeForeground,
      "a failed replacement must not re-import the bundle it was replacing"
    )
    XCTAssertTrue(installCalls.isEmpty, "the replaced event must never go back on the air by itself")
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(
      viewModel.status, .acquisitionFailed(.transportFailure),
      "the operator's last signal must still be on screen, not replaced by a serving state"
    )
  }

  /// The same defect through the lifecycle door: backgrounding mid-fetch must
  /// not let the failed replacement leave its intent standing.
  ///
  /// `sceneDidEnterBackground()` calls `invalidate()`, which bumps the
  /// generation, and deliberately does not touch `wantsServing`. The catch
  /// branches tested generation equality before abandoning the replacement, so
  /// a fetch that failed after a background return returned early and left the
  /// intent in force. On foreground, `refresh()` found no receipt, fell
  /// through to `restoreFromStorage()`, and the replaced event went back on
  /// the air.
  ///
  /// Generation equality cannot carry this: it answers "was this request
  /// superseded", and a lifecycle invalidation supersedes a request without
  /// establishing a new intent. Those are different questions and this test is
  /// the one that separates them.
  ///
  /// The scripted replies are again the ones that SUCCEED, so the previous
  /// version fails by actually serving the replaced event rather than on an
  /// unscripted call. Reverting `supply`'s catch branches to gate
  /// `abandonReplacement()` behind the generation guard turns this RED.
  func testBackgroundingDuringAReplacementFetchStillAbandonsTheFailedIntent() async throws {
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    // The replacement fetch is still in flight.
    acquisition.replies = [.deferred]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://replacement.example/bundle")!,
        handoffSource: URL(string: "https://replacement.example/handoff")!,
        sourceDescription: "replacement.example"
      )
    }
    await acquisition.waitForAcquisitionCount(1)

    // The operator backgrounds the app while it is fetching. This bumps the
    // generation without touching the intent.
    viewModel.sceneDidEnterBackground()
    // Only now does the fetch fail.
    XCTAssertTrue(acquisition.failAcquisition(id: 0, with: .transportFailure))
    await task.value

    let importsBeforeForeground = importCalls.count
    await viewModel.sceneWillEnterForeground()

    XCTAssertEqual(
      importCalls.count, importsBeforeForeground,
      "a replacement that failed while backgrounded must not re-import the bundle it was replacing"
    )
    XCTAssertTrue(installCalls.isEmpty, "the replaced event must never go back on the air by itself")
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(
      viewModel.status, .idle,
      "the screen was reset by backgrounding and nothing may put it back into a serving state"
    )
  }

  /// The property round 10 verified, kept explicit so the invalidation fix
  /// above cannot be "simplified" into reopening it: a stale request that
  /// fails must never clear an intent a NEWER request established.
  func testAStaleFailedFetchDoesNotClearTheIntentOfANewerRequest() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    acquisition.replies = [.deferred, .artifact(fixture.artifact)]
    let stale = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://stale.example/bundle")!,
        handoffSource: URL(string: "https://stale.example/handoff")!,
        sourceDescription: "stale.example"
      )
    }
    await acquisition.waitForAcquisitionCount(1)

    // A newer supply lands and succeeds while the first is still in flight.
    await viewModel.supply(
      bundleSource: URL(string: "https://current.example/bundle")!,
      handoffSource: URL(string: "https://current.example/handoff")!,
      sourceDescription: "current.example"
    )
    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      )
    )

    // The superseded fetch now fails. It must not tear down the newer one.
    XCTAssertTrue(acquisition.failAcquisition(id: 0, with: .transportFailure))
    await stale.value

    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      ),
      "a stale failure must not clear the intent or the state a newer request established"
    )
    // And a foreground return must still be able to refresh, which it cannot
    // do if the stale failure cleared the newer intent.
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]
    await viewModel.sceneWillEnterForeground()
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
  }

  /// Bytes that are recognisably NOT the stored artifact, so a test can say
  /// WHICH event reached the verifier rather than merely that one did.
  private var replacementArtifact: VenuePublicArtifact {
    VenuePublicArtifact(bundleBytes: Data([0xA1, 0xA2, 0xA3]), handoffBytes: Data([0xB1, 0xB2]))
  }

  private var importedBundleBytes: [Data] {
    ports.calls.compactMap {
      if case .importing(_, let bundle, _) = $0 { return bundle }
      return nil
    }
  }

  /// Route 2: a clock change while a replacement is still downloading must not
  /// put the event being replaced on the air.
  ///
  /// Nothing fails here, which is what makes it a different defect from the
  /// acquisition-failure one. `supply` sets `wantsServing` before acquiring,
  /// so `systemClockDidChange()` passes its guard, `refresh()` finds no
  /// receipt — because the supply has not produced one YET — and falls through
  /// to `restoreFromStorage()`. The stored bytes are the ones the operator is
  /// replacing.
  ///
  /// `receipt == nil` has three causes and only one of them warrants
  /// restoring: nothing ever supplied. "A supply is in flight" and "a supply
  /// just failed" both mean the operator has asked for something else.
  func testClockChangeWhileAReplacementIsInFlightDoesNotServeTheReplacedEvent() async throws {
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    acquisition.replies = [.deferred]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://replacement.example/bundle")!,
        handoffSource: URL(string: "https://replacement.example/handoff")!,
        sourceDescription: "replacement.example"
      )
    }
    await acquisition.waitForAcquisitionCount(1)

    // The wall clock moves while the replacement is still downloading.
    await viewModel.systemClockDidChange()

    XCTAssertFalse(
      importedBundleBytes.contains(fixture.artifact.bundleBytes),
      "the event being replaced must not be imported while its replacement is still downloading"
    )
    XCTAssertTrue(installCalls.isEmpty, "nothing may go on the air during a pending replacement")
    XCTAssertNil(ports.installedPermit)

    // Let the in-flight supply finish so the task does not outlive the test.
    XCTAssertTrue(acquisition.completeAcquisition(id: 0, with: replacementArtifact))
    await task.value
  }

  /// Route 3, the worst of the three: the replacement SUCCEEDS and is silently
  /// discarded, leaving the replaced event on the air with nothing on screen
  /// to say so.
  ///
  /// `refresh()` calls `invalidate()` before it does anything else, so a clock
  /// change during a pending supply bumps the generation. When the fetch then
  /// succeeds, `supply` hits its own generation guard and returns — the new
  /// bundle is never stored, never imported, never served, and no error is
  /// raised because nothing failed.
  ///
  /// This is why the guard has to sit BEFORE `invalidate()` rather than at the
  /// `receipt == nil` fallback: by the time the fallback is reached the
  /// generation has already moved and the supply is already doomed.
  ///
  /// A test that only looked for an error state would pass here while the
  /// device served the wrong event, so this asserts WHICH bytes reached the
  /// verifier.
  func testAReplacementThatSucceedsDuringAClockChangeIsNotSilentlyDiscarded() async throws {
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    acquisition.replies = [.deferred]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://replacement.example/bundle")!,
        handoffSource: URL(string: "https://replacement.example/handoff")!,
        sourceDescription: "replacement.example"
      )
    }
    await acquisition.waitForAcquisitionCount(1)

    await viewModel.systemClockDidChange()
    // The replacement arrives successfully, after the clock change.
    XCTAssertTrue(acquisition.completeAcquisition(id: 0, with: replacementArtifact))
    await task.value

    XCTAssertTrue(
      importedBundleBytes.contains(replacementArtifact.bundleBytes),
      "the replacement the operator asked for must actually be imported, not silently dropped"
    )
    XCTAssertFalse(
      importedBundleBytes.contains(fixture.artifact.bundleBytes),
      "the replaced event must not be the one that ends up served"
    )
    XCTAssertEqual(
      store.record?.bundleBytes, replacementArtifact.bundleBytes,
      "a replacement that succeeded must be the one stored"
    )
    XCTAssertEqual(viewModel.storedSourceDescription, "replacement.example")
  }

  /// Requirement 3: the fallback still exists for the case it was written for.
  /// Nothing supplied this run, a stored record present, a foreground return —
  /// the stored artifact is restored, exactly as before.
  func testAForegroundReturnWithNothingSuppliedStillRestoresTheStoredArtifact() async throws {
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    // The operator presses reload, which is the only way `wantsServing`
    // becomes true without a supply, then backgrounds and returns.
    await viewModel.restoreFromStorage()
    XCTAssertTrue(importedBundleBytes.contains(fixture.artifact.bundleBytes))

    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await viewModel.sceneWillEnterForeground()

    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      ),
      "the restore path the fallback exists for must keep working"
    )
  }

  /// The stored record itself is untouched, and the explicit reload path still
  /// works. The fix clears the operator's INTENT, not their data: a stored
  /// bundle they may well want to load again deliberately stays exactly where
  /// it was, reachable from the screen's own button.
  func testFailedReplacementLeavesTheStoredBundleLoadableOnDemand() async throws {
    store.store(
      VenuePublicArtifactRecord(
        bundleBytes: fixture.artifact.bundleBytes,
        handoffBytes: fixture.artifact.handoffBytes,
        sourceDescription: "previous.example",
        storedAt: Date()
      )
    )
    let viewModel = makeViewModel()
    acquisition.replies = [.failure(.unreadable)]
    await viewModel.supply(
      bundleSource: URL(string: "https://replacement.example/bundle")!,
      handoffSource: URL(string: "https://replacement.example/handoff")!,
      sourceDescription: "replacement.example"
    )
    XCTAssertEqual(viewModel.status, .acquisitionFailed(.unreadable))
    XCTAssertNotNil(store.record, "a failed fetch must not delete what was already stored")

    // The operator presses "reload stored bundle", which is the path
    // `VenueSignedServingView` wires to `restoreFromStorage()` directly.
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await viewModel.restoreFromStorage()

    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      ),
      "clearing the intent must not disable the explicit reload the operator can still choose"
    )
  }

  // MARK: - The production clock supplier this view model reads (beid#530)

  /// `VenueDeviceClock.read` must round its `Date` UP, not truncate it.
  ///
  /// Truncating turns a reading taken 0.1 s BEFORE a permit's exclusive
  /// `stopAtUnixSeconds` into `stopAt - 1`. That passes `install`'s
  /// `now < permit.stopAtUnixSeconds` guard, and `VenueExpiryTimer.schedule`
  /// then computes `stopAt - now == 1` and sleeps a whole second -- so the
  /// timer fires roughly 0.9 s AFTER the exclusive deadline, with expired
  /// signed bytes on the air for that interval. Rounding up yields `stopAt`,
  /// the guard fails, and the permit is refused. That direction can only ever
  /// refuse EARLIER than the true instant, never later, which is the safe way
  /// to be wrong about a deadline.
  ///
  /// This test drives the REAL `VenueDeviceClock.read`, deliberately. Every
  /// other test in this file hands the view model a hand-built
  /// `.available(...)`, which would pass identically before and after this
  /// fix and would prove nothing: the defect and its fix both live inside
  /// `read`. Reverting `read`'s body to `Int64(now().timeIntervalSince1970)`
  /// turns this RED; see the PR body for the captured output.
  func testSubSecondClockReadBeforeTheDeadlineRefusesRatherThanServingPastIt() async throws {
    let stopAt = VenueServingContractFixture.exclusiveStopUnixSeconds
    clockReading = VenueDeviceClock.read(now: { Date(timeIntervalSince1970: Double(stopAt) - 0.1) })

    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    // Two replies: the permit `install` has to refuse, then the verdict the
    // re-evaluation it runs instead consumes. Without the second reply the
    // refusal path would ask the ports for an unscripted evaluation.
    ports.evaluationReplies = [
      .immediate(.permitted(fixture.permit())),
      .immediate(.blocked(try rejection(.expired))),
    ]

    await supply(viewModel)

    XCTAssertTrue(
      installCalls.isEmpty,
      "a clock reading 0.1s before the exclusive deadline must not install: truncating it to stopAt - 1 "
        + "passes the guard and then leaves expired signed bytes on the air for the timer's whole second"
    )
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
  }

  /// The same rounding, asserted directly on the clock rather than through
  /// the view model, so a future reader can see the reading itself.
  func testClockRoundsASubSecondReadingUpRatherThanTruncatingItBackwards() {
    let stopAt = VenueServingContractFixture.exclusiveStopUnixSeconds
    XCTAssertEqual(
      VenueDeviceClock.read(now: { Date(timeIntervalSince1970: Double(stopAt) - 0.1) }),
      .available(unixSeconds: stopAt)
    )
    // An exact whole second is already the instant it names; rounding up must
    // not push it forward by one.
    XCTAssertEqual(
      VenueDeviceClock.read(now: { Date(timeIntervalSince1970: Double(stopAt)) }),
      .available(unixSeconds: stopAt)
    )
  }

  /// Rounding up must not lift an implausible reading over the sanity floor
  /// and make `.unavailable` unreachable. 2001-01-01T00:00:00Z is the instant
  /// factory-reset devices and simulators without network time frequently
  /// boot at, which is the case `VenueDeviceClock`'s floor exists to catch.
  func testRoundingUpLeavesTheSanityFloorAndNegativeReadingsUnavailable() {
    XCTAssertEqual(VenueDeviceClock.read(now: { Date(timeIntervalSince1970: 978_307_200) }), .unavailable)
    XCTAssertEqual(
      VenueDeviceClock.read(now: { Date(timeIntervalSince1970: Double(VenueDeviceClock.sanityFloorUnixSeconds - 1)) }),
      .unavailable
    )
    // Before the epoch: rounding toward +infinity must stay well below the
    // floor rather than landing on it.
    XCTAssertEqual(VenueDeviceClock.read(now: { Date(timeIntervalSince1970: -1.5) }), .unavailable)
  }

  /// A registry `validFrom` can be supplied in the wrong unit (for example,
  /// milliseconds), producing a recheck instant far beyond UInt64 nanoseconds.
  /// The production timer must saturate that delay rather than trapping while
  /// still allowing the operator to cancel the pending wait.
  func testExpiryTimerSaturatesHugeRecheckWithoutOverflow() async {
    let timer = VenueExpiryTimer()
    var fired = false

    timer.schedule(stopAtUnixSeconds: Int64.max, now: 0) {
      fired = true
    }
    timer.cancel()
    await Task.yield()

    XCTAssertFalse(fired, "a cancelled saturated recheck must not fire")
  }

  /// The exclusive deadline remains immediate when it has already been
  /// reached; saturation must not alter that normal boundary behavior.
  func testExpiryTimerFiresImmediatelyAtExclusiveDeadline() async {
    let timer = VenueExpiryTimer()
    var fired = false

    timer.schedule(stopAtUnixSeconds: 10, now: 10) {
      fired = true
    }
    await Task.yield()

    XCTAssertTrue(fired)
    timer.cancel()
  }

  /// A clock that moves BACKWARD across an ENIN boundary during evaluation
  /// must not install either.
  ///
  /// The permit is verified for one specific ENIN — `currentEnin` — whose
  /// wall-clock window is `[currentEnin * eninSeconds, (currentEnin + 1) *
  /// eninSeconds)`, the upper end being `stopAtUnixSeconds`. The guard in
  /// `install` checked only that upper end, so a reading that fell BEFORE the
  /// verified slice still passed it, and an envelope verified for a later
  /// slice was installed for an earlier one it was never checked against.
  ///
  /// This is the exact mirror of beid#530. That defect and its round-up fix
  /// both closed the upper end; the lower end was open the whole time. The
  /// clock-change notification is asynchronous and cannot win this race.
  ///
  /// Reverting the guard to `now < permit.stopAtUnixSeconds` alone turns this
  /// RED; see the PR body for the captured output.
  func testClockMovingBackBeforeTheVerifiedEninDuringEvaluationIsNeverInstalled() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.deferred, .immediate(.blocked(try rejection(.expired)))]

    acquisition.replies = [.artifact(fixture.artifact)]
    let task = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/bundle")!,
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )
    }
    await ports.waitForCallCount(3)

    // One second before the permit's own slice begins, and so still comfortably
    // below `stopAtUnixSeconds` — which is exactly why the upper-bound-only
    // guard let it through.
    clockReading = .available(unixSeconds: VenueServingContractFixture.currentUnixSeconds - 1)
    ports.completeEvaluation(id: 1, with: .permitted(fixture.permit()))
    await task.value

    XCTAssertTrue(
      installCalls.isEmpty,
      "an envelope verified for a later ENIN must never be installed for an earlier one"
    )
    XCTAssertNil(ports.installedPermit)
    // Re-evaluated with the fresh reading rather than serving: the second
    // scripted reply is what that re-run consumed.
    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertFalse(expiry.isScheduled, "nothing was installed, so no deadline may be armed")
  }

  // MARK: - Scenario 5 — a current lease, then expiry

  func testPermittedLeaseInstallsExactPermitBytesAndArmsTheExclusiveDeadline() async throws {
    let viewModel = makeViewModel()
    let permit = fixture.permit()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(permit))]

    await supply(viewModel)

    XCTAssertEqual(
      viewModel.status,
      .serving(
        displayName: VenueServingContractFixture.displayName,
        stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
      )
    )
    XCTAssertEqual(ports.installedPermit?.container, fixture.container)
    // The deadline is the permit's own instant, not a recomputed one.
    XCTAssertEqual(expiry.scheduledStopAt, VenueServingContractFixture.exclusiveStopUnixSeconds)
    XCTAssertEqual(expiry.scheduledNow, now)
  }

  // MARK: - beid#531 — the serving screen names the event actually installed

  func testServingEventIdIsTheInstalledPermitsEvent() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    guard case .serving = viewModel.status else {
      return XCTFail("expected .serving, got \(viewModel.status)")
    }
    let installed = try XCTUnwrap(ports.installedPermit)
    XCTAssertEqual(viewModel.servingEventIdHex, installed.identity.eventIdHex)
    XCTAssertEqual(viewModel.servingEventIdHex, VenueServingContractFixture.eventIdHex)
  }

  /// The threat in beid#531 is a different event's pack being served at the
  /// same venue, so the ID on screen must come from the permit that reached
  /// `installAndStart`, not from the import receipt. The two agree for every
  /// permit the production verifier builds today; this test separates them so
  /// a display sourced from the receipt goes red.
  func testServingEventIdFollowsThePermitWhenItNamesAnotherEvent() async throws {
    let viewModel = makeViewModel()
    let otherIdentity = VenueArtifactIdentity(
      eventIdHex: "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90",
      definitionSequence: 1,
      bundleDigestHex: VenueServingContractFixture.bundleDigestHex
    )
    // Without this the test would stop discriminating if the literal above
    // ever drifted onto the fixture's own event.
    XCTAssertNotEqual(otherIdentity.eventIdHex, fixture.identity.eventIdHex)
    let otherEventPermit = VenueServingContractTestFactory.permit(
      identity: otherIdentity,
      container: fixture.container,
      displayName: VenueServingContractFixture.displayName,
      payloadDigestHex: VenueServingContractFixture.payloadDigestHex,
      currentEnin: VenueServingContractFixture.currentEnin,
      startAtUnixSeconds: VenueServingContractFixture.currentUnixSeconds,
      stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
    )
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(otherEventPermit))]

    await supply(viewModel)

    guard case .serving = viewModel.status else {
      return XCTFail("expected .serving, got \(viewModel.status)")
    }
    XCTAssertEqual(ports.installedPermit?.identity.eventIdHex, otherIdentity.eventIdHex)
    XCTAssertEqual(viewModel.servingEventIdHex, otherIdentity.eventIdHex)
    XCTAssertNotEqual(viewModel.servingEventIdHex, fixture.identity.eventIdHex)
  }

  func testExpiryClearsBeforeReEvaluatingAndABlockedRefreshLeavesNothingLive() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [
      .immediate(.permitted(fixture.permit())),
      .immediate(.blocked(try rejection(.expired))),
    ]

    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)

    let callsBeforeExpiry = ports.calls.count
    expiry.fire()
    // Wait on the fake's own recording rather than yielding a fixed number of
    // times: expiry clears and then re-evaluates, so those two calls are the
    // deterministic signal that the refresh has run.
    await ports.waitForCallCount(callsBeforeExpiry + 2)

    XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
    XCTAssertNil(ports.installedPermit, "expiry must clear rather than leave bytes live")
    // The first thing expiry did was clear.
    XCTAssertEqual(ports.calls[callsBeforeExpiry], .clearing)
  }

  // MARK: - Scenario 6 — clock discontinuity

  func testBackwardAndForwardClockJumpsReEvaluateRatherThanRecompute() async throws {
    for jump in [Int64(-86_400), Int64(86_400), Int64(1_000_000)] {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      clockReading = .available(unixSeconds: now)
      let viewModel = makeViewModel()
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [
        .immediate(.permitted(fixture.permit())),
        .immediate(.blocked(try rejection(.expired))),
      ]

      await supply(viewModel)
      XCTAssertNotNil(ports.installedPermit)

      // The wall clock jumps, including a jump clean over the whole lease.
      clockReading = .available(unixSeconds: now + jump)
      await viewModel.systemClockDidChange()

      XCTAssertNil(ports.installedPermit, "a clock jump must clear: \(jump)")
      XCTAssertEqual(viewModel.status, .blocked(try rejection(.expired)))
      // The re-decision came from the verifier, asked with the NEW reading.
      XCTAssertEqual(
        ports.calls.last(where: {
          if case .evaluating = $0 { return true }
          return false
        }),
        .evaluating(id: 2, identity: fixture.identity, clock: .available(unixSeconds: now + jump))
      )
    }
  }

  func testForegroundReturnWithAnOldCompletionStillPendingDiscardsIt() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.deferred, .immediate(.blocked(try rejection(.staleDefinition)))]

    acquisition.replies = [.artifact(fixture.artifact)]
    let pending = Task {
      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/bundle")!,
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )
    }
    await ports.waitForCallCount(3)

    viewModel.sceneDidEnterBackground()
    await viewModel.sceneWillEnterForeground()

    // The evaluation from before backgrounding finally answers, with a permit.
    ports.completeEvaluation(id: 1, with: .permitted(fixture.permit()))
    _ = await pending.value

    XCTAssertNil(ports.installedPermit, "a superseded permit must never reach the radio")
    XCTAssertTrue(installCalls.isEmpty)
  }

  func testSceneDepartureClearsImmediately() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)

    viewModel.sceneDidEnterBackground()

    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.status, .idle)
    XCTAssertEqual(ports.calls.last, .clearing)
  }

  /// A clock notification can be delivered while CoreBluetooth keeps the
  /// process alive after the scene entered background. The VM transition must
  /// remain ineligible there: a callback must not re-evaluate the selected
  /// receipt, install a permit, or arm a new deadline.
  ///
  /// This is deliberately a VM-only witness. It proves the effect of a
  /// delivered callback, not that iOS delivers NSSystemClockDidChange in the
  /// background or that radio bytes remain on air after suspension.
  func testBackgroundClockChangeCannotRestartAnActiveServingLease() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertTrue(expiry.isScheduled)

    viewModel.sceneDidEnterBackground()
    let callsAfterBackground = ports.calls.count

    await viewModel.systemClockDidChange()

    XCTAssertEqual(
      ports.calls.count,
      callsAfterBackground,
      "a background clock callback must not start a new verification"
    )
    XCTAssertNil(ports.installedPermit, "background clock must not restart serving")
    XCTAssertFalse(expiry.isScheduled, "background clock must not arm a deadline")
    XCTAssertEqual(viewModel.status, .idle)
  }

  // MARK: - Scenario 7 — clear before replace, clear again on failure

  func testRejectedReplacementClearsBeforeInstallingAndClearsAgainOnFailure() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [
      .immediate(.imported(fixture.imported())),
      .immediate(.imported(fixture.imported())),
    ]
    ports.evaluationReplies = [
      .immediate(.permitted(fixture.permit())),
      .immediate(.permitted(fixture.permit())),
    ]

    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit, "the first install must succeed")

    let boundary = ports.calls.count
    ports.nextInstallFailure = .containerInstallRejected
    await supply(viewModel)

    // The exact ordered RADIO effects of a rejected replacement, with the
    // verification calls filtered out so the order being asserted is the one
    // that matters: clear, attempt, clear again.
    let effects = ports.calls[boundary...].filter {
      switch $0 {
      case .clearing, .installing: return true
      case .importing, .evaluating: return false
      }
    }
    XCTAssertEqual(
      effects,
      [
        .clearing,
        .installing(
          container: fixture.container,
          stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
        ),
        .clearing,
      ],
      "a rejected replacement must clear, attempt, and clear again"
    )
    XCTAssertNil(ports.installedPermit, "the previous container must not survive a failed replacement")
    XCTAssertEqual(viewModel.status, .radioRefused(.containerInstallRejected))
    XCTAssertEqual(viewModel.radio.state, .failed)
    XCTAssertEqual(viewModel.radio.failure, .containerInstallRejected)
  }

  // MARK: - Scenarios 8 and 9 — radio states without inventing confirmation

  func testRadioUpdatesAreSurfacedAndAdvertisingRequestedIsNeverPromoted() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .waitingForBluetooth)))
    XCTAssertEqual(viewModel.radio.state, .waitingForBluetooth)

    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .advertisingRequested)))
    XCTAssertEqual(viewModel.radio.state, .advertisingRequested)
    // Requested is the strongest claim available: the SDK reports advertising
    // before the OS confirms and never emits a success event, so nothing here
    // may report on-air.
    XCTAssertNil(viewModel.radio.failure)

    // Stopping after a request must not be recorded as having been on air.
    viewModel.stop()
    XCTAssertEqual(viewModel.radio.state, .stopped)
    XCTAssertEqual(viewModel.status, .idle)
  }

  func testEveryRadioFailureIsSurfaced() async throws {
    let viewModel = makeViewModel()
    for failure in VenueRadioFailure.allCases {
      ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: failure)))
      XCTAssertEqual(viewModel.radio.state, .failed)
      XCTAssertEqual(viewModel.radio.failure, failure)
    }
  }

  func testAnExplicitStopSurvivesForegroundingAndClockChanges() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)
    XCTAssertNotNil(ports.installedPermit)

    viewModel.stop()
    let callsAfterStop = ports.calls.count

    // Nothing further is scripted. If either lifecycle hook re-evaluated, the
    // fake would record an unscripted call and fail this test for us.
    await viewModel.sceneWillEnterForeground()
    await viewModel.systemClockDidChange()

    XCTAssertEqual(ports.calls.count, callsAfterStop, "a stop must not be undone by lifecycle events")
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(viewModel.status, .idle)
  }

  // MARK: - Scenario 10 — restored bytes are re-imported, never resumed

  func testRestoreReImportsStoredBytesAndRefusesWhenTheyNoLongerVerify() async throws {
    // A previous run stored public bytes and served them.
    let first = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(first)
    XCTAssertNotNil(store.record, "supply must persist the public source bytes")

    // A fresh view model over the SAME store restores. The bytes go back
    // through the verifier, which now refuses them.
    ports = ScriptedVenuePorts()
    expiry = FakeVenueExpiryScheduler()
    let restored = makeViewModel()
    ports.importReplies = [.immediate(.rejected(.registryUnavailable))]

    await restored.restoreFromStorage()

    XCTAssertEqual(restored.status, .importRejected(.registryUnavailable))
    XCTAssertTrue(installCalls.isEmpty, "a restore must never resume serving")
    XCTAssertNil(ports.installedPermit)
    // The restore re-imported rather than resuming: an import call was made
    // with the stored bytes.
    XCTAssertEqual(
      ports.calls.first,
      .clearing
    )
    XCTAssertTrue(
      ports.calls.contains(.importing(id: 0, bundle: fixture.artifact.bundleBytes, handoff: fixture.artifact.handoffBytes)),
      "restore must re-import the stored public bytes"
    )
  }

  func testFailedOrUnfinishedChecksKeepThePreviousPackAndItsSource() async throws {
    seedStoredArtifact()
    let saved = try XCTUnwrap(store.record)
    let model = makeViewModel()
    for failure in VenueImportFailure.allCases {
      ports.importReplies = [.immediate(.rejected(failure))]
      await supply(model)
      XCTAssertEqual(model.status, .importRejected(failure))
      XCTAssertEqual(store.record, saved)
      XCTAssertEqual(model.storedSourceDescription, "previous.example")
    }
    for reason in VenueServingBlock.allCases where reason != .notStarted {
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.blocked(try rejection(reason)))]
      await supply(model)
      XCTAssertEqual(model.status, .blocked(try rejection(reason)))
      XCTAssertEqual(store.record, saved)
      XCTAssertEqual(model.storedSourceDescription, "previous.example")
    }
  }

  func testUnfinishedSelectionIsSavedWhenAPermitArrivesAfterReturningToTheForeground() async throws {
    for duringImport in [true, false] {
      let fileURL = temporaryStoreURL()
      defer { try? FileManager.default.removeItem(at: fileURL) }
      store = VenuePublicArtifactStore(fileURL: fileURL)
      seedStoredArtifact()
      let model = makeViewModel(requiresStartConfirmation: true)
      if duringImport {
        ports.importReplies = [.immediate(.rejected(.registryUnavailable)), .immediate(.imported(fixture.imported()))]
      } else {
        ports.importReplies = [.immediate(.imported(fixture.imported()))]
        ports.evaluationReplies = [.immediate(.blocked(try rejection(.registryUnavailable)))]
      }
      acquisition.replies = [.artifact(replacementArtifact)]
      await model.supply(bundleSource: URL(string: "https://next.example/b")!,
                         handoffSource: URL(string: "https://next.example/h")!, sourceDescription: "next")
      XCTAssertEqual(VenuePublicArtifactStore(fileURL: fileURL).record?.artifact, fixture.artifact)

      model.sceneDidEnterBackground()
      ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
      await model.sceneWillEnterForeground()

      let restored = try XCTUnwrap(VenuePublicArtifactStore(fileURL: fileURL).record)
      XCTAssertEqual(restored.artifact, replacementArtifact)
      XCTAssertEqual(restored.sourceDescription, "next")
    }
  }

  func testEmptyStoreKeepsAnUnfinishedPackButNeverARefusedPack() async {
    let model = makeViewModel()
    for failure in VenueImportFailure.allCases where failure != .registryUnavailable {
      ports.importReplies = [.immediate(.rejected(failure))]
      await supply(model)
      XCTAssertNil(store.record, failure.rawValue)
    }
    ports.importReplies = [.immediate(.rejected(.registryUnavailable))]
    await supply(model)
    XCTAssertEqual(store.record?.sourceDescription, "venue.example")
  }

  func testNotStartedReplacesOnlyBeforeABroadcastWasStarted() async throws {
    for started in [false, true] {
      resetOwnershipHarness()
      let model = makeViewModel(requiresStartConfirmation: true)
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
      await supply(model)
      if started { await model.startBroadcasting() }
      XCTAssertEqual(model.didRequestBroadcast, started)
      let saved = try XCTUnwrap(store.record)
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.blocked(try rejection(.notStarted)))]
      acquisition.replies = [.artifact(replacementArtifact)]
      await model.supply(bundleSource: URL(string: "https://next.example/b")!,
                         handoffSource: URL(string: "https://next.example/h")!, sourceDescription: "next")
      XCTAssertEqual(model.status, .blocked(try rejection(.notStarted)))
      if started { XCTAssertEqual(store.record, saved) }
      else { XCTAssertEqual(store.record?.artifact, replacementArtifact) }
    }
  }

  func testNotStartedReplacementIsSavedWhenThePlannedCheckPermitsIt() async throws {
    let fileURL = temporaryStoreURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }
    store = VenuePublicArtifactStore(fileURL: fileURL)
    let model = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    await model.startBroadcasting()
    XCTAssertTrue(model.didRequestBroadcast)

    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.notStarted)))]
    acquisition.replies = [.artifact(replacementArtifact)]
    await model.supply(bundleSource: URL(string: "https://next.example/b")!,
                       handoffSource: URL(string: "https://next.example/h")!, sourceDescription: "next")
    XCTAssertEqual(expiry.scheduledStopAt, now + 60)
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: fileURL).record?.artifact, fixture.artifact)

    clockReading = .available(unixSeconds: now + 60)
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await expiry.fireAndWait()

    let restored = try XCTUnwrap(VenuePublicArtifactStore(fileURL: fileURL).record)
    XCTAssertEqual(restored.artifact, replacementArtifact)
    XCTAssertEqual(restored.sourceDescription, "next")
  }

  func testFinalRefusalClearsThePendingSaveForAReplacement() async throws {
    let model = makeViewModel(requiresStartConfirmation: true)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    await model.startBroadcasting()
    XCTAssertTrue(model.didRequestBroadcast)

    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [
      .immediate(.blocked(try rejection(.registryUnavailable))),
      .immediate(.blocked(try rejection(.envelopeRejected))),
      .immediate(.permitted(fixture.permit())),
    ]
    acquisition.replies = [.artifact(replacementArtifact)]
    await model.supply(bundleSource: URL(string: "https://next.example/b")!,
                       handoffSource: URL(string: "https://next.example/h")!, sourceDescription: "next")
    await model.refresh()
    XCTAssertEqual(model.status, .blocked(try rejection(.envelopeRejected)))
    await model.refresh()
    XCTAssertEqual(store.record?.artifact, fixture.artifact)
  }

  func testStoredRecordHoldsOnlyPublicBytes() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)

    let record = try XCTUnwrap(store.record)
    XCTAssertEqual(record.bundleBytes, fixture.artifact.bundleBytes)
    XCTAssertEqual(record.handoffBytes, fixture.artifact.handoffBytes)
    // The permit's display name and container are SDK-verified facts that must
    // not be reachable from storage.
    let encoded = try JSONEncoder().encode(record)
    let text = try XCTUnwrap(String(data: encoded, encoding: .utf8))
    XCTAssertFalse(
      text.contains(VenueServingContractFixture.displayName),
      "a stored artifact must not carry a permit's display name"
    )

    // Structural (beid#702, T5): the record's fields are EXACTLY the public
    // bytes, their source and when they were stored. Screen 14 reads this
    // record, so the day a display name, verdict, deadline or key field is
    // added here is the day 14 could present a stale verification as current.
    // Checked twice because each misses something: the encoded keys omit a nil
    // optional (`encodeIfPresent`), and the declared fields do not show a key
    // smuggled in by a custom `encode(to:)`.
    let publicFields: Set<String> = ["bundleBytes", "handoffBytes", "sourceDescription", "storedAt", "refreshSource"]
    let object = try XCTUnwrap(try JSONSerialization.jsonObject(with: encoded) as? [String: Any])
    XCTAssertFalse(object.isEmpty, "the encoded record must have keys to compare")
    XCTAssertEqual(Set(object.keys), publicFields)
    let declared = Mirror(reflecting: record).children.compactMap(\.label)
    XCTAssertEqual(declared.count, publicFields.count, "declared fields: \(declared)")
    XCTAssertEqual(Set(declared), publicFields)
  }

  // MARK: - Acquisition refusals are not import verdicts

  func testAcquisitionFailureIsNotReportedAsAnImportRejection() async throws {
    for failure in VenueAcquisitionFailure.allCases {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      let viewModel = makeViewModel()
      acquisition.replies = [.failure(failure)]

      await viewModel.supply(
        bundleSource: URL(string: "https://venue.example/bundle")!,
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )

      XCTAssertEqual(viewModel.status, .acquisitionFailed(failure))
      // Nothing was verified, so nothing may be reported as rejected, and
      // nothing may be stored.
      XCTAssertNil(store.record)
      // The ONLY port call is the opening clear. No import was attempted, so
      // no verdict about the bundle exists to report.
      XCTAssertEqual(ports.calls, [.clearing], "acquisition failure must not reach the verifier: \(failure)")
    }
  }

  // MARK: - Outcome coverage, from OBSERVED outcomes

  func testObservedOutcomesCoverEveryDeclaredCase() async throws {
    var observedImports: Set<VenueImportFailure> = []
    var observedServing: Set<VenueServingBlock> = []
    var observedRadio: Set<VenueRadioState> = []
    var observedRadioFailures: Set<VenueRadioFailure> = []

    // Scripting FROM allCases is fine; what must not be prefilled is the
    // observed set, which only ever records what the view model surfaced.
    for failure in VenueImportFailure.allCases {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      let viewModel = makeViewModel()
      ports.importReplies = [.immediate(.rejected(failure))]
      await supply(viewModel)
      if case .importRejected(let observed) = viewModel.status {
        observedImports.insert(observed)
      }
    }

    for reason in VenueServingBlock.allCases {
      ports = ScriptedVenuePorts()
      acquisition = StubVenueArtifactAcquisition()
      store = makeTemporaryArtifactStore()
      expiry = FakeVenueExpiryScheduler()
      let viewModel = makeViewModel()
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.blocked(try rejection(reason)))]
      await supply(viewModel)
      if case .blocked(let observed) = viewModel.status {
        observedServing.insert(observed.reason)
      }
    }

    ports = ScriptedVenuePorts()
    acquisition = StubVenueArtifactAcquisition()
    store = makeTemporaryArtifactStore()
    expiry = FakeVenueExpiryScheduler()
    let viewModel = makeViewModel()
    observedRadio.insert(viewModel.radio.state)

    for state in [VenueRadioState.waitingForBluetooth, .advertisingRequested] {
      ports.emit(try XCTUnwrap(VenueRadioUpdate(state: state)))
      observedRadio.insert(viewModel.radio.state)
    }
    for failure in VenueRadioFailure.allCases {
      ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: failure)))
      observedRadio.insert(viewModel.radio.state)
      if let observed = viewModel.radio.failure {
        observedRadioFailures.insert(observed)
      }
    }
    viewModel.stop()
    observedRadio.insert(viewModel.radio.state)

    assertVenueOutcomeCoverage(
      imports: observedImports,
      serving: observedServing,
      radio: observedRadio,
      radioFailures: observedRadioFailures
    )
  }
}


// MARK: - Accepted Issue 545 ownership model: behavioral regression witnesses

extension VenueSignedServingViewModelTests {
  private enum PendingStage: String, CaseIterable {
    case acquisition, importing, evaluation
  }

  private func resetOwnershipHarness() {
    ports = ScriptedVenuePorts()
    acquisition = StubVenueArtifactAcquisition()
    store = makeTemporaryArtifactStore()
    expiry = FakeVenueExpiryScheduler()
    clockReading = .available(unixSeconds: now)
  }

  private func seedStoredArtifact() {
    store.store(VenuePublicArtifactRecord(
      bundleBytes: fixture.artifact.bundleBytes,
      handoffBytes: fixture.artifact.handoffBytes,
      sourceDescription: "previous.example", storedAt: Date()
    ))
  }

  private func startPending(
    _ stage: PendingStage, model: VenueSignedServingViewModel
  ) async -> Task<Void, Never> {
    acquisition.replies = stage == .acquisition ? [.deferred] : [.artifact(replacementArtifact)]
    ports.importReplies = stage == .importing ? [.deferred] : [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = stage == .evaluation ? [.deferred] : [.immediate(.permitted(fixture.permit()))]
    let task = Task {
      await model.supply(
        bundleSource: URL(string: "https://replacement.example/bundle")!,
        handoffSource: URL(string: "https://replacement.example/handoff")!,
        sourceDescription: "replacement.example"
      )
    }
    switch stage {
    case .acquisition: await acquisition.waitForAcquisitionCount(1)
    case .importing: await ports.waitForCallCount(2)
    case .evaluation: await ports.waitForCallCount(3)
    }
    return task
  }

  private func finishPending(_ stage: PendingStage, success: Bool) {
    switch stage {
    case .acquisition:
      if success { XCTAssertTrue(acquisition.completeAcquisition(id: 0, with: replacementArtifact)) }
      else { XCTAssertTrue(acquisition.failAcquisition(id: 0, with: .transportFailure)) }
    case .importing:
      XCTAssertTrue(ports.completeImport(
        id: 0, with: success ? .imported(fixture.imported()) : .rejected(.definitionRejected)
      ))
    case .evaluation:
      XCTAssertTrue(ports.completeEvaluation(
        id: 1, with: success ? .permitted(fixture.permit()) : .blocked(VenueServingRejection(reason: .expired)!)
      ))
    }
  }

  func testW04BackgroundSuccessPreservesReplacementWithBothForegroundOrders() async throws {
    for foregroundBeforeResult in [false, true] {
      resetOwnershipHarness()
      seedStoredArtifact()
      let model = makeViewModel()
      let pending = await startPending(.acquisition, model: model)
      model.sceneDidEnterBackground()
      if foregroundBeforeResult { await model.sceneWillEnterForeground() }
      finishPending(.acquisition, success: true)
      await pending.value
      if !foregroundBeforeResult {
        XCTAssertNil(ports.installedPermit, "W04 no background install")
        await model.sceneWillEnterForeground()
      }
      XCTAssertEqual(store.record?.bundleBytes, replacementArtifact.bundleBytes, "W04 selected B retained")
      XCTAssertTrue(importedBundleBytes.contains(replacementArtifact.bundleBytes), "W04 B imported")
      XCTAssertFalse(importedBundleBytes.contains(fixture.artifact.bundleBytes), "W04 A never restored")
      XCTAssertNotNil(ports.installedPermit, "W04 current B can serve after foreground")
      print("W04 foregroundBeforeResult=\(foregroundBeforeResult)")
    }
  }

  func testW08ReloadDeadlineClearsWhileObsoleteSupplyIsPendingAtEveryStage() async throws {
    for stage in PendingStage.allCases {
      for completeOldBeforeDeadline in [false, true] {
        resetOwnershipHarness()
        seedStoredArtifact()
        let model = makeViewModel()
        let old = await startPending(stage, model: model)
        ports.importReplies = [.immediate(.imported(fixture.imported()))]
        ports.evaluationReplies = [
          .immediate(.permitted(fixture.permit())),
          .immediate(.blocked(VenueServingRejection(reason: .expired)!)),
        ]
        await model.restoreFromStorage()
        XCTAssertNotNil(ports.installedPermit)
        if completeOldBeforeDeadline {
          finishPending(stage, success: true)
          await old.value
        }
        let callsBefore = ports.calls.count
        clockReading = .available(unixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds)
        await expiry.fireAndWait()
        XCTAssertNil(ports.installedPermit, "W08 deadline independent of obsolete \(stage)")
        XCTAssertEqual(ports.calls.dropFirst(callsBefore).first, .clearing, "W08 clear first")
        XCTAssertEqual(model.status, .blocked(VenueServingRejection(reason: .expired)!))
        if !completeOldBeforeDeadline {
          finishPending(stage, success: true)
          await old.value
        }
        XCTAssertNil(ports.installedPermit, "W08 stale cleanup cannot resurrect")
        print("W08 stage=\(stage.rawValue) oldBeforeDeadline=\(completeOldBeforeDeadline)")
      }
    }
  }

  func testW14CancelledTaskCannotCommitNormalLateResultAtAnyStage() async throws {
    for stage in PendingStage.allCases {
      for success in [false, true] {
        resetOwnershipHarness()
        seedStoredArtifact()
        let model = makeViewModel()
        let task = await startPending(stage, model: model)
        let recordBeforeCancel = store.record
        let importsBeforeCancel = importedBundleBytes
        task.cancel()
        finishPending(stage, success: success)
        await task.value
        XCTAssertNil(ports.installedPermit, "W14 cancelled \(stage) result=\(success)")
        XCTAssertTrue(installCalls.isEmpty)
        XCTAssertEqual(store.record, recordBeforeCancel, "W14 no post-cancel persistence")
        XCTAssertEqual(importedBundleBytes, importsBeforeCancel, "W14 no next stage after cancel")
        XCTAssertEqual(model.status, .idle, "W14 cancelled workflow retires locally")
        print("W14 stage=\(stage.rawValue) success=\(success)")
      }
    }
  }

  func testW11ClockWhileBackgroundNeverInstallsAtAnyStage() async throws {
    for stage in PendingStage.allCases {
      resetOwnershipHarness()
      seedStoredArtifact()
      let model = makeViewModel()
      let task = await startPending(stage, model: model)
      model.sceneDidEnterBackground()
      await model.systemClockDidChange()
      finishPending(stage, success: true)
      await task.value
      await model.systemClockDidChange()
      XCTAssertNil(ports.installedPermit, "W11 \(stage) background clock")
      XCTAssertTrue(installCalls.isEmpty)
      XCTAssertFalse(expiry.isScheduled)
      print("W11 stage=\(stage.rawValue)")
    }
  }

  func testTwoClockChangesDuringSelectionSaveOnlyWhenTheStoreIsEmpty() async throws {
    for hasPrevious in [false, true] {
      resetOwnershipHarness()
      let fileURL = temporaryStoreURL()
      defer { try? FileManager.default.removeItem(at: fileURL) }
      store = VenuePublicArtifactStore(fileURL: fileURL)
      if hasPrevious { seedStoredArtifact() }
      let model = makeViewModel()
      let pending = await startPending(.evaluation, model: model)
      ports.evaluationReplies = [.deferred]
      await model.systemClockDidChange()
      finishPending(.evaluation, success: true)
      await ports.waitForCallCount(4)
      await model.systemClockDidChange()
      let second = try XCTUnwrap(ports.pendingEvaluationIDs.first)
      XCTAssertTrue(ports.completeEvaluation(id: second, with: .permitted(fixture.permit())))
      await pending.value

      XCTAssertNil(ports.installedPermit)
      let restored = try XCTUnwrap(VenuePublicArtifactStore(fileURL: fileURL).record)
      XCTAssertEqual(restored.artifact, hasPrevious ? fixture.artifact : replacementArtifact)
    }
  }

  func testW18RepeatedStalePermitsConsumeAtMostOneImmediateRetry() async throws {
    let model = makeViewModel()
    clockReading = .available(unixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds)
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    // A finite tail makes the defective recursion terminate, so RED is an
    // assertion about excess work, never a test process hang or stack crash.
    ports.evaluationReplies = [
      .immediate(.permitted(fixture.permit())),
      .immediate(.permitted(fixture.permit())),
      .immediate(.permitted(fixture.permit())),
      .immediate(.blocked(VenueServingRejection(reason: .expired)!)),
    ]
    await supply(model)
    let evaluations = ports.calls.filter { if case .evaluating = $0 { return true }; return false }
    XCTAssertEqual(evaluations.count, 2, "W18 initial evaluation plus one fresh retry")
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
  }

  /// A delayed first verification can return a permit after its window has
  /// ended. The VM must perform only one fresh decision, then surface a
  /// terminal expired state without installing or spinning on the registry.
  func testW20DelayedVerificationCrossingDeadlineStopsAfterOneFreshDecision() async throws {
    let model = makeViewModel()
    let pending = await startPending(.evaluation, model: model)
    ports.evaluationReplies = [.immediate(.blocked(try rejection(.expired)))]
    clockReading = .available(unixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds)

    finishPending(.evaluation, success: true)
    await pending.value

    let evaluations = ports.calls.filter { if case .evaluating = $0 { return true }; return false }
    XCTAssertEqual(evaluations.count, 2)
    XCTAssertTrue(installCalls.isEmpty)
    XCTAssertEqual(model.status, .blocked(try rejection(.expired)))
    XCTAssertFalse(expiry.isScheduled)
  }

  func testW19NonfutureNotStartedDoesNotArmAnImmediateLoop() async throws {
    for offset in [Int64(0), -1] {
      resetOwnershipHarness()
      let model = makeViewModel()
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.blocked(
        VenueServingRejection(reason: .notStarted, recheckAtUnixSeconds: now + offset)!
      ))]
      await supply(model)
      XCTAssertFalse(expiry.isScheduled, "W19 recheck offset=\(offset) cannot enqueue immediate retries")
      XCTAssertNil(ports.installedPermit)
      print("W19 offset=\(offset)")
    }
  }
}


extension VenueSignedServingViewModelTests {
  func testW05DuplicateAcquisitionAllResultAndCompletionOrders() async throws {
    for oldFirst in [false, true] {
      for oldSuccess in [false, true] {
        for currentSuccess in [false, true] {
          resetOwnershipHarness()
          seedStoredArtifact()
          let model = makeViewModel()
          acquisition.replies = [.deferred, .deferred]
          ports.importReplies = [.immediate(.imported(fixture.imported()))]
          ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
          let first = Task {
            await model.supply(bundleSource: URL(string: "https://old.example/b")!,
                               handoffSource: URL(string: "https://old.example/h")!, sourceDescription: "old")
          }
          await acquisition.waitForAcquisitionCount(1)
          let second = Task {
            await model.supply(bundleSource: URL(string: "https://current.example/b")!,
                               handoffSource: URL(string: "https://current.example/h")!, sourceDescription: "current")
          }
          await acquisition.waitForAcquisitionCount(2)
          for id in oldFirst ? [0, 1] : [1, 0] {
            let success = id == 0 ? oldSuccess : currentSuccess
            if success {
              XCTAssertTrue(acquisition.completeAcquisition(
                id: id, with: id == 0 ? fixture.artifact : replacementArtifact
              ))
            } else { XCTAssertTrue(acquisition.failAcquisition(id: id, with: .transportFailure)) }
            if id == 0 { await first.value } else { await second.value }
            if oldFirst && id == 0 {
              // The stale completion cannot release the pending current work.
              await model.sceneWillEnterForeground()
              await model.systemClockDidChange()
              XCTAssertTrue(importedBundleBytes.isEmpty, "W05 obsolete completion released current workflow")
            }
          }
          XCTAssertFalse(importedBundleBytes.contains(fixture.artifact.bundleBytes))
          XCTAssertEqual(store.record?.sourceDescription, currentSuccess ? "current" : "previous.example")
          XCTAssertEqual(store.record?.bundleBytes, currentSuccess ? replacementArtifact.bundleBytes : fixture.artifact.bundleBytes)
          XCTAssertEqual(installCalls.count, currentSuccess ? 1 : 0)
          print("W05 oldFirst=\(oldFirst) oldSuccess=\(oldSuccess) currentSuccess=\(currentSuccess)")
        }
      }
    }
  }

  func testW06ObsoleteAcquisitionCannotReleaseCurrentImportOrEvaluation() async throws {
    for stage in [PendingStage.importing, .evaluation] {
      for oldSuccess in [false, true] {
        resetOwnershipHarness()
        let model = makeViewModel()
        let old = await startPending(.acquisition, model: model)
        acquisition.replies = [.artifact(replacementArtifact)]
        ports.importReplies = stage == .importing ? [.deferred] : [.immediate(.imported(fixture.imported()))]
        ports.evaluationReplies = stage == .evaluation ? [.deferred] : [.immediate(.permitted(fixture.permit()))]
        let second = Task {
          await model.supply(bundleSource: URL(string: "https://current.example/b")!,
                             handoffSource: URL(string: "https://current.example/h")!, sourceDescription: "current")
        }
        await ports.waitForCallCount(stage == .importing ? 3 : 4)
        let before = ports.calls.count
        finishPending(.acquisition, success: oldSuccess)
        await old.value
        await model.sceneWillEnterForeground()
        XCTAssertEqual(ports.calls.count, before, "W06 obsolete task must not unlock current \(stage)")
        if stage == .importing {
          XCTAssertTrue(ports.completeImport(id: 0, with: .imported(fixture.imported())))
        } else {
          XCTAssertTrue(ports.completeEvaluation(id: 1, with: .permitted(fixture.permit())))
        }
        await second.value
        XCTAssertNotNil(ports.installedPermit)
        XCTAssertEqual(store.record?.sourceDescription, "current")
        print("W06 stage=\(stage.rawValue) oldSuccess=\(oldSuccess)")
      }
    }
  }

  func testW07ExplicitReloadOwnsEveryLateResultPartition() async throws {
    for stage in PendingStage.allCases {
      for success in [false, true] {
        resetOwnershipHarness()
        seedStoredArtifact()
        let model = makeViewModel()
        let old = await startPending(stage, model: model)
        let selectedRecord = store.record
        ports.importReplies = [.immediate(.imported(fixture.imported()))]
        ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
        await model.restoreFromStorage()
        let selectedStatus = model.status
        let count = ports.calls.count
        finishPending(stage, success: success)
        await old.value
        XCTAssertEqual(model.status, selectedStatus)
        XCTAssertEqual(store.record, selectedRecord)
        XCTAssertEqual(ports.calls.count, count, "W07 no obsolete side effects")
        XCTAssertNotNil(ports.installedPermit)
        print("W07 stage=\(stage.rawValue) oldSuccess=\(success)")
      }
    }
  }

  func testW09StopRetiresEveryLateResultPartition() async throws {
    for stage in PendingStage.allCases {
      for success in [false, true] {
        resetOwnershipHarness()
        seedStoredArtifact()
        let model = makeViewModel()
        let old = await startPending(stage, model: model)
        model.stop()
        let recordAtStop = store.record
        let countAtStop = ports.calls.count
        finishPending(stage, success: success)
        await old.value
        await model.sceneWillEnterForeground()
        await model.systemClockDidChange()
        XCTAssertEqual(model.status, .idle)
        XCTAssertEqual(store.record, recordAtStop)
        XCTAssertEqual(ports.calls.count, countAtStop)
        XCTAssertNil(ports.installedPermit)
        print("W09 stage=\(stage.rawValue) success=\(success)")
      }
    }
  }

  func testW10BackgroundRetainsSelectedWorkAcrossAllStagesAndForegroundOrders() async throws {
    for stage in PendingStage.allCases {
      for foregroundFirst in [false, true] {
        resetOwnershipHarness()
        seedStoredArtifact()
        let model = makeViewModel()
        let old = await startPending(stage, model: model)
        if stage == .evaluation { ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))] }
        model.sceneDidEnterBackground()
        if foregroundFirst { await model.sceneWillEnterForeground() }
        finishPending(stage, success: true)
        await old.value
        if !foregroundFirst {
          XCTAssertNil(ports.installedPermit)
          XCTAssertEqual(store.record?.sourceDescription, "previous.example", "no verdict yet")
          await model.sceneWillEnterForeground()
        }
        XCTAssertEqual(store.record?.bundleBytes, replacementArtifact.bundleBytes)
        XCTAssertFalse(importedBundleBytes.contains(fixture.artifact.bundleBytes), "W10 no automatic A fallback")
        XCTAssertNotNil(ports.installedPermit, "W10 selected workflow resumes \(stage)")
        print("W10 stage=\(stage.rawValue) foregroundFirst=\(foregroundFirst)")
      }
    }
  }

  func testW15QueuedExpiryCannotReviveStoppedOrReplacedWorkflow() async throws {
    for replacement in ["stop", "supply", "reload"] {
      resetOwnershipHarness()
      let model = makeViewModel()
      ports.importReplies = [.immediate(.imported(fixture.imported()))]
      ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
      await supply(model)
      let queued = try XCTUnwrap(expiry.takeQueuedFire())
      if replacement == "stop" {
        model.stop()
      } else {
        ports.importReplies = [.immediate(.rejected(.definitionRejected))]
        if replacement == "supply" { await supply(model) }
        else { await model.restoreFromStorage() }
      }
      let count = ports.calls.count
      let status = model.status
      await queued()
      XCTAssertEqual(ports.calls.count, count)
      XCTAssertEqual(model.status, status)
      XCTAssertNil(ports.installedPermit)
      print("W15 replacement=\(replacement)")
    }
  }
}


extension VenueSignedServingViewModelTests {
  func testW13SessionLossRetiresPendingWorkAndRejectsLateResults() async throws {
    for stage in PendingStage.allCases {
      resetOwnershipHarness()
      seedStoredArtifact()
      let model = makeViewModel()
      model.beginSession(isForeground: true)
      let old = await startPending(stage, model: model)
      model.endSession()
      let recordAtLoss = store.record
      let countAtLoss = ports.calls.count
      XCTAssertEqual(model.status, .idle, "W13 synchronous session retirement")
      finishPending(stage, success: true)
      await old.value
      XCTAssertEqual(model.status, .idle)
      XCTAssertNil(ports.installedPermit)
      XCTAssertEqual(store.record, recordAtLoss)
      XCTAssertEqual(ports.calls.count, countAtLoss)
      // A new destination session starts stopped; it never restores by itself.
      model.beginSession(isForeground: true)
      await model.sceneWillEnterForeground()
      XCTAssertEqual(model.status, .idle)
      XCTAssertNil(ports.installedPermit)
      print("W13 stage=\(stage.rawValue)")
    }
  }

  func testW13SessionLossClearsCurrentEffectImmediately() async throws {
    let model = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    XCTAssertNotNil(ports.installedPermit)
    model.endSession()
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertEqual(model.status, .idle)
  }
}


extension VenueSignedServingViewModelTests {
  func testInvalidConfiguredReplacementCannotClaimFailureWhileAnOlderPermitIsServing() async throws {
    let model = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)

    let permitBefore = ports.installedPermit
    let statusBefore = model.status
    XCTAssertNotNil(permitBefore)
    XCTAssertTrue(expiry.isScheduled)

    await model.supplyConfigured(
      canonicalEventIdHex: fixture.identity.eventIdHex,
      bundleURLTemplate: "http://venue.example/artifacts/{eventId}",
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )

    XCTAssertEqual(model.status, statusBefore, "invalid input must not contradict the active permit")
    XCTAssertEqual(ports.installedPermit?.identity.eventIdHex, permitBefore?.identity.eventIdHex)
    XCTAssertTrue(expiry.isScheduled)
  }

  func testConfiguredBundleTemplateUsesCanonicalEventIDForAcquisition() async throws {
    let model = makeViewModel()
    acquisition.replies = [.artifact(fixture.artifact)]
    ports.importReplies = [.immediate(.rejected(.definitionRejected))]
    let eventId = String(repeating: "ab", count: 32)
    let task = Task {
      await model.supplyConfigured(
        canonicalEventIdHex: eventId,
        bundleURLTemplate: "https://venue.example/artifacts/{eventId}",
        handoffSource: URL(string: "https://venue.example/handoff")!,
        sourceDescription: "venue.example"
      )
    }
    await acquisition.waitForAcquisitionCount(1)
    XCTAssertEqual(acquisition.requestedSources.first?.bundle.absoluteString,
                   "https://venue.example/artifacts/\(eventId)")
    XCTAssertEqual(acquisition.requestedSources.first?.handoff?.absoluteString,
                   "https://venue.example/handoff")
    _ = await task.value
  }

  func testConfiguredBundleTemplateRejectsNonHTTPSAndMalformedEventID() throws {
    let eventId = String(repeating: "ab", count: 32)
    XCTAssertNil(VenueBundleURLTemplate.url(template: "http://venue.example/{eventId}", eventIdHex: eventId))
    XCTAssertNil(VenueBundleURLTemplate.url(template: "https://venue.example/{eventId}", eventIdHex: "not-an-event-id"))
  }

  func testConfiguredAcquisitionFailureLeavesManualHandoffRescueAvailable() async throws {
    let model = makeViewModel()
    acquisition.replies = [.failure(.transportFailure)]
    await model.supplyConfigured(
      canonicalEventIdHex: String(repeating: "cd", count: 32),
      bundleURLTemplate: "https://venue.example/artifacts/{eventId}",
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )
    XCTAssertEqual(model.status, .acquisitionFailed(.transportFailure))
    XCTAssertTrue(acquisition.requestedSources.count == 1)
  }

  func testConfiguredAcquisitionRejectsAValidBundleForAnotherEvent() async throws {
    let model = makeViewModel()
    acquisition.replies = [.artifact(fixture.artifact)]
    let otherIdentity = VenueArtifactIdentity(
      eventIdHex: String(repeating: "ef", count: 32),
      definitionSequence: fixture.identity.definitionSequence,
      bundleDigestHex: fixture.identity.bundleDigestHex
    )
    ports.importReplies = [.immediate(.imported(VenueImportedBundle(
      identity: otherIdentity, publicArtifact: fixture.artifact
    )))]
    await model.supplyConfigured(
      canonicalEventIdHex: fixture.identity.eventIdHex,
      bundleURLTemplate: "https://venue.example/artifacts/{eventId}",
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )
    XCTAssertEqual(model.status, .acquisitionFailed(.eventIdentityMismatch))
    XCTAssertNil(store.record)
    XCTAssertTrue(installCalls.isEmpty)
  }

  func testW22FailedSaveIsVisibleAndDoesNotMasqueradeAsDurableReplacement() throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let url = directory.appendingPathComponent("artifact.json")
    // Missing parent reliably fails atomic write without changing permissions.
    let failingStore = VenuePublicArtifactStore(fileURL: url)
    let record = VenuePublicArtifactRecord(
      bundleBytes: fixture.artifact.bundleBytes, handoffBytes: fixture.artifact.handoffBytes,
      sourceDescription: "memory-only", storedAt: Date()
    )
    failingStore.store(record)
    XCTAssertEqual(failingStore.record, record, "W22 current session retains public bytes")
    XCTAssertNotNil(failingStore.persistenceWriteFailure, "W22 write failure must be visible")
    XCTAssertNil(VenuePublicArtifactStore(fileURL: url).record, "W22 no false restart retention")
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    failingStore.store(record)
    XCTAssertNil(failingStore.persistenceWriteFailure, "W22 an explicit successful retry clears failure")
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: url).record, record)
  }

  func testAsynchronousRadioStopAfterInstallClearsServingLease() async throws {
    let viewModel = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]

    await supply(viewModel)
    XCTAssertEqual(viewModel.status, .serving(
      displayName: VenueServingContractFixture.displayName,
      stopAtUnixSeconds: VenueServingContractFixture.exclusiveStopUnixSeconds
    ))
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertTrue(expiry.isScheduled)

    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .stopped)))

    XCTAssertEqual(viewModel.status, .idle)
    XCTAssertNil(ports.installedPermit)
    XCTAssertFalse(expiry.isScheduled)
    XCTAssertEqual(viewModel.radio.state, .stopped)
  }
}


extension VenueSignedServingViewModelTests {
  func testW14CancellationRetiresAuthorityBeforeNoncooperativeOperationReturns() async throws {
    for stage in PendingStage.allCases {
      resetOwnershipHarness()
      seedStoredArtifact()
      let model = makeViewModel()
      let pending = await startPending(stage, model: model)
      pending.cancel()
      // Cancellation retirement runs on MainActor. No external result is
      // delivered until this local-authority assertion has completed.
      for _ in 0..<100 where model.status != .idle { await Task.yield() }
      XCTAssertEqual(model.status, .idle)
      XCTAssertNil(ports.installedPermit)
      let calls = ports.calls.count
      await model.sceneWillEnterForeground()
      XCTAssertEqual(ports.calls.count, calls)
      finishPending(stage, success: true)
      await pending.value
      XCTAssertEqual(model.status, .idle)
      XCTAssertNil(ports.installedPermit)
    }
  }

  func testClockDiscontinuityDuringEvaluationRequiresFreshDecision() async throws {
    resetOwnershipHarness()
    let model = makeViewModel()
    let pending = await startPending(.evaluation, model: model)
    ports.evaluationReplies = [.immediate(.blocked(VenueServingRejection(reason: .expired)!))]
    await model.systemClockDidChange()
    finishPending(.evaluation, success: true)
    await pending.value
    XCTAssertNil(ports.installedPermit)
    XCTAssertEqual(model.status, .blocked(VenueServingRejection(reason: .expired)!))
    let decisions = ports.calls.filter { if case .evaluating = $0 { return true }; return false }
    XCTAssertEqual(decisions.count, 2)
  }
}

// MARK: - beid#702: screen 14's Saved pack area reads storage and nothing else

extension VenueSignedServingViewModelTests {
  private func savedPackRecord(_ source: String = "link, bundle from organizer.example") -> VenuePublicArtifactRecord {
    VenuePublicArtifactRecord(
      bundleBytes: fixture.artifact.bundleBytes,
      handoffBytes: fixture.artifact.handoffBytes,
      sourceDescription: source,
      storedAt: Date(timeIntervalSince1970: 1_790_000_000)
    )
  }

  /// Screen 14's objects over `store`, with every port scripted, exactly as
  /// production builds them apart from the ports.
  private func makeOrganizerTools(store: VenuePublicArtifactStore) -> OrganizerToolsObjects {
    OrganizerToolsObjects(store: store) { [unowned self] store in
      VenueSignedServingViewModel(
        verifier: ports,
        broadcasting: ports,
        acquisition: acquisition,
        store: store,
        clock: { [unowned self] in self.clockReading },
        expiry: expiry,
        requiresStartConfirmation: false
      )
    }
  }

  private func temporaryStoreURL() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("venue-artifact-702-\(UUID().uuidString).json")
  }

  // T1 — the four states and their order.
  func testSavedPackRowStateResolvesEveryStateInPriorityOrder() {
    let record = savedPackRecord()
    XCTAssertFalse(record.sourceDescription.isEmpty, "a real record must be the input")
    let resolve = SavedPackRowState.resolve

    // S0
    XCTAssertEqual(resolve(nil, false, false, false), SavedPackRowState.none)
    // S1: nothing held, and the unreadable file was set aside.
    XCTAssertEqual(resolve(nil, false, false, true), .unreadable)
    // S1: nothing held, and the unreadable file was left in place (writes suspended).
    XCTAssertEqual(resolve(nil, false, true, false), .unreadable)
    // S2: the source and time are the record's own, not substitutes.
    XCTAssertEqual(
      resolve(record, false, false, false),
      .saved(source: record.sourceDescription, storedAt: record.storedAt)
    )
    guard case .saved(let source, let storedAt) = resolve(record, false, false, false) else {
      return XCTFail("a durable record must resolve to .saved")
    }
    XCTAssertEqual(source, "link, bundle from organizer.example")
    XCTAssertEqual(storedAt, Date(timeIntervalSince1970: 1_790_000_000))
    // S3 over S2: a failed or suspended write still leaves `record` set.
    XCTAssertEqual(resolve(record, true, false, false), .notSaved(source: record.sourceDescription))
    XCTAssertEqual(resolve(record, false, true, false), .notSaved(source: record.sourceDescription))
    XCTAssertEqual(resolve(record, true, true, true), .notSaved(source: record.sourceDescription))
    // S2 over S1: a record held after a quarantine is what this device has now.
    XCTAssertEqual(
      resolve(record, false, false, true),
      .saved(source: record.sourceDescription, storedAt: record.storedAt)
    )
    // A failure with nothing held is not a pack that was not saved.
    XCTAssertEqual(resolve(nil, true, false, false), SavedPackRowState.none)
    XCTAssertEqual(resolve(nil, true, true, true), .unreadable)
  }

  // T1 — the store's real properties reach the resolver.
  func testSavedPackRowStateReadsTheStoresRealState() throws {
    // S0 on a fresh store.
    XCTAssertEqual(makeOrganizerTools(store: VenuePublicArtifactStore(fileURL: temporaryStoreURL())).savedPack, SavedPackRowState.none)

    // S2 after a durable write, read back through a fresh load.
    let url = temporaryStoreURL()
    defer { try? FileManager.default.removeItem(at: url) }
    let record = savedPackRecord()
    VenuePublicArtifactStore(fileURL: url).store(record)
    let reloaded = VenuePublicArtifactStore(fileURL: url)
    XCTAssertEqual(reloaded.record, record, "the record must really have been written")
    XCTAssertEqual(
      makeOrganizerTools(store: reloaded).savedPack,
      .saved(source: record.sourceDescription, storedAt: record.storedAt)
    )

    // S3 from a real failed write (missing parent directory, as in W22).
    let failingURL = FileManager.default.temporaryDirectory
      .appendingPathComponent(UUID().uuidString).appendingPathComponent("artifact.json")
    let failing = VenuePublicArtifactStore(fileURL: failingURL)
    failing.store(record)
    XCTAssertNotNil(failing.record)
    XCTAssertNotNil(failing.persistenceWriteFailure)
    XCTAssertEqual(makeOrganizerTools(store: failing).savedPack, .notSaved(source: record.sourceDescription))

    // S1 from a real quarantine.
    let corruptURL = temporaryStoreURL()
    try Data("not a record".utf8).write(to: corruptURL)
    let quarantined = VenuePublicArtifactStore(fileURL: corruptURL)
    let movedTo = try XCTUnwrap(quarantined.quarantinedFileURL, "the corrupt file must really be quarantined")
    defer { try? FileManager.default.removeItem(at: movedTo) }
    XCTAssertNil(quarantined.record)
    XCTAssertEqual(makeOrganizerTools(store: quarantined).savedPack, .unreadable)

    // S1 from a real unpreserved load: a DIRECTORY at the store's path exists,
    // cannot be read as data, and that read error is not a DecodingError, so
    // nothing is quarantined and writes are suspended instead.
    let blockedURL = temporaryStoreURL()
    try FileManager.default.createDirectory(at: blockedURL, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: blockedURL) }
    let unpreserved = VenuePublicArtifactStore(fileURL: blockedURL)
    XCTAssertTrue(unpreserved.isPersistenceSuspended, "the unreadable path must really suspend writes")
    XCTAssertNil(unpreserved.quarantinedFileURL, "a read failure that is not a decode failure is left in place")
    XCTAssertNil(unpreserved.record)
    XCTAssertEqual(makeOrganizerTools(store: unpreserved).savedPack, .unreadable)
  }

  // T1 (view) — `OrganizerToolsView` itself renders `tools.savedPack` when
  // there is no fixture. Every test above reads `OrganizerToolsObjects
  // .savedPack` directly, so none of them would notice if the VIEW's own
  // `savedPackFixture ?? tools.savedPack` were mutated to
  // `savedPackFixture ?? .none` — the fixture branch never fires here
  // (no `-beid-organizer-frame` argument), so that mutation would render
  // `.none` even though a real record is saved.
  func testOrganizerToolsViewRendersTheStoresRealStateWithNoFixture() throws {
    XCTAssertFalse(
      ProcessInfo.processInfo.arguments.contains("-beid-organizer-frame"),
      "this test only proves something if it is not on the fixture branch"
    )
    let record = savedPackRecord()
    store.store(record)
    XCTAssertNotNil(store.record, "a stored pack must exist, or there is nothing for the view to render")

    let tools = makeOrganizerTools(store: store)
    let view = OrganizerToolsView(toolsForTesting: tools)

    XCTAssertEqual(
      view.savedPackForTesting,
      .saved(source: record.sourceDescription, storedAt: record.storedAt),
      "with no fixture, the view must render the store's real state, not a fixture default"
    )
  }

  // T2 — building 14 and reading its state fetches nothing, verifies nothing
  // and touches no radio.
  func testOrganizerToolsReadsStorageWithoutFetchingVerifyingOrBroadcasting() async throws {
    store.store(savedPackRecord())
    XCTAssertNotNil(store.record, "a stored pack must exist, or there is nothing 14 could act on")

    let tools = makeOrganizerTools(store: store)
    XCTAssertEqual(tools.savedPack, .saved(source: savedPackRecord().sourceDescription, storedAt: savedPackRecord().storedAt))
    // Give any work construction may have started a chance to reach a port.
    for _ in 0..<10 { await Task.yield() }
    XCTAssertEqual(tools.savedPack, .saved(source: savedPackRecord().sourceDescription, storedAt: savedPackRecord().storedAt))

    XCTAssertTrue(ports.calls.isEmpty, "14 must not import, evaluate, install or clear: \(ports.calls)")
    XCTAssertTrue(acquisition.requestedSources.isEmpty, "14 must not fetch")
    XCTAssertEqual(tools.serving.status, .idle)

    // Positive control: the same doubles DO count when 14b acts, so the zeros
    // above are not a broken counter.
    ports.importReplies = [.immediate(.rejected(.registryUnavailable))]
    await tools.serving.restoreFromStorage()
    XCTAssertTrue(
      ports.calls.contains(.importing(id: 0, bundle: fixture.artifact.bundleBytes, handoff: fixture.artifact.handoffBytes)),
      "14b's reload must reach the verifier through these doubles: \(ports.calls)"
    )
    acquisition.replies = [.failure(.transportFailure)]
    await tools.serving.supply(
      bundleSource: URL(string: "https://venue.example/bundle")!,
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )
    XCTAssertEqual(acquisition.requestedSources.count, 1, "14b's supply must reach acquisition through this double")
  }

  /// 14 and 14b share ONE store: what 14b saves is what 14 then reports.
  func testOrganizerToolsViewModelWritesTheSameStoreFourteenReads() async throws {
    let tools = makeOrganizerTools(store: store)
    XCTAssertTrue(tools.store === store)
    XCTAssertEqual(tools.savedPack, SavedPackRowState.none)
    ports.importReplies = [.immediate(.rejected(.registryUnavailable))]
    acquisition.replies = [.artifact(fixture.artifact)]

    await tools.serving.supply(
      bundleSource: URL(string: "https://venue.example/bundle")!,
      handoffSource: URL(string: "https://venue.example/handoff")!,
      sourceDescription: "venue.example"
    )

    let record = try XCTUnwrap(tools.store.record, "14b's supply must have stored into 14's store")
    XCTAssertEqual(tools.savedPack, .saved(source: "venue.example", storedAt: record.storedAt))
  }

  // T3 — building 14 and reading its state writes nothing.
  func testOrganizerToolsLeavesTheStoredFileUntouched() async throws {
    let url = temporaryStoreURL()
    defer { try? FileManager.default.removeItem(at: url) }
    VenuePublicArtifactStore(fileURL: url).store(savedPackRecord())
    let before = try Data(contentsOf: url)
    let inodeBefore = try FileManager.default.attributesOfItem(atPath: url.path)[.systemFileNumber] as? Int
    XCTAssertFalse(before.isEmpty, "the stored file must exist and hold the record")
    XCTAssertNotNil(inodeBefore)

    let tools = makeOrganizerTools(store: VenuePublicArtifactStore(fileURL: url))
    XCTAssertEqual(tools.savedPack, .saved(source: savedPackRecord().sourceDescription, storedAt: savedPackRecord().storedAt))
    for _ in 0..<10 { await Task.yield() }
    _ = tools.savedPack

    XCTAssertEqual(try Data(contentsOf: url), before, "14 must not rewrite the stored pack")
    // An atomic write replaces the file even with identical bytes.
    let inodeAfter = try FileManager.default.attributesOfItem(atPath: url.path)[.systemFileNumber] as? Int
    XCTAssertEqual(inodeAfter, inodeBefore, "14 must not replace the stored file")
  }

  // T6's isolation — a UI-test launch gets its own store file; any other
  // launch keeps the default one.
  func testOrganizerStoreURLIsIsolatedOnlyUnderUITest() throws {
    XCTAssertNil(OrganizerToolsObjects.storeURL(arguments: []))
    XCTAssertNil(OrganizerToolsObjects.storeURL(arguments: ["Beid", "-beid-organizer-frame", "14-saved"]))

    let arguments = ["Beid", "-beid-ui-test"]
    let first = try XCTUnwrap(OrganizerToolsObjects.storeURL(arguments: arguments), "a UI-test launch must get its own file")
    let second = try XCTUnwrap(OrganizerToolsObjects.storeURL(arguments: arguments))

    let temporary = FileManager.default.temporaryDirectory.standardizedFileURL
    XCTAssertEqual(first.deletingLastPathComponent().standardizedFileURL, temporary)
    XCTAssertEqual(second.deletingLastPathComponent().standardizedFileURL, temporary)
    XCTAssertEqual(first.pathExtension, "json")
    XCTAssertTrue(first.lastPathComponent.hasPrefix("beid-venue-public-artifact-"), first.lastPathComponent)

    let documents = try XCTUnwrap(FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first)
    let defaultURL = documents.appendingPathComponent("venue-public-artifact.json")
    XCTAssertNotEqual(first.standardizedFileURL, defaultURL.standardizedFileURL, "a UI test must never write the real file")
    XCTAssertNotEqual(second.standardizedFileURL, defaultURL.standardizedFileURL)
    // A new UUID per call: one launch shares a file only because
    // `productionStoreURL` computes it once.
    XCTAssertNotEqual(first, second)

    // The isolated file really starts empty and holds what is stored into it.
    defer { try? FileManager.default.removeItem(at: first) }
    XCTAssertFalse(FileManager.default.fileExists(atPath: first.path))
    let isolated = VenuePublicArtifactStore(fileURL: first)
    XCTAssertNil(isolated.record)
    XCTAssertEqual(makeOrganizerTools(store: isolated).savedPack, SavedPackRowState.none)
    isolated.store(savedPackRecord())
    XCTAssertTrue(FileManager.default.fileExists(atPath: first.path), "the store must write to the isolated file")
    XCTAssertEqual(VenuePublicArtifactStore(fileURL: first).record, savedPackRecord())
  }

  /// A started broadcast whose sheet stands in a window that can change its width.
  private func startBroadcastInSheet(isWide: Bool = true) async -> VenueSignedServingViewModel {
    let model = makeViewModel(requiresStartConfirmation: true)
    XCTAssertTrue(model.sheetDidAppear(isNew: true, isForeground: true))
    model.windowFitsFullScreen = isWide
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    XCTAssertFalse(model.showsFullScreen, "a checked pack stays in the sheet until Start")
    await model.startBroadcasting()
    XCTAssertEqual(installCalls.count, 1)
    XCTAssertEqual(model.showsFullScreen, isWide)
    return model
  }

  private var clearCount: Int { ports.calls.filter { $0 == .clearing }.count }

  private enum ScreenEvent {
    case resize(isWide: Bool), appears(VenueSignedServingViewModel.BroadcastScreen)
    case leaves(VenueSignedServingViewModel.BroadcastScreen)
  }

  /// Plays the events. No screen that leaves may end the session, and a check
  /// from a time without a screen may not end it once a screen is back.
  private func play(_ events: [ScreenEvent], on model: VenueSignedServingViewModel, _ name: String) {
    var checks: [Int] = []
    for event in events {
      switch event {
      case .resize(let isWide): model.windowFitsFullScreen = isWide
      case .appears(.sheet):
        XCTAssertFalse(model.sheetDidAppear(isNew: false, isForeground: true), "\(name): it has begun already")
      case .appears(.fullScreen): model.screenDidAppear(.fullScreen)
      case .leaves(let screen): XCTAssertFalse(model.screenDidDisappear(screen), name)
      }
      if let period = model.hiddenSince {
        checks.append(period)
      } else {
        for check in checks { XCTAssertFalse(model.endIfHidden(since: check), name) }
      }
    }
  }

  /// A window that becomes wide and narrow leaves the broadcast alone in
  /// whichever order its two screens appear and leave.
  func testResizingNeitherStartsNorEndsTheBroadcastInAnyOrder() async {
    let orders: [(String, [ScreenEvent])] = [
      ("the sheet stays below the full screen", [
        .resize(isWide: true), .appears(.fullScreen), .resize(isWide: false), .leaves(.fullScreen),
      ]),
      ("each screen appears before the other leaves", [
        .resize(isWide: true), .appears(.fullScreen), .leaves(.sheet),
        .resize(isWide: false), .appears(.sheet), .leaves(.fullScreen),
      ]),
      ("each screen leaves before the other appears", [
        .resize(isWide: true), .leaves(.sheet), .appears(.fullScreen),
        .resize(isWide: false), .leaves(.fullScreen), .appears(.sheet),
      ]),
      ("the window is narrow again before the sheet has left", [
        .resize(isWide: true), .appears(.fullScreen), .resize(isWide: false), .leaves(.sheet),
        .leaves(.fullScreen), .appears(.sheet),
      ]),
      ("the window is wide again before the full screen has left", [
        .resize(isWide: true), .appears(.fullScreen), .resize(isWide: false), .resize(isWide: true),
        .leaves(.fullScreen), .appears(.fullScreen), .resize(isWide: false), .leaves(.fullScreen),
      ]),
    ]
    for (name, events) in orders {
      ports = ScriptedVenuePorts()
      let model = await startBroadcastInSheet(isWide: false)
      let clears = clearCount
      let installed = ports.installedPermit
      play(events + events, on: model, name)
      XCTAssertNil(model.hiddenSince, name)
      XCTAssertFalse(model.showsFullScreen, name)
      XCTAssertEqual(installCalls.count, 1, name)
      XCTAssertEqual(clearCount, clears, name)
      XCTAssertNotNil(installed, name)
      XCTAssertTrue(ports.installedPermit === installed, name)
    }
  }

  /// A check that belongs to an earlier change of screens leaves the next one
  /// its own time.
  func testACheckFromAnEarlierChangeOfScreensEndsNothing() async throws {
    let model = await startBroadcastInSheet()
    let clears = clearCount
    XCTAssertFalse(model.screenDidDisappear(.sheet))
    let first = try XCTUnwrap(model.hiddenSince)
    model.screenDidAppear(.fullScreen)
    model.windowFitsFullScreen = false
    XCTAssertFalse(model.screenDidDisappear(.fullScreen))
    let second = try XCTUnwrap(model.hiddenSince)

    XCTAssertFalse(model.endIfHidden(since: first))
    XCTAssertEqual(clearCount, clears)
    XCTAssertTrue(model.endIfHidden(since: second), "no screen followed")
    XCTAssertEqual(clearCount, clears + 1)
    XCTAssertFalse(model.endIfHidden(since: second), "one end")
  }

  /// The route is dismissed as a whole. In a window that never was wide the
  /// sheet ends the session at once, as it did before.
  func testLeavingTheRouteEndsTheBroadcastOnce() async throws {
    let narrow = await startBroadcastInSheet(isWide: false)
    let narrowClears = clearCount
    XCTAssertTrue(narrow.screenDidDisappear(.sheet))
    XCTAssertEqual(clearCount, narrowClears + 1)
    XCTAssertNil(ports.installedPermit)

    let routes: [(String, [ScreenEvent])] = [
      ("the sheet, while the full screen opens", [.leaves(.sheet)]),
      ("the sheet first", [.appears(.fullScreen), .leaves(.sheet), .leaves(.fullScreen)]),
      ("the full screen first", [.appears(.fullScreen), .leaves(.fullScreen), .leaves(.sheet)]),
      ("the sheet of a window that was wide", [
        .appears(.fullScreen), .resize(isWide: false), .leaves(.fullScreen), .leaves(.sheet),
      ]),
    ]
    for (name, events) in routes {
      ports = ScriptedVenuePorts()
      let model = await startBroadcastInSheet()
      let clears = clearCount
      play(events, on: model, name)
      XCTAssertTrue(model.endIfHidden(since: try XCTUnwrap(model.hiddenSince, name)), name)
      XCTAssertEqual(clearCount, clears + 1, name)
      XCTAssertNil(ports.installedPermit, name)
      XCTAssertEqual(model.status, .idle, name)
      XCTAssertFalse(model.showsFullScreen, name)
    }
  }

  /// A broadcast that never had the full screen ends at once with its sheet,
  /// also when an earlier broadcast of the same session had it.
  func testALaterBroadcastInANarrowWindowEndsAtOnceWithItsSheet() async {
    let model = await startBroadcastInSheet()
    play([.appears(.fullScreen)], on: model, "the first broadcast")
    model.stop()
    play([.leaves(.fullScreen), .resize(isWide: false)], on: model, "after Stop")

    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    await model.startBroadcasting()
    XCTAssertEqual(installCalls.count, 2)
    XCTAssertNotNil(ports.installedPermit)
    XCTAssertFalse(model.showsFullScreen)

    XCTAssertTrue(model.screenDidDisappear(.sheet), "no full screen in this broadcast, so it ends at once")
    XCTAssertNil(ports.installedPermit)
  }

  /// The real wait: nothing ends before two seconds without a screen, and the
  /// broadcast has ended after them. A screen that comes back keeps it.
  func testTheBroadcastHasEndedAfterTwoSecondsWithoutAScreen() async throws {
    XCTAssertEqual(VenueSignedServingViewModel.timeWithoutScreen, .seconds(2))
    for comesBack in [false, true] {
      ports = ScriptedVenuePorts()
      let model = await startBroadcastInSheet()
      let clears = clearCount
      var ends = 0
      model.screenDidAppear(.fullScreen)
      XCTAssertNil(model.screenDidDisappear(.fullScreen) { ends += 1 }, "the sheet is still shown")
      let start = ContinuousClock.now
      let wait = try XCTUnwrap(model.screenDidDisappear(.sheet) { ends += 1 })
      XCTAssertNotNil(ports.installedPermit, "the broadcast goes on while the screens change")
      if comesBack { model.screenDidAppear(.fullScreen) }
      await wait.value
      XCTAssertGreaterThanOrEqual(ContinuousClock.now - start, .seconds(2))
      XCTAssertEqual(ends, comesBack ? 0 : 1)
      XCTAssertEqual(clearCount, clears + (comesBack ? 0 : 1))
      XCTAssertEqual(ports.installedPermit == nil, !comesBack)
    }
  }

  /// Stop ends the broadcast by itself. The screens that change after it add
  /// no second end, with the sheet still below the full screen or gone.
  func testStopEndsTheBroadcastOnceWithEitherScreenAlone() async {
    let changes: [(String, before: [ScreenEvent], after: [ScreenEvent])] = [
      ("the sheet stays", [.appears(.fullScreen)], [.leaves(.fullScreen)]),
      ("the sheet comes back", [.appears(.fullScreen), .leaves(.sheet)], [.leaves(.fullScreen), .appears(.sheet)]),
    ]
    for (name, before, after) in changes {
      ports = ScriptedVenuePorts()
      let model = await startBroadcastInSheet()
      let clears = clearCount
      play(before, on: model, name)
      model.stop()
      XCTAssertFalse(model.showsFullScreen, "\(name): Stop returns to the sheet")
      play(after, on: model, name)
      XCTAssertEqual(installCalls.count, 1, name)
      XCTAssertEqual(clearCount, clears + 1, "\(name): one end")
      XCTAssertNil(ports.installedPermit, name)
      XCTAssertTrue(model.savedPack.hasPack, "\(name): the sheet still has the event's pack")
    }

    ports = ScriptedVenuePorts()
    let model = await startBroadcastInSheet(isWide: false)
    let clears = clearCount
    model.stop()
    XCTAssertEqual(clearCount, clears + 1, "one end in a narrow window")
  }

  /// The route is opened again before the two seconds are over. That ends the
  /// session that was left, and the new one owes it nothing.
  func testOpeningTheRouteAgainAtOnceBeginsANewSession() async {
    let model = await startBroadcastInSheet()
    let clears = clearCount
    play([.appears(.fullScreen), .leaves(.fullScreen), .leaves(.sheet)], on: model, "left")
    model.requestSavedPackCheckOnOpen()
    XCTAssertEqual(clearCount, clears + 1, "the session that was left has ended")
    XCTAssertNil(ports.installedPermit)
    model.windowFitsFullScreen = false
    XCTAssertTrue(model.sheetDidAppear(isNew: true, isForeground: true))
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await model.checkSavedPackOnOpen()
    await model.startBroadcasting()
    XCTAssertNotNil(ports.installedPermit, "the requested check ran, so Start works")
    XCTAssertTrue(model.screenDidDisappear(.sheet), "no full screen in this session, so it ends at once")
    XCTAssertNil(ports.installedPermit)

    ports = ScriptedVenuePorts()
    let stopped = await startBroadcastInSheet()
    play([.appears(.fullScreen), .leaves(.fullScreen), .leaves(.sheet)], on: stopped, "left without the shortcut")
    XCTAssertTrue(stopped.sheetDidAppear(isNew: true, isForeground: true))
    XCTAssertNil(ports.installedPermit)
  }

  func testAProblemKeepsTheFullScreenAndTheEventNameUntilStop() async throws {
    let model = await startBroadcastInSheet()
    ports.emit(try XCTUnwrap(VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable)))
    XCTAssertEqual(model.status, .radioRefused(.bluetoothUnavailable))
    XCTAssertTrue(model.showsFullScreen)
    XCTAssertEqual(model.startedEventName, VenueServingContractFixture.displayName)

    model.sceneDidEnterBackground()
    XCTAssertTrue(model.showsFullScreen)
    model.stop()
    XCTAssertFalse(model.showsFullScreen)
    XCTAssertNil(model.startedEventName)
  }

  // T4 — 14b's departure ends serving, which is why 14 never shows it.
  func testEndSessionWhileServingStopsTheRadioAndForgetsTheServedEvent() async throws {
    let model = makeViewModel()
    ports.importReplies = [.immediate(.imported(fixture.imported()))]
    ports.evaluationReplies = [.immediate(.permitted(fixture.permit()))]
    await supply(model)
    guard case .serving = model.status else {
      return XCTFail("expected .serving before ending the session, got \(model.status)")
    }
    XCTAssertNotNil(model.servingEventIdHex)
    let clearsBefore = ports.calls.filter { $0 == .clearing }.count

    model.endSession()

    XCTAssertEqual(model.status, .idle)
    XCTAssertNil(model.servingEventIdHex)
    XCTAssertGreaterThan(ports.calls.filter { $0 == .clearing }.count, clearsBefore, "ending must clear the radio")
    XCTAssertNil(ports.installedPermit)
  }
}
#endif
