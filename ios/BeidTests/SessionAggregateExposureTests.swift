// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

/// beid#142 — `SensingCoordinator.sessionAggregate` is the full shared
/// `BeidSharedKit.aggregation.SessionAggregate` published alongside
/// `devicesVerified`, so `RecordingView`'s window-buildup line can read
/// `mutualDeviceCount`/`windowCount`/`windowAt(index:)` straight off
/// shared's own type instead of a second native re-projection (beid#222
/// removed the corresponding mutual-confirmations line from `RecordingView`
/// itself, but `mutualDeviceCount`/`mutualObservationCount` stay covered
/// here at the coordinator level). `DeviceCountTests` covers
/// `devicesVerified` itself in depth; this file covers the additional
/// fields this property surfaces.
@MainActor
final class SessionAggregateExposureTests: XCTestCase {
  func testSilentDeviceExpiresButEarlierWindowObservationsRemain() {
    let coordinator = makeCoordinator()
    var now = Date(timeIntervalSince1970: 1_800_000_000)
    let clock = { now }
    let id = DetectionFixture.displayId(device: 0)
    coordinator.startSensing(eventCode: "TEST-EXPIRY")
    XCTAssertNil(coordinator.recentlyDetectedDeviceCount(at: clock()))
    coordinator.handleDetection(enin: 6_000_000, rpid: "peer", detectedDisplayId: id, observedAt: clock())
    now += 299
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
    XCTAssertEqual(coordinator.recentlyDetectedDeviceCount(at: clock()), 1)
    now += 1
    XCTAssertTrue(coordinator.currentlyDetectedDisplayIDs(at: clock()).isEmpty)
    XCTAssertEqual(coordinator.recentlyDetectedDeviceCount(at: clock()), 0)
    XCTAssertEqual(coordinator.devicesVerified, 1)
    XCTAssertEqual(coordinator.sessionAggregate?.deviceCount, 1)
    XCTAssertEqual(coordinator.sessionAggregate?.windowCount, 1)
    XCTAssertEqual(coordinator.sessionAggregate?.windowAt(index: 0)?.windowIndex, 6_000_000)
    XCTAssertEqual(coordinator.sessionAggregate?.windowAt(index: 0)?.peerCount, 1)
    XCTAssertEqual(coordinator.sessionAggregate?.windowAt(index: 0)?.observationCount, 1)
    coordinator.handleDetection(enin: 6_000_000, rpid: "peer", detectedDisplayId: id, observedAt: clock())
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
  }

  func testSignalUpdatesRefreshOnlyTheirDeviceAndOldUpdatesCannotRewindExpiry() {
    let coordinator = makeCoordinator()
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    let first = DetectionFixture.displayId(device: 0)
    let second = DetectionFixture.displayId(device: 1)
    coordinator.startSensing(eventCode: "TEST-SIGNAL-EXPIRY")
    coordinator.handleDetection(enin: 6_000_000, rpid: "first", detectedDisplayId: first, observedAt: start)
    coordinator.handleDetection(enin: 6_000_000, rpid: "second", detectedDisplayId: second, observedAt: start)
    coordinator.handleSignalStrength(rssi: -60, detectedDisplayId: first, at: start + 20)
    coordinator.handleSignalStrength(rssi: -60, detectedDisplayId: first, at: start + 1)
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: start + 300), [first])
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: start + 319), [first])
    XCTAssertTrue(coordinator.currentlyDetectedDisplayIDs(at: start + 320).isEmpty)
    XCTAssertEqual(coordinator.sessionAggregate?.deviceCount, 2)
    coordinator.reset()
    XCTAssertTrue(coordinator.currentlyDetectedDisplayIDs(at: start + 20).isEmpty)
    XCTAssertNil(coordinator.recentlyDetectedDeviceCount(at: start + 20))
  }

  func testHeardDeviceWithUnusableRSSIStillRefreshesItsDisplayLifetime() {
    let coordinator = makeCoordinator()
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    let id = DetectionFixture.displayId(device: 0)
    coordinator.startSensing(eventCode: "TEST-UNMEASURED-EXPIRY")
    coordinator.handleDetection(enin: 6_000_000, rpid: "peer", detectedDisplayId: id, observedAt: start)
    coordinator.handleSignalStrength(rssi: 0, detectedDisplayId: id, at: start + 29)
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: start + 328), [id])
    XCTAssertTrue(coordinator.currentlyDetectedDisplayIDs(at: start + 329).isEmpty)
    XCTAssertEqual(coordinator.sessionAggregate?.windowAt(index: 0)?.peerCount, 1)
  }

  func testSilentDeviceDimsAtThirtySecondsAndReappearsBright() {
    let coordinator = makeCoordinator()
    // Start just before a window boundary: it must not expire the node.
    var now = Date(timeIntervalSince1970: 1_800_000_299)
    let clock = { now }
    let id = DetectionFixture.displayId(device: 0)
    coordinator.startSensing(eventCode: "TEST-DIMMING")
    coordinator.handleDetection(enin: 6_000_000, rpid: "peer", detectedDisplayId: id, observedAt: clock())
    now += 29.999
    XCTAssertFalse(coordinator.isDetectedDeviceDimmed(id, at: clock()))
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
    now += 0.001
    XCTAssertTrue(coordinator.isDetectedDeviceDimmed(id, at: clock()))
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
    now += 269.999
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
    now += 0.001
    XCTAssertTrue(coordinator.currentlyDetectedDisplayIDs(at: clock()).isEmpty)
    coordinator.handleSignalStrength(rssi: -60, detectedDisplayId: id, at: clock())
    XCTAssertEqual(coordinator.currentlyDetectedDisplayIDs(at: clock()), [id])
    XCTAssertFalse(coordinator.isDetectedDeviceDimmed(id, at: clock()))
    now += 30
    XCTAssertTrue(coordinator.isDetectedDeviceDimmed(id, at: clock()))
    coordinator.handleDetection(enin: 6_000_002, rpid: "peer", detectedDisplayId: id, observedAt: clock())
    XCTAssertFalse(coordinator.isDetectedDeviceDimmed(id, at: clock()))
    XCTAssertEqual(coordinator.devicesVerified, 1)
  }

  private func makeCoordinator() -> SensingCoordinator {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("session-aggregate-test-\(UUID().uuidString)", isDirectory: true)
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    } catch {
      preconditionFailure("Unable to create test directory: \(error)")
    }
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    let coordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(
        fileURL: directory.appendingPathComponent("window-reports.json")
      ),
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
      sensingCryptography: DeterministicSensingCryptography()
    )
    coordinator.useDemoEventMode = false
    return coordinator
  }

  func testSessionAggregateIsNilBeforeAnyObservation() {
    let coordinator = makeCoordinator()

    XCTAssertNil(coordinator.sessionAggregate)
  }

  func testSessionAggregateDeviceCountMatchesDevicesVerified() {
    let coordinator = makeCoordinator()
    coordinator.startSensing(eventCode: "TEST-SESSION-AGGREGATE-DEVICE-COUNT")

    for device in 0..<3 {
      coordinator.handleDetection(
        enin: 1,
        rpid: DetectionFixture.rotatingRpid(device: device, enin: 1),
        detectedDisplayId: DetectionFixture.displayId(device: device)
      )
    }

    XCTAssertEqual(Int(coordinator.sessionAggregate?.deviceCount ?? -1), coordinator.devicesVerified)
    XCTAssertEqual(coordinator.devicesVerified, 3)
  }

  /// #109's own documented limitation, restated as a coordinator-level
  /// guarantee: no real caller can set `mutual: true` today, so the mutual
  /// scope stays an honest `0` however many devices are observed. This is
  /// the field `RecordingView`'s mutual-confirmations line reads (DECISIONS
  /// 2026-08-09 "相互観測数は端末上では 0 のまま正直に表示する").
  func testSessionAggregateMutualCountsStayZeroRegardlessOfDeviceCount() {
    let coordinator = makeCoordinator()
    coordinator.startSensing(eventCode: "TEST-SESSION-AGGREGATE-MUTUAL-ZERO")

    for device in 0..<5 {
      coordinator.handleDetection(
        enin: 1,
        rpid: DetectionFixture.rotatingRpid(device: device, enin: 1),
        detectedDisplayId: DetectionFixture.displayId(device: device)
      )
    }

    XCTAssertEqual(Int(coordinator.sessionAggregate?.mutualDeviceCount ?? -1), 0)
    XCTAssertEqual(Int(coordinator.sessionAggregate?.mutualObservationCount ?? -1), 0)
  }

  /// The window series backs #142's buildup indicator: one distinct ENIN
  /// window observed produces exactly one `WindowAggregate` row, sparse (no
  /// zero-filling) per shared's own sparse-series contract.
  func testSessionAggregateWindowSeriesReflectsDistinctWindowsObserved() {
    let coordinator = makeCoordinator()
    coordinator.startSensing(eventCode: "TEST-SESSION-AGGREGATE-WINDOWS")

    for enin in 1...3 {
      coordinator.handleDetection(
        enin: enin,
        rpid: DetectionFixture.rotatingRpid(device: 0, enin: enin),
        detectedDisplayId: DetectionFixture.displayId(device: 0)
      )
    }

    let aggregate = coordinator.sessionAggregate
    XCTAssertEqual(Int(aggregate?.windowCount ?? -1), 3)
    XCTAssertEqual(aggregate?.windowAt(index: 0)?.windowIndex, 1)
    XCTAssertEqual(aggregate?.windowAt(index: 2)?.windowIndex, 3)
  }

  func testOneLiveDeviceReachesPastAndCurrentBarsBeforeSealing() throws {
    let coordinator = makeCoordinator()
    coordinator.startSensing(eventCode: "TEST-LIVE-BARS")
    let id = DetectionFixture.displayId(device: 0)
    for enin in 6_000_000...6_000_002 {
      let now = Date(timeIntervalSince1970: TimeInterval(enin * 300 + 17))
      coordinator.handleDetection(
        enin: enin, rpid: DetectionFixture.rotatingRpid(device: 0, enin: enin),
        detectedDisplayId: id, observedAt: now
      )
      let aggregate = try XCTUnwrap(coordinator.sessionAggregate)
      XCTAssertEqual(aggregate.deviceCount, 1)
      XCTAssertEqual(aggregate.windowCount, Int32(enin - 6_000_000 + 1))
      for index in 0..<aggregate.windowCount {
        let window = try XCTUnwrap(aggregate.windowAt(index: index))
        XCTAssertEqual(Int64(window.windowIndex), 6_000_000 + Int64(index))
        XCTAssertEqual(window.peerCount, 1)
      }
    }
    let now = Date(timeIntervalSince1970: 1_800_000_617)
    let bars = SensingWindowBars(aggregate: coordinator.sessionAggregate, now: now)
    XCTAssertEqual(bars.slotPeerCounts, [nil, nil, nil, 1, 1, 1])
    let next = SensingWindowBars(aggregate: coordinator.sessionAggregate, now: now + 300)
    XCTAssertEqual(next.slotPeerCounts, [nil, nil, 1, 1, 1, nil])
  }

  func testFirstLiveObservationSuppliesWindowAndDisplayOnlySensingData() {
    let coordinator = makeCoordinator()
    let observedAt = Date(timeIntervalSince1970: 1_800_000_000)
    coordinator.startSensing(eventCode: "TEST-LIVE-WINDOW")

    XCTAssertNil(coordinator.firstSightingAt)
    XCTAssertTrue(coordinator.detectedDisplayIDs.isEmpty)
    coordinator.handleDetection(
      enin: 6_000_000,
      rpid: DetectionFixture.rotatingRpid(device: 0, enin: 6_000_000),
      detectedDisplayId: DetectionFixture.displayId(device: 0),
      observedAt: observedAt
    )

    // The first window is still open; shared already exposes its observed row.
    XCTAssertEqual(Int(coordinator.sessionAggregate?.windowCount ?? -1), 1)
    XCTAssertEqual(coordinator.firstSightingAt, observedAt)
    XCTAssertEqual(coordinator.detectedDisplayIDs, Set([DetectionFixture.displayId(device: 0)]))

    coordinator.reset()
    XCTAssertNil(coordinator.firstSightingAt)
    XCTAssertTrue(coordinator.detectedDisplayIDs.isEmpty)
    XCTAssertNil(coordinator.sessionAggregate)
  }

  func testSessionAggregateResetsToNilOnSessionReset() {
    let coordinator = makeCoordinator()
    coordinator.startSensing(eventCode: "TEST-SESSION-AGGREGATE-RESET")
    coordinator.handleDetection(
      enin: 1,
      rpid: DetectionFixture.rotatingRpid(device: 0, enin: 1),
      detectedDisplayId: DetectionFixture.displayId(device: 0)
    )
    XCTAssertNotNil(coordinator.sessionAggregate)

    coordinator.reset()

    XCTAssertNil(coordinator.sessionAggregate)
  }

  /// Demo mode (`observeOneDemoDevice`, beid#162) drives the same
  /// `recordDeviceIdentity` path as real detections, so it must publish
  /// `sessionAggregate` too — this is what lets `RecordingView`'s new lines
  /// render real (if fabricated) values on the Simulator, the only place
  /// this UI is reachable without a physical device (no BLE radio).
  func testDemoModeAlsoPublishesSessionAggregate() async {
    let coordinator = makeCoordinator()
    coordinator.useDemoEventMode = true

    coordinator.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await coordinator.waitForDemoSequenceToFinish()

    XCTAssertEqual(Int(coordinator.sessionAggregate?.deviceCount ?? -1), coordinator.devicesVerified)
    XCTAssertGreaterThan(coordinator.devicesVerified, 0)
  }
}
