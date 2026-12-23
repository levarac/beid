// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

final class DiagnosticsPayloadTests: XCTestCase {
  func testEncodedBatchMatchesSharedFieldFixtureForEveryProducedEvent() throws {
    let base = DiagnosticsTimestamp(wall: 1_795_676_400_000, monotonic: 2_000)
    var now = base
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let queue = DiagnosticsQueue(
      directory: directory,
      metadata: DiagnosticsMetadata(
        model: "SyntheticPhone", osVersion: "27.0", appBuild: "123",
        sourceSHA: String(repeating: "a", count: 40)
      ),
      clock: { now }
    )
    defer {
      try? queue.revoke()
      try? FileManager.default.removeItem(at: directory.appendingPathExtension("revoked"))
    }

    let runID = "11111111-1111-4111-8111-111111111111"
    let key = (0..<32).map { String(format: "%02x", $0) }.joined()
    try queue.enable(code: "\(runID).\(key)")
    queue.setClockCorrection(.init(sampledAt: base, offset: 0, uncertainty: 5))

    let rpid = "01" + (240...255).map { String(format: "%02x", $0) }.joined()
    let alias = try XCTUnwrap(queue.alias(forRpid: rpid))
    let ownRpid = "01" + (0..<16).map { String(format: "%02x", $0) }.joined()
    let ownAlias = try XCTUnwrap(queue.alias(forRpid: ownRpid))
    let lifecycle: [DiagnosticsLifecycle] = [
      .advertisingStarted, .advertisingStopped, .scanStarted, .scanStopped,
      .joined, .left, .stopRequested, .stopConfirmed, .relayEnabled, .relayDisabled, .foreground, .background,
    ]
    let observations: [DiagnosticsObservation] = lifecycle.map { .lifecycle($0) } + [
      .peerDetected(rpid: rpid, rssi: -62),
      .peerDetected(rpid: rpid, rssi: 127),
      .rssiUpdated(rpid: rpid, rssi: -62),
      .rssiUpdated(rpid: rpid, rssi: 127),
      .gattReadFinished(.b002, .success),
      .gattReadFinished(.b002, .failure),
      .windowOpened(3),
      .windowClosed(3),
      .lastDetectionUpdated(alias, wall: base.wall + 13, reason: .detection),
      .lastDetectionUpdated(alias, wall: base.wall + 13, reason: .rssiUpdate),
      .radarPeerRendered(alias),
      .radarPeerRemoved(alias),
      .selfAlias(ownAlias, validFrom: base.wall, validUntil: base.wall + 25),
    ]

    for observation in observations {
      now = DiagnosticsTimestamp(wall: now.wall + 1, monotonic: now.monotonic + 1)
      XCTAssertTrue(queue.record(observation, at: now), "Failed to encode \(observation)")
    }

    now = DiagnosticsTimestamp(wall: now.wall + 1, monotonic: now.monotonic + 1)
    let batch = try XCTUnwrap(queue.nextBatch(throughUTC: now.wall))
    var encoded = try XCTUnwrap(JSONSerialization.jsonObject(with: batch.body) as? [String: Any])
    let expected = try loadFixture()

    // The install and batch IDs are deliberately fresh. Check both before
    // normalizing them so a missing field cannot pass the comparison.
    for field in ["debug_id", "batch_id"] {
      let value = try XCTUnwrap(encoded[field] as? String)
      XCTAssertNotNil(UUID(uuidString: value))
      encoded[field] = expected[field]
    }
    XCTAssertEqual(encoded as NSDictionary, expected as NSDictionary)
  }

  private func loadFixture() throws -> [String: Any] {
    #if SWIFT_PACKAGE
      let bundle = Bundle.module
    #else
      let bundle = Bundle(for: DiagnosticsPayloadTests.self)
    #endif
    let url = try XCTUnwrap(bundle.url(forResource: "diagnostics-ios-v1", withExtension: "json"))
    return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
  }
}
