// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import XCTest
@testable import Beid

final class BeidConfigThresholdTests: XCTestCase {
  func testOneOtherDeviceIsEnoughByDefault() {
    XCTAssertEqual(BeidConfig.eventConfirmThreshold, 1)
  }

  func testNativeDefaultFollowsTheSharedOnePeerPolicy() {
    let sharedThreshold = Int(BeidSharedKit.sensing.defaultEventConfirmThreshold)
    XCTAssertEqual(sharedThreshold, 1)
    XCTAssertEqual(BeidConfig.eventConfirmThreshold, sharedThreshold)
  }
}
