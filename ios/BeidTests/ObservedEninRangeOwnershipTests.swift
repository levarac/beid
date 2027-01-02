// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import XCTest
@testable import Beid

/// Shared code owns the two ends of the windows a session observed. A native
/// copy of the rule, even an equivalent one, must turn one of these tests red.
@MainActor
final class ObservedEninRangeOwnershipTests: XCTestCase {
  func testCoordinatorOnlyPassesWindowsToTheSharedRange() throws {
    let source = try SharedOwnershipSource("Beid/Sensing/SensingCoordinator.swift")
    XCTAssertEqual(
      try source.declaration("private func includeInObservedEninRange("),
      try SharedOwnershipSource.normalized("""
        private func includeInObservedEninRange(_ enin: Int) {
          let window = Int64(enin)
          observedEninRange =
            observedEninRange?.including(enin: window)
            ?? BeidSharedKit.sensing.ObservedEninRange(lowest: window, highest: window)
        }
        """)
    )
    for line in [
      "private var observedEninRange: BeidSharedKit.sensing.ObservedEninRange?",
      "private var firstWindowEnin: Int? { observedEninRange.map { Int($0.lowest) } }",
      "private var lastWindowEnin: Int? { observedEninRange.map { Int($0.highest) } }",
    ] {
      XCTAssertEqual(source.occurrences(of: line), 1, line)
    }
    XCTAssertEqual(source.occurrences(of: "observedEninRange = "), 2, "the shared step and the reset")
    // The checkpoint and the self-proof read both ends, and nothing else does.
    XCTAssertEqual(source.occurrences(of: "let start = firstWindowEnin, let end = lastWindowEnin"), 2)
    XCTAssertEqual(source.occurrences(of: "firstWindowEnin"), 3)
    XCTAssertEqual(source.occurrences(of: "lastWindowEnin"), 3)
  }

  func testCoordinatorHoldsTheSharedRangeAndSignsItsEnds() throws {
    let cryptography = DeterministicSensingCryptography()
    let coordinator = makeIsolatedSensingCoordinator(
      for: self, sensingCryptography: cryptography, eventJoinControl: RecordingEventJoinControl()
    )
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "TEST-OBSERVED-RANGE")
    for enin in [7, 9, 6, 8] {
      for device in 0..<BeidConfig.eventConfirmThreshold {
        coordinator.handleDetection(
          enin: enin, rpid: "peer-\(device)", detectedDisplayId: DetectionFixture.displayId(device: device)
        )
      }
    }

    let stored = Mirror(reflecting: coordinator).children.first { $0.label == "observedEninRange" }?.value
    let range = try XCTUnwrap(stored as? BeidSharedKit.sensing.ObservedEninRange)
    XCTAssertEqual([range.lowest, range.highest], [6, 9])

    let record = try XCTUnwrap(coordinator.stopSensing())
    XCTAssertEqual([record.eninStart, record.eninEnd], [6, 9])
    let signedRanges = cryptography.calls.compactMap { call -> [UInt64]? in
      guard case let .signSelfProof(_, _, start, end) = call else { return nil }
      return [start, end]
    }
    XCTAssertEqual(signedRanges, [[6, 9]])
  }
}
