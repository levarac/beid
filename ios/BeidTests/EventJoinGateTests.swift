// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import CoreBluetooth
import XCTest
@testable import Beid

/// The iOS half of the beid#374 join gate (beid#410).
///
/// ## What the first version of this suite got wrong
///
/// It asserted refusals without reaching them. `makeIsolatedSensingCoordinator`
/// passed no registry, so `beginRegistryVerifiedJoin` returned at its *first*
/// guard and nothing downstream ran — the read, the issuer and every refusal
/// past "none configured" were untouched. **Deleting the entire body of that
/// method left every test green.** The file also carried a long comment
/// claiming it drove every refusal and could tell a working gate from a
/// missing one. It drove one early return, and it could not.
///
/// The specific error is worth naming because it is subtle: the suite *did*
/// have a positive control — it asserted the permission callback was reached.
/// That control was simply one layer too shallow. Reaching the permission
/// callback and then hitting a nil-registry guard is also exactly what a
/// deleted gate body looks like, so the control could not separate them.
///
/// ## What makes these tests bite instead
///
/// `FakeEventJoinRegistry` records the event ids the gate actually asked
/// about. A test that asserts `requestedEventIdHexes` is non-empty is
/// asserting the gate reached the *read* — the depth the old suite never got
/// to. Delete the body of `beginRegistryVerifiedJoin` now and those
/// assertions fail, which is the property a coverage claim has to have.
///
/// Two tests go further and pin behaviour that is invisible to a refusal
/// assertion alone. A late permission grant, and a late registry answer, both
/// used to act on a session the user had already left; the tests for those
/// assert on what the *stale* path would have done (asked the registry;
/// skipped a cancel), because asserting "nothing joined" cannot distinguish a
/// working guard from an answer that would never have joined anyway.
///
/// Shared test factories now make both failed and successful registry
/// resolutions constructible from Swift. The tests below therefore pin the
/// production adapter's failed-read filter and the operator-lookup refusal
/// for an ineligible definition directly.
@MainActor
final class EventJoinGateTests: XCTestCase {
  private let canonicalEventIdHex = "0x\(String(repeating: "a", count: 64))"

  /// Lets the coordinator's `Task { @MainActor in ... }` hops run.
  private func settle() async {
    try? await Task.sleep(nanoseconds: 20_000_000)
  }

  private func makeGatedCoordinator(
    engine: RecordingEventJoinControl,
    registry: FakeEventJoinRegistry? = nil,
    relay: RecordingParticipantRelayControl? = nil,
    joinDiagnosticLog: @escaping (String) -> Void = { _ in }
  ) -> SensingCoordinator {
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      participantRelayControl: relay,
      eventJoinControl: engine,
      eventJoinRegistry: registry,
      joinDiagnosticLog: joinDiagnosticLog
    )
    coordinator.useDemoEventMode = false
    return coordinator
  }

  // MARK: - Selecting is not joining

  func testRegistryRefusalErrorLogNeverIncludesArbitraryErrorText() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let hostileError = "FAKE_PRIVATE_RPID_KEY_SIGNATURE_CREDENTIAL\nFAKE_FORGED_LOG_LINE"
    registry.answer = .readFails(errorCode: hostileError)
    var refusalLines: [String] = []
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry,
      joinRefusalLog: { refusalLines.append($0) }
    )
    coordinator.useDemoEventMode = false

    coordinator.joinEvent("fake-private-code", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    await settle()

    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex])
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertEqual(coordinator.joinRefusal, .registryReadFailed)
    XCTAssertEqual(coordinator.joinRefusalReasonKey, "unknown")
    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(refusalLines, [
      "join_refused outcome=rejected_registry_read_failed reason=unknown"
    ])
  }

  private func expectedDiagnostics(_ debugLines: [String]) -> [String] {
    #if DEBUG
    return debugLines
    #else
    return []
    #endif
  }

  func testManualJoinLogsEachPermissionRefusalWithoutReadingTheRegistry() async {
    for (canScan, canAdvertise) in [(false, false), (false, true), (true, false)] {
      let engine = RecordingEventJoinControl()
      engine.permissionOutcome = .reports(canScan: canScan, canAdvertise: canAdvertise)
      let registry = FakeEventJoinRegistry()
      var lines: [String] = []
      let coordinator = makeGatedCoordinator(
        engine: engine, registry: registry, joinDiagnosticLog: { lines.append($0) }
      )

      coordinator.joinEvent("fake-private-code", canonicalEventIdHex: canonicalEventIdHex)
      coordinator.startSensing()
      await settle()

      XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
      XCTAssertEqual(coordinator.phase, .idle)
      XCTAssertFalse(engine.didJoin)
      XCTAssertTrue(registry.requestedEventIdHexes.isEmpty)
      XCTAssertEqual(lines, expectedDiagnostics([
        diagnostic("admission", "rejected_permission_denied", attempt: "none")
      ]))
    }
  }

  func testManualJoinLogsPendingReadAndFailureWithoutRawErrorOrCode() async throws {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .holds
    var lines: [String] = []
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry,
      joinDiagnosticLog: { lines.append($0) }
    )
    coordinator.useDemoEventMode = false
    coordinator.joinEvent("private-join-code", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    let readStarted = try await SubmissionTestWait.until { registry.isHoldingRead }
    XCTAssertTrue(readStarted)
    XCTAssertEqual(lines, expectedDiagnostics([diagnostic("registry_resolution", "started")]))

    registry.answerHeldReadAsFailure()
    let finished = try await SubmissionTestWait.until { coordinator.joinRefusal != nil }
    XCTAssertTrue(finished)
    XCTAssertEqual(coordinator.joinRefusal, .registryReadFailed)
    XCTAssertEqual(lines, expectedDiagnostics([
      diagnostic("registry_resolution", "started"),
      diagnostic("registry_resolution", "rejected_unknown"),
      diagnostic("admission", "rejected_registry_read_failed", attempt: "none")
    ]))
  }

  func testSuccessfulManualRegistryReadAndAdmissionAreBothLogged() async throws {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex))
    var lines: [String] = []
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry,
      joinDiagnosticLog: { lines.append($0) }
    )
    coordinator.useDemoEventMode = false
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    let finished = try await SubmissionTestWait.until { engine.didJoin }
    XCTAssertTrue(finished)
    XCTAssertEqual(lines, expectedDiagnostics([
      diagnostic("registry_resolution", "started"),
      diagnostic("registry_resolution", "success"),
      diagnostic("admission", "admitted", attempt: "none")
    ]))
  }

  private func diagnostic(_ stage: String, _ outcome: String, attempt: String = "1") -> String {
    "join_stage event_id=aaaaaaaa stage=\(stage) outcome=\(outcome) " +
      "attempt=\(attempt) retry_at_epoch_ms=none"
  }

  /// The defect this issue exists for, stated as its inverse. `joinEvent` used
  /// to call `BarnardEngine.joinEvent` on its very next line.
  func testSelectingAnEventDoesNotJoinBarnard() {
    let engine = RecordingEventJoinControl()
    let coordinator = makeGatedCoordinator(engine: engine)

    XCTAssertTrue(coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex))

    XCTAssertFalse(engine.didJoin, "selecting must not reach Barnard")
    XCTAssertEqual(coordinator.joinedEventCode, "ethtokyo2026")
  }

  // MARK: - Refusals that actually reach the read

  /// Mirrors Android's `joinEventStartsNeitherJoinNorSensingWhenNoRegistryIsConfigured`.
  ///
  /// The load-bearing assertion is `phase`, not `joinRefusal`. `startSensing`
  /// sets `.sensing` before the permission request, so a gate that returns
  /// without calling `refuseJoin` leaves the user on a sensing screen with the
  /// radio off and nothing on screen to explain it — the exact failure
  /// `refuseJoin`'s own doc comment says it exists to kill. A test that
  /// asserted only the published refusal value would stay green through
  /// precisely that regression, which is why the phase assertion comes first.
  ///
  /// This branch had a test at f21e2b1
  /// (`testStartSensingStartsNeitherJoinNorSensingWhenNoRegistryIsConfigured`)
  /// and lost it at 38ea66d, when the suite was rebuilt around
  /// `FakeEventJoinRegistry` and every remaining case started passing a
  /// registry. The rewrite that made the gate testable dropped the one branch
  /// that was already covered.
  func testStartSensingLeavesNoSensingScreenWhenNoRegistryIsConfigured() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let relay = RecordingParticipantRelayControl()
    // No registry at all: `makeGatedCoordinator` defaults `registry` to nil.
    var lines: [String] = []
    let coordinator = makeGatedCoordinator(
      engine: engine, relay: relay, joinDiagnosticLog: { lines.append($0) }
    )
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(
      coordinator.phase, .idle,
      "a refusal must return the session to idle; leaving it sensing strands the user on a sensing screen with the radio off"
    )
    XCTAssertEqual(coordinator.joinRefusal, .noRegistryConfigured)
    XCTAssertFalse(engine.didJoin, "no registry means nothing was verified, so nothing may join")
    XCTAssertNil(relay.verifier, "a refused join must leave the relay disarmed")
    XCTAssertEqual(lines, expectedDiagnostics([
      diagnostic("registry_resolution", "rejected_no_registry", attempt: "none"),
      diagnostic("admission", "rejected_no_registry_configured", attempt: "none")
    ]))
  }

  func testRefusedJoinWritesAnAdmissionDiagnostic() {
    var lines: [String] = []
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      joinDiagnosticLog: { lines.append($0) }
    )

    coordinator.applyJoinGateDecision(
      .refuse(.noRegistryConfigured, "No registry configured; refusing to join.")
    )

    XCTAssertEqual(coordinator.joinRefusal, .noRegistryConfigured)
    XCTAssertEqual(
      lines,
      expectedDiagnostics([
        "join_stage event_id=unknown stage=admission outcome=rejected_no_registry_configured " +
          "attempt=none retry_at_epoch_ms=none"
      ])
    )
  }

  /// Mirrors Android's `joinEventStartsNeitherJoinNorSensingWhenTheRegistryLookupFails`.
  func testStartSensingStartsNeitherJoinNorSensingWhenTheRegistryReadFails() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .readFails(errorCode: nil)
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(
      registry.requestedEventIdHexes, [canonicalEventIdHex],
      "the gate must reach the registry read; an empty list means it refused earlier and this test proves nothing"
    )
    XCTAssertFalse(engine.didJoin, "a failed read must start neither join nor sensing")
    XCTAssertEqual(coordinator.joinRefusal, .registryReadFailed)
    XCTAssertEqual(coordinator.phase, .idle, "a refusal must not leave the user on a sensing screen")
  }

  func testRecordingCoverageIsReceivedOnTheRegistryCallbackThread() async {
    let delivered = expectation(description: "coverage delivered before the main actor hop")
    let answer = FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex)
    let registry = RegistryEventJoinRegistry(testReader: { _, _, completion in
      DispatchQueue.global().async { completion(answer) }
      return NoopEventJoinRequest()
    })
    let request = registry.readRecordingCoverage(
      eventIdHex: canonicalEventIdHex, nowEpochSeconds: Int64(Date().timeIntervalSince1970)
    ) { response in
      XCTAssertFalse(Thread.isMainThread)
      XCTAssertTrue(response.isSuccess)
      delivered.fulfill()
    }
    await fulfillment(of: [delivered], timeout: 3)
    request.cancel()
  }

  func testRegistryAdapterFiltersFailedNonNullResolutionToNil() async {
    let failedResolution = BeidSharedKit.jointestsupport
      .createFailedEventDefinitionResolutionForTesting(
        errorCode: "definition_not_found",
        errorMessage: "no definition was available"
      )
    let registry = RegistryEventJoinRegistry(testReader: { _, _, completion in
      completion(failedResolution)
      return NoopEventJoinRequest()
    })
    var receivedResolution: ExportedKotlinPackages.org.levarac.parallax.registry
      .EventDefinitionResolution?
    var receivedErrorCode: String?

    registry.resolveEventDefinition(
      eventIdHex: canonicalEventIdHex,
      nowEpochSeconds: 1_800_000_000,
      completion: { resolution, errorCode in
        receivedResolution = resolution
        receivedErrorCode = errorCode
      }
    )
    await settle()

    XCTAssertNil(receivedResolution)
    XCTAssertEqual(receivedErrorCode, "definition_not_found")
  }

  /// Mirrors Android's `joinEventStartsNeitherJoinNorSensingWhileTheRegistryLookupIsPending`.
  func testStartSensingStartsNeitherJoinNorSensingWhileTheRegistryReadIsPending() async throws {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .holds
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    let readStarted = try await SubmissionTestWait.until { registry.isHoldingRead }
    XCTAssertTrue(readStarted)

    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex])
    XCTAssertTrue(registry.isHoldingRead, "the read must still be outstanding for this to be the pending case")
    XCTAssertFalse(engine.didJoin, "a read still in flight must start nothing")
  }

  /// A code that never obtained a canonical id never had a registry answer, so
  /// the gate refuses before the read rather than reading with nothing to ask.
  func testStartSensingStartsNothingWithoutACanonicalEventId() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    var lines: [String] = []
    let coordinator = makeGatedCoordinator(
      engine: engine, registry: registry, joinDiagnosticLog: { lines.append($0) }
    )
    coordinator.joinEvent("ethtokyo2026")

    coordinator.startSensing()
    await settle()

    XCTAssertTrue(registry.requestedEventIdHexes.isEmpty, "there is no id to ask about")
    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(coordinator.joinRefusal, .noCanonicalEventId)
    XCTAssertEqual(lines, expectedDiagnostics([
      "join_stage event_id=unknown stage=registry_resolution outcome=rejected_no_canonical_event_id " +
        "attempt=none retry_at_epoch_ms=none",
      "join_stage event_id=unknown stage=admission outcome=rejected_no_canonical_event_id " +
        "attempt=none retry_at_epoch_ms=none"
    ]))
  }

  /// gh#101. The event code used to fall back to the literal
  /// `"beid-demo-event"`, so a host that had never joined anything could start
  /// its radio on a hardcoded code.
  func testStartSensingStartsNothingWhenNoEventWasSelected() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    XCTAssertFalse(engine.didJoin, "no event was selected, so there is nothing to sense for")
    XCTAssertEqual(engine.joinedCodes, [], "and Barnard must never receive the beid-demo-event fallback")
    guard case .idle = coordinator.phase else {
      return XCTFail("starting nothing must return the phase to idle, not leave it at \(coordinator.phase)")
    }
  }

  func testStartSensingStartsNothingWhenPermissionsAreRefused() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .denied
    let registry = FakeEventJoinRegistry()
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    XCTAssertTrue(registry.requestedEventIdHexes.isEmpty, "a refused grant must not even reach the read")
    XCTAssertFalse(engine.didJoin)
    // Proving the radio stayed off is not enough: `startSensing` moves the
    // phase to `.sensing` before it asks for permission, so a refusal that
    // returns without undoing that leaves the Sensing screen up over a radio
    // that never started. The user waits for detections that cannot arrive,
    // and the screen agrees with them. Observed on device 2026-09-10.
    guard case .idle = coordinator.phase else {
      return XCTFail("a refused grant must return the phase to idle, not leave it at \(coordinator.phase)")
    }
  }

  /// The first test in this repository that drives the join gate to **admit**.
  ///
  /// Every other gate test asserts the refusing half. That was not a choice:
  /// until beid#473 there was no way to build a successful
  /// `EventDefinitionResolution` from Swift, so the branch that decides *when
  /// a device may switch its radio on* had no coverage at all. A regression
  /// that refused every event would have kept this suite green.
  func testGateAdmitsAVerifiedOpenEventAndStartsTheRadio() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(
      FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex)
    )
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(
      registry.requestedEventIdHexes,
      [canonicalEventIdHex],
      "the gate must ask the registry about the canonical id, not the typed code"
    )
    XCTAssertTrue(engine.didJoin, "a verified open event is what the gate exists to allow")
    // The **canonical Event ID**, not the typed code. `1d4bc0f` made that the
    // engine's wire contract on purpose ("The operator code is only a
    // lookup/UI hint"), and this assertion is what noticed: it asserted the
    // typed code and went red on `main`, where it stayed red because every
    // lane that runs iOS tests was down — the GitHub-hosted jobs on billing,
    // Xcode Cloud since 2026-09-10, and the self-hosted lane only fires on
    // `opened`/`ready_for_review` (gh#479), which a push never sends.
    //
    // Normalized: `fromOperatorLookup` runs `normalizedHexOrNull`, which
    // drops the `0x`.
    XCTAssertEqual(
      engine.joinedCodes,
      [String(repeating: "a", count: 64)],
      "the engine is handed the verified definition's canonical Event ID"
    )
    guard case .sensing = coordinator.phase else {
      return XCTFail("an admitted join must leave the session sensing, not \(coordinator.phase)")
    }
  }

  func testWakeIntoKnownExtensionWorksOfflineAndLateAnswerCannotReviveSession() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let joined: Int64 = 1_800_000_000
    let last = joined + 86_400
    var now = joined
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: canonicalEventIdHex, nowEpochSeconds: joined
    ))
    let sensing = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry, nearbyDiscoveryClock: { now * 1_000 }
    )
    sensing.useDemoEventMode = false
    sensing.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    sensing.startSensing()
    await settle()
    XCTAssertTrue(engine.didJoin)
    now = last - 300
    sensing.reconcileRecordingPeriod()
    XCTAssertEqual(registry.requestedEventIdHexes.count, 1)
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: canonicalEventIdHex, nowEpochSeconds: joined + 600
    ))
    now += 1
    sensing.reconcileRecordingPeriod()
    await settle()
    XCTAssertEqual(registry.requestedEventIdHexes.count, 2)
    registry.answer = .holds
    now = last + 1
    sensing.reconcileRecordingPeriod()
    XCTAssertEqual(sensing.phase, .sensing)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 0)
    now = last + 600
    sensing.reconcileRecordingPeriod()
    XCTAssertTrue(registry.isHoldingRead)
    now += 1
    registry.answerHeldRead(with: FakeEventJoinRegistry.admittingResolution(
      eventIdHex: canonicalEventIdHex, nowEpochSeconds: now
    ))
    await settle()
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
    XCTAssertEqual(engine.joinAndStartContexts.count, 1)
  }

  func testFirstDetectionAfterThePeriodCannotStartARecord() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let joined: Int64 = 1_800_000_000
    var now = joined
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: canonicalEventIdHex, nowEpochSeconds: joined
    ))
    let sensing = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry, nearbyDiscoveryClock: { now * 1_000 }
    )
    sensing.useDemoEventMode = false
    sensing.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    sensing.startSensing()
    await settle()
    XCTAssertTrue(engine.didJoin)
    now = joined + 86_401
    sensing.handleDetection(
      enin: Int(now / 300), rpid: DetectionFixture.rotatingRpid(device: 0, enin: Int(now / 300)),
      detectedDisplayId: DetectionFixture.displayId(device: 0),
      observedAt: Date(timeIntervalSince1970: TimeInterval(now))
    )
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertNil(sensing.currentProofID)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, 1)
  }

  /// The same read, refused for one reason: the definition is not open
  /// admission. Routed through the real decision rather than a second one, so
  /// this stays honest if the eligibility rules change.
  func testGateRefusesAGatedEventEvenWhenTheReadSucceeds() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(
      FakeEventJoinRegistry.admittingResolution(
        eventIdHex: canonicalEventIdHex,
        joinMode: ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode.GATED
      )
    )
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex], "the read still happened")
    XCTAssertFalse(engine.didJoin, "a successful read is not by itself permission to join")
    XCTAssertEqual(coordinator.joinRefusal, .definitionNotEligible)
    guard case .idle = coordinator.phase else {
      return XCTFail("a refused join must return the phase to idle, not \(coordinator.phase)")
    }
  }

  /// The same refusal on the card path (beid#141). It already resets the
  /// phase; this pins that down so the two entry points cannot drift apart
  /// again in the other direction.
  func testNearbyJoinReturnsToIdleWhenPermissionsAreRefused() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .denied
    let registry = FakeEventJoinRegistry()
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)

    coordinator.joinNearbyEvent(eventCodeHashHex: "0102030405060708")
    await settle()

    XCTAssertFalse(engine.didJoin)
    guard case .idle = coordinator.phase else {
      return XCTFail("a refused grant must return the phase to idle, not leave it at \(coordinator.phase)")
    }
  }

  func testNearbyJoinRefusesAnUnverifiedCandidateAfterPermissionCompletes() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let store = ExportedKotlinPackages.org.levarac.parallax.discovery
      .createNearbyEventDiscoveryStore()
    _ = ExportedKotlinPackages.org.levarac.parallax.discovery.recordNearbyEventHintFromHex(
      store: store,
      peripheralId: "peripheral-unverified",
      eventDisplayName: "Unverified beacon",
      eventCodeHashHex: "0102030405060708",
      censusHex: nil,
      additionalNamesOmitted: false,
      additionalEventsOmitted: false,
      observedAtEpochMillis: 1_800_000_000_000
    )
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      nearbyDiscoveryStore: store,
      nearbyDiscoveryClock: { 1_800_000_000_000 }
    )
    coordinator.useDemoEventMode = false

    coordinator.joinNearbyEvent(eventCodeHashHex: "0102030405060708")
    await settle()

    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(coordinator.joinRefusal, .definitionNotEligible)
    XCTAssertEqual(coordinator.phase, .idle)
  }

  func testRegistryRefusalClearsWhenTheSelectedEventIsRetriedSuccessfully() async throws {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .readFails(errorCode: nil)
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    XCTAssertTrue(coordinator.joinEvent("retry-event", canonicalEventIdHex: canonicalEventIdHex))

    coordinator.startSensing()
    let refused = try await SubmissionTestWait.until(timeout: SubmissionTestWait.hangGuard) {
      coordinator.joinRefusal == .registryReadFailed
    }
    XCTAssertTrue(refused)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertNotNil(coordinator.joinRefusalReasonKey)
    XCTAssertFalse(engine.didJoin)

    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex))
    coordinator.startSensing()
    let admitted = try await SubmissionTestWait.until(timeout: SubmissionTestWait.hangGuard) {
      engine.didJoin
    }

    XCTAssertTrue(admitted)
    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex, canonicalEventIdHex])
    XCTAssertEqual(engine.joinedCodes, [String(canonicalEventIdHex.dropFirst(2))])
    XCTAssertEqual(coordinator.phase, .sensing)
    XCTAssertNil(coordinator.joinRefusal)
    XCTAssertNil(coordinator.joinRefusalReasonKey)
  }

  // MARK: - Answers that arrive after the user moved on

  /// Mirrors Android's `aVerificationThatAnswersAfterTheUserLeftStartsNothing`.
  ///
  /// Asserts that the stale grant never reaches the registry. Asserting only
  /// "nothing joined" would pass whether or not the guard exists, so the
  /// registry request assertion is the evidence that the abandoned attempt
  /// never reached the join gate.
  func testAPermissionGrantThatLandsAfterTheUserStoppedStartsNothing() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .answersLate
    let registry = FakeEventJoinRegistry()
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()
    XCTAssertTrue(engine.isHoldingPermissionRequest, "the grant must be outstanding for this to be the late case")

    _ = coordinator.stopSensing()
    engine.grantHeldPermissionRequest()
    await settle()

    XCTAssertTrue(
      registry.requestedEventIdHexes.isEmpty,
      "a grant landing after the user stopped must not start a registry read for an abandoned session"
    )
    XCTAssertFalse(engine.didJoin)
  }

  /// Mirrors the read half of Android's
  /// `aVerificationThatAnswersAfterTheUserLeftStartsNothing`, which fires both
  /// `completeHeldLookup` and `completeHeldDefinition`. iOS previously
  /// mirrored only its permission half.
  ///
  /// The other half of the same guard: the *read* can also answer after the
  /// user stopped, and that half had no test at all.
  ///
  /// `beginRegistryVerifiedJoin` checks `isCurrentJoinAttempt` twice, once at
  /// the permission grant and once inside the read's completion, because the
  /// two waits are separate and either can outlive the attempt. Only the first
  /// was pinned. Cancellation does not make this redundant: a real registry
  /// client may already have the answer in flight when `cancel` arrives, so
  /// the completion has to be safe on its own rather than merely unlikely.
  ///
  /// The assertion with teeth is `joinRefusal`, not `didJoin`. A stale answer
  /// that got through would write `.registryReadFailed` into a session the
  /// user already ended, leaving a refusal on screen for an attempt that no
  /// longer exists; `didJoin` would stay false either way, so this assertion
  /// distinguishes the stale-answer guard from the ordinary refusal path.
  func testARegistryReadThatAnswersAfterTheUserStoppedStartsNothing() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .holds
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()
    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex])
    XCTAssertTrue(registry.isHoldingRead, "the read must be outstanding for this to be the late case")

    _ = coordinator.stopSensing()
    registry.answerHeldReadAsFailure()
    await settle()

    XCTAssertNil(
      coordinator.joinRefusal,
      "an answer landing after the user stopped must not record a refusal against the ended session"
    )
    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(coordinator.phase, .idle)
  }

  /// beid#513: the discovery scan can report a device while the permission
  /// answer is outstanding. The join must still complete, and only detections
  /// after it count.
  func testADetectionWhilePermissionsAreOutstandingDoesNotCancelTheJoin() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .answersLate
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex))
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    await settle()
    XCTAssertTrue(engine.isHoldingPermissionRequest)

    receiveFromRadio(coordinator)
    XCTAssertEqual(coordinator.phase, .sensing, "nothing is joined yet, so no event was found")
    XCTAssertTrue(coordinator.nodeSignalStrengths.isEmpty)

    engine.grantHeldPermissionRequest()
    await settle()
    XCTAssertTrue(engine.didJoin, "the detection must not cancel the attempt")

    receiveFromRadio(coordinator)
    guard case .recording = coordinator.phase else {
      return XCTFail("a detection after the join must count, got \(coordinator.phase)")
    }
    XCTAssertFalse(coordinator.nodeSignalStrengths.isEmpty)
  }

  /// beid#513, the second wait: a refusal that arrives after such a detection
  /// must still end the attempt and be shown.
  func testADetectionDuringTheRegistryReadDoesNotHideTheRefusal() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .holds
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    await settle()
    XCTAssertTrue(registry.isHoldingRead)

    receiveFromRadio(coordinator)
    registry.answerHeldReadAsFailure()
    await settle()

    XCTAssertEqual(coordinator.joinRefusal, .registryReadFailed)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertFalse(engine.didJoin)
  }

  /// beid#513, the third wait: a detection from before the join must not be
  /// kept while the stores load and then replayed into the waiting attempt.
  func testADetectionWhileTheStoresLoadDoesNotCancelTheJoin() async throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .answersLate
    let coordinator = SensingCoordinator(
      loadingFromDirectory: directory,
      sensingCryptography: DeterministicSensingCryptography(),
      eventJoinControl: engine
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(coordinator.isLedgerLoading)

    receiveFromRadio(coordinator)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    coordinator.startSensing()
    receiveFromRadio(coordinator)
    await coordinator.waitForLedgerLoadToFinish()

    XCTAssertTrue(engine.isHoldingPermissionRequest)
    XCTAssertEqual(coordinator.phase, .sensing, "nothing is joined yet, so no event was found")
    XCTAssertTrue(coordinator.nodeSignalStrengths.isEmpty)
  }

  /// The tests above call the checked entry points. Barnard's event structs
  /// have no public initializer, so this reads the source to make sure that
  /// the engine's events take the same way.
  func testEngineEventsReachTheSessionOnlyThroughTheCheckedEntryPoints() throws {
    let handler = try SharedOwnershipSource("Beid/Sensing/SensingCoordinator.swift")
      .declaration("private func handle(_ event: BarnardEvent) {")
    let expectedCalls = [
      "receiveRadioDetection(": 1, "receiveRadioSignalStrength(": 1,
      " handleDetection(": 0, " handleSignalStrength(": 0
    ]
    for (call, count) in expectedCalls {
      XCTAssertEqual(handler.components(separatedBy: call).count - 1, count, call)
    }
  }

  private func receiveFromRadio(_ coordinator: SensingCoordinator) {
    let now = Date()
    let device = "0a0b0c0d"
    coordinator.receiveRadioDetection(
      enin: Int(now.timeIntervalSince1970) / 300,
      rpid: String(repeating: "ab", count: 16),
      detectedDisplayId: device,
      reporterRpid: String(repeating: "cd", count: 16),
      rssi: -60,
      observedAt: now
    )
    coordinator.receiveRadioSignalStrength(rssi: -62, detectedDisplayId: device, at: now, diagnosticRpid: nil)
  }

  /// Leaving must cancel an outstanding read rather than let it answer into a
  /// session that no longer exists. Asserted through the cancel count, which a
  /// missing guard would leave at zero.
  func testLeavingCancelsAnOutstandingRegistryRead() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .holds
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()
    XCTAssertTrue(registry.isHoldingRead)

    coordinator.leaveEvent()
    await settle()

    XCTAssertEqual(registry.cancelCount, 1, "an abandoned read must be cancelled, not merely ignored")
    XCTAssertFalse(engine.didJoin)
  }

  /// Mirrors Android's `aRefusedJoinLeavesNoRecordingAndNoRelay`.
  ///
  /// beid#374's invariant has four parts — join, key, recording, relay — and
  /// until now this test asserted two of them while its doc comment claimed
  /// the Android mirror, which also drives detections. Detections keep
  /// arriving from the radio whether or not this device joined anything, so
  /// "nothing joined" does not by itself establish that a later detection
  /// cannot carry a refused join into a recording session. That is the part
  /// the detections below add.
  func testARefusedJoinLeavesNoRecordingAndNoRelay() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .readFails(errorCode: nil)
    let relay = RecordingParticipantRelayControl()
    let coordinator = makeGatedCoordinator(engine: engine, registry: registry, relay: relay)
    coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)

    coordinator.startSensing()
    await settle()

    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex])
    XCTAssertFalse(engine.didJoin)
    XCTAssertNil(relay.verifier, "a refused join must leave the relay disarmed")

    // The radio does not stop because this device refused to join.
    coordinator.handleDetection(enin: 1, rpid: "aa", detectedDisplayId: "device-1")
    coordinator.handleDetection(enin: 2, rpid: "bb", detectedDisplayId: "device-2")
    coordinator.handleDetection(enin: 3, rpid: "cc", detectedDisplayId: "device-3")
    await settle()

    switch coordinator.phase {
    case .recording, .eventFound, .signalLost:
      XCTFail(
        "detections must not carry a refused join into a recording session; phase was \(coordinator.phase)"
      )
    case .idle, .sensing:
      break
    }
    XCTAssertNil(relay.verifier, "detections must not arm the relay for a refused join")
    XCTAssertFalse(engine.didJoin, "detections must not retroactively join a refused event")
  }

  // MARK: - Demo mode stays outside the gate

  /// Debug demo mode never reaches Barnard. It must not
  /// ask for permissions, read the registry, or join.
  func testDemoModeNeitherRequestsPermissionsNorReadsTheRegistry() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = true

    coordinator.startSensing()
    await settle()
    #if DEBUG
    XCTAssertTrue(coordinator.useDemoEventMode)
    XCTAssertNotEqual(coordinator.phase, .idle)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    #else
    XCTAssertFalse(coordinator.useDemoEventMode)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    #endif
    XCTAssertTrue(registry.requestedEventIdHexes.isEmpty)
    XCTAssertFalse(engine.didJoin)
  }

  // MARK: - Leaving

  func testLeavingClearsTheJoinedEvent() {
    let engine = RecordingEventJoinControl()
    engine.currentEventCode = "ethtokyo2026"
    let coordinator = makeGatedCoordinator(engine: engine)

    coordinator.leaveEvent()

    XCTAssertEqual(engine.leaveJoinedEventCallCount, 1)
    XCTAssertNil(coordinator.joinedEventCode)
  }
}

@MainActor
private final class NoopEventJoinRequest: EventIdentityVerificationRequest {
  func cancel() {}
}

#if !DEBUG
@MainActor
final class JoinDiagnosticReleaseExclusionTests: XCTestCase {
  func testReleaseJoinTransitionsNeverCallTheInjectedDiagnosticSink() async throws {
    var lines: [String] = []
    var refusalLines: [String] = []
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, joinDiagnosticLog: { lines.append($0) },
      joinRefusalLog: { refusalLines.append($0) }
    )
    let eventIdHex = "0x" + String(repeating: "ab", count: 32)

    emitJoinStageDiagnostic(
      { lines.append($0) }, eventIdHex: eventIdHex,
      stage: "registry_resolution", outcome: "rejected_unknown",
      attempt: "2", retryAtEpochMillis: 1_800_000_005_000
    )
    coordinator.handleUnverifiedEventInfoEnvelopeV2()
    XCTAssertEqual(coordinator.nearbyEventCandidates.unverifiedEnvelopeCount, 1)

    coordinator.joinEvent("fake-private-code", canonicalEventIdHex: eventIdHex)
    coordinator.startSensing()
    try await Task.sleep(nanoseconds: 20_000_000)

    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    XCTAssertEqual(coordinator.joinRefusal, .noRegistryConfigured)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertFalse(engine.didJoin)
    XCTAssertTrue(lines.isEmpty)
    XCTAssertEqual(refusalLines.count, 1)
  }
}
#endif

@MainActor
final class SensingRadioRecoveryTests: XCTestCase {
  private let engine = RecordingEventJoinControl()
  private let monitor = BluetoothMonitor(makeCentralManager: { _ in nil })
  private let registry = FakeEventJoinRegistry()
  private var now: Int64 = 1_800_000_000
  private var app: AppCoordinator!
  private var sensing: SensingCoordinator { app.sensingCoordinator }

  private func beginJoin(losingPowerFirst: Bool = false) async throws {
    let id = "0x" + String(repeating: "a", count: 64)
    engine.permissionOutcome = .granted
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(eventIdHex: id, nowEpochSeconds: now))
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, participantRelayControl: RecordingParticipantRelayControl(),
      eventJoinControl: engine, eventJoinRegistry: registry,
      nearbyDiscoveryClock: { [weak self] in (self?.now ?? 0) * 1_000 }
    )
    coordinator.useDemoEventMode = false
    monitor.receiveAuthorizationState(.granted)
    let defaults = try XCTUnwrap(UserDefaults(suiteName: "SensingRadioRecoveryTests.\(UUID().uuidString)"))
    app = AppCoordinator(sensingCoordinator: coordinator, registryClient: nil, userDefaults: defaults,
                         bluetoothMonitor: monitor)
    XCTAssertTrue(coordinator.joinEvent("sample-event", canonicalEventIdHex: id))
    coordinator.startSensing()
    if losingPowerFirst {
      XCTAssertFalse(engine.didJoin)
      monitor.receiveAuthorizationState(.poweredOff)
    }
    try await waitUntil { self.engine.didJoin }
  }

  private func join() async throws {
    try await beginJoin()
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { self.sensing.isScanning && self.sensing.isAdvertising }
    XCTAssertTrue(sensing.showsArrival)
  }

  private func waitUntil(_ ready: () -> Bool) async throws {
    for _ in 0..<200 {
      if ready() { return }
      try await Task.sleep(for: .milliseconds(10))
    }
    XCTAssertTrue(ready())
  }

  private func interrupt(_ state: BluetoothAuthorizationState = .poweredOff) async throws {
    monitor.receiveAuthorizationState(state)
    engine.emitState(isScanning: false)
    try await waitUntil { !self.sensing.isScanning && !self.sensing.isAdvertising }
    XCTAssertFalse(sensing.showsArrival)
  }

  func testAdvertisingFailureOnOrdinaryJoinKeepsScanningWithoutRecovery() async throws {
    try await join()
    let stops = engine.stopAutomaticOperationCallCount
    engine.emitAdvertisingFailure()
    try await waitUntil { !self.sensing.isAdvertising }
    try await Task.sleep(for: .milliseconds(350))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, stops)
    XCTAssertTrue(sensing.isScanning)
    XCTAssertFalse(sensing.isRadioPaused)
  }

  func testSlowInitialAdvertisingNeverPausesSensing() async throws {
    try await beginJoin()
    engine.emitState(isScanning: true)
    try await waitUntil { self.sensing.isScanning }
    try await Task.sleep(for: .milliseconds(350))
    XCTAssertFalse(sensing.isRadioPaused)
    XCTAssertTrue(sensing.showsArrival)
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { self.sensing.isAdvertising }
    XCTAssertFalse(sensing.isRadioPaused)
  }

  func testPowerLostBeforeTheJoinCompletesStillResumes() async throws {
    try await beginJoin(losingPowerFirst: true)
    XCTAssertTrue(sensing.isRadioPaused)
    monitor.receiveAuthorizationState(.granted)
    try await waitUntil { self.engine.resumedCodes.count == 1 }
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { !self.sensing.isRadioPaused }
  }

  func testPowerReturnsAwayFromDetailsWithoutAnotherJoin() async throws {
    try await join()
    app.selectedHomeTab = .records
    XCTAssertFalse(app.scanPresented)
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    monitor.receiveAuthorizationState(.granted)
    try await waitUntil { !self.engine.resumedCodes.isEmpty }
    engine.emitState(isScanning: true)
    try await waitUntil { self.sensing.isScanning }
    XCTAssertFalse(sensing.showsArrival)
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { self.sensing.showsArrival }
    try await Task.sleep(for: .milliseconds(650))
    XCTAssertEqual(engine.resumedCodes, [String(repeating: "a", count: 64)])
    XCTAssertEqual(engine.joinedCodes, [String(repeating: "a", count: 64)])
    XCTAssertEqual(registry.requestedEventIdHexes.count, 1)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 0)
  }

  func testHealthyStateBeforeRetryPreventsADuplicateStart() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { self.sensing.showsArrival }
    try await Task.sleep(for: .milliseconds(350))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
  }

  func testResumeRebuildsGattWithTheSameVerifiedCodeBeforeStarting() throws {
    let adapter = try SharedOwnershipSource("Beid/Sensing/EventJoinControlling.swift")
      .declaration("extension BarnardEngine: EventJoinControlling {")
    let resume = try XCTUnwrap(adapter.range(of: "func resumeAutomaticOperation("))
    let body = try XCTUnwrap(adapter[resume.upperBound...].components(separatedBy: "func leaveJoinedEvent(").first)
    XCTAssertTrue(body.contains("getCurrentEventCode() == context.joinCode"))
    XCTAssertTrue(body.contains("joinAndStart(context)"))
    XCTAssertTrue(adapter.contains("joinEvent(context.joinCode) startAuto()"))
  }

  func testResetWaitsForPowerThenRestarts() async throws {
    try await join()
    try await interrupt(.notDetermined)
    try await Task.sleep(for: .milliseconds(350))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    monitor.receiveAuthorizationState(.granted)
    try await waitUntil { self.engine.resumedCodes.count == 1 }
  }

  func testWaitsForBothManagersAfterResetEvenWhenMonitorReturnsEarly() async throws {
    try await join()
    let joinedAt = sensing.arrival.joinedAt
    try await interrupt(.notDetermined)
    engine.emitManagerState("central_state", .poweredOff)
    engine.emitManagerState("peripheral_state", .resetting)
    monitor.receiveAuthorizationState(.granted)
    engine.emitManagerState("central_state", .poweredOn)
    try await Task.sleep(for: .seconds(2))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    XCTAssertTrue(sensing.isRadioPaused)
    engine.emitManagerState("peripheral_state", .poweredOn)
    try await waitUntil { self.engine.resumedCodes.count == 1 }
    engine.emitState(isScanning: true, isAdvertising: true)
    try await waitUntil { !self.sensing.isRadioPaused }
    XCTAssertEqual(sensing.arrival.joinedAt, joinedAt)
    XCTAssertEqual(engine.resumedCodes, [String(repeating: "a", count: 64)])
    XCTAssertEqual(engine.joinedCodes.count, 1)
  }

  func testStopWhileWaitingForPeripheralPowerCancelsResume() async throws {
    try await join()
    try await interrupt()
    engine.emitManagerState("peripheral_state", .poweredOff)
    monitor.receiveAuthorizationState(.granted)
    try await Task.sleep(for: .milliseconds(350))
    app.requestScanClose()
    engine.emitManagerState("peripheral_state", .poweredOn)
    try await Task.sleep(for: .milliseconds(350))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    XCTAssertNil(engine.currentEventCode)
  }

  func testSilentManagersGetOneLaterAttempt() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    try await Task.sleep(for: .seconds(2))
    XCTAssertEqual(engine.resumedCodes.count, 2)
    engine.onResume = { [weak engine] in engine?.emitState(isScanning: true, isAdvertising: true) }
    try await waitUntil { self.engine.resumedCodes.count == 3 }
    try await waitUntil { !self.sensing.isRadioPaused }
  }

  func testRadioLossAfterPowerNotificationAlsoRestarts() async throws {
    try await join()
    monitor.receiveAuthorizationState(.granted)
    engine.emitState(isScanning: false, isAdvertising: true)
    try await waitUntil { self.engine.resumedCodes.count == 1 }
    XCTAssertFalse(sensing.showsArrival)
  }

  func testPermissionDenialCancelsPendingRestart() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    monitor.receiveAuthorizationState(.denied)
    try await Task.sleep(for: .milliseconds(650))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    XCTAssertFalse(sensing.showsArrival)
  }

  func testStopCancelsRemainingAttempts() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    try await waitUntil { self.engine.resumedCodes.count == 1 }
    app.requestScanClose()
    engine.emitState(isScanning: false)
    monitor.receiveAuthorizationState(.poweredOff)
    monitor.receiveAuthorizationState(.granted)
    try await Task.sleep(for: .milliseconds(650))
    XCTAssertEqual(engine.resumedCodes.count, 1)
    XCTAssertNil(engine.currentEventCode)
  }

  func testLeavingCancelsPendingRestart() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    sensing.leaveEvent()
    try await Task.sleep(for: .milliseconds(650))
    XCTAssertTrue(engine.resumedCodes.isEmpty)
    XCTAssertNil(engine.currentEventCode)
  }

  func testExpiryBeforeRetryStopsTheSession() async throws {
    try await join()
    try await interrupt()
    monitor.receiveAuthorizationState(.granted)
    now += 86_401
    try await waitUntil { self.sensing.phase == .idle }
    XCTAssertTrue(engine.resumedCodes.isEmpty)
  }

  func testAdvertisingFailuresExhaustThreeAttemptsDespiteStartReports() async throws {
    try await join()
    engine.onResume = { [weak engine] in
      engine?.emitState(isScanning: true, isAdvertising: true)
      engine?.emitAdvertisingFailure()
    }
    try await interrupt()
    let stops = engine.stopAutomaticOperationCallCount
    monitor.receiveAuthorizationState(.granted)
    try await waitUntil { self.engine.resumedCodes.count == 3 }
    try await Task.sleep(for: .milliseconds(650))
    monitor.receiveAuthorizationState(.granted)
    engine.emitAdvertisingFailure()
    try await Task.sleep(for: .milliseconds(650))
    XCTAssertEqual(engine.resumedCodes.count, 3)
    XCTAssertFalse(sensing.showsArrival)
    XCTAssertEqual(engine.stopAutomaticOperationCallCount, stops)
    XCTAssertTrue(sensing.isScanning)
  }
}
