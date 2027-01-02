// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import SwiftUI
import XCTest
@testable import Beid

/// Proves the manual event-code join path (beid#258 P1-1) through
/// `AppCoordinator.joinEventResolvingCanonicalId(code:)` — the composed
/// "resolve, then join with that exact code" method `EventCodeEntryView
/// .submit()` calls — never a hand-substituted `canonicalEventIdHex` passed
/// straight into `joinEvent`, which would skip the lookup this suite exists
/// to exercise.
///
/// Most of this suite intentionally does not stand up a real network
/// server: this codebase's `createSepoliaRegistryClient(...)` refuses
/// loopback HTTP for every URL template it accepts (`RegistryClientTest.kt`'s
/// own `localhostHttpDefinitionTemplateSurfacesTypedConfigurationError` /
/// `loopbackAddressHttpDefinitionTemplateSurfacesTypedConfigurationError`
/// establish that as an existing, deliberate constraint predating this
/// change, not something specific to the new lookup) — so a hermetic
/// success-path fetch is not reachable from a Swift XCTest for this
/// package. That path is proven at the Kotlin layer instead, against a real
/// `RegistryHttpTransport`-shaped fake transport that exercises the actual
/// `EventCodeLookupFetcher`/JSON-parsing/hex-validation logic:
/// `EventCodeLookupFetcherTest.fetchReturnsTheEventIdFromASuccessfulLookup`
/// et al. in `shared/src/commonTest`. `EventCodeEntryView.submit()` itself
/// is a private method on a SwiftUI view and, like this codebase's other
/// view-level behavior, belongs to `EventMembershipUITests` rather than a
/// unit test.
///
/// The one property that genuinely needs a controlled concurrent race —
/// `joinAttemptGeneration` supersession while an earlier lookup is still
/// suspended — uses `AppCoordinator.resolveCanonicalEventIdHexOverride`
/// (test-only, see its own doc comment) plus `ContinuationRelay` below to
/// get a real, test-controlled suspension point without a flaky
/// wall-clock-dependent test. A naive *sequential* version of this test
/// (`Task { await coordinator.joinEventResolvingCanonicalId(...) }` then
/// immediately `coordinator.returnToBluetoothPermission()`) does **not** work:
/// Swift's `Task { }` creation never suspends its creator, so the
/// cancellation's generation bump provably runs before the child task's own
/// bump — the reverse of a real abandon-mid-lookup. `ContinuationRelay`
/// exists specifically to get the ordering right instead.
@MainActor
final class EventCodeLookupJoinIntegrationTests: XCTestCase {
  func testMissingRegistryDefersTheSingleRefusalDiagnosticToJoinPreflight() async {
    var lines: [String] = []
    let coordinator = AppCoordinator(registryClient: nil, joinDiagnosticLog: { lines.append($0) })
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let sensing = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, joinDiagnosticLog: { lines.append($0) }
    )
    sensing.useDemoEventMode = false

    let result = await coordinator.lookUpCanonicalEventId(forCode: "private-code")

    XCTAssertNil(result.eventIdHex)
    XCTAssertNil(result.errorCode)
    XCTAssertTrue(lines.isEmpty, "selection is not a join refusal; preflight owns that diagnostic")
    XCTAssertTrue(sensing.joinEvent("private-code", canonicalEventIdHex: result.eventIdHex))
    sensing.startSensing()
    let deadline = Date().addingTimeInterval(5)
    while sensing.joinRefusal == nil && Date() < deadline {
      try? await Task.sleep(nanoseconds: 5_000_000)
    }
    XCTAssertEqual(sensing.joinRefusal, .noRegistryConfigured)
    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(lines, [
      "join_stage event_id=unknown stage=registry_resolution outcome=rejected_no_registry " +
        "attempt=none retry_at_epoch_ms=none",
      "join_stage event_id=unknown stage=admission outcome=rejected_no_registry_configured " +
        "attempt=none retry_at_epoch_ms=none"
    ])
  }

  func testInvalidCodeLogsPreflightRefusalWithoutStartingLookup() async throws {
    var lines: [String] = []
    let coordinator = try makeCoordinator(
      eventCodeLookupUrlTemplate: "https://operator.example/v1/events/by-code/{code}",
      joinDiagnosticLog: { lines.append($0) }
    )

    let result = await coordinator.lookUpCanonicalEventId(forCode: "   ")

    XCTAssertNotNil(coordinator.registryClient)
    XCTAssertNil(result.eventIdHex)
    XCTAssertNil(result.errorCode)
    XCTAssertEqual(lines, [
      "join_stage event_id=unknown stage=registry_resolution outcome=rejected_invalid_code " +
        "attempt=none retry_at_epoch_ms=none"
    ])
  }

  func testManualLookupDiagnosticsBracketTheAwaitAndBoundEveryField() async {
    var lines: [String] = []
    let coordinator = AppCoordinator(registryClient: nil, joinDiagnosticLog: { lines.append($0) })
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      XCTAssertEqual(lines, [
        "join_stage event_id=unknown stage=registry_lookup outcome=started attempt=1 retry_at_epoch_ms=none"
      ])
      return .init(eventIdHex: "0x" + String(repeating: "ab", count: 32), errorCode: nil)
    }
    _ = await coordinator.joinEventResolvingCanonicalId(code: "private-code")
    XCTAssertEqual(lines, [
      "join_stage event_id=unknown stage=registry_lookup outcome=started attempt=1 retry_at_epoch_ms=none",
      "join_stage event_id=abababab stage=registry_lookup outcome=success attempt=1 retry_at_epoch_ms=none"
    ])

    lines.removeAll()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: nil, errorCode: "private-rpid-error\nforged_line")
    }
    _ = await coordinator.joinEventResolvingCanonicalId(code: "private-code")
    XCTAssertEqual(lines, [
      "join_stage event_id=unknown stage=registry_lookup outcome=started attempt=1 retry_at_epoch_ms=none",
      "join_stage event_id=unknown stage=registry_lookup outcome=rejected_unknown attempt=1 retry_at_epoch_ms=none"
    ])
  }

  /// Selecting a code with no registry client configured is not a *code
  /// entry* error, so this surface shows nothing. It is also not a join:
  /// `SensingCoordinator.joinEvent` records the code and tells Barnard
  /// nothing (beid#410). The refusal lives one step later, in
  /// `beginRegistryVerifiedJoin` at `startSensing`, which answers
  /// `.noRegistryConfigured` — pinned by
  /// `EventJoinGateTests.testStartSensingLeavesNoSensingScreenWhenNoRegistryIsConfigured`,
  /// which asserts the session returns to idle rather than merely that the
  /// refusal value was published.
  ///
  /// Named for selection on purpose. Under its previous name this test read
  /// as proof that an unverified *join* was acceptable, and that reading sent
  /// two separate reviewers after a P1 that does not exist (2026-09-09).
  func testSelectingAnEventCodeIsNotAnErrorWhenNoRegistryClientIsConfigured() async throws {
    let coordinator = AppCoordinator(registryClient: nil)

    let outcome = await coordinator.joinEventResolvingCanonicalId(code: "ethtokyo2026")

    XCTAssertEqual(outcome, .completed(nil))
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  /// Same distinction as above for an unconfigured lookup URL template: the
  /// selection is recorded with no canonical id, and the nil asserted below
  /// is precisely the state `beginRegistryVerifiedJoin` refuses with
  /// `.noCanonicalEventId` — pinned by
  /// `EventJoinGateTests.testStartSensingStartsNothingWithoutACanonicalEventId`.
  func testSelectingAnEventCodeIsNotAnErrorWhenTheLookupUrlTemplateIsNotConfigured() async throws {
    let coordinator = try makeCoordinator(eventCodeLookupUrlTemplate: nil)

    let outcome = await coordinator.joinEventResolvingCanonicalId(code: "ethtokyo2026")

    XCTAssertEqual(outcome, .completed(nil))
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  func testResolveCanonicalEventIdHexReturnsNilWhenTheLookupUrlTemplateIsInvalid() async throws {
    // Missing the required `{code}` placeholder.
    let coordinator = try makeCoordinator(
      eventCodeLookupUrlTemplate: "https://operator.example/v1/events/by-code/fixed"
    )

    let canonicalEventIdHex = await coordinator.resolveCanonicalEventIdHex(forCode: "ethtokyo2026")

    XCTAssertNil(canonicalEventIdHex)
  }

  func testResolveCanonicalEventIdHexReturnsNilForAnEmptyCodeWithoutAttemptingALookup() async throws {
    let coordinator = try makeCoordinator(
      eventCodeLookupUrlTemplate: "https://operator.example/v1/events/by-code/{code}"
    )

    let canonicalEventIdHex = await coordinator.resolveCanonicalEventIdHex(forCode: "   ")

    XCTAssertNil(canonicalEventIdHex)
  }

  /// A resolved ID never bypasses `attemptJoinEvent`'s existing validation —
  /// composing the two calls with a code that normalizes to empty still
  /// reports `.emptyCode`, exactly as it would with no lookup at all.
  func testJoinEventResolvingCanonicalIdStillReportsEmptyCode() async throws {
    let coordinator = AppCoordinator(registryClient: nil)

    let outcome = await coordinator.joinEventResolvingCanonicalId(code: "   ")

    XCTAssertEqual(outcome, .completed(.emptyCode))
  }

  /// The `joinAttemptGeneration` guard must not treat ordinary, one-at-a-time
  /// sequential calls as superseding each other — only a call that starts
  /// while an *earlier* one is still awaiting its lookup should ever see its
  /// result discarded. Two fully-awaited calls in a row both reporting their
  /// own real, non-`.superseded` outcome is the non-pathological baseline
  /// this suite's real race test (below) builds on.
  func testSequentialJoinAttemptsEachCompleteWithoutSupersedingEachOther() async throws {
    let coordinator = AppCoordinator(registryClient: nil)

    let first = await coordinator.joinEventResolvingCanonicalId(code: "   ")
    let second = await coordinator.joinEventResolvingCanonicalId(code: "ethtokyo2026")

    XCTAssertEqual(first, .completed(.emptyCode))
    XCTAssertEqual(second, .completed(nil))
  }

  /// The actual concurrent race: attempt "first" starts and suspends inside
  /// its lookup (captured by the relay, never a real network call), then
  /// attempt "second" starts and completes *while "first" is still
  /// suspended*, then only "first"'s continuation is released. "first" must
  /// come back `.superseded` — its lookup does complete, just too late to
  /// matter — and must not have joined anything; "second" must complete
  /// normally, unaffected by "first" ever existing.
  func testALaterConcurrentAttemptSupersedesAnEarlierStillSuspendedOne() async throws {
    let coordinator = AppCoordinator(registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { code in
      code == "first"
        ? .init(eventIdHex: await relay.suspend(), errorCode: nil)
        : .noAnswer
    }

    async let firstOutcome = coordinator.joinEventResolvingCanonicalId(code: "first")
    await relay.waitUntilSuspended()
    let secondOutcome = await coordinator.joinEventResolvingCanonicalId(code: "second")
    await relay.resume(returning: nil)

    let resolvedFirstOutcome = await firstOutcome
    XCTAssertEqual(resolvedFirstOutcome, .superseded)
    XCTAssertEqual(secondOutcome, .completed(nil))
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  /// Same shape as the race above, but "first" is superseded by
  /// `cancelPendingJoinAttempt` (via `returnToBluetoothPermission`, its only
  /// production caller) instead of by a second join attempt — the onboarding
  /// join surface's path behind the beid#258 P1-1 round-2 fix (abandoning
  /// the join surface must invalidate whatever lookup was still in flight).
  func testReturnToBluetoothPermissionWhileSuspendedSupersedesTheInFlightOnboardingAttempt() async throws {
    let coordinator = AppCoordinator(registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }

    async let outcome = coordinator.joinEventResolvingCanonicalId(code: "abandoned")
    await relay.waitUntilSuspended()
    coordinator.returnToBluetoothPermission()
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))

    let resolvedOutcome = await outcome
    XCTAssertEqual(resolvedOutcome, .superseded)
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  /// The account-sheet join surface's equivalent of the test above — the
  /// path behind the beid#258 P1-1 round-3 fix, where `AccountSheetView`'s
  /// custom cancelling `Binding` and its toolbar Cancel button both call
  /// `cancelPendingAccountSheetJoinAttempt()` synchronously before dismissing
  /// the sheet. Calling that same coordinator method directly here — rather
  /// than re-deriving it in the test — is what actually makes this exercise
  /// the account-sheet path specifically: without it, this test would pass
  /// even if the round-3 `Binding`/Cancel-button fix were reverted back to
  /// the reactive `.onChange` this round replaced, since nothing else here
  /// would call it.
  func testCancelPendingAccountSheetJoinAttemptWhileSuspendedSupersedesTheInFlightAttempt() async throws {
    let coordinator = AppCoordinator(registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }

    async let outcome = coordinator.joinEventFromAccountSheetResolvingCanonicalId(code: "abandoned")
    await relay.waitUntilSuspended()
    coordinator.cancelPendingAccountSheetJoinAttempt()
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))

    let resolvedOutcome = await outcome
    XCTAssertEqual(resolvedOutcome, .superseded)
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  func testCancelledPastEventRejoinIgnoresALateLookupAndStaysOnRecords() async {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    coordinator.selectedHomeTab = .records
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }

    let rejoin = Task { await coordinator.rejoinPastEventResolvingCanonicalId(code: "past") }
    await relay.waitUntilSuspended()
    rejoin.cancel()
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))
    await rejoin.value

    XCTAssertNil(sensing.joinedEventCode)
    XCTAssertNil(sensing.joinedCanonicalEventIdHex)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertFalse(coordinator.scanPresented)
    XCTAssertEqual(coordinator.selectedHomeTab, .records)
  }

  func testPastEventRejoinCancelledBeforeStartingDoesNotLookUpTheCode() async {
    let coordinator = AppCoordinator(registryClient: nil)
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      XCTFail("A cancelled rejoin must not start a lookup")
      return .noAnswer
    }
    let rejoin = Task { @MainActor in
      await coordinator.rejoinPastEventResolvingCanonicalId(code: "past")
    }
    rejoin.cancel()
    await rejoin.value
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testRecordsRejoinSurvivesAnAccountVisitDuringLookup() async {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    coordinator.screen = .home
    coordinator.selectedHomeTab = .records
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }

    let rejoin = Task { await coordinator.rejoinPastEventResolvingCanonicalId(code: "past") }
    await relay.waitUntilSuspended()
    coordinator.accountSheetPresented = true
    coordinator.accountSheetPresented = false
    coordinator.accountSheetUntilDismissed = false
    let eventID = "0x" + String(repeating: "aa", count: 32)
    await relay.resume(returning: eventID)
    await rejoin.value

    XCTAssertEqual(sensing.joinedCanonicalEventIdHex, eventID)
    XCTAssertEqual(coordinator.selectedHomeTab, .now)
    XCTAssertTrue(coordinator.scanPresented)
    _ = sensing.stopSensing()
  }

  func testRecordsRejoinWaitsForAccountDismissalAndStillHonorsCancellation() async {
    for cancel in [false, true] {
      let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
      sensing.useDemoEventMode = false
      let resolved = expectation(description: "Lookup finished behind Account")
      let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil, joinDiagnosticLog: {
        if $0.contains("stage=registry_lookup outcome=success") { resolved.fulfill() }
      })
      coordinator.screen = .home
      coordinator.selectedHomeTab = .records
      let relay = ContinuationRelay()
      coordinator.resolveCanonicalEventIdHexOverride = { _ in
        .init(eventIdHex: await relay.suspend(), errorCode: nil)
      }

      let rejoin = Task { await coordinator.rejoinPastEventResolvingCanonicalId(code: "past") }
      await relay.waitUntilSuspended()
      coordinator.accountSheetPresented = true
      await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))
      await fulfillment(of: [resolved], timeout: 5)

      XCTAssertTrue(coordinator.accountSheetPresented)
      XCTAssertEqual(coordinator.selectedHomeTab, .records)
      XCTAssertFalse(coordinator.scanPresented)
      XCTAssertNil(sensing.joinedEventCode)
      coordinator.accountSheetPresented = false
      XCTAssertFalse(coordinator.scanPresented)
      if cancel { rejoin.cancel() }
      coordinator.accountSheetUntilDismissed = false
      await rejoin.value

      XCTAssertEqual(coordinator.scanPresented, !cancel)
      XCTAssertEqual(sensing.joinedEventCode, cancel ? nil : "past")
      XCTAssertEqual(coordinator.selectedHomeTab, cancel ? .records : .now)
      _ = sensing.stopSensing()
    }
  }

  func testDismissingAccountSheetWhileSuspendedCancelsPastEventRejoin() async {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }
    coordinator.accountSheetPresented = true

    async let rejoin: Void = coordinator.rejoinPastEventResolvingCanonicalId(code: "abandoned")
    await relay.waitUntilSuspended()
    coordinator.accountSheetPresented = false
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))
    await rejoin

    XCTAssertNil(sensing.joinedEventCode)
    XCTAssertNil(sensing.joinedCanonicalEventIdHex)
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertFalse(coordinator.scanPresented)
  }

  func testPastEventRejoinCompletesWhenAccountSheetStaysOpen() async {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }
    coordinator.accountSheetPresented = true
    let eventIdHex = "0x" + String(repeating: "aa", count: 32)

    async let rejoin: Void = coordinator.rejoinPastEventResolvingCanonicalId(code: "kept")
    await relay.waitUntilSuspended()
    await relay.resume(returning: eventIdHex)
    await rejoin

    XCTAssertEqual(sensing.joinedEventCode, "kept")
    XCTAssertEqual(sensing.joinedCanonicalEventIdHex, eventIdHex)
    XCTAssertEqual(sensing.phase, .sensing)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertFalse(coordinator.accountSheetPresented)
    _ = sensing.stopSensing()
  }

  /// PR #716 review (Codex, P2): Home's 04b sheet presents through
  /// `$coordinator.homeEventCodeSheetPresented`, so swipe-to-dismiss writes
  /// `false` to that property and runs no other code. This test performs
  /// exactly that write -- not the toolbar Cancel button's explicit
  /// `cancelPendingAccountSheetJoinAttempt()` -- so it stays RED for as long
  /// as dismissing the sheet leaves a suspended lookup free to join.
  func testDismissingHomeEventCodeSheetWhileSuspendedSupersedesTheInFlightAttempt() async throws {
    let coordinator = AppCoordinator(registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }
    coordinator.homeEventCodeSheetPresented = true

    async let outcome = coordinator.joinEventFromHomeResolvingCanonicalId(code: "abandoned")
    await relay.waitUntilSuspended()
    coordinator.homeEventCodeSheetPresented = false
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))

    let resolvedOutcome = await outcome
    XCTAssertEqual(resolvedOutcome, .superseded)
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
  }

  /// Vacuity guard for the test above: with the sheet left open, the same
  /// suspended Home attempt runs to completion, so `.superseded` there is
  /// caused by the dismissal and not by this setup.
  func testHomeEventCodeSheetAttemptCompletesWhenTheSheetStaysOpen() async throws {
    let coordinator = AppCoordinator(registryClient: nil)
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }
    coordinator.homeEventCodeSheetPresented = true

    async let outcome = coordinator.joinEventFromHomeResolvingCanonicalId(code: "kept")
    await relay.waitUntilSuspended()
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))

    let resolvedOutcome = await outcome
    XCTAssertNotEqual(resolvedOutcome, .superseded)
  }

  /// Uses the same presentation binding as both scan-flow entry points.
  /// No disappearance cleanup runs before the real lookup resumes. This
  /// checks the binding contract, not UIKit's interactive-pop write timing.
  func testScanCodeEntryPopIntentInvalidatesLookupBeforeDisappearance() async {
    let coordinator = makeScanCodeEntryCoordinator()
    let relay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      .init(eventIdHex: await relay.suspend(), errorCode: nil)
    }
    let submission = EventCodeEntrySubmission()
    var presented = true
    let presentation = submission.presentationBinding(
      Binding(get: { presented }, set: { presented = $0 }), coordinator: coordinator
    )
    var outcome: AppCoordinator.JoinAttemptOutcome?
    submission.isSubmitting = true
    let task = Task { @MainActor in
      outcome = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "abandoned")
    }
    submission.task = task
    await relay.waitUntilSuspended()

    presentation.wrappedValue = false
    // Release after the pop write, deliberately before calling the fallback.
    await relay.resume(returning: "0x" + String(repeating: "aa", count: 32))
    await task.value

    XCTAssertFalse(presented)
    XCTAssertTrue(task.isCancelled)
    XCTAssertFalse(submission.isSubmitting)
    XCTAssertEqual(outcome, .superseded)
    XCTAssertNil(coordinator.sensingCoordinator.joinedEventCode)
    XCTAssertNil(coordinator.sensingCoordinator.joinedCanonicalEventIdHex)
    XCTAssertEqual(coordinator.sensingCoordinator.phase, .idle)
    submission.cancel(coordinator: coordinator)
  }

  func testScanCodeEntryPopBeforeTaskEntryPreventsLookupAndResetsControls() async {
    let coordinator = makeScanCodeEntryCoordinator()
    var lookups = 0
    coordinator.resolveCanonicalEventIdHexOverride = { _ in
      lookups += 1
      return .noAnswer
    }
    let submission = EventCodeEntrySubmission()
    var presented = true
    let presentation = submission.presentationBinding(
      Binding(get: { presented }, set: { presented = $0 }), coordinator: coordinator
    )
    submission.isSubmitting = true
    let task = Task { @MainActor in
      guard !Task.isCancelled else { return }
      _ = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "queued")
    }
    submission.task = task
    // This actor has not yielded: the queued task cannot have entered yet.
    presentation.wrappedValue = false
    // A cancelled interactive transition may restore the presentation.
    presentation.wrappedValue = true
    await task.value

    XCTAssertTrue(presented)
    XCTAssertEqual(lookups, 0)
    XCTAssertFalse(submission.isSubmitting)
    XCTAssertNil(submission.task)
    XCTAssertNil(coordinator.sensingCoordinator.joinedEventCode)

    // The retained route can retry; it has no permanently disabled owner.
    let retry = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "retry")
    XCTAssertEqual(retry, .completed(nil))
    XCTAssertEqual(lookups, 1)
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "retry")
  }

  func testOldScanCodeEntryDisappearanceCannotCancelANewerRouteLookup() async {
    let coordinator = makeScanCodeEntryCoordinator()
    let abandonedRelay = ContinuationRelay()
    let currentRelay = ContinuationRelay()
    coordinator.resolveCanonicalEventIdHexOverride = { code in
      .init(eventIdHex: await (code == "abandoned" ? abandonedRelay : currentRelay).suspend(), errorCode: nil)
    }
    let abandoned = EventCodeEntrySubmission()
    var presented = true
    let presentation = abandoned.presentationBinding(
      Binding(get: { presented }, set: { presented = $0 }), coordinator: coordinator
    )
    abandoned.isSubmitting = true
    var oldOutcome: AppCoordinator.JoinAttemptOutcome?
    let oldTask = Task { @MainActor in
      oldOutcome = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "abandoned")
    }
    abandoned.task = oldTask
    await abandonedRelay.waitUntilSuspended()
    presentation.wrappedValue = false

    let currentTask = Task { @MainActor in
      await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "current")
    }
    await currentRelay.waitUntilSuspended()
    // The old view's late onDisappear is a no-op after the binding consumed
    // its ownership. Repeated false writes must be harmless as well.
    abandoned.cancel(coordinator: coordinator)
    presentation.wrappedValue = false
    await abandonedRelay.resume(returning: nil)
    await oldTask.value
    await currentRelay.resume(returning: nil)
    let currentOutcome = await currentTask.value

    XCTAssertEqual(oldOutcome, .superseded)
    XCTAssertEqual(currentOutcome, .completed(nil))
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "current")
  }

  func testDismissedHomeLookupCannotReplaceTheActiveScanCodeSelection() async {
    let coordinator = makeScanCodeEntryCoordinator()
    let homeLookup = ContinuationRelay()
    let abandonedID = "0x" + String(repeating: "aa", count: 32)
    let currentID = "0x" + String(repeating: "bb", count: 32)
    coordinator.resolveCanonicalEventIdHexOverride = { code in
      let eventID = code == "abandoned" ? await homeLookup.suspend() : currentID
      return .init(eventIdHex: eventID, errorCode: nil)
    }

    coordinator.homeEventCodeSheetPresented = true
    async let abandoned = coordinator.joinEventFromHomeResolvingCanonicalId(code: "abandoned")
    await homeLookup.waitUntilSuspended()
    coordinator.homeEventCodeSheetPresented = false

    coordinator.scanPresented = true
    let current = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: "current")
    await homeLookup.resume(returning: abandonedID)
    let late = await abandoned

    XCTAssertEqual(current, .completed(nil))
    XCTAssertEqual(late, .superseded)
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "current")
    XCTAssertEqual(coordinator.sensingCoordinator.joinedCanonicalEventIdHex, currentID)
    XCTAssertTrue(coordinator.scanPresented)
    XCTAssertFalse(coordinator.homeEventCodeSheetPresented)
  }

  private func makeScanCodeEntryCoordinator() -> AppCoordinator {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    return AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
  }

  private func makeCoordinator(
    eventCodeLookupUrlTemplate: String?,
    joinDiagnosticLog: @escaping (String) -> Void = { _ in }
  ) throws -> AppCoordinator {
    let registryClient = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.registry.createSepoliaRegistryClient(
        readerAddressHex: "0x" + String(repeating: "11", count: 20),
        etherscanApiKey: nil,
        definitionUrlTemplate: nil,
        eventKeySetUrlTemplate: nil,
        eventCodeLookupUrlTemplate: eventCodeLookupUrlTemplate,
        eventCodeHashLookupUrlTemplate: nil
      )
    )
    return AppCoordinator(registryClient: registryClient, joinDiagnosticLog: joinDiagnosticLog)
  }
}

/// A one-shot async gate for deterministically interleaving two concurrent
/// tasks in a test: `suspend()` parks the caller until `resume(returning:)`
/// is called from elsewhere, and `waitUntilSuspended()` lets that elsewhere
/// wait until a caller has genuinely parked before proceeding — without
/// either side polling or relying on real scheduling/timing order. An
/// actor, not a class with a lock, so it's safe to share across the
/// concurrent tasks a race test exists to create.
private actor ContinuationRelay {
  private var pending: CheckedContinuation<String?, Never>?
  private var suspendedSignal: CheckedContinuation<Void, Never>?

  func suspend() async -> String? {
    await withCheckedContinuation { continuation in
      pending = continuation
      suspendedSignal?.resume()
      suspendedSignal = nil
    }
  }

  func waitUntilSuspended() async {
    if pending != nil { return }
    await withCheckedContinuation { suspendedSignal = $0 }
  }

  func resume(returning value: String?) {
    pending?.resume(returning: value)
    pending = nil
  }
}

/// beid#472 — what a participant is told when the join gate refuses.
///
/// Before this, `SensingCoordinator` held the refusal in `joinRefusal` and no
/// view read it. "Nothing is happening" looked identical whether the radio had
/// never started or was simply alone in the room — the state the owner spent a
/// field session in on 2026-09-10.
///
/// These assert the reason key the coordinator publishes, not the copy: the
/// classification is `shared/`'s decision and is worth pinning, while the
/// sentences are this host's and belong to the view.
///
/// The refusal is deliberately **not** raised when the code is merely
/// selected. Selecting is not joining (`SensingCoordinator.joinEvent`, and the
/// two `testSelectingAnEventCodeIsNotAnError...` tests above), and an earlier
/// attempt at this feature that refused at selection broke both of them — the
/// gate is where the answer exists.
@MainActor
final class JoinGateRefusalReasonTests: XCTestCase {
  private let canonicalEventIdHex = "0x" + String(repeating: "a", count: 64)

  /// Waits until `condition` holds, or fails with `description`.
  ///
  /// **Not a fixed number of `Task.yield()` calls, and not a fixed sleep.** A
  /// refusal travels through the registry completion and a
  /// `Task { @MainActor }` hop, so how many turns it needs is a property of
  /// the machine, not of the code. The first version of these tests yielded
  /// eight times: it passed on the development machine and failed on the
  /// self-hosted runner, where four of them reported a nil reason key because
  /// the work simply had not happened yet. That is the lane earning its
  /// keep — and a reason not to take a local pass as the whole answer.
  private func waitUntil(
    _ description: String,
    timeout: TimeInterval = 5,
    _ condition: @MainActor () -> Bool
  ) async {
    let deadline = Date().addingTimeInterval(timeout)
    while Date() < deadline {
      if condition() { return }
      try? await Task.sleep(nanoseconds: 5_000_000)
    }
    XCTFail("timed out waiting for \(description)")
  }

  private func refusalReasonKey(
    lookupErrorCode: String?,
    canonicalEventIdHex: String?
  ) async -> String? {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(
      coordinator.joinEvent(
        "ethtokyo2026",
        canonicalEventIdHex: canonicalEventIdHex,
        lookupErrorCode: lookupErrorCode
      )
    )
    coordinator.startSensing()
    await waitUntil("a refusal to be published") { coordinator.joinRefusalReasonKey != nil }
    return coordinator.joinRefusalReasonKey
  }

  func testPastEventRejoinPreservesTheRegistryFailureReason() async {
    for (error, expected) in [("timeout", "network_required"), ("event_code_lookup_not_found", "event_not_found")] {
      let engine = RecordingEventJoinControl()
      engine.permissionOutcome = .granted
      let sensing = makeIsolatedSensingCoordinator(
        for: self, eventJoinControl: engine, eventJoinRegistry: FakeEventJoinRegistry()
      )
      sensing.useDemoEventMode = false
      let coordinator = AppCoordinator(sensingCoordinator: sensing, registryClient: nil)
      coordinator.resolveCanonicalEventIdHexOverride = { _ in .init(eventIdHex: nil, errorCode: error) }

      await coordinator.rejoinPastEventResolvingCanonicalId(code: "past-event")

      await waitUntil("a rejoin refusal for \(error)") { sensing.joinRefusalReasonKey != nil }
      XCTAssertEqual(sensing.joinRefusalReasonKey, expected)
      XCTAssertFalse(engine.didJoin)
    }
  }

  func testATransportFailureDuringLookupIsReportedAsNeedingANetwork() async {
    let key = await refusalReasonKey(lookupErrorCode: "timeout", canonicalEventIdHex: nil)
    XCTAssertEqual(
      key,
      "network_required",
      "a lookup that never arrived must not be reported as a bad code"
    )
  }

  func testAnUnregisteredCodeIsReportedAsNoSuchEvent() async {
    let key = await refusalReasonKey(
      lookupErrorCode: "event_code_lookup_not_found",
      canonicalEventIdHex: nil
    )
    XCTAssertEqual(
      key,
      "event_not_found",
      "the endpoint answered and no event is registered — that is the participant's answer"
    )
  }

  func testAMisconfiguredDeploymentIsNotBlamedOnTheNetwork() async {
    let key = await refusalReasonKey(
      lookupErrorCode: "event_code_lookup_not_configured",
      canonicalEventIdHex: nil
    )
    XCTAssertEqual(
      key,
      "verification_failed",
      "a deployment with no lookup endpoint is broken for everyone and is not fixed by finding Wi-Fi"
    )
  }

  /// No canonical id and no error code either: nothing was asked.
  func testNoLookupAnswerAtAllIsStillExplained() async {
    let key = await refusalReasonKey(lookupErrorCode: nil, canonicalEventIdHex: nil)
    XCTAssertEqual(key, "verification_failed")
  }

  /// The gate's own verdict, for a read that succeeded. A definition outside
  /// its validity window is `EVENT_NOT_ACTIVE`, not a verification failure —
  /// the distinction a participant can act on, and the reason the gate's
  /// verdict is carried rather than flattened.
  func testAnExpiredDefinitionIsReportedAsNotOpenRightNow() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let expiredWindowNow = Int64(Date().timeIntervalSince1970) - 10 * 86_400
    registry.answer = .resolves(
      FakeEventJoinRegistry.admittingResolution(
        eventIdHex: canonicalEventIdHex,
        nowEpochSeconds: expiredWindowNow
      )
    )
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(
      coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    )
    coordinator.startSensing()
    await waitUntil("a refusal to be published") { coordinator.joinRefusalReasonKey != nil }

    XCTAssertFalse(engine.didJoin, "an expired definition must not start a radio")
    XCTAssertEqual(
      coordinator.joinRefusalReasonKey,
      "event_not_active",
      "an expired event is not the same situation as one beid could not verify"
    )
  }

  /// A definition read that answered with nothing, carrying a transport error
  /// code. Before beid#472's follow-up this branch could only say `UNKNOWN`,
  /// because the adapter collapsed a failed read to nil and dropped the code
  /// with it.
  func testADefinitionReadThatFailedOnTransportSaysSo() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .readFails(errorCode: "timeout")
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(
      coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    )
    coordinator.startSensing()
    await waitUntil("a refusal to be published") { coordinator.joinRefusalReasonKey != nil }

    XCTAssertEqual(registry.requestedEventIdHexes, [canonicalEventIdHex], "the read happened")
    XCTAssertFalse(engine.didJoin)
    XCTAssertEqual(
      coordinator.joinRefusalReasonKey,
      "network_required",
      "a read that never arrived is a connection problem, not an unverifiable event"
    )
  }

  /// The same read failing with no error code at all. Nothing to classify, so
  /// it must not pretend to know.
  func testADefinitionReadFailureWithNoCodeStaysUnknown() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .readFails(errorCode: nil)
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(
      coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    )
    coordinator.startSensing()
    await waitUntil("a refusal to be published") { coordinator.joinRefusalReasonKey != nil }

    XCTAssertEqual(coordinator.joinRefusalReasonKey, "unknown")
  }

  /// An admitted join leaves nothing to explain.
  func testAnAdmittedJoinPublishesNoRefusal() async {
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    registry.answer = .resolves(
      FakeEventJoinRegistry.admittingResolution(eventIdHex: canonicalEventIdHex)
    )
    let coordinator = makeIsolatedSensingCoordinator(
      for: self,
      eventJoinControl: engine,
      eventJoinRegistry: registry
    )
    coordinator.useDemoEventMode = false
    XCTAssertTrue(
      coordinator.joinEvent("ethtokyo2026", canonicalEventIdHex: canonicalEventIdHex)
    )
    coordinator.startSensing()
    await waitUntil("the gate to admit and start the radio") { engine.didJoin }

    XCTAssertNil(
      coordinator.joinRefusalReasonKey,
      "an admitted join leaves nothing to explain"
    )
  }
}

/// The iOS half of `golden/event-join-outcomes-v1.json` (beid#517). Android runs
/// the same cases in `EventJoinOutcomesGoldenVectorTest`.
///
/// Each case holds an entered event code and the registry's answers. The test
/// enters the code through the method that the scan flow's code entry calls,
/// and lets the real `AppCoordinator` and `SensingCoordinator` decide. It then
/// compares what this app ends up with: the event the radio is told to join, or
/// the reason the sensing screen shows, and whether the first detected device
/// starts a recording. A test that called `shared/` directly would pass even if
/// this app did not use it.
///
/// Not compared: the name each app signs a session under. After a readable code
/// iOS uses the code and Android the Event ID, which beid#1126 tracks.
@MainActor
final class EventJoinOutcomesGoldenVectorTests: XCTestCase {
  private static let fixtureName = "event-join-outcomes-v1.json"

  func testEveryCaseEndsAsRecorded() async throws {
    var document = try GoldenFixture.load(Self.fixtureName)
    XCTAssertEqual(document["schema"] as? String, "beid-golden/event-join-outcomes/v1")
    let now = try XCTUnwrap(GoldenFixture.int64(document["nowEpochSeconds"]))
    let recorded = try XCTUnwrap(document["cases"] as? [[String: Any]])
    XCTAssertFalse(recorded.isEmpty)

    var actual: [[String: Any]] = []
    for var testCase in recorded {
      testCase["expected"] = try await outcome(of: testCase, now: now)
      actual.append(testCase)
    }
    document["cases"] = actual
    let path = try GoldenFixture.writeActual(document, name: Self.fixtureName, testCase: self)

    GoldenFixture.assertCasesEqual(recorded: recorded, actual: actual, section: "cases", actualPath: path)
  }

  private func outcome(of testCase: [String: Any], now: Int64) async throws -> [String: Any] {
    let name = try XCTUnwrap(testCase["name"] as? String)
    let code = try XCTUnwrap(testCase["code"] as? String)
    let answers = testCase["registry"] as? [String: Any]
    let engine = RecordingEventJoinControl()
    engine.permissionOutcome = .granted
    var registry: FakeEventJoinRegistry?
    if let answers { registry = try makeRegistry(answers: answers) }
    let sensing = makeIsolatedSensingCoordinator(
      for: self, eventJoinControl: engine, eventJoinRegistry: registry, nearbyDiscoveryClock: { now * 1_000 }
    )
    sensing.useDemoEventMode = false
    let coordinator = try makeCoordinator(sensing: sensing)
    if let lookup = answers?["lookup"] as? [String: Any] {
      let answer = AppCoordinator.CanonicalEventIdLookup(
        eventIdHex: lookup["eventIdHex"] as? String, errorCode: lookup["errorCode"] as? String
      )
      coordinator.resolveCanonicalEventIdHexOverride = { _ in answer }
    }

    let entry = await coordinator.joinEventFromScanFlowResolvingCanonicalId(code: code)
    let outcome: String
    if entry == .completed(.emptyCode) {
      outcome = "code_required"
    } else {
      let settled = try await SubmissionTestWait.until {
        engine.didJoin || sensing.joinRefusalReasonKey != nil
      }
      XCTAssertTrue(settled, "\(name): the join neither started nor was refused")
      outcome = sensing.joinRefusalReasonKey != nil ? "refused" : engine.didJoin ? "joined" : "unsettled"
    }

    // The radio reports devices whether or not this phone joined.
    let enin = Int(now / 300)
    sensing.receiveRadioDetection(
      enin: enin,
      rpid: DetectionFixture.rotatingRpid(device: 0, enin: enin),
      detectedDisplayId: DetectionFixture.displayId(device: 0),
      reporterRpid: nil,
      rssi: -60,
      observedAt: Date(timeIntervalSince1970: TimeInterval(now))
    )
    var recordsFirstDevice = false
    if case .recording = sensing.phase { recordsFirstDevice = true }
    let result: [String: Any] = [
      "outcome": outcome,
      "reason": GoldenFixture.value(sensing.joinRefusalReasonKey),
      "joinedEventIdHex": GoldenFixture.value(engine.joinedCodes.first),
      "definitionReadFor": GoldenFixture.value(registry?.requestedEventIdHexes.first),
      "recordsFirstDevice": recordsFirstDevice
    ]
    _ = sensing.stopSensing()
    return result
  }

  /// What a case records goes to stores of its own. The report store and the
  /// report link store are the app's: `AppCoordinator` opens them, but nothing
  /// here adds a row, because the injected `sensing` has neither a report
  /// runtime nor a link store.
  private func makeCoordinator(sensing: SensingCoordinator) throws -> AppCoordinator {
    let suiteName = "EventJoinOutcomesGoldenVectorTests.\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
    let proofsURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(suiteName).json")
    addTeardownBlock {
      UserDefaults().removePersistentDomain(forName: suiteName)
      try? FileManager.default.removeItem(at: proofsURL)
    }
    return AppCoordinator(
      proofStore: ProofStore(fileURL: proofsURL),
      sensingCoordinator: sensing,
      registryClient: nil,
      userDefaults: defaults
    )
  }

  private func makeRegistry(answers: [String: Any]) throws -> FakeEventJoinRegistry {
    let registry = FakeEventJoinRegistry()
    // Without a definition the lookup fails, and no definition may be read.
    guard let definition = answers["definition"] as? [String: Any] else { return registry }
    if let errorCode = definition["errorCode"] as? String {
      registry.answer = .readFails(errorCode: errorCode)
      return registry
    }
    let joinMode = try XCTUnwrap(definition["joinMode"] as? String)
    XCTAssertTrue(["OPEN", "GATED"].contains(joinMode), "unknown join mode \(joinMode)")
    registry.answer = .resolves(
      BeidSharedKit.jointestsupport.createEventDefinitionResolutionForTesting(
        eventIdHex: try XCTUnwrap(definition["eventIdHex"] as? String),
        definitionHashHex: "0x" + String(repeating: "b", count: 64),
        blockHashHex: "0x" + String(repeating: "c", count: 64),
        eventCodeHashHex: nil,
        validFromEpochSeconds: try XCTUnwrap(GoldenFixture.int64(definition["validFromEpochSeconds"])),
        validUntilEpochSeconds: try XCTUnwrap(GoldenFixture.int64(definition["validUntilEpochSeconds"])),
        joinMode: joinMode == "GATED"
          ? ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode.GATED
          : ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode.OPEN,
        keySetDigestHex: nil
      )
    )
    return registry
  }
}
