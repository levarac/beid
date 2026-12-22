// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class BeidConfigThresholdTests: XCTestCase {
  func testOneOtherDeviceIsEnoughByDefault() {
    XCTAssertEqual(BeidConfig.eventConfirmThreshold, 1)
  }
}
