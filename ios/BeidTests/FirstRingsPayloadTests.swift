// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import BeidSharedKit
import Combine
import Foundation
import UIKit
import XCTest
import os
@testable import Beid

@MainActor
final class FirstRingsPayloadTests: XCTestCase {
  private typealias Sample = ReportSubmissionGoldenScenario

  func testPictureLeavesSigningAndOperatorBodyByteIdentical() async throws {
    let plain = try fixture(picture: nil)
    let illustrated = try fixture(picture: picture())
    let plainWindow = try legacyWindowMessage(plain)
    XCTAssertFalse(plainWindow.isEmpty)
    XCTAssertEqual(try legacyWindowMessage(illustrated), plainWindow)
    let plainMessage = try recoveredSigningMessage(plain)
    let illustratedMessage = try recoveredSigningMessage(illustrated)
    XCTAssertEqual(plainMessage.count, 135)
    XCTAssertEqual(illustratedMessage, plainMessage)

    // Each run uses a fresh queue and a loopback-only test operator. The
    // production runtime must sign once and reach the operator exactly once.
    let before = try await Sample.run(in: plain.directory)
    let after = try await Sample.run(in: illustrated.directory)
    Sample.assertMatchesGolden(before)
    for (name, first, second) in [
      ("signing input", before.signatureInputHex, after.signatureInputHex),
      ("signed observation", before.signedObservationHex, after.signedObservationHex),
      ("POST body", before.postBodyHex, after.postBodyHex)
    ] {
      let bytes = try XCTUnwrap(goldenData(fromHex: first))
      XCTAssertFalse(bytes.isEmpty, name)
      XCTAssertEqual(try XCTUnwrap(goldenData(fromHex: second)), bytes, name)
    }
    try assertFixture(plain)
    try assertFixture(illustrated)
  }

  func testPictureLeavesSupportExportAndSharedTextByteIdentical() throws {
    let plain = try fixture(picture: nil)
    let illustrated = try fixture(picture: picture())
    let before = try supportBytes(plain)
    let after = try supportBytes(illustrated)
    XCTAssertEqual(after.export, before.export)
    XCTAssertEqual(after.share, before.share)
    try assertFixture(plain)
    try assertFixture(illustrated)
  }

  private struct Fixture {
    let directory: URL
    let proof: Proof
    let picture: FirstRingsPicture?
    let parentBytes: Data
    var parentURL: URL { directory.appendingPathComponent("proofs.json") }
    var linksURL: URL { directory.appendingPathComponent("report-proof-links.json") }
  }

  private func picture() throws -> FirstRingsPicture {
    let start = Sample.createdAt
    var arrival = SensingArrival()
    arrival.join(at: start)
    arrival.hear("private-device", at: start)
    arrival.hear("private-device", at: start.addingTimeInterval(3))
    var field = SensingGravityField()
    field.advance(to: 30, heard: arrival.devices, settlesAt: 30, isStill: true)
    let picture = try XCTUnwrap(FirstRingsPicture(field: field))
    XCTAssertFalse(picture.dots.isEmpty)
    return picture
  }

  private func fixture(picture: FirstRingsPicture?) throws -> Fixture {
    let directory = try makeReportProofLinkTestDirectory(for: self, named: "first-rings-payload")
    let proof = Proof(
      id: try XCTUnwrap(UUID(uuidString: "70100000-0000-4000-8000-0000000000f1")),
      eventName: "Sample", date: Sample.createdAt, peersVerified: Sample.peerRpids.count,
      eventCode: Sample.eventCode
    )
    let parentURL = directory.appendingPathComponent("proofs.json")
    let store = ProofStore(fileURL: parentURL)
    XCTAssertTrue(store.add(proof))
    let fixture = Fixture(
      directory: directory, proof: proof, picture: picture, parentBytes: try Data(contentsOf: parentURL)
    )
    try ReportProofLinkStore(fileURL: fixture.linksURL).add(windowId: Sample.captureId, proofId: proof.id)
    XCTAssertNil(store.firstRings(for: proof.id))
    if let picture { XCTAssertTrue(store.saveFirstRings(picture, for: proof.id)) }
    try assertFixture(fixture)
    return fixture
  }

  private func assertFixture(_ fixture: Fixture) throws {
    let reopened = ProofStore(fileURL: fixture.parentURL)
    XCTAssertEqual(reopened.proof(withId: fixture.proof.id), fixture.proof)
    XCTAssertEqual(reopened.firstRings(for: fixture.proof.id)?.data, fixture.picture?.data)
    XCTAssertEqual(try Data(contentsOf: fixture.parentURL), fixture.parentBytes)
    let links = ReportProofLinkStore(fileURL: fixture.linksURL)
    XCTAssertEqual(try links.proofId(forWindowId: Sample.captureId).get(), fixture.proof.id)
  }

  private func legacyWindowMessage(_ fixture: Fixture) throws -> Data {
    let linked = try ReportProofLinkStore(fileURL: fixture.linksURL).proofId(forWindowId: Sample.captureId).get()
    let parent = ProofStore(fileURL: fixture.parentURL)
    let proof = try XCTUnwrap(parent.proof(withId: try XCTUnwrap(linked)))
    return SensingCoordinator.windowReportPayload(
      eventCode: try XCTUnwrap(proof.eventCode), enin: Sample.enin,
      peerRpids: Set(Sample.peerRpids), commit: Sample.participantCommitment
    )
  }

  /// Recover a fixed checkpoint with the real parent store. Compare the
  /// message at the signer boundary, before the new record UUID and signedAt.
  private func recoveredSigningMessage(_ fixture: Fixture) throws -> Data {
    func file(_ name: String) -> URL { fixture.directory.appendingPathComponent(name) }
    let proof = fixture.proof
    let event = try XCTUnwrap(proof.eventCode)
    let synthetic = TestSensingCryptography()
    let signer = DeterministicSensingCryptography(
      eventSigningPublicKey: synthetic.eventSigningPublicKey(eventCode: event),
      ownerPublicKey: try synthetic.ownerPublicKey()
    )
    let checkpoint = SelfProofCheckpointStore(fileURL: file("checkpoint.json"))
    let index = UInt64(Sample.enin)
    checkpoint.save(SelfProofCheckpoint(
      proofId: proof.id, eventCode: event, eninStart: index, eninEnd: index,
      eventSigningPublicKey: signer.eventSigningPublicKeyResult
    ))
    let seals = SelfProofStore(fileURL: file("signatures.json"))
    let parent = ProofStore(fileURL: fixture.parentURL)
    let coordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: file("windows.json")),
      selfProofStore: seals, selfProofCheckpointStore: checkpoint,
      bindingRecordStore: BindingRecordStore(fileURL: file("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: file("aggregates.json")),
      unsentWindowLedgerFileURL: file("ledger.snapshot"), sensingCryptography: signer,
      reportProofLinkStore: ReportProofLinkStore(fileURL: fixture.linksURL),
      eventJoinControl: RecordingEventJoinControl(), proofStore: parent
    )
    defer { withExtendedLifetime(coordinator) {} }
    XCTAssertEqual(parent.firstRings(for: proof.id)?.data, fixture.picture?.data)
    let seal = try XCTUnwrap(seals.durableRecord(forProofId: proof.id))
    let calls = signer.calls.filter { if case .signSelfProof = $0 { return true }; return false }
    XCTAssertEqual(calls.count, 1)
    guard case let .signSelfProof(hash, publicKey, start, end) = try XCTUnwrap(calls.first) else {
      throw CocoaError(.coderInvalidValue)
    }
    XCTAssertEqual(hash, EventIdHash.compute(eventCode: event))
    XCTAssertEqual(start, index)
    XCTAssertEqual(end, index)
    let owner = try XCTUnwrap(goldenData(fromHex: seal.ownerPublicKeyHex))
    let message = try XCTUnwrap(BarnardCoreSigning.buildSelfProofMessage(
      eventIdHash: Array(hash), eventSigningPublicKey: Array(publicKey),
      eninStart: start, eninEnd: end, ownerPublicKey: Array(owner)
    ))
    return Data(message)
  }

  /// Account shares a support history. Its inputs are UI transitions only.
  private func supportBytes(_ fixture: Fixture) throws -> (export: Data, share: Data) {
    let proof = try XCTUnwrap(ProofStore(fileURL: fixture.parentURL).proof(withId: fixture.proof.id))
    let phases = PassthroughSubject<ScanPhase, Never>()
    let diagnostics = SupportDiagnostics(
      phases: phases.eraseToAnyPublisher(),
      refusalReasons: Empty<String?, Never>().eraseToAnyPublisher(),
      ownerKeyFailures: Empty<OwnerKeyOperationFailure?, Never>().eraseToAnyPublisher(),
      clock: { 7_234_567 }
    )
    let event = EventSession(
      id: try XCTUnwrap(proof.eventCode), name: proof.eventName, venue: nil,
      canonicalEventIdHex: Sample.eventIdHex, sessionID: proof.id
    )
    phases.send(.sensing)
    phases.send(.recording(event: event, peersVerified: proof.peersVerified))
    let text = diagnostics.exportJson()
    let exported = Data(text.utf8)
    let json = try XCTUnwrap(JSONSerialization.jsonObject(with: exported) as? [String: Any])
    let entries = try XCTUnwrap(json["entries"] as? [[String: Any]])
    XCTAssertEqual(entries.compactMap { $0["state"] as? String }, ["SENSING", "RECORDING"])

    let item = SupportShareItem(text: text)
    let controller = UIActivityViewController(activityItems: [item], applicationActivities: nil)
    phases.send(.idle)
    XCTAssertNotEqual(diagnostics.exportJson(), text)
    let shared = try XCTUnwrap(item.activityViewController(controller, itemForActivityType: nil) as? String)
    let placeholder = try XCTUnwrap(item.activityViewControllerPlaceholderItem(controller) as? String)
    XCTAssertEqual(Data(shared.utf8), exported)
    XCTAssertEqual(Data(placeholder.utf8), exported)
    return (exported, Data(shared.utf8))
  }
}

extension FirstRingsPayloadTests {
  private enum PictureStorage { case absent, saved, blocked }

  func testOpeningPicturePreservesObservationsAcrossThirtySeconds() async throws {
    let before = (1...25).map { "01" + String(format: "%032x", $0) }
    let after = (26...50).map { "01" + String(format: "%032x", $0) }
    let baseline = try await observe(before, after, storage: .absent)
    XCTAssertEqual(baseline.count, 2)
    for storage in [PictureStorage.saved, .blocked] {
      let observed = try await observe(before, after, storage: storage)
      XCTAssertEqual(observed, baseline, "\(storage)")
    }
  }

  private func observe(_ before: [String], _ after: [String], storage: PictureStorage) async throws -> [Data] {
    let directory = try makeReportProofLinkTestDirectory(for: self, named: "opening-observations")
    func file(_ name: String) -> URL { directory.appendingPathComponent(name) }
    let crypto = TestSensingCryptography()
    let receiptKey = try crypto.ownerPublicKey()
    let server = try StubOperatorServer(
      eventId: try XCTUnwrap(goldenData(fromHex: Sample.eventIdHex)),
      signingPrivateKey: [1], signingPublicKey: receiptKey
    )
    defer { server.stop() }
    let endpoint = try await server.start()
    let digest = Data(repeating: 0xbb, count: 32) // FakeEventJoinRegistry's verified definition.
    let configuration = try XCTUnwrap(
      ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionOperatorConfiguration(
        endpoint: endpoint.absoluteString, receiptPublicKeyHex: goldenHex(receiptKey),
        eventIdHex: Sample.eventIdHex, eventDefinitionDigestHex: goldenHex(digest),
        validFrom: 0, validUntil: 4_102_444_800, allowInsecureLoopbackForTests: true
      )
    )
    let now = Date()
    let clock = OSAllocatedUnfairLock(initialState: now)
    let signer = SignatureInputRecordingCryptography(wrapping: crypto)
    let submissions = ReportSubmissionStore(fileURL: file("submissions.json"))
    let runtime = try XCTUnwrap(ReportSubmissionRuntime.makeIfEnabled(
      hasViewedFirstUploadNotice: { true }, bundle: try enabledBundle(in: directory),
      eventSigningCryptography: signer,
      definitionProvider: StaticEventDefinitionContextProvider(configuration: configuration),
      store: submissions, wallClock: { clock.withLock { $0 } }, allowInsecureLoopbackForTests: true
    ))
    let reports = WindowReportStore(fileURL: file("windows.json"))
    let proofs = ProofStore(fileURL: file("proofs.json"))
    let radio = RecordingEventJoinControl()
    radio.permissionOutcome = .granted
    let registry = FakeEventJoinRegistry()
    let eventID = "0x" + Sample.eventIdHex
    registry.answer = .resolves(FakeEventJoinRegistry.admittingResolution(
      eventIdHex: eventID, nowEpochSeconds: Int64(now.timeIntervalSince1970)
    ))
    let sensing = SensingCoordinator(
      windowReportStore: reports, selfProofStore: SelfProofStore(fileURL: file("signatures.json")),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: file("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: file("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: file("aggregates.json")),
      unsentWindowLedgerFileURL: file("ledger.snapshot"), sensingCryptography: crypto,
      reportSubmissionRuntime: runtime, reportProofLinkStore: ReportProofLinkStore(fileURL: file("links.json")),
      eventJoinControl: radio, eventJoinRegistry: registry,
      nearbyDiscoveryClock: { clock.withLock { Int64($0.timeIntervalSince1970 * 1_000) } },
      participantRelayControl: RecordingParticipantRelayControl(), proofStore: storage == .absent ? nil : proofs
    )
    // Keep the parent and the actual runtime alive in all three cases. Only
    // the picture-free control omits the coordinator's optional store reference.
    defer { withExtendedLifetime(sensing) {} }
    sensing.onProofCollected = { proofs.add($0) }
    sensing.onPeersVerifiedChanged = { proofs.updatePeersVerified(for: $0, to: $1) }
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: Sample.eventCode, eventIdHex: eventID)
    let admitted = try await SubmissionTestWait.until { radio.didJoin }
    XCTAssertTrue(admitted)
    let start = try XCTUnwrap(sensing.arrival.joinedAt)
    // A burst per partial interval keeps each group together even when
    // the join falls near a five-minute boundary.
    let early = start.addingTimeInterval(1)
    let late = start.addingTimeInterval(31)
    func hear(_ peers: [String], at instant: Date, startingWith first: Int) {
      clock.withLock { $0 = instant }
      for (offset, peer) in peers.enumerated() {
        sensing.receiveRadioDetection(
          enin: Int(instant.timeIntervalSince1970) / 300, rpid: peer,
          detectedDisplayId: DetectionFixture.displayId(device: first + offset),
          reporterRpid: Sample.reporterRpid, rssi: -60, observedAt: instant
        )
      }
    }

    hear(before, at: early, startingWith: 1)
    let id = try XCTUnwrap(sensing.currentProofID)
    let blocked = proofs.firstRingsStore.fileURL(for: id).deletingLastPathComponent()
    if storage == .blocked { try Data([1]).write(to: blocked) }
    clock.withLock { $0 = start.addingTimeInterval(29) }
    sensing.finishArrivalIfDue(at: clock.withLock { $0 })
    XCTAssertFalse(sensing.arrival.isFinished)
    XCTAssertNil(sensing.firstRingsPicture)
    XCTAssertEqual(sensing.arrival.devices.count, 24)
    XCTAssertEqual(sensing.devicesVerified, 25)
    sensing.checkpointOpenWindowForBackgrounding()
    XCTAssertEqual(reports.reports.first?.peerCount, 25, "All 25 devices before the finish, \(storage)")

    clock.withLock { $0 = start.addingTimeInterval(30) }
    sensing.finishArrivalIfDue(at: clock.withLock { $0 })
    XCTAssertEqual(sensing.arrival.isFinished, storage != .absent)
    let frozen = sensing.firstRingsPicture
    XCTAssertEqual(frozen != nil, storage != .absent)
    sensing.acknowledgeSensingFinish()
    hear(after, at: late, startingWith: 26)
    XCTAssertEqual(sensing.devicesVerified, 50)
    XCTAssertEqual(sensing.currentProofID, id)
    XCTAssertEqual(sensing.firstRingsPicture, frozen)
    _ = sensing.stopSensing()
    let reopened = ProofStore(fileURL: file("proofs.json"))
    XCTAssertEqual(reopened.proof(withId: id)?.peersVerified, 50)
    XCTAssertEqual(reopened.firstRings(for: id), storage == .saved ? frozen : nil)
    if storage == .blocked { XCTAssertEqual(try Data(contentsOf: blocked), Data([1])) }

    let received = try await SubmissionTestWait.until {
      submissions.records.count == 2 && submissions.records.allSatisfy(\.isReceiptStored)
    }
    XCTAssertTrue(received)
    XCTAssertEqual(reports.reports.map(\.peerCount), [25, 25])
    XCTAssertEqual(signer.signatureInputs.count, 2)
    XCTAssertEqual(server.postBodies.count, 2)
    // Every session generates a new commitment and each partial interval a
    // fresh UUID. Check the full payload with its own commitment, then compare
    // the actual encoded device arrays across independent sessions.
    return try zip(reports.reports, [(before, early), (after, late)]).map { report, input in
      let (peers, instant) = input
      let enin = Int(instant.timeIntervalSince1970) / 300
      XCTAssertEqual(report.enin, enin)
      let record = try XCTUnwrap(submissions.record(id: report.id))
      let signed = try XCTUnwrap(goldenData(fromHex: record.signedObservationHex))
      let post = try XCTUnwrap(server.postBodies.first { $0 == signed })
      let devices = TestCbor.array(try peers.map { TestCbor.bytes(try XCTUnwrap(goldenData(fromHex: $0))) })
      let payload = TestCbor.bytes(TestCbor.map([
        (TestCbor.uint(1), TestCbor.bytes(digest)),
        (TestCbor.uint(2), TestCbor.uint(UInt64(enin))),
        (TestCbor.uint(3), devices),
        (TestCbor.uint(4), Data([0xf6])),
        (TestCbor.uint(5), TestCbor.bytes(try XCTUnwrap(goldenData(fromHex: report.commitHex))))
      ]))
      XCTAssertEqual(signer.signatureInputs.filter { $0.range(of: payload) != nil }.count, 1)
      XCTAssertNotNil(post.range(of: payload))
      return post.subdata(in: try XCTUnwrap(post.range(of: devices)))
    }
  }

  private func enabledBundle(in directory: URL) throws -> Bundle {
    let plist = ["CFBundlePackageType": "BNDL", "BeidReportSubmissionEnabled": "1"]
    let url = directory.appendingPathComponent("submission-enabled.bundle", isDirectory: true)
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
      .write(to: url.appendingPathComponent("Info.plist"))
    return try XCTUnwrap(Bundle(url: url))
  }
}
