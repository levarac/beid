// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Barnard
import BarnardCore
import BeidSharedKit
import XCTest
@testable import Beid

/// Contract test for levarac/dispatch#50's pre-delivery criterion: a device
/// that never heard the venue source receives the event info through a relay,
/// joins, and ends up with an observation record handed to the submission
/// runtime seam.
///
/// ## What makes the input relayed
///
/// Spec 134 re-broadcast copies the signed envelope byte for byte and changes
/// only the container's hop count. The relayed copy here is barnard's own
/// `encodeContainer(relayHopCount: 1, …)` around barnard's B005 v2
/// conformance-vector envelope (`test-vectors/b005-envelope-v2.txt`, `v1_*`):
/// genuinely signed, genuinely hop 1, and arriving from a relayer peripheral.
/// The join-and-record test never supplies a hop-zero container. A separate
/// expiry test supplies both copies to check the organizer's continued support.
///
/// ## What it drives, and what it does not
///
/// barnard's real `verify` produces the verified envelope, and the agreement
/// closure evaluates barnard's real `registryAgreement` against the definition
/// the coordinator itself builds from the registry answer, so the promotion
/// only happens if the relayed copy genuinely agrees. The join goes through
/// the real capability gate, detections cross the confirm threshold, and
/// ending the session closes the window into the report store and hands it to
/// the submission runtime through `WindowReportSubmissionRuntimeProtocol`.
///
/// The envelope enters through the production entry.
/// `handleObservedEventInfoEnvelopeV2(_:)` is the body of `handle(_:)`'s
/// `.eventInfoEnvelopeV2` case: the verification guard, the mapping from the
/// event's fields onto the recording call, and the agreement closure that case
/// used to build inline. `BarnardEventInfoEnvelopeV2Event` has no public
/// initializer, so what arrives is a stub conforming to
/// `ObservedEventInfoEnvelopeV2` carrying barnard's own verified envelope.
/// No part of the decision is restated in this file, so a regression confined
/// to the production closure does turn this test red (beid#571).
///
/// Not driven:
/// - The single line `handle(_:)` keeps: `case .eventInfoEnvelopeV2(let event)`
///   forwarding to the seam. Deleting that line falls into `default: break`,
///   and no test in this bundle notices. Everything the case used to decide
///   now sits below it.
/// - The real `ReportSubmissionRuntime`. The runtime here is
///   `RelayedWindowSubmissionSpy`, which only records the
///   `captureAndQueueWindow` hand-off, so the real runtime's queue and send
///   are not exercised.
///
/// Real-radio relay between physical devices is the ship gate's job
/// (levarac/dispatch#62), not this test's.
@MainActor
final class RelayedEventInfoContractTests: XCTestCase {
  /// barnard's `v1_envelope`: authority-direct mode, signed over ENINs
  /// 5_999_990...6_000_010 with relay expiry 6_000_002.
  private static let sourceEnvelopeHex =
    "011111111111111111111111111111111111111111222222222222222222222222222222222222222233333333333333333333333333333333333333333333333333333333333333330102f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f900012c005b8d76005b8d8a005b8d82029adc61d60dda843e3a4261726e6172642052656c617920436f6e666f726d616e6365204576656e742030313233343536373839206162636465666768696a6b6c6d6e6f00f3e5c7db67db1a676b3e488b9f7805bdb0c7078a97cd65a01b2ba8630bc7bb334a594053371a53830a4cac5f57e74cbd1d684ca822859ca5fa510ef28b203b5000"
  private static let eventIdHex =
    "5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195"
  private static let keySetDigestHex =
    "cba59e50c7666ef2468a14f2e53f04decfd078933cd245a9a2d77532eb23b700"
  private static let eventCodeHashHex = "9adc61d60dda843e"
  /// The vector's window in Unix seconds: `validFrom * 300` through
  /// `(validThrough + 1) * 300 - 1`. The registry window must contain
  /// this signed window; a wider registered window is accepted.
  private static let validFromEpochSeconds: Int64 = 1_799_997_000
  private static let validUntilEpochSeconds: Int64 = 1_800_003_299
  /// ENIN 6_000_000, inside `[validFrom, relayExpires)`.
  private static let currentEnin: Int64 = 6_000_000
  private static let nowEpochMillis: Int64 = 1_800_000_000_000
  /// barnard reports the relayer as a `UUID`; the coordinator records its
  /// `uuidString`, which is what the discovery snapshot is asserted against.
  private static let relayerPeripheralId = UUID(
    uuidString: "0BE1D000-0000-4000-8000-000000000571"
  )!

  func testRelayedEventInfoFromAParticipantReachesJoinAndAQueuedRecord() async throws {
    let sourceEnvelope = try XCTUnwrap(Self.bytes(fromHex: Self.sourceEnvelopeHex))
    let relayedContainer = try XCTUnwrap(
      BarnardB005EnvelopeV2.encodeContainer(relayHopCount: 1, signedEnvelope: sourceEnvelope)
    )
    let verified = try XCTUnwrap(
      BarnardB005EnvelopeV2.verify(
        container: relayedContainer,
        currentEnin: Self.currentEnin,
        nameValidator: BarnardB005NativeDisplayNameNormalizer()
      )
    )
    // Guards the premise: if this ever stopped being a verifiable hop-1 copy,
    // the rest of the test would silently exercise a direct receipt instead.
    XCTAssertEqual(verified.relayHopCount, 1)

    let registry = makeRegistry()
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine,
      registry: registry,
      submission: submission
    )

    // Exactly what barnard hands `handle(_:)`, in the shape the production
    // case reads: the relayer's id, the bytes off the wire, and barnard's own
    // verified envelope. The observation time is left to the coordinator's
    // injected `nearbyDiscoveryClock`, as production leaves it.
    coordinator.handleObservedEventInfoEnvelopeV2(
      StubObservedEventInfoEnvelopeV2(
        peripheralId: Self.relayerPeripheralId,
        rawContainer: Data(relayedContainer),
        verifiedEnvelope: verified
      )
    )
    try await waitUntil("the relayed candidate is registry-verified") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.receiverState == .REGISTRY_VERIFIED
    }

    let candidate = try XCTUnwrap(coordinator.nearbyEventCandidates.candidateAt(index: 0))
    XCTAssertEqual(
      candidate.sourceAt(index: 0)?.peripheralId,
      Self.relayerPeripheralId.uuidString
    )
    XCTAssertNil(candidate.sourceAt(index: 1), "only the relayer was ever heard")
    XCTAssertEqual(candidate.rawEnvelopeContainerHex, Self.hex(relayedContainer))

    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty, "discovery must wait for explicit JOIN")
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertEqual(reportStore.reports.count, 0)
    XCTAssertTrue(submission.queuedWindows.isEmpty)

    coordinator.joinNearbyEvent(eventCodeHashHex: Self.eventCodeHashHex)
    try await waitUntil("the relayed candidate is joined") { !engine.joinAndStartContexts.isEmpty }
    XCTAssertEqual(engine.joinAndStartContexts.count, 1)
    XCTAssertEqual(Self.normalized(engine.joinAndStartContexts.first?.eventIdHex), Self.eventIdHex)

    let threshold = BeidConfig.eventConfirmThreshold
    for index in 0..<threshold {
      coordinator.handleDetection(
        enin: Int(Self.currentEnin),
        rpid: "peer-\(index)",
        detectedDisplayId: DetectionFixture.displayId(device: index)
      )
    }
    guard case .recording = coordinator.phase else {
      XCTFail("expected .recording after \(threshold) detections, got \(coordinator.phase)")
      return
    }

    coordinator.reset()

    XCTAssertEqual(reportStore.reports.count, 1, "one observation record for the relayed event")
    XCTAssertEqual(submission.queuedWindows.count, 1, "that window was queued for submission")
    XCTAssertEqual(Self.normalized(submission.queuedWindows.first?.eventIdHex), Self.eventIdHex)
    XCTAssertEqual(submission.queuedWindows.first?.id, reportStore.reports.first?.id)
  }

  func testTamperedRelayedSignatureCreatesNoCandidateOrRegistryRead() throws {
    var signedEnvelope = try XCTUnwrap(Self.bytes(fromHex: Self.sourceEnvelopeHex))
    // Keep the container well formed and change only a signature byte.
    signedEnvelope[signedEnvelope.count - 1] ^= 0x01
    let event = try observedRelay(signedEnvelope: signedEnvelope)
    XCTAssertNil(event.verifiedEnvelope, "Barnard must reject the altered signed input")

    let registry = makeRegistry()
    let engine = RecordingEventJoinControl()
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine, registry: registry, submission: submission
    )
    defer { coordinator.reset() }

    coordinator.handleObservedEventInfoEnvelopeV2(event)

    XCTAssertEqual(coordinator.nearbyEventCandidates.candidateCount, 0)
    XCTAssertEqual(coordinator.nearbyEventCandidates.unverifiedEnvelopeCount, 1)
    XCTAssertTrue(registry.requestedEventIdHexes.isEmpty)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertTrue(reportStore.reports.isEmpty)
    XCTAssertTrue(submission.queuedWindows.isEmpty)
  }

  func testRelayedEnvelopeExpiresAtItsSignedExclusiveBoundary() throws {
    let lastValid = try observedRelay(currentEnin: 6_000_001)
    XCTAssertNotNil(lastValid.verifiedEnvelope, "the same signed input is valid before expiry")
    let expired = try observedRelay(currentEnin: 6_000_002)
    XCTAssertNil(expired.verifiedEnvelope, "the signed relay expiry is exclusive")

    let registry = makeRegistry()
    let engine = RecordingEventJoinControl()
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine, registry: registry, submission: submission,
      clock: { 1_800_000_600_000 }
    )
    defer { coordinator.reset() }

    coordinator.handleObservedEventInfoEnvelopeV2(expired)

    XCTAssertEqual(coordinator.nearbyEventCandidates.candidateCount, 0)
    XCTAssertEqual(coordinator.nearbyEventCandidates.unverifiedEnvelopeCount, 1)
    XCTAssertTrue(registry.requestedEventIdHexes.isEmpty)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty)
    XCTAssertTrue(reportStore.reports.isEmpty)
    XCTAssertTrue(submission.queuedWindows.isEmpty)
  }

  func testPreviouslyAcceptedRelayCardLeavesAtTheSignedDeadline() throws {
    var now: Int64 = 1_800_000_599_000
    let (coordinator, _) = makeCoordinator(
      engine: RecordingEventJoinControl(), registry: makeRegistry(),
      submission: RelayedWindowSubmissionSpy(), clock: { now }
    )
    defer { coordinator.reset() }
    coordinator.handleObservedEventInfoEnvelopeV2(try observedRelay(currentEnin: 6_000_001))
    XCTAssertEqual(coordinator.nearbyEventCandidates.nextExpiryAtEpochMillis, 1_800_000_600_000)

    now = 1_800_000_599_999
    coordinator.refreshNearbyEventDiscovery()
    XCTAssertEqual(coordinator.nearbyEventCandidates.candidateCount, 1)

    now = 1_800_000_600_000
    coordinator.refreshNearbyEventDiscovery()
    let presentation = NearbyEventCardListPresentation(
      candidates: coordinator.nearbyEventCandidates, nowEpochSeconds: now / 1_000
    )
    XCTAssertTrue(presentation.cards.isEmpty)
    XCTAssertEqual(coordinator.nearbyEventCandidates.candidateCount, 0)
  }

  func testDirectCopyStillSupportsJoinWhenTheRelayedCopyExpires() async throws {
    var now: Int64 = 1_800_000_580_000
    let (coordinator, _) = makeCoordinator(
      engine: RecordingEventJoinControl(), registry: makeRegistry(),
      submission: RelayedWindowSubmissionSpy(), clock: { now }
    )
    defer { coordinator.reset() }
    let organizer = UUID()
    coordinator.handleObservedEventInfoEnvelopeV2(try observedRelay(currentEnin: 6_000_001))
    coordinator.handleObservedEventInfoEnvelopeV2(
      try observedRelay(hop: 0, currentEnin: 6_000_001, peripheralId: organizer)
    )
    try await waitUntil("the nearby event is registry-verified") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.receiverState == .REGISTRY_VERIFIED
    }

    now = 1_800_000_600_000
    coordinator.refreshNearbyEventDiscovery()
    let candidate = try XCTUnwrap(coordinator.nearbyEventCandidates.candidateAt(index: 0))
    XCTAssertEqual(candidate.sourceAt(index: 0)?.peripheralId, organizer.uuidString)
    XCTAssertNil(candidate.sourceAt(index: 1))
    let presentation = NearbyEventCardListPresentation(
      candidates: coordinator.nearbyEventCandidates, nowEpochSeconds: now / 1_000
    )
    XCTAssertEqual(presentation.cards.first?.joinActionEventCodeHashHex, Self.eventCodeHashHex)
  }

  func testRegistryReplyChecksTheRelayDeadlineBeforeTheScheduledRefresh() async throws {
    var now: Int64 = 1_800_000_580_000
    let registry = makeRegistry()
    let (coordinator, _) = makeCoordinator(
      engine: RecordingEventJoinControl(), registry: registry,
      submission: RelayedWindowSubmissionSpy(), clock: { now }
    )
    defer { coordinator.reset() }
    let relay = try observedRelay(currentEnin: 6_000_001)
    let envelope = try XCTUnwrap(relay.verifiedEnvelope)
    coordinator.handleEventInfoEnvelopeV2(
      peripheralId: "organizer", eventDisplayName: "Event", eventCodeHash: Data(envelope.eventCodeHash),
      rawContainer: Data([3, 0, 0, 1, 1]), relayHopCount: 0, relayExpiresAtEnin: 6_000_004, eninSeconds: 300,
      verifiedEventIdHex: "0x" + Self.eventIdHex, registryAgreement: { _ in true }
    )
    coordinator.handleObservedEventInfoEnvelopeV2(relay)

    // The registry callback reaches the main actor before the scheduled refresh.
    now = 1_800_000_600_000
    try await waitUntil("the definition is registered") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.registryStatus == .REGISTERED_VIA_OPERATOR_LOOKUP
    }
    let candidate = try XCTUnwrap(coordinator.nearbyEventCandidates.candidateAt(index: 0))
    XCTAssertEqual(candidate.sourceAt(index: 0)?.peripheralId, "organizer")
    XCTAssertNil(candidate.sourceAt(index: 1))
    XCTAssertEqual(candidate.receiverState, .RADIO_SELF_VERIFIED)
  }

  func testRelayedAuthorityThatDisagreesWithRegisteredKeysCannotJoin() async throws {
    try await assertRegistryDisagreementPreventsJoin(
      registry: makeRegistry(keySetDigestHex: String(repeating: "a", count: 64))
    )
  }

  func testRelayedEnvelopeExtendingBeyondTheRegisteredWindowCannotJoin() async throws {
    let registeredEnd = Self.validUntilEpochSeconds - 300
    XCTAssertLessThan(Self.nowEpochMillis / 1_000, registeredEnd)
    try await assertRegistryDisagreementPreventsJoin(
      registry: makeRegistry(validUntilEpochSeconds: registeredEnd)
    )
  }

  func testRelayedEnvelopeWithinAWiderRegisteredWindowCanJoin() async throws {
    let registeredEnd = Self.validUntilEpochSeconds + 300
    let registry = makeRegistry(validUntilEpochSeconds: registeredEnd)
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine, registry: registry, submission: submission
    )
    defer { coordinator.reset() }

    let event = try observedRelay()
    XCTAssertNotNil(event.verifiedEnvelope)
    coordinator.handleObservedEventInfoEnvelopeV2(event)
    try await waitUntil("the contained relayed envelope is registry-verified") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.receiverState == .REGISTRY_VERIFIED
    }
    let candidate = try XCTUnwrap(coordinator.nearbyEventCandidates.candidateAt(index: 0))
    XCTAssertEqual(candidate.definitionValidUntilEpochSeconds, registeredEnd)
    XCTAssertEqual(registry.requestedEventIdHexes, ["0x" + Self.eventIdHex])
    let presentation = NearbyEventCardListPresentation(
      candidates: coordinator.nearbyEventCandidates,
      nowEpochSeconds: Self.nowEpochMillis / 1_000
    )
    XCTAssertEqual(presentation.cards.first?.joinActionEventCodeHashHex, Self.eventCodeHashHex)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty)

    coordinator.joinNearbyEvent(eventCodeHashHex: Self.eventCodeHashHex)
    try await waitUntil("the contained relayed candidate is joined") {
      !engine.joinAndStartContexts.isEmpty
    }
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    XCTAssertEqual(engine.joinAndStartContexts.count, 1)
    XCTAssertEqual(Self.normalized(engine.joinAndStartContexts.first?.eventIdHex), Self.eventIdHex)
    XCTAssertEqual(coordinator.phase, .sensing)
    XCTAssertTrue(reportStore.reports.isEmpty)
    XCTAssertTrue(submission.queuedWindows.isEmpty)
  }

  func testRepeatedRelaysAtBothHopsNeverJoinOrCreateObservations() async throws {
    let registry = makeRegistry()
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine, registry: registry, submission: submission
    )
    defer { coordinator.reset() }

    for index in 1...6 {
      let event = try observedRelay(
        hop: index.isMultiple(of: 2) ? 2 : 1,
        peripheralId: try XCTUnwrap(UUID(
          uuidString: "0BE1D000-0000-4000-8000-00000000000\(index)"
        ))
      )
      XCTAssertNotNil(event.verifiedEnvelope)
      coordinator.handleObservedEventInfoEnvelopeV2(event)
    }
    try await waitUntil("repeated relays are registry-verified") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.receiverState == .REGISTRY_VERIFIED
    }

    let presentation = NearbyEventCardListPresentation(
      candidates: coordinator.nearbyEventCandidates,
      nowEpochSeconds: Self.nowEpochMillis / 1_000
    )
    XCTAssertEqual(presentation.cards.count, 1, "relay volume must not duplicate the event")
    XCTAssertEqual(presentation.cards.first?.joinActionEventCodeHashHex, Self.eventCodeHashHex)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty)
    XCTAssertEqual(coordinator.phase, .idle)
    XCTAssertNil(coordinator.joinedEventCode)
    XCTAssertEqual(coordinator.devicesVerified, 0, "relays are discovery input, not observations")
    XCTAssertTrue(reportStore.reports.isEmpty)
    XCTAssertTrue(submission.queuedWindows.isEmpty)
    coordinator.reset()
    XCTAssertTrue(reportStore.reports.isEmpty)
    XCTAssertTrue(submission.queuedWindows.isEmpty)
  }

  // MARK: - Helpers

  private func observedRelay(
    signedEnvelope: [UInt8]? = nil,
    hop: UInt8 = 1,
    currentEnin: Int64? = nil,
    peripheralId: UUID? = nil
  ) throws -> StubObservedEventInfoEnvelopeV2 {
    let envelope = try XCTUnwrap(signedEnvelope ?? Self.bytes(fromHex: Self.sourceEnvelopeHex))
    let container = try XCTUnwrap(
      BarnardB005EnvelopeV2.encodeContainer(relayHopCount: hop, signedEnvelope: envelope)
    )
    return StubObservedEventInfoEnvelopeV2(
      peripheralId: peripheralId ?? Self.relayerPeripheralId,
      rawContainer: Data(container),
      verifiedEnvelope: BarnardB005EnvelopeV2.verify(
        container: container,
        currentEnin: currentEnin ?? Self.currentEnin,
        nameValidator: BarnardB005NativeDisplayNameNormalizer()
      )
    )
  }

  private func makeRegistry(
    keySetDigestHex: String? = nil,
    validUntilEpochSeconds: Int64? = nil
  ) -> FakeEventJoinRegistry {
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(
      BeidSharedKit.jointestsupport.createEventDefinitionResolutionForTesting(
        eventIdHex: "0x" + Self.eventIdHex,
        definitionHashHex: "0x" + String(repeating: "b", count: 64),
        blockHashHex: "0x" + String(repeating: "c", count: 64),
        eventCodeHashHex: Self.eventCodeHashHex,
        validFromEpochSeconds: Self.validFromEpochSeconds,
        validUntilEpochSeconds: validUntilEpochSeconds ?? Self.validUntilEpochSeconds,
        joinMode: ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode.OPEN,
        keySetDigestHex: keySetDigestHex ?? Self.keySetDigestHex
      )
    )
    return registry
  }

  private func assertRegistryDisagreementPreventsJoin(
    registry: FakeEventJoinRegistry,
    file: StaticString = #filePath,
    line: UInt = #line
  ) async throws {
    let event = try observedRelay()
    XCTAssertNotNil(event.verifiedEnvelope, "the relayed signature itself must be valid", file: file, line: line)
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let submission = RelayedWindowSubmissionSpy()
    let (coordinator, reportStore) = makeCoordinator(
      engine: engine, registry: registry, submission: submission
    )
    defer { coordinator.reset() }

    coordinator.handleObservedEventInfoEnvelopeV2(event)
    try await waitUntil("registry resolution completes") {
      coordinator.nearbyEventCandidates.candidateAt(index: 0)?.registryStatus == .REGISTERED_VIA_OPERATOR_LOOKUP
    }
    let candidate = try XCTUnwrap(coordinator.nearbyEventCandidates.candidateAt(index: 0))
    XCTAssertEqual(registry.requestedEventIdHexes, ["0x" + Self.eventIdHex], file: file, line: line)
    XCTAssertEqual(candidate.receiverState, .RADIO_SELF_VERIFIED, file: file, line: line)
    let presentation = NearbyEventCardListPresentation(
      candidates: coordinator.nearbyEventCandidates,
      nowEpochSeconds: Self.nowEpochMillis / 1_000
    )
    XCTAssertNil(presentation.cards.first?.joinActionEventCodeHashHex, file: file, line: line)

    // Even a stale or forged action cannot bypass the current capability gate.
    coordinator.joinNearbyEvent(eventCodeHashHex: Self.eventCodeHashHex)
    try await waitUntil("the attempted join is refused") { coordinator.joinRefusal != nil }

    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1, file: file, line: line)
    XCTAssertTrue(engine.joinAndStartContexts.isEmpty, file: file, line: line)
    XCTAssertTrue(reportStore.reports.isEmpty, file: file, line: line)
    XCTAssertTrue(submission.queuedWindows.isEmpty, file: file, line: line)
  }

  private func makeCoordinator(
    engine: RecordingEventJoinControl,
    registry: FakeEventJoinRegistry,
    submission: RelayedWindowSubmissionSpy,
    clock: (() -> Int64)? = nil
  ) -> (SensingCoordinator, WindowReportStore) {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("relayed-event-info-contract-\(UUID().uuidString)", isDirectory: true)
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    } catch {
      preconditionFailure("Unable to create test directory: \(error)")
    }
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    let reportStore = WindowReportStore(
      fileURL: directory.appendingPathComponent("window-reports.json")
    )
    let coordinator = SensingCoordinator(
      windowReportStore: reportStore,
      selfProofStore: SelfProofStore(
        fileURL: directory.appendingPathComponent("self-proofs.json")
      ),
      selfProofCheckpointStore: SelfProofCheckpointStore(
        fileURL: directory.appendingPathComponent("self-proof-checkpoint.json")
      ),
      bindingRecordStore: BindingRecordStore(
        fileURL: directory.appendingPathComponent("binding-records.json")
      ),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
      ),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography(),
      reportSubmissionRuntime: submission,
      eventJoinControl: engine,
      eventJoinRegistry: registry,
      nearbyDiscoveryClock: clock ?? { Self.nowEpochMillis }
    )
    coordinator.useDemoEventMode = false
    return (coordinator, reportStore)
  }

  /// Yields to the main actor until `condition` holds, failing after a bound
  /// rather than hanging, because the registry and permission completions
  /// each hop through `Task { @MainActor in }`.
  private func waitUntil(
    _ description: String,
    file: StaticString = #filePath,
    line: UInt = #line,
    _ condition: () -> Bool
  ) async throws {
    for _ in 0..<200 {
      if condition() { return }
      try await Task.sleep(nanoseconds: 5_000_000)
    }
    XCTFail("timed out waiting until \(description)", file: file, line: line)
    throw CancellationError()
  }

  private static func normalized(_ hex: String?) -> String? {
    guard let hex else { return nil }
    let lowered = hex.lowercased()
    return lowered.hasPrefix("0x") ? String(lowered.dropFirst(2)) : lowered
  }

  private static func hex(_ bytes: [UInt8]) -> String {
    bytes.map { String(format: "%02x", $0) }.joined()
  }

  private static func bytes(fromHex hex: String) -> [UInt8]? {
    guard hex.count % 2 == 0 else { return nil }
    var result: [UInt8] = []
    result.reserveCapacity(hex.count / 2)
    var index = hex.startIndex
    while index < hex.endIndex {
      let next = hex.index(index, offsetBy: 2)
      guard let byte = UInt8(hex[index..<next], radix: 16) else { return nil }
      result.append(byte)
      index = next
    }
    return result
  }
}

/// The three fields `handle(_:)`'s `.eventInfoEnvelopeV2` case reads off
/// barnard's event. barnard's own event type is unavailable to a test
/// (`BarnardEventInfoEnvelopeV2Event` has no public initializer), but every
/// field it carries is: the verified envelope here is the one barnard's real
/// `verify` produced from the relayed container, not a synthesized stand-in.
private struct StubObservedEventInfoEnvelopeV2: ObservedEventInfoEnvelopeV2 {
  let peripheralId: UUID
  let rawContainer: Data
  let verifiedEnvelope: BarnardB005VerifiedEnvelope?
}

/// Records what the coordinator hands the submission runtime at window close.
private final class RelayedWindowSubmissionSpy: WindowReportSubmissionRuntimeProtocol {
  struct QueuedWindow {
    let id: UUID
    let eventIdHex: String?
  }

  private(set) var queuedWindows: [QueuedWindow] = []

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
    queuedWindows.append(QueuedWindow(id: id, eventIdHex: eventIdHex))
  }

  func submitPending() {}

  func submissionState(forEventCode eventCode: String) -> ReportSubmissionState? {
    nil
  }

  func excludedWindowCount(forEventCode _: String) -> Int { 0 }
}
