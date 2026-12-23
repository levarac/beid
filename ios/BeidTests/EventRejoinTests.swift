// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Combine
import Security
import XCTest
@testable import Beid

/// beid#230 — rejoining a previously joined event by tapping a past-events
/// row, using the `eventCode` already stored on a `Proof` (beid#137) instead
/// of retyping it, and the related Account code-entry and sensing routes.
/// `EventGrouping.pastEvents(from:)` (the derivation feeding that list) is
/// covered in `EventGroupingTests`.
@MainActor
final class EventRejoinTests: XCTestCase {
  override func tearDown() {
    UserDefaults.standard.removeObject(forKey: "barnard.eventCode")
    super.tearDown()
  }

  func testRejoinPastEventJoinsWhenNothingIsCurrentlyJoined() {
    let coordinator = makeApp()

    coordinator.rejoinPastEvent(code: "beid-test-event")

    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "beid-test-event")
  }

  /// beid#226 is resolved (DECISIONS 2026-08-20): `rejoinPastEvent` now
  /// shares `attemptJoinEvent`'s normalization (trim surrounding
  /// whitespace, then fold case) instead of passing `code` through
  /// verbatim. This keeps rejoin and a fresh join of the same typed text
  /// deriving the same RPID — including for a `Proof.eventCode` stored
  /// before this fix, which may still carry surrounding whitespace or
  /// mixed case from the old, platform-diverging behavior.
  func testRejoinPastEventNormalizesTheStoredCode() {
    let coordinator = makeApp()

    coordinator.rejoinPastEvent(code: "  ETHTOKYO  ")

    XCTAssertEqual(
      coordinator.sensingCoordinator.joinedEventCode, "ethtokyo",
      "rejoinPastEvent must normalize through the same shared decision attemptJoinEvent uses."
    )
  }

  func testRejoinPastEventIsANoOpWhileAnEventIsAlreadyJoined() {
    let coordinator = makeApp()
    coordinator.rejoinPastEvent(code: "first-event")
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "first-event")

    coordinator.rejoinPastEvent(code: "second-event")

    XCTAssertEqual(
      coordinator.sensingCoordinator.joinedEventCode, "first-event",
      "rejoinPastEvent must not replace an already-joined event — matches the single-slot invariant Join event already enforces (EventMembershipUITests)."
    )
  }

  /// A joined code outlives STOP, so the guard keys on an active session:
  /// after stopping, rejoining the same or another event works and starts
  /// sensing again.
  func testRejoinAfterStoppingTheSessionJoinsAgainAndStartsSensing() {
    let coordinator = makeApp()
    coordinator.rejoinPastEvent(code: "first-event")
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    _ = coordinator.sensingCoordinator.stopSensing()
    coordinator.scanPresented = false
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertTrue(coordinator.sensingCoordinator.canSelectEventToJoin)

    coordinator.rejoinPastEvent(code: "first-event")

    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "first-event")

    _ = coordinator.sensingCoordinator.stopSensing()
    coordinator.rejoinPastEvent(code: "second-event")
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "second-event")
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    _ = coordinator.sensingCoordinator.reset()
  }

  func testLeaveAfterStopClearsSelectionBeforeRejoiningAnotherEvent() {
    let engine = RecordingEventJoinControl()
    let coordinator = makeApp(engine: engine)
    let sensing = coordinator.sensingCoordinator
    let firstID = "0x" + String(repeating: "aa", count: 32)
    let secondID = "0x" + String(repeating: "bb", count: 32)
    coordinator.rejoinPastEvent(code: "first-event", canonicalEventIdHex: firstID)
    XCTAssertEqual(sensing.joinedCanonicalEventIdHex, firstID)
    coordinator.requestScanClose()
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(sensing.joinedEventCode, "first-event")

    coordinator.leaveEvent()

    XCTAssertEqual(engine.leaveJoinedEventCallCount, 1)
    XCTAssertNil(sensing.joinedEventCode)
    XCTAssertNil(sensing.joinedCanonicalEventIdHex)
    XCTAssertFalse(coordinator.scanPresented)

    coordinator.selectedHomeTab = .records
    coordinator.rejoinPastEvent(code: "second-event", canonicalEventIdHex: secondID)

    XCTAssertEqual(sensing.joinedEventCode, "second-event")
    XCTAssertEqual(sensing.joinedCanonicalEventIdHex, secondID)
    XCTAssertEqual(sensing.phase, .sensing)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertFalse(coordinator.homeDiscoveryHeldAfterStop)
  }

  func testSelectingAnEventIsUnavailableWhileASessionIsActive() {
    let coordinator = makeApp()
    XCTAssertTrue(coordinator.sensingCoordinator.canSelectEventToJoin)
    coordinator.rejoinPastEvent(code: "first-event")
    XCTAssertFalse(coordinator.sensingCoordinator.canSelectEventToJoin)
    _ = coordinator.sensingCoordinator.reset()
  }

  func testStoppedEventIsNoLongerCurrentWhileJoinedCodeIsRetained() {
    let coordinator = makeApp()
    let sensing = coordinator.sensingCoordinator
    XCTAssertNil(sensing.currentEventCode)
    coordinator.rejoinPastEvent(code: "first-event")
    XCTAssertEqual(sensing.currentEventCode, "first-event")

    _ = sensing.stopSensing()

    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(sensing.joinedEventCode, "first-event")
    XCTAssertNil(sensing.currentEventCode)
  }

  func testSuccessfulRejoinStartsSensingAndShowsItFromTheNowTab() {
    let coordinator = makeApp()
    coordinator.selectedHomeTab = .records
    coordinator.accountSheetPresented = true
    coordinator.eventCodeEntrySheetPresented = true
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)

    coordinator.rejoinPastEvent(code: "beid-test-event")

    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertFalse(coordinator.accountSheetPresented)
    XCTAssertFalse(coordinator.eventCodeEntrySheetPresented)
    XCTAssertNil(coordinator.sealedSnapshot)

    _ = coordinator.sensingCoordinator.reset()
  }

  func testRejoinThatIsRefusedDoesNotPresentSensingAgain() {
    let coordinator = makeApp()
    coordinator.rejoinPastEvent(code: "first-event")
    coordinator.scanPresented = false

    coordinator.rejoinPastEvent(code: "second-event")

    XCTAssertFalse(coordinator.scanPresented, "a no-op rejoin must not present the sensing screen")
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "first-event")
    _ = coordinator.sensingCoordinator.reset()
  }

  func testSuccessfulAccountSheetJoinStartsSensingAndShowsItFromTheNowTab() {
    let coordinator = makeApp()
    coordinator.screen = .home
    coordinator.selectedHomeTab = .records
    coordinator.accountSheetPresented = true
    coordinator.eventCodeEntrySheetPresented = true

    let error = coordinator.joinEventFromAccountSheet(code: "beid-test-event")

    XCTAssertNil(error)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertFalse(coordinator.accountSheetPresented)
    XCTAssertFalse(coordinator.eventCodeEntrySheetPresented)
    XCTAssertTrue(coordinator.accountSheetUntilDismissed)
    XCTAssertFalse(coordinator.scanPresented, "Sensing details must wait for the native Account sheet to dismiss")

    // CollectionHomeView clears this flag in the Account sheet's onDismiss.
    coordinator.accountSheetUntilDismissed = false
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertNil(coordinator.sealedSnapshot)
    _ = coordinator.sensingCoordinator.reset()
  }

  func testFailedAccountSheetJoinKeepsTheSheetsAndStaysIdle() {
    let coordinator = makeApp()
    coordinator.accountSheetPresented = true
    coordinator.eventCodeEntrySheetPresented = true

    let error = coordinator.joinEventFromAccountSheet(code: "   ")

    XCTAssertEqual(error, .emptyCode)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertTrue(coordinator.accountSheetPresented)
    XCTAssertTrue(coordinator.eventCodeEntrySheetPresented)
    coordinator.accountSheetPresented = false
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented, "Dismissing Account after a failed join must not present sensing")
  }

  func testStopBeforeAccountDismissalCancelsPendingNavigation() {
    let coordinator = makeApp()
    beginAccountJoin(coordinator)

    coordinator.requestScanClose()

    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    XCTAssertTrue(coordinator.canPresentRootEventSigningKeyFailure)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testPermissionDenialBeforeAccountDismissalCancelsPendingNavigation() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .denied
    let coordinator = makeApp(engine: engine)
    beginAccountJoin(coordinator)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)

    let rejected = expectation(description: "Permission result returns sensing to idle")
    let subscription = coordinator.sensingCoordinator.$phase.first(where: { $0 == .idle }).sink { _ in
      rejected.fulfill()
    }
    defer { subscription.cancel() }
    await fulfillment(of: [rejected], timeout: 5)

    XCTAssertNil(coordinator.sensingCoordinator.joinRefusalReasonKey)
    XCTAssertTrue(coordinator.canPresentRootEventSigningKeyFailure)
    XCTAssertTrue(coordinator.accountSheetUntilDismissed)
    coordinator.updateHomeStandby(isVisible: true, isSceneActive: true)
    XCTAssertTrue(coordinator.homeStandbyDiscoveryActive)
    XCTAssertEqual(engine.startDiscoveryScanCallCount, 1)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testAbandoningAccountPresenterReleasesRootAlertAndQueuedNavigation() {
    let coordinator = makeApp()
    beginAccountJoin(coordinator)
    XCTAssertFalse(coordinator.canPresentRootEventSigningKeyFailure)

    coordinator.screen = .bluetoothOff

    XCTAssertFalse(coordinator.accountSheetUntilDismissed)
    XCTAssertTrue(coordinator.canPresentRootEventSigningKeyFailure)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testReopeningAccountDiscardsPreviousPendingNavigation() {
    let coordinator = makeApp()
    beginAccountJoin(coordinator)

    coordinator.accountSheetPresented = true
    XCTAssertTrue(coordinator.canPresentRootEventSigningKeyFailure)
    coordinator.accountSheetPresented = false
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testReplacingSensingBeforeAccountDismissalDoesNotPresentTheReplacement() {
    let coordinator = makeApp()
    beginAccountJoin(coordinator)

    coordinator.sensingCoordinator.startSensing()

    XCTAssertEqual(coordinator.sensingCoordinator.phase, .sensing)
    XCTAssertTrue(coordinator.canPresentRootEventSigningKeyFailure)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testHomeJoinDoesNotWaitForAnEarlierAccountDismissal() async {
    let coordinator = makeApp()
    beginAccountJoin(coordinator)
    coordinator.requestScanClose()
    XCTAssertTrue(coordinator.accountSheetUntilDismissed)
    coordinator.homeEventCodeSheetPresented = true

    let outcome = await coordinator.joinEventFromHomeResolvingCanonicalId(code: "home-event")

    XCTAssertEqual(outcome, .completed(nil))
    XCTAssertFalse(coordinator.homeEventCodeSheetPresented)
    XCTAssertEqual(coordinator.sensingCoordinator.currentEventCode, "home-event")
    XCTAssertTrue(coordinator.scanPresented)
  }

  func testAccountDismissalStillPresentsStorageRecovery() throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let cryptography = DeterministicSensingCryptography()
    let checkpoint = SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json"))
    checkpoint.save(SelfProofCheckpoint(
      proofId: UUID(), eventCode: "previous-event", eninStart: 10, eninEnd: 11,
      eventSigningPublicKey: cryptography.eventSigningPublicKey(eventCode: "previous-event")
    ))
    let sensing = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json"), writeData: { _, _ in
        throw CocoaError(.fileWriteNoPermission)
      }),
      selfProofCheckpointStore: checkpoint,
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("aggregates.json")),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: cryptography, eventJoinControl: RecordingEventJoinControl()
    )
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    beginAccountJoin(coordinator)

    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertFalse(coordinator.canPresentRootEventSigningKeyFailure)

    coordinator.updateHomeStandby(isVisible: true, isSceneActive: true)

    XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
    XCTAssertFalse(coordinator.homeStandbyDiscoveryActive)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertFalse(coordinator.canPresentRootEventSigningKeyFailure)
    XCTAssertEqual(SensingCantJoinReason(joinRefusalKey: sensing.joinRefusalReasonKey)?.isStorageRefusal, true)
  }

  func testAccountDismissalPreservesNetworkRefusalWhenStandbyKeyReadWouldFail() async {
    let keychain = InMemoryDeviceSecretKeychain(storedData: Data(repeating: 0x31, count: 32))
    let cryptography = BarnardSensingCryptography(deviceSecretStore: DeviceSecretKeychainStore(keychain: keychain))
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let sensing = makeIsolatedSensingCoordinator(
      for: self, sensingCryptography: cryptography, eventJoinControl: engine, eventJoinRegistry: FakeEventJoinRegistry()
    )
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    beginAccountJoin(coordinator, lookupErrorCode: "timeout")

    let refused = expectation(description: "Network refusal returns sensing to idle")
    let subscription = sensing.$phase.first(where: { $0 == .idle }).sink { _ in refused.fulfill() }
    defer { subscription.cancel() }
    await fulfillment(of: [refused], timeout: 5)
    XCTAssertEqual(sensing.joinRefusalReasonKey, "network_required")

    keychain.readResults = [.failure(errSecInteractionNotAllowed)]
    coordinator.updateHomeStandby(isVisible: true, isSceneActive: true)

    XCTAssertEqual(sensing.joinRefusalReasonKey, "network_required")
    XCTAssertFalse(coordinator.homeStandbyDiscoveryActive)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertEqual(sensing.joinRefusalReasonKey, "network_required")
  }

  func testAccountNavigationSurvivesAutomaticStorageAdmission() async throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let engine = RecordingEventJoinControl()
    let sensing = SensingCoordinator(loadingFromDirectory: directory,
                                    sensingCryptography: DeterministicSensingCryptography(), eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    beginAccountJoin(coordinator)
    XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_loading")

    await sensing.waitForLedgerLoadToFinish()

    XCTAssertNil(sensing.joinRefusalReasonKey)
    XCTAssertEqual(engine.requestJoinPermissionsCallCount, 1)
    XCTAssertFalse(coordinator.scanPresented)
    coordinator.accountSheetUntilDismissed = false
    XCTAssertTrue(coordinator.scanPresented)
  }

  private func beginAccountJoin(_ coordinator: AppCoordinator, lookupErrorCode: String? = nil) {
    coordinator.screen = .home
    coordinator.accountSheetPresented = true
    coordinator.eventCodeEntrySheetPresented = true
    XCTAssertNil(coordinator.joinEventFromAccountSheet(code: "beid-test-event", lookupErrorCode: lookupErrorCode))
    XCTAssertFalse(coordinator.scanPresented)
  }

  private func makeApp(engine: RecordingEventJoinControl = RecordingEventJoinControl()) -> AppCoordinator {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: engine)
    sensing.useDemoEventMode = false
    let defaults = UserDefaults(suiteName: "EventRejoinTests.\(UUID().uuidString)")!
    return AppCoordinator(sensingCoordinator: sensing, registryClient: nil, userDefaults: defaults)
  }
}
