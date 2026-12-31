// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import XCTest
@testable import Beid

final class SensingArrivalTests: XCTestCase {
  private let start = Date(timeIntervalSince1970: 1_800_000_000)
  private func at(_ seconds: TimeInterval) -> Date { start.addingTimeInterval(seconds) }

  func testAnEarlyRecordFinishesThirtySecondsAfterJoining() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    XCTAssertEqual(arrival.stage(at: at(3), recordIsStored: false), .looking)
    arrival.createRecord(at: at(4))
    XCTAssertEqual(arrival.stage(at: at(4), recordIsStored: true), .recordCreated)

    arrival.finishIfDue(at: at(29.9), recordIsStored: true)
    XCTAssertFalse(arrival.isFinished)
    arrival.finishIfDue(at: at(30), recordIsStored: true)
    XCTAssertEqual(arrival.stage(at: at(30), recordIsStored: true), .finished)
  }

  func testARecordThatWasNotStoredIsNotAnEmptyRoom() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    arrival.createRecord(at: at(4))
    XCTAssertEqual(arrival.stage(at: at(61), recordIsStored: false), .looking)
  }

  func testALateRecordStaysOnScreenForEightSeconds() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    arrival.createRecord(at: at(74))
    arrival.finishIfDue(at: at(81.9), recordIsStored: true)
    XCTAssertFalse(arrival.isFinished)
    arrival.finishIfDue(at: at(82), recordIsStored: true)
    XCTAssertTrue(arrival.isFinished)
  }

  func testWithoutARecordItSaysSoAfterAMinuteAndNeverFinishes() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    XCTAssertEqual(arrival.stage(at: at(59.9), recordIsStored: false), .looking)
    XCTAssertEqual(arrival.stage(at: at(60), recordIsStored: false), .nobodyYet)
    arrival.finishIfDue(at: at(3_600), recordIsStored: false)
    XCTAssertEqual(arrival.stage(at: at(3_600), recordIsStored: false), .nobodyYet)
  }

  func testARecordThatWasNotStoredDoesNotFinish() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    arrival.createRecord(at: at(4))
    arrival.finishIfDue(at: at(40), recordIsStored: false)
    XCTAssertFalse(arrival.isFinished)
    XCTAssertEqual(arrival.stage(at: at(40), recordIsStored: false), .looking)
    arrival.finishIfDue(at: at(41), recordIsStored: true)
    XCTAssertTrue(arrival.isFinished)
  }

  func testDoneCountsOnlyAfterTheFinish() {
    var arrival = SensingArrival()
    arrival.join(at: at(0))
    arrival.createRecord(at: at(1))
    arrival.acknowledge()
    XCTAssertFalse(arrival.isAcknowledged)
    arrival.finishIfDue(at: at(30), recordIsStored: true)
    arrival.acknowledge()
    XCTAssertTrue(arrival.isAcknowledged)
    XCTAssertEqual(arrival.stage(at: at(5), recordIsStored: true), .finished, "a clock that moves back reopens nothing")
  }

  func testOnlyTheMomentOfTheRecordGivesATouch() {
    XCTAssertTrue(SensingArrivalView.marksRecord(from: .looking, to: .recordCreated))
    XCTAssertTrue(SensingArrivalView.marksRecord(from: .nobodyYet, to: .recordCreated))
    XCTAssertFalse(SensingArrivalView.marksRecord(from: .recordCreated, to: .finished))
    XCTAssertFalse(SensingArrivalView.marksRecord(from: .looking, to: .nobodyYet))
  }

  func testTheFinishKeepsTheAppOpenAndClaimsNoResult() {
    let copy = SensingArrivalCopy(stage: .finished)
    XCTAssertEqual(String(localized: copy.title), "Record saved")
    XCTAssertEqual(
      String(localized: copy.body),
      "You don't need to watch the screen. Keep beid open to keep adding nearby devices."
    )
  }
}

@MainActor
final class SensingArrivalSessionTests: XCTestCase {
  private var store: ProofStore!

  /// Permissions and the registry read can take longer than the opening. The
  /// time spent on them must not count.
  func testTheOpeningStartsWhenTheJoinIsAdmitted() throws {
    let sensing = makeSensing()
    sensing.startSensing(eventCode: "ARRIVAL")
    XCTAssertNil(sensing.arrival.joinedAt)
    XCTAssertFalse(sensing.showsArrival, "nothing is being looked for before the join is admitted")

    let admittedAt = Date()
    try admit(sensing)
    XCTAssertGreaterThanOrEqual(try XCTUnwrap(sensing.arrival.joinedAt), admittedAt)
    XCTAssertTrue(sensing.showsArrival)
  }

  func testTheOpeningFinishesWhileSensingGoesOn() throws {
    let sensing = makeSensing()
    try join(sensing, "ARRIVAL")
    XCTAssertTrue(sensing.showsArrival)
    sensing.finishArrivalIfDue(at: .distantFuture)
    XCTAssertFalse(sensing.arrival.isFinished, "no Record, no finish")

    hearDevice(sensing)
    XCTAssertTrue(sensing.currentRecordIsStored)
    XCTAssertFalse(sensing.arrival.isFinished)
    sensing.finishArrivalIfDue(at: .distantFuture)
    XCTAssertTrue(sensing.arrival.isFinished)
    XCTAssertTrue(sensing.showsArrival)
    assertRecording(sensing)

    sensing.acknowledgeSensingFinish()
    XCTAssertFalse(sensing.showsArrival)
    assertRecording(sensing)

    _ = sensing.stopSensing()
    XCTAssertEqual(sensing.arrival, SensingArrival())
  }

  func testADeviceHeardAfterDoneIsAddedToTheSameRecord() throws {
    let sensing = makeSensing()
    try join(sensing, "ARRIVAL")
    hearDevice(sensing)
    sensing.finishArrivalIfDue(at: .distantFuture)
    sensing.acknowledgeSensingFinish()
    let recordID = try XCTUnwrap(store.proofs.first?.id)

    hearDevice(sensing, device: 1)
    XCTAssertEqual(sensing.devicesVerified, 2)
    assertRecording(sensing)
    _ = sensing.stopSensing()
    XCTAssertEqual(store.proofs.map(\.id), [recordID])
    XCTAssertEqual(store.proofs.first?.peersVerified, 2)
  }

  func testARecordThatCouldNotBeSavedNeverFinishes() throws {
    let sensing = makeSensing(writeData: { _, _ in throw CocoaError(.fileWriteOutOfSpace) })
    try join(sensing, "ARRIVAL")
    hearDevice(sensing)
    assertRecording(sensing)
    sensing.finishArrivalIfDue(at: .distantFuture)
    XCTAssertFalse(sensing.arrival.isFinished)
  }

  func testTheNextSessionHasItsOwnOpening() throws {
    let sensing = makeSensing()
    try join(sensing, "ARRIVAL")
    hearDevice(sensing)
    sensing.finishArrivalIfDue(at: .distantFuture)
    sensing.acknowledgeSensingFinish()
    _ = sensing.stopSensing()

    try join(sensing, "ARRIVAL-2")
    XCTAssertTrue(sensing.showsArrival)
    XCTAssertFalse(sensing.arrival.isFinished)
    XCTAssertNil(sensing.arrival.recordCreatedAt)
  }

  private func join(_ sensing: SensingCoordinator, _ eventCode: String) throws {
    sensing.startSensing(eventCode: eventCode)
    try admit(sensing)
  }

  /// Hands the coordinator the answer it gets after the permissions and the
  /// registry read. A Swift test cannot build the operator-lookup resolution,
  /// so the context comes from a nearby candidate (see `ParticipantRelayTests`).
  private func admit(_ sensing: SensingCoordinator) throws {
    typealias Discovery = ExportedKotlinPackages.org.levarac.parallax.discovery
    let now = Int64(Date().timeIntervalSince1970)
    let hashHex = "6c86c6aac5fb24bc"
    let eventIdHex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    let store = Discovery.createNearbyEventDiscoveryStore()
    _ = Discovery.recordNearbyEventRadioSelfVerifiedEnvelopeFromHex(
      store: store, peripheralId: "peripheral-a", eventDisplayName: "Community night",
      eventCodeHashHex: hashHex, rawContainerHex: "0300000411223344",
      relayHopCount: 0, relayExpiresAtEnin: 10, eninSeconds: 300,
      agreesWithRegistry: false, additionalNamesOmitted: false, additionalEventsOmitted: false,
      observedAtEpochMillis: now * 1_000)
    let attempt = try XCTUnwrap(Discovery.beginNearbyEventRegistryResolutionFromHex(
      store: store, eventCodeHashHex: hashHex))
    let candidates = Discovery.completeNearbyEventRegistryResolutionFromHex(
      store: store, attempt: attempt, result: .VERIFIED, resolvedEventIdHex: eventIdHex,
      verifiedDefinitionJoinMode: .OPEN, verifiedDefinitionEventIdHex: eventIdHex,
      verifiedDefinitionEventCodeHashHex: hashHex, envelopeAgreesWithRegistry: true,
      verifiedDefinitionHashHex: String(repeating: "b", count: 64),
      registryBlockHashHex: String(repeating: "c", count: 64),
      verifiedDefinitionValidFromEpochSeconds: now - 600,
      verifiedDefinitionValidUntilEpochSeconds: now + 3_600
    ).snapshot
    let context = try XCTUnwrap(Discovery.RegistryVerifiedJoinContext.Companion.shared.fromNearbyCandidate(
      candidates: candidates, eventCodeHashHex: hashHex, nowEpochSeconds: now))
    sensing.applyJoinGateDecision(.admit(context))
  }

  private func hearDevice(_ sensing: SensingCoordinator, device: Int = 0) {
    sensing.handleDetection(
      enin: 1, rpid: "peer-\(device)", detectedDisplayId: DetectionFixture.displayId(device: device))
  }

  private func assertRecording(_ sensing: SensingCoordinator, line: UInt = #line) {
    guard case .recording = sensing.phase else {
      return XCTFail("expected recording, got \(sensing.phase)", line: line)
    }
  }

  private func makeSensing(
    writeData: @escaping (Data, URL) throws -> Void = { try $0.write(to: $1, options: .atomic) }
  ) -> SensingCoordinator {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("sensing-arrival-\(UUID().uuidString)", isDirectory: true)
    XCTAssertNoThrow(try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true))
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    func file(_ name: String) -> URL { directory.appendingPathComponent(name) }
    let store = ProofStore(fileURL: file("proofs.json"), writeData: writeData)
    self.store = store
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
    sensing.onProofCollected = { store.add($0) }
    sensing.onPeersVerifiedChanged = { store.updatePeersVerified(for: $0, to: $1) }
    sensing.useDemoEventMode = false
    return sensing
  }
}
