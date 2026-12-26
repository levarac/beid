// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI
import UIKit
import XCTest
@testable import Beid

@MainActor
final class EventCodeJoinTests: XCTestCase {
  override func tearDown() {
    UserDefaults.standard.removeObject(forKey: "barnard.eventCode")
    super.tearDown()
  }

  func testJoinEventWithEmptyCodeReturnsValidationErrorAndDoesNotAdvance() {
    let coordinator = AppCoordinator()
    coordinator.screen = .eventCodeEntry

    let error = coordinator.joinEvent(code: "   ")

    XCTAssertEqual(error, .emptyCode)
    XCTAssertEqual(coordinator.screen, .eventCodeEntry)
    XCTAssertNil(coordinator.sensingCoordinator.joinedEventCode)
  }

  func testJoinEventWithValidCodeAdvancesToBluetoothPermissionWithoutWallet() {
    let coordinator = AppCoordinator()
    coordinator.screen = .eventCodeEntry

    let error = coordinator.joinEvent(code: "  ethtokyo2026  ")

    XCTAssertNil(error)
    XCTAssertEqual(coordinator.screen, .bluetoothPermission)
    XCTAssertNil(coordinator.walletAddress, "the event-code path must never set a wallet address")
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "ethtokyo2026")
  }

  /// beid#226/DECISIONS 2026-08-20: `joinEvent(code:)` case-folds through
  /// `attemptJoinEvent`'s shared `normalizedEventCodeOrNull` call, not a
  /// native `.trimmingCharacters`-only check — proves the fix end-to-end,
  /// not just at the pure-function level.
  func testJoinEventCaseFoldsTheCodeEndToEnd() {
    let coordinator = AppCoordinator()
    coordinator.screen = .eventCodeEntry

    let error = coordinator.joinEvent(code: "  ETHTOKYO2026  ")

    XCTAssertNil(error)
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "ethtokyo2026")
  }

  func testOpenEventCodeEntryFromAccountSheetPresentsSheet() {
    let coordinator = AppCoordinator()

    coordinator.openEventCodeEntryFromAccountSheet()

    XCTAssertTrue(coordinator.eventCodeEntrySheetPresented)
  }

  func testJoinEventFromAccountSheetWithValidCodeDismissesSheetWithoutTouchingScreen() {
    let sensing = makeIsolatedSensingCoordinator(for: self, eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    let coordinator = AppCoordinator(
      sensingCoordinator: sensing,
      registryClient: nil,
      userDefaults: UserDefaults(suiteName: "EventCodeJoinTests.\(UUID().uuidString)")!
    )
    coordinator.screen = .home
    coordinator.eventCodeEntrySheetPresented = true

    let error = coordinator.joinEventFromAccountSheet(code: "  ethtokyo2026  ")

    XCTAssertNil(error)
    XCTAssertEqual(
      coordinator.screen, .home,
      "the Account-sheet join path must never touch onboarding screen"
    )
    XCTAssertFalse(coordinator.eventCodeEntrySheetPresented)
    XCTAssertEqual(coordinator.sensingCoordinator.joinedEventCode, "ethtokyo2026")
  }

  func testJoinEventFromAccountSheetWithEmptyCodeReturnsValidationErrorAndKeepsSheetPresented() {
    let coordinator = AppCoordinator()
    coordinator.screen = .home
    coordinator.eventCodeEntrySheetPresented = true

    let error = coordinator.joinEventFromAccountSheet(code: "   ")

    XCTAssertEqual(error, .emptyCode)
    XCTAssertEqual(coordinator.screen, .home)
    XCTAssertTrue(coordinator.eventCodeEntrySheetPresented)
    XCTAssertNil(coordinator.sensingCoordinator.joinedEventCode)
  }

  func testSensingCoordinatorJoinEventCallsBarnardSDKAndReportsSuccess() {
    let coordinator = makeIsolatedSensingCoordinator(for: self)

    let joined = coordinator.joinEvent("beid-test-event")

    XCTAssertTrue(joined)
    XCTAssertEqual(coordinator.joinedEventCode, "beid-test-event")
  }

  func testLeaveEventClearsJoinedEventCode() {
    let coordinator = makeIsolatedSensingCoordinator(for: self)

    let joined = coordinator.joinEvent("beid-test-event")
    XCTAssertTrue(joined)
    XCTAssertEqual(coordinator.joinedEventCode, "beid-test-event")

    coordinator.leaveEvent()

    XCTAssertNil(coordinator.joinedEventCode)
  }

  func testStartSensingStillWorksAfterJoiningAnEventManually() async {
    // Regression check: startSensing's eventCode parameter became optional
    // (falling back to joinedEventCode, then the demo default) to carry a
    // manually joined code through to sensing — this must not disturb the
    // DemoEvent path the simulator relies on.
    let coordinator = makeIsolatedSensingCoordinator(for: self)
    coordinator.joinEvent("beid-test-event")

    coordinator.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await coordinator.waitForDemoSequenceToFinish()

    guard case .recording(let event, _) = coordinator.phase else {
      XCTFail("expected .recording phase, got \(coordinator.phase)")
      return
    }
    XCTAssertEqual(event.name, EventSession.demoSample.name)
    XCTAssertEqual(coordinator.joinedEventCode, "beid-test-event")
  }
}

/// The offer on the code entry screen (beid#1258). Every test supplies the
/// list, so none of them reaches the site. The rules for the list itself are
/// tested in `shared/`.
@MainActor
final class EventCodeSuggestionTests: XCTestCase {
  private var deliveries: [(BeidSharedKit.event.SuggestedEvents) -> Void] = []
  private var cancelled = 0
  private var waits: [() -> Void] = []
  private var keyboardShown = 0
  private var time: TimeInterval = 1500

  func testARunningEventIsOfferedAndGivesItsCodeAtTheTap() async {
    let suggestion = makeSuggestion()
    XCTAssertFalse(suggestion.isOffered)
    XCTAssertNil(suggestion.codeForTap())

    suggestion.load { self.keyboardShown += 1 }
    await deliver(runningEvent)

    XCTAssertTrue(suggestion.isOffered)
    XCTAssertEqual(suggestion.codeForTap(), "sample-one")
    XCTAssertTrue(suggestion.isOffered)
  }

  func testNothingIsOfferedForAnExpiredEmptyOrMalformedList() async {
    time = 2000
    let expired = makeSuggestion()
    expired.load { self.keyboardShown += 1 }
    await deliver(runningEvent)
    XCTAssertFalse(expired.isOffered)
    XCTAssertNil(expired.codeForTap())

    time = 1500
    for json in [#"{"version": 1, "events": []}"#, "<!DOCTYPE html><html></html>", ""] {
      let suggestion = makeSuggestion()
      suggestion.load { self.keyboardShown += 1 }
      await deliver(json)
      XCTAssertFalse(suggestion.isOffered, json)
      XCTAssertNil(suggestion.codeForTap(), json)
    }
  }

  func testAnEventThatEndedOnScreenGivesNoCodeAndIsNoLongerOffered() async {
    let suggestion = makeSuggestion()
    suggestion.load { self.keyboardShown += 1 }
    time = 1999.9
    await deliver(runningEvent)
    XCTAssertTrue(suggestion.isOffered)

    time = 2000
    XCTAssertNil(suggestion.codeForTap())
    XCTAssertFalse(suggestion.isOffered)
  }

  func testOneOpeningReadsOnceAndTheNextOpeningReadsAgain() async {
    let suggestion = makeSuggestion()
    suggestion.load { self.keyboardShown += 1 }
    suggestion.load { self.keyboardShown += 1 }
    XCTAssertEqual(deliveries.count, 1)
    await deliver(runningEvent)
    suggestion.load { self.keyboardShown += 1 }
    XCTAssertEqual(deliveries.count, 1)

    suggestion.cancel()
    XCTAssertEqual(cancelled, 1)
    XCTAssertFalse(suggestion.isOffered)
    XCTAssertNil(suggestion.codeForTap())
    suggestion.load { self.keyboardShown += 1 }
    XCTAssertEqual(deliveries.count, 2)
  }

  func testAnAnswerForAClosedScreenIsDiscarded() async {
    let suggestion = makeSuggestion()
    suggestion.load { self.keyboardShown += 1 }
    suggestion.cancel()
    await deliver(runningEvent)
    XCTAssertFalse(suggestion.isOffered)

    suggestion.load { self.keyboardShown += 1 }
    await deliver(runningEvent, to: 0)
    XCTAssertFalse(suggestion.isOffered, "the first opening's answer must not reach the second one")
    await deliver(runningEvent, to: 1)
    XCTAssertTrue(suggestion.isOffered)
  }

  func testTheKeyboardOpensOnceWhenNoEventIsRunning() async {
    for json in [#"{"version": 1, "events": []}"#, "<!DOCTYPE html><html></html>", ""] {
      keyboardShown = 0
      let suggestion = makeSuggestion()
      suggestion.load { self.keyboardShown += 1 }
      XCTAssertEqual(keyboardShown, 0, "the keyboard waits for the answer")
      await deliver(json)
      XCTAssertEqual(keyboardShown, 1, json)
      await endWait()
      XCTAssertEqual(keyboardShown, 1, json)
    }
  }

  func testTheKeyboardStaysClosedWhenARunningEventArrivesInTime() async {
    let suggestion = makeSuggestion()
    suggestion.load { self.keyboardShown += 1 }
    await deliver(runningEvent)
    await endWait()
    XCTAssertTrue(suggestion.isOffered)
    XCTAssertEqual(keyboardShown, 0)
  }

  func testTheKeyboardOpensAtTheEndOfTheWaitAndALateEventIsStillOffered() async {
    let suggestion = makeSuggestion()
    suggestion.load { self.keyboardShown += 1 }
    await endWait()
    XCTAssertEqual(keyboardShown, 1)
    XCTAssertFalse(suggestion.isOffered)
    await deliver(runningEvent)
    XCTAssertTrue(suggestion.isOffered)
    XCTAssertEqual(keyboardShown, 1)
  }

  func testTheKeyboardStaysClosedAfterAJoinStartsOrTheScreenCloses() async {
    let joining = makeSuggestion()
    joining.load { self.keyboardShown += 1 }
    joining.leaveKeyboardClosed()
    await endWait()
    await deliver("")
    XCTAssertEqual(keyboardShown, 0)

    let reopened = makeSuggestion()
    reopened.load { self.keyboardShown += 1 }
    reopened.cancel()
    reopened.load { self.keyboardShown += 1 }
    await endWait(at: waits.count - 2)
    XCTAssertEqual(keyboardShown, 0, "the first opening's wait must not reach the second one")
    await endWait()
    XCTAssertEqual(keyboardShown, 1)
  }

  /// Hosts the real screen in each mode, so the test fails if onboarding
  /// starts to read. Now and Sensing prove that a hosted screen does read.
  func testOnlyNowAndSensingReadTheList() async throws {
    let cases: [(name: String, mode: EventCodeEntryView.Mode, reads: Int)] = [
      ("onboarding", .onboarding, 0),
      ("account sheet", .accountSheet, 0),
      ("Now", .home, 1),
      ("Sensing", .scanFlow, 1),
    ]
    let original = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
      .flatMap(\.windows).first { $0.isKeyWindow })
    let scene = try XCTUnwrap(original.windowScene)
    defer { original.makeKeyAndVisible() }
    for (name, mode, reads) in cases {
      deliveries = []
      let appeared = expectation(description: "\(name) appeared")
      let window = UIWindow(windowScene: scene)
      defer { window.isHidden = true }
      window.rootViewController = UIHostingController(
        rootView: EventCodeEntryView(mode: mode, suggestion: makeSuggestion())
          .environmentObject(AppCoordinator())
          .onAppear { appeared.fulfill() }
      )
      window.makeKeyAndVisible()
      await fulfillment(of: [appeared], timeout: 10)
      await Task { @MainActor in }.value
      XCTAssertEqual(deliveries.count, reads, name)
    }
  }

  /// An event that runs from second 1000 to second 2000.
  private let runningEvent =
    #"{"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}"#

  private func makeSuggestion() -> EventCodeSuggestion {
    EventCodeSuggestion(
      fetch: { completion in
        self.deliveries.append(completion)
        return { self.cancelled += 1 }
      },
      wait: { ended in
        self.waits.append(ended)
        return {}
      },
      now: { Date(timeIntervalSince1970: self.time) }
    )
  }

  /// Answers the latest read, or the one at `index`, and waits until the main
  /// actor has handled the answer.
  private func deliver(_ json: String, to index: Int? = nil) async {
    deliveries[index ?? deliveries.count - 1](BeidSharedKit.event.suggestedEventsFromJson(json: json))
    await Task { @MainActor in }.value
  }
  /// Ends the latest wait, or the one at `index`. No real time passes. A
  /// cancelled wait can still end here, as one that was already on its way.
  private func endWait(at index: Int? = nil) async {
    waits[index ?? waits.count - 1]()
    await Task { @MainActor in }.value
  }
}
