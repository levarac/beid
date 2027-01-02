// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import Beid

@MainActor
final class FirstRingsStoreTests: XCTestCase {
  private func fixture() throws -> URL {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    addTeardownBlock { try? FileManager.default.removeItem(at: folder) }
    return folder.appendingPathComponent("proofs.json")
  }

  private func picture(secondDevice: Bool = false) throws -> FirstRingsPicture {
    let now = Date(timeIntervalSince1970: 1_800_000_000)
    var arrival = SensingArrival()
    arrival.join(at: now)
    arrival.hear("private-device", at: now)
    arrival.hear("private-device", at: now.addingTimeInterval(3))
    if secondDevice { arrival.hear("another", at: now.addingTimeInterval(12)) }
    var field = SensingGravityField()
    field.advance(to: 30, heard: arrival.devices, settlesAt: 30, isStill: true)
    return try XCTUnwrap(FirstRingsPicture(field: field))
  }

  func testSavedPictureWithoutSigilClearsMissingArtworkOnTileAndEventLink() throws {
    let store = ProofStore(fileURL: try fixture())
    let proof = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    XCTAssertTrue(store.add(proof))
    let artwork = [RecordSigilPlacement.recordsGrid, .eventDetailRow].map {
      SavedRecordArtwork(proofStore: store, proofID: proof.id, input: nil, placement: $0)
    }
    for view in artwork {
      XCTAssertEqual(view.accessibilitySummary, "No artwork for this record")
    }

    XCTAssertTrue(store.saveFirstRings(try picture(), for: proof.id))
    for view in artwork {
      XCTAssertNil(view.accessibilitySummary)
    }
  }

  func testAttachmentRequiresSavedParentAndLeavesRecordBytesAlone() throws {
    let url = try fixture()
    let proof = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    let store = ProofStore(fileURL: url)
    let picture = try picture()
    XCTAssertFalse(store.saveFirstRings(picture, for: proof.id))
    XCTAssertTrue(store.add(proof))
    let before = try Data(contentsOf: url)
    XCTAssertNil(store.firstRings(for: proof.id))
    let file = store.firstRingsStore.fileURL(for: proof.id)
    let pending = file.appendingPathExtension("pending")
    try FileManager.default.createDirectory(at: pending.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data([1]).write(to: pending)
    XCTAssertTrue(store.saveFirstRings(picture, for: proof.id))
    XCTAssertFalse(FileManager.default.fileExists(atPath: pending.path))
    XCTAssertTrue(store.saveFirstRings(picture, for: proof.id))
    XCTAssertFalse(store.saveFirstRings(try self.picture(secondDevice: true), for: proof.id))
    XCTAssertEqual(ProofStore(fileURL: url).firstRings(for: proof.id), picture)
    XCTAssertEqual(try Data(contentsOf: url), before)
    let bytes = try Data(contentsOf: file)
    XCTAssertEqual(bytes, Data([1]) + Data(proof.id.uuidString.utf8) + picture.data)
    XCTAssertLessThanOrEqual(bytes.count, 2048)
    for item in [file, file.deletingLastPathComponent()] {
      XCTAssertEqual(try item.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
    }
    try FileManager.default.removeItem(at: url)
    XCTAssertNil(ProofStore(fileURL: url).firstRings(for: proof.id))
  }

  func testWrongRecordCorruptUnknownAndMissingAttachmentAllFallBack() throws {
    let url = try fixture()
    let store = ProofStore(fileURL: url)
    let first = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    let second = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    XCTAssertTrue(store.add(first))
    XCTAssertTrue(store.add(second))
    let picture = try picture()
    XCTAssertTrue(store.saveFirstRings(picture, for: first.id))
    let bytes = try Data(contentsOf: store.firstRingsStore.fileURL(for: first.id))
    let target = store.firstRingsStore.fileURL(for: second.id)
    let header = Data([1]) + Data(second.id.uuidString.utf8)
    let future = Data([2]) + header.dropFirst() + picture.data
    let malformed = header + picture.data.dropLast()
    let oversized = header + Data(repeating: 0, count: 4096)
    for bad in [bytes, future, malformed, oversized, Data()] {
      try bad.write(to: target)
      let restored = ProofStore(fileURL: url)
      XCTAssertNil(restored.firstRings(for: second.id))
      XCTAssertEqual(restored.firstRings(for: first.id), picture)
      XCTAssertFalse(restored.saveFirstRings(picture, for: second.id))
      XCTAssertEqual(try Data(contentsOf: target), bad)
    }
    try FileManager.default.removeItem(at: target)
    XCTAssertNil(ProofStore(fileURL: url).firstRings(for: second.id))
  }

  func testDeletingOnePictureEvictsOnlyItAndResetAlsoDeletesOrphans() throws {
    let url = try fixture()
    let store = ProofStore(fileURL: url)
    let first = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    let second = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    let picture = try picture()
    for proof in [first, second] {
      XCTAssertTrue(store.add(proof))
      XCTAssertTrue(store.saveFirstRings(picture, for: proof.id))
      XCTAssertEqual(store.firstRings(for: proof.id), picture)
    }
    try store.firstRingsStore.remove(proofId: first.id)
    XCTAssertNil(store.firstRings(for: first.id))
    XCTAssertNil(ProofStore(fileURL: url).firstRings(for: first.id))
    XCTAssertEqual(store.firstRings(for: second.id), picture)
    let file = store.firstRingsStore.fileURL(for: second.id)
    let orphan = store.firstRingsStore.fileURL(for: UUID())
    try Data([1]).write(to: orphan)
    store.resetForUITesting()
    XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    XCTAssertFalse(FileManager.default.fileExists(atPath: orphan.path))
    XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
    XCTAssertTrue(store.add(second))
    XCTAssertNil(store.firstRings(for: second.id))
  }

  func testAttachmentWriteFailureDoesNotAffectParentOrAnotherStore() throws {
    let url = try fixture()
    let store = ProofStore(fileURL: url)
    let proof = Proof(eventName: "Sample", date: Date(), peersVerified: 1)
    XCTAssertTrue(store.add(proof))
    let before = try Data(contentsOf: url)
    let blocked = store.firstRingsStore.fileURL(for: proof.id).deletingLastPathComponent()
    try Data([1]).write(to: blocked)
    XCTAssertFalse(store.saveFirstRings(try picture(), for: proof.id))
    XCTAssertNil(store.firstRings(for: proof.id))
    XCTAssertEqual(try Data(contentsOf: url), before)
    XCTAssertNil(store.lastPersistenceError)
    let other = ProofStore(fileURL: url.deletingLastPathComponent().appendingPathComponent("other.json"))
    XCTAssertTrue(other.add(proof))
    XCTAssertTrue(other.saveFirstRings(try picture(), for: proof.id))
    store.resetForUITesting()
    XCTAssertNotNil(other.firstRings(for: proof.id))
  }
}
