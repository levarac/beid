// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import Combine
import SwiftUI
import UIKit
import XCTest
@testable import Beid

@MainActor
final class ProofStoreTests: XCTestCase {
  func testRecordingPersistsTheLatestPeerCountOnTheOriginalProof() async throws {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("proof-recording-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("proofs.json")
    let suiteName = "ProofStoreTests.\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
    defer { defaults.removePersistentDomain(forName: suiteName) }
    let sensing = makeIsolatedSensingCoordinator(for: self)
    let coordinator = AppCoordinator(
      proofStore: ProofStore(fileURL: fileURL),
      sensingCoordinator: sensing,
      reportSubmissionStore: ReportSubmissionStore(fileURL: directory.appendingPathComponent("reports.json")),
      reportProofLinkStore: ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json")),
      registryClient: nil,
      userDefaults: defaults
    )
    var firstSavedProof: Proof?
    let observation = coordinator.proofStore.$proofs.sink { proofs in
      if firstSavedProof == nil { firstSavedProof = proofs.first }
    }
    defer { observation.cancel() }
    let event = EventSession(id: "TEST-SAVED-PROOF", name: "Saved Proof", venue: nil)
    sensing.runDemoSequence(demoEvent: event, stepDelayNanos: 0)
    await sensing.waitForDemoSequenceToFinish()

    let reloaded = ProofStore(fileURL: fileURL)
    XCTAssertEqual(reloaded.proofs.count, 1)
    let proof = try XCTUnwrap(reloaded.proofs.first)
    XCTAssertEqual(proof.eventCode, event.id)
    XCTAssertEqual(firstSavedProof?.peersVerified, BeidConfig.eventConfirmThreshold)
    XCTAssertEqual(proof.id, firstSavedProof?.id)
    XCTAssertEqual(proof.peersVerified, BeidConfig.eventConfirmThreshold + 2)
  }

  func testInjectedEncodeAndWriteFailuresAreObservableAndKeepCommittedHistory() throws {
    for failEncoding in [true, false] {
      for hasExisting in [true, false] {
        let fileURL = makeTempFileURL()
        defer { try? FileManager.default.removeItem(at: fileURL) }
        let existing = Proof(eventName: "Saved", date: Date(), peersVerified: 2)
        if hasExisting { ProofStore(fileURL: fileURL).add(existing) }
        var shouldFail = true
        let store = ProofStore(
          fileURL: fileURL,
          encodeRecords: { records in
            if shouldFail && failEncoding { throw CocoaError(.coderInvalidValue) }
            return try RecordSchemaEnvelope.encodeRecords(records)
          },
          writeData: { data, url in
            if shouldFail && !failEncoding { throw CocoaError(.fileWriteNoPermission) }
            try data.write(to: url, options: .atomic)
          }
        )
        let added = Proof(eventName: "New", date: Date(), peersVerified: 3)
        XCTAssertFalse(store.add(added))
        XCTAssertNotNil(store.lastPersistenceError)
        let expected = hasExisting ? [existing] : []
        XCTAssertEqual(store.proofs, expected)
        XCTAssertEqual(ProofStore(fileURL: fileURL).proofs, expected)
        shouldFail = false
        XCTAssertTrue(store.add(added))
        XCTAssertNil(store.lastPersistenceError)
        XCTAssertEqual(ProofStore(fileURL: fileURL).proofs, [added] + expected)
      }
    }
  }

  func testOpeningLeavingAndReopeningIncompleteDetailPreservesRecordAndBothArtifacts() async throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let suite = "ProofStoreTests.\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    defer { defaults.removePersistentDomain(forName: suite) }
    let proofURL = directory.appendingPathComponent("proofs.json")
    let signatureURL = directory.appendingPathComponent("self-proofs.json")
    let bindingURL = directory.appendingPathComponent("binding-records.json")
    let code = "SAVED"
    let date = Date(timeIntervalSince1970: 1_700_000_000)
    let proof = Proof(
      eventName: "Saved session", date: date, peersVerified: 2, eventCode: code,
      selfProofDiscardedForKeyChange: true, signingKeyChangeNoticeAcknowledged: true
    )
    // A discarded checkpoint must not erase an already saved signature for this record.
    let signature = BarnardCoreRecoverableSignature(
      r: [UInt8](repeating: 1, count: 32), s: [UInt8](repeating: 2, count: 32), v: 0
    )
    let eventKey = Data(repeating: 2, count: 33)
    let ownerKey = Data(repeating: 3, count: 33)
    let saved = SelfProofRecord(
      proofId: proof.id, eventCode: code, eventIdHash: Data(repeating: 4, count: 32),
      eventSigningPublicKey: eventKey, eninStart: 300, eninEnd: 400,
      ownerPublicKey: ownerKey, signature: signature, signedAt: date
    )
    let binding = BindingRecord(
      proofId: proof.id, eventCode: code, walletAddress: "0x" + String(repeating: "01", count: 20),
      eventSigningPublicKey: eventKey, ownerPublicKey: ownerKey, chainId: 1,
      nonce: Data(repeating: 5, count: 16), issuedAt: "2023-11-14T22:13:20Z",
      walletSignatureHex: String(repeating: "06", count: 65), deviceSignature: signature
    )
    XCTAssertTrue(ProofStore(fileURL: proofURL).add(proof))
    XCTAssertTrue(SelfProofStore(fileURL: signatureURL).add(saved))
    XCTAssertTrue(BindingRecordStore(fileURL: bindingURL).add(binding))
    let files = [proofURL, signatureURL, bindingURL]
    let originalBytes = try files.map { try Data(contentsOf: $0) }

    let proofs = ProofStore(fileURL: proofURL)
    let sensing = SensingCoordinator(
      loadingFromDirectory: directory, sensingCryptography: DeterministicSensingCryptography(),
      ownerKeyRestorationAcknowledgementDefaults: defaults, proofStore: proofs
    )
    await sensing.waitForLedgerLoadToFinish()
    let app = AppCoordinator(
      proofStore: proofs, sensingCoordinator: sensing,
      reportSubmissionStore: ReportSubmissionStore(fileURL: directory.appendingPathComponent("reports.json")),
      reportProofLinkStore: ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json")),
      registryClient: nil, userDefaults: defaults
    )
    let original = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
      .flatMap(\.windows).first { $0.isKeyWindow })
    let window = UIWindow(windowScene: try XCTUnwrap(original.windowScene))
    let navigation = UINavigationController(rootViewController: UIViewController())
    window.rootViewController = navigation
    window.makeKeyAndVisible()
    defer { window.isHidden = true; original.makeKeyAndVisible() }

    for _ in 0..<2 {
      let record = try XCTUnwrap(app.proofStore.proof(withId: proof.id))
      XCTAssertEqual(record, proof)
      XCTAssertEqual(sensing.selfProofRecord(forProofId: proof.id), saved)
      XCTAssertEqual(sensing.bindingRecord(forProofId: proof.id), binding)
      let opened = expectation(description: "Record detail appeared")
      let closed = expectation(description: "Record detail disappeared")
      let detail = UIHostingController(rootView: ItemDetailView(proof: record)
        .environmentObject(app).onAppear { opened.fulfill() }.onDisappear { closed.fulfill() })
      navigation.pushViewController(detail, animated: false)
      await fulfillment(of: [opened], timeout: 5)
      XCTAssertTrue(navigation.popViewController(animated: false) === detail)
      await fulfillment(of: [closed], timeout: 5)
      XCTAssertEqual(try files.map { try Data(contentsOf: $0) }, originalBytes)
      XCTAssertEqual(ProofStore(fileURL: proofURL).proof(withId: proof.id), proof)
      XCTAssertEqual(SelfProofStore(fileURL: signatureURL).record(forProofId: proof.id), saved)
      XCTAssertEqual(BindingRecordStore(fileURL: bindingURL).record(forProofId: proof.id), binding)
    }
  }

  func testFailedUpdatesKeepExistingPeersAndLegacySignatureAcrossRestart() throws {
    let fileURL = makeTempFileURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let existing = Proof(eventName: "Saved", date: Date(), peersVerified: 2, signatureState: .deferred)
    ProofStore(fileURL: fileURL).add(existing)
    let store = ProofStore(fileURL: fileURL, writeData: { _, _ in throw CocoaError(.fileWriteUnknown) })
    XCTAssertFalse(store.updatePeersVerified(for: existing.id, to: 9))
    XCTAssertFalse(store.updateSignatureState(for: existing.id, to: .rejected))
    XCTAssertEqual(store.proofs, [existing])
    XCTAssertEqual(ProofStore(fileURL: fileURL).proofs, [existing])
  }

  func testSuspendedStoreReturnsFailureWhileKeepingItsInMemoryFallback() throws {
    let fileURL = makeTempFileURL()
    try FileManager.default.createDirectory(at: fileURL, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let store = ProofStore(fileURL: fileURL)
    let proof = Proof(eventName: "Unsaved", date: Date(), peersVerified: 1)
    XCTAssertFalse(store.add(proof))
    XCTAssertNotNil(store.lastPersistenceError)
    XCTAssertTrue(store.isPersistenceSuspended)
    XCTAssertEqual(store.proofs.count, 1)
    XCTAssertNil(store.proof(withId: proof.id), "memory-only records cannot support a saved-record claim")
  }

  func testOpeningAListedMemoryOnlyRecordDoesNotRequireASavedProof() throws {
    let fileURL = makeTempFileURL()
    try FileManager.default.createDirectory(at: fileURL, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let store = ProofStore(fileURL: fileURL)
    let proof = Proof(eventName: "Unsaved", date: Date(), peersVerified: 1)
    XCTAssertFalse(store.add(proof))
    let listed = EventGrouping.homeGroups(from: store.proofs, activeEventCode: nil).flatMap { $0 }
    XCTAssertEqual(listed, [proof])

    var opening = RecordsOpening()
    for grouping in [RecordsOpening.Grouping.allRecords, .byEvent] {
      let item: RecordsOpening.Item = grouping == .byEvent ? .event(proof.id) : .record(proof.id)
      opening.open(item)
      for wide in [false, true] {
        let selected = opening.item(
          in: listed.map(\.id), grouping: grouping, showsDetailBesideList: wide,
          isStored: { store.hasPersistedProof(withId: $0) }
        )
        XCTAssertEqual(selected, item)
        XCTAssertEqual(selected?.proof(in: store), proof)
      }
    }
    XCTAssertNil(RecordsOpening().item(
      in: listed.map(\.id), grouping: .allRecords, showsDetailBesideList: true,
      isStored: { store.hasPersistedProof(withId: $0) }
    ))
    XCTAssertNil(store.proof(withId: proof.id))
  }

  func testFailedAtomicWriteDoesNotPublishAnUnsavedProof() throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let fileURL = directory.appendingPathComponent("proofs.json")
    let store = ProofStore(fileURL: fileURL)
    // Make the destination unwritable after loading an otherwise healthy store.
    try FileManager.default.createDirectory(at: fileURL, withIntermediateDirectories: false)
    store.add(Proof(eventName: "Unsaved", date: Date(), peersVerified: 1))
    XCTAssertTrue(store.proofs.isEmpty, "an atomic-write failure must not publish a saved record")
  }

  func testFailedEncodingDoesNotReplaceExistingProofs() {
    let fileURL = makeTempFileURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let store = ProofStore(fileURL: fileURL)
    let existing = Proof(eventName: "Saved", date: Date(), peersVerified: 2)
    store.add(existing)
    store.add(Proof(eventName: "Unsaved", date: Date(timeIntervalSince1970: .infinity), peersVerified: 1))
    XCTAssertEqual(store.proofs, [existing], "an encoding failure must leave the committed state intact")
    XCTAssertEqual(ProofStore(fileURL: fileURL).proofs, [existing])
  }

  private func makeTempFileURL() -> URL {
    FileManager.default.temporaryDirectory
      .appendingPathComponent("proofs-test-\(UUID().uuidString).json")
  }

  #if DEBUG
  func testFrame09SelectsASavedRecordForItsSignedDetail() throws {
    let fileURL = makeTempFileURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }
    let store = ProofStore(fileURL: fileURL)
    let app = AppCoordinator(
      proofStore: store, sensingCoordinator: makeIsolatedSensingCoordinator(for: self), registryClient: nil
    )

    app.showProofDetailScreenshot()

    let proof = try XCTUnwrap(app.selectedProof)
    XCTAssertEqual(proof.id.uuidString, "9C410000-0000-4000-8000-00000000E2A7")
    XCTAssertEqual(ProofStore(fileURL: fileURL).proof(withId: proof.id), proof)
    let presentation = try XCTUnwrap(app.proofDetailScreenshotPresentation)
    let ladder = RecordSendingLadderPresentation(
      hasSelfProof: presentation.isSealedOnDevice, records: [], isStored: store.hasPersistedProof(withId: proof.id)
    )
    XCTAssertEqual(ladder.localStatus, "Signed and kept on this device")
  }
  #endif

  func testAddPersistsAndReloadsRoundTrip() {
    let fileURL = makeTempFileURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }

    let store = ProofStore(fileURL: fileURL)
    let proof = Proof(eventName: "ETHGlobal Tokyo", date: Date(), peersVerified: 3)
    store.add(proof)

    XCTAssertEqual(store.proofs.count, 1)

    let reloaded = ProofStore(fileURL: fileURL)
    XCTAssertEqual(reloaded.proofs.count, 1)
    XCTAssertEqual(reloaded.proofs.first?.eventName, "ETHGlobal Tokyo")
    XCTAssertEqual(reloaded.proofs.first?.id, proof.id)
  }

  func testNewestProofIsFirst() {
    let fileURL = makeTempFileURL()
    defer { try? FileManager.default.removeItem(at: fileURL) }

    let store = ProofStore(fileURL: fileURL)
    let first = Proof(eventName: "Event A", date: Date(), peersVerified: 1)
    let second = Proof(eventName: "Event B", date: Date(), peersVerified: 2)
    store.add(first)
    store.add(second)

    XCTAssertEqual(store.proofs.map(\.eventName), ["Event B", "Event A"])
  }

  func testEmptyStoreLoadsWithNoFile() {
    let fileURL = makeTempFileURL()
    let store = ProofStore(fileURL: fileURL)
    XCTAssertTrue(store.proofs.isEmpty)
  }
}
