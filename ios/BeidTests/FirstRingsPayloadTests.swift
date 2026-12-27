// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import Combine
import Foundation
import UIKit
import XCTest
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
