// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

#if DEBUG
import Foundation
import XCTest
@testable import Beid

/// Barnard 0.9.2 keeps the last joined event code in `UserDefaults`
/// (`barnard.eventCode`) and every new `BarnardEngine` reads it at init. A
/// venue broadcast started on a phone that joined an event as a participant
/// must not serve that event's B002, B003 and B004 values, so
/// `BarnardVenueSignedContainerBroadcasting.installAndStart` leaves the stored
/// event before it installs the signed container.
@MainActor
final class VenueBroadcastStaleEventTests: XCTestCase {
  private let storedEventCodeKey = "barnard.eventCode"

  override func setUp() {
    super.setUp()
    UserDefaults.standard.removeObject(forKey: storedEventCodeKey)
  }

  override func tearDown() {
    UserDefaults.standard.removeObject(forKey: storedEventCodeKey)
    super.tearDown()
  }

  /// Fails if the leave is removed (the stored code survives and the engine
  /// stays joined) and if it moves after the container install (Barnard's
  /// `leaveEvent` clears the installed container).
  func testVenueBroadcastLeavesTheStoredEventAndKeepsTheContainer() throws {
    UserDefaults.standard.set("stale-participant-event", forKey: storedEventCodeKey)
    let keychain = InMemoryDeviceSecretKeychain(storedData: Data(repeating: 0x11, count: 32))
    let broadcaster = BarnardVenueSignedContainerBroadcasting(
      deviceSecretStore: DeviceSecretKeychainStore(keychain: keychain)
    )
    let permit = try VenueServingContractFixture.load().permit()

    try broadcaster.installAndStart(permit)
    defer { broadcaster.clearAndStop() }

    XCTAssertNil(UserDefaults.standard.string(forKey: storedEventCodeKey))
    XCTAssertNil(broadcaster.engineEventCodeForTesting)
    XCTAssertEqual(broadcaster.ownContainerForTesting, permit.container)
  }
}
#endif
