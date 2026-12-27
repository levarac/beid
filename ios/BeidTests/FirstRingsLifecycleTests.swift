// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

@MainActor
final class FirstRingsLifecycleTests: XCTestCase {
  #if DEBUG && targetEnvironment(simulator)
  func testDemoControlElapsedTimeStartsOnceOnFirstDetection() async throws {
    let sensing = makeIsolatedSensingCoordinator(for: self)
    sensing.useDemoEventMode = true
    sensing.demoControlOwnsDemo = true
    sensing.startSensing()
    await sensing.waitForDemoSequenceToFinish()
    defer { _ = sensing.stopSensing() }
    XCTAssertNil(sensing.firstSightingAt)
    XCTAssertTrue(sensing.demoControlHear("demo-device-1", rssi: -55))
    let start = try XCTUnwrap(sensing.firstSightingAt)
    sensing.demoControlAdvanceClock(by: 420)
    XCTAssertTrue(sensing.demoControlHear("demo-device-1", rssi: -55))
    XCTAssertEqual(sensing.firstSightingAt, start)
    XCTAssertGreaterThanOrEqual(sensing.sensingPresentationNow(Date()).timeIntervalSince(start), 420)
  }
  #endif

  func testBackBeforeDoneAndBackgroundFinishWithoutACanvas() async throws {
    let app = try await recording()
    let sensing = app.sensingCoordinator
    let id = try XCTUnwrap(sensing.currentProofID)
    let finish = try XCTUnwrap(sensing.arrival.finishDate)
    app.scanPresented = false
    sensing.checkpointOpenWindowForBackgrounding()
    sensing.finishArrivalIfDue(at: finish.addingTimeInterval(-0.001))
    XCTAssertNil(sensing.firstRingsPicture)
    sensing.finishArrivalIfDue(at: finish)
    let picture = try XCTUnwrap(sensing.firstRingsPicture)
    XCTAssertEqual(app.proofStore.firstRings(for: id)?.data, picture.data)
    XCTAssertFalse(sensing.arrival.isAcknowledged)

    app.scanPresented = true
    sensing.acknowledgeSensingFinish()
    sensing.handleSignalStrength(
      rssi: -50, detectedDisplayId: "demo-device-1", at: finish.addingTimeInterval(1)
    )
    sensing.finishArrivalIfDue(at: .distantFuture)
    XCTAssertEqual(sensing.firstRingsPicture?.data, picture.data)
    app.requestScanClose()
    app.confirmStopSensing()
    XCTAssertEqual(app.sealedSnapshot?.recordID, id)
    XCTAssertEqual(app.sealedSnapshot?.firstRingsPicture?.data, picture.data)
    XCTAssertNil(sensing.firstRingsPicture)
    XCTAssertEqual(app.proofStore.firstRings(for: id)?.data, picture.data)
  }

  func testPartlyDrawnFieldSettlesOnceAndKeepsItsMotionSetting() async throws {
    let app = try await recording()
    let sensing = app.sensingCoordinator
    let start = try XCTUnwrap(sensing.arrival.joinedAt)
    let finish = try XCTUnwrap(sensing.arrival.finishDate)
    let field = sensing.arrivalField
    var expected = field.field(
      for: sensing.arrival, at: start.addingTimeInterval(12), recordIsStored: true, isStill: true
    )
    let end = finish.timeIntervalSince(start)
    expected.advance(to: end, heard: sensing.arrival.devices, settlesAt: end, isStill: true)
    sensing.finishArrivalIfDue(at: finish)
    let picture = try XCTUnwrap(FirstRingsPicture(field: expected))
    XCTAssertEqual(sensing.firstRingsPicture?.data, picture.data)
    _ = sensing.stopSensing()
    XCTAssertFalse(sensing.arrivalField === field)
    XCTAssertNil(sensing.firstRingsPicture)
  }

  func testEarlyStopWithoutACanvasFreezesOnlyTheOpeningSoFar() async throws {
    let app = try await recording()
    let sensing = app.sensingCoordinator
    let id = try XCTUnwrap(sensing.currentProofID)
    XCTAssertFalse(sensing.arrival.isFinished)
    XCTAssertNil(sensing.firstRingsPicture)
    let deviceCount = sensing.arrival.devices.count
    XCTAssertGreaterThan(deviceCount, 0)
    app.requestScanClose()
    app.confirmStopSensing()
    let picture = try XCTUnwrap(app.sealedSnapshot?.firstRingsPicture)
    XCTAssertEqual(picture.rings.count, 1)
    XCTAssertEqual(picture.dots.count, deviceCount)
    XCTAssertEqual(app.sealedSnapshot?.recordID, id)
    XCTAssertEqual(app.proofStore.firstRings(for: id)?.data, picture.data)
    XCTAssertNil(sensing.firstRingsPicture)
    app.doneWithSealedRecord()
    XCTAssertEqual(app.proofStore.firstRings(for: id)?.data, picture.data)
  }

  func testStopNeverOpensAFutureRingOrLosesTheFirstDotOfANewRing() throws {
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    for stop in [0.0, 9.999, 10, 19.999, 20] {
      var arrival = SensingArrival()
      arrival.join(at: start)
      arrival.hear("new", at: start.addingTimeInterval(stop))
      var field = SensingGravityField()
      field.advance(to: stop, heard: arrival.devices, settlesAt: 30, isStill: false)
      field.settleForStop(at: stop, finish: 30, heard: arrival.devices, isStill: false)
      let picture = try XCTUnwrap(FirstRingsPicture(field: field))
      XCTAssertEqual(picture.rings.count, Int(stop / 10) + 1)
      XCTAssertEqual(picture.dots.map(\.ring), [Int(stop / 10)])
    }
  }

  func testDrawingIdentityStaysLocalToOneOpening() async throws {
    let app = try await recording()
    let sensing = app.sensingCoordinator
    let first = sensing.arrival.devices.map(\.id)
    let start = try XCTUnwrap(sensing.arrival.joinedAt)
    let ordinals = first.indices.map { String($0) }
    XCTAssertEqual(first, ordinals, "Only local ordinals may reach the opening")
    sensing.handleSignalStrength(rssi: -50, detectedDisplayId: "demo-device-1", at: start.addingTimeInterval(3))
    XCTAssertEqual(sensing.arrival.devices.map(\.id), first)
    XCTAssertNotNil(sensing.arrival.devices.first?.visits[0]?.stayedAt)

    func angles() -> [Double] {
      var field = SensingGravityField()
      field.advance(to: 4, heard: sensing.arrival.devices, settlesAt: nil, isStill: true)
      let ids = field.dots.map(\.id) + field.drifters.map(\.id)
      XCTAssertEqual(ids.sorted(), ordinals.sorted(), "Do not publish a device ID or a random alias")
      return field.dots.map(\.angle) + field.drifters.map(\.angle)
    }
    let before = angles()
    XCTAssertEqual(before.count, first.count)
    XCTAssertEqual(angles(), before)
    _ = sensing.stopSensing()
    sensing.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await sensing.waitForDemoSequenceToFinish()
    let next = try XCTUnwrap(sensing.arrival.joinedAt)
    sensing.handleSignalStrength(rssi: -50, detectedDisplayId: "demo-device-1", at: next.addingTimeInterval(3))
    XCTAssertEqual(sensing.arrival.devices.count, first.count)
    XCTAssertEqual(sensing.arrival.devices.map(\.id), ordinals)
    XCTAssertNotEqual(angles(), before)
    _ = sensing.stopSensing()
  }

  func testFailedRecordWriteLeavesNoPicture() async throws {
    let app = try await recording(writeData: { _, _ in throw CocoaError(.fileWriteOutOfSpace) })
    let sensing = app.sensingCoordinator
    let id = try XCTUnwrap(sensing.currentProofID)
    sensing.finishArrivalIfDue(at: .distantFuture)
    XCTAssertFalse(sensing.arrival.isFinished)
    XCTAssertNil(sensing.firstRingsPicture)
    _ = sensing.stopSensing()
    XCTAssertNil(app.proofStore.firstRings(for: id))
  }

  private func recording(
    writeData: @escaping (Data, URL) throws -> Void = { try $0.write(to: $1, options: .atomic) }
  ) async throws -> AppCoordinator {
    let name = "first-rings-\(UUID())"
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(name, isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    addTeardownBlock {
      try? FileManager.default.removeItem(at: directory)
      UserDefaults.standard.removePersistentDomain(forName: name)
    }
    func file(_ name: String) -> URL { directory.appendingPathComponent(name) }
    let store = ProofStore(fileURL: file("proofs.json"), writeData: writeData)
    let sensing = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: file("windows.json")),
      selfProofStore: SelfProofStore(fileURL: file("signatures.json")),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: file("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: file("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: file("aggregates.json")),
      unsentWindowLedgerFileURL: file("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography(),
      eventJoinControl: RecordingEventJoinControl(),
      proofStore: store
    )
    let app = AppCoordinator(
      proofStore: store, sensingCoordinator: sensing, registryClient: nil,
      userDefaults: try XCTUnwrap(UserDefaults(suiteName: name))
    )
    app.scanPresented = true
    sensing.runDemoSequence(demoEvent: .demoSample, stepDelayNanos: 0)
    await sensing.waitForDemoSequenceToFinish()
    return app
  }
}
