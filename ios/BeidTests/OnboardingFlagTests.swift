// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

@MainActor
final class OnboardingFlagTests: XCTestCase {
  func testOnboardingStartsWithBluetoothPermission() {
    // Legacy feature flags must not introduce a wallet step.
    let coordinator = AppCoordinator()
    coordinator.beginOnboarding()

    XCTAssertEqual(coordinator.screen, .bluetoothPermission)
    XCTAssertNil(coordinator.walletAddress)
  }

  func testWalletFirstOrderReachesBluetoothPermissionAfterConnect() throws {
    guard OnboardingMode.current == .walletFirst else {
      throw XCTSkip("only applicable when OnboardingMode.current == .walletFirst")
    }
    let coordinator = AppCoordinator()
    coordinator.beginOnboarding()
    XCTAssertEqual(coordinator.screen, .bluetoothPermission)

    coordinator.completeWalletConnect(
      address: LiveWalletAddress.fromConnectorResult(address: "0xREALADDRESS", chainId: "eip155:1")
    )
    XCTAssertEqual(coordinator.walletAddress, "0xREALADDRESS")
    XCTAssertEqual(coordinator.screen, .bluetoothPermission)
  }

  func testLeavingLegacyCodeEntryReturnsToBluetoothWithoutWalletPresentation() {
    let coordinator = AppCoordinator()
    coordinator.screen = .eventCodeEntry
    coordinator.returnToBluetoothPermission()
    XCTAssertEqual(coordinator.screen, .bluetoothPermission)
    XCTAssertNil(coordinator.walletAddress)
  }

  func testGuestFirstOrderSkipsWalletStepInitially() throws {
    guard OnboardingMode.current == .guestFirst else {
      throw XCTSkip("only applicable when OnboardingMode.current == .guestFirst")
    }
    let coordinator = AppCoordinator()
    coordinator.beginOnboarding()
    XCTAssertEqual(coordinator.screen, .bluetoothPermission)
    XCTAssertNil(coordinator.walletAddress)
  }
}

#if DEBUG && targetEnvironment(simulator)
final class UITestStandardStreamsTests: XCTestCase {
  func testOnlyDedicatedLaunchArgumentRequestsRedirect() {
    XCTAssertTrue(UITestStandardStreams.shouldRedirect(arguments: ["Beid", "-beid-ui-test-quiet-streams"]))
    XCTAssertFalse(UITestStandardStreams.shouldRedirect(arguments: ["Beid"]))
    XCTAssertFalse(UITestStandardStreams.shouldRedirect(arguments: ["Beid", "-beid-ui-test"]))
  }
}
#endif

final class AppVersionMetadataTests: XCTestCase {
  func testMissingShortVersionHasNoWelcomeFallback() throws {
    try withBundle(shortVersion: nil) { bundle in
      XCTAssertNil(AppVersion.shortVersion(bundle: bundle))
      XCTAssertEqual(AppVersion.displayString(bundle: bundle), "0.0.0 (local+42)")
    }
  }

  func testEmptyShortVersionIsOmitted() throws {
    try withBundle(shortVersion: "") { bundle in
      XCTAssertNil(AppVersion.shortVersion(bundle: bundle))
    }
  }

  func testNonemptyShortVersionComesFromBundleMetadata() throws {
    try withBundle(shortVersion: "9.8.7") { bundle in
      XCTAssertEqual(AppVersion.shortVersion(bundle: bundle), "9.8.7")
    }
  }

  func testNonStringShortVersionIsUnavailable() throws {
    try withBundle(shortVersion: 987) { bundle in
      XCTAssertNil(AppVersion.shortVersion(bundle: bundle))
    }
  }

  func testFullVersionRowKeepsItsExistingBuildFormat() throws {
    try withBundle(shortVersion: "9.8.7") { bundle in
      XCTAssertEqual(AppVersion.displayString(bundle: bundle), "9.8.7 (local+42)")
    }
  }

  private func withBundle(shortVersion: Any?, assertions: (Bundle) throws -> Void) throws {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent(UUID().uuidString).appendingPathExtension("bundle")
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    var metadata: [String: Any] = [
      "CFBundleIdentifier": "org.example.beid.metadata.\(UUID().uuidString)",
      "CFBundlePackageType": "BNDL",
      "CFBundleVersion": "42"
    ]
    metadata["CFBundleShortVersionString"] = shortVersion
    let data = try PropertyListSerialization.data(fromPropertyList: metadata, format: .xml, options: 0)
    try data.write(to: directory.appendingPathComponent("Info.plist"))
    try assertions(XCTUnwrap(Bundle(url: directory)))
  }
}

final class BluetoothPermissionPurposeTests: XCTestCase {
  func testAppBluetoothPurposeDescribesDeviceSignalsAndRecords() {
    for key in ["NSBluetoothAlwaysUsageDescription", "NSBluetoothPeripheralUsageDescription"] {
      XCTAssertEqual(
        Bundle.main.object(forInfoDictionaryKey: key) as? String,
        "beid uses Bluetooth to exchange signals with nearby devices and keep a record of what it observes.",
        "\(key) must describe nearby-device signals and recorded observations"
      )
    }
  }
}

@MainActor
final class AboutSensingPresentationTests: XCTestCase {
  private typealias SendingState = AboutSensingView.SendingState
  private let states: [SendingState] = [.unavailable, .notAllowed, .allowed]

  func testTextsFollowTheSendingChoice() {
    XCTAssertEqual(AboutSensingView.sendingStatus(.allowed), "Sending is on.")
    XCTAssertEqual(AboutSensingView.sendingStatus(.notAllowed), "Sending is off. You can turn it on in Account.")
    XCTAssertEqual(AboutSensingView.sendingStatus(.unavailable), "Sending is off in this version.")
    XCTAssertEqual(
      WhatWeSendView.savedObservationsDetail(.allowed), "Saved observations are sent to the event operator."
    )
    XCTAssertEqual(
      WhatWeSendView.savedObservationsDetail(.notAllowed), "Sending is off. Saved observations stay on this device."
    )
    XCTAssertEqual(
      WhatWeSendView.savedObservationsDetail(.unavailable),
      "Sending is off in this version. Records stay on this device."
    )
  }

  func testDebugFixtureSelectsEveryPresentationState() {
    for (setting, expected) in [("on", SendingState.allowed), ("not-allowed", .notAllowed), ("off", .unavailable)] {
      for actual in states {
        let shown = resolve(actual, ["-beid-ui-test", "-beid-about-sending", setting])
        #if DEBUG
        XCTAssertEqual(shown, expected)
        #else
        XCTAssertEqual(shown, actual)
        #endif
      }
    }
  }

  func testNonDebugPresentationIgnoresTheFixture() {
    for actual in states {
      XCTAssertEqual(resolve(actual, ["-beid-ui-test", "-beid-about-sending", "off"], debugBuild: false), actual)
      XCTAssertEqual(resolve(actual, ["-beid-ui-test", "-beid-about-sending", "on"], debugBuild: false), actual)
    }
  }

  func testMissingMalformedOrAmbiguousFixtureUsesTheActualState() {
    let arguments = [
      ["-beid-about-sending", "off"],
      ["-beid-ui-test"],
      ["-beid-ui-test", "-beid-about-sending"],
      ["-beid-ui-test", "-beid-about-sending", "ON"],
      ["-beid-ui-test", "-beid-about-sending", "true"],
      ["-beid-ui-test", "-beid-about-sending", "off "],
      ["-beid-ui-test", "-beid-about-sending", "off", "-beid-about-sending", "on"]
    ]
    for input in arguments {
      for actual in states { XCTAssertEqual(resolve(actual, input), actual) }
    }
  }

  private func resolve(_ actual: SendingState, _ arguments: [String], debugBuild: Bool = true) -> SendingState {
    AboutSensingView.resolveSendingState(actual: actual, arguments: arguments, debugBuild: debugBuild)
  }
}
