// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import BeidSharedKit
import XCTest
@testable import Beid

/// `SensingCoordinator`'s self-proof crash-recovery checkpoint
/// (`docs/specs/session-end-finalization.md` §7.1 Option B, §8.3, sub-slice
/// 3). Golden-vector discipline (`barnard-binding-conformance.md` §5): the
/// signing call itself (`OwnerKeyProvider.signSelfProof`/
/// `BarnardCoreSigning.buildSelfProofMessage`) is already covered by
/// `SelfProofMessageLayoutTests`/`OwnerKeyProviderSelfProofTests` and is not
/// re-tested here. What these tests cover is the reconciliation *path*:
/// given a checkpoint file with known `eninStart`/`eninEnd`, reconciliation
/// (run once, at `SensingCoordinator.init`) produces a `SelfProofRecord`
/// whose signature verifies via Barnard's own `BarnardCoreSigning
/// .verifySelfProof` — same pattern
/// `OwnerKeyProviderSelfProofTests.testSignSelfProofProducesABarnardVerifiableSignature`
/// already establishes, exercised through the new reconciliation call site
/// instead of the direct `stopSensing()` path.
@MainActor
final class SelfProofCheckpointRecoveryTests: XCTestCase {
  func testNextJoinReloadsRecoveredParentStoreBeforeAdmission() async throws {
    for entry in ["typed", "nearby", "demo"] {
      for useRetry in [false, true] {
        let directory = makeTemporaryDirectory()
        let proofURL = directory.appendingPathComponent("proofs.json")
        let checkpointURL = directory.appendingPathComponent("checkpoint.json")
        let selfProofURL = directory.appendingPathComponent("self-proofs.json")
        let cryptography = DeterministicSensingCryptography()
        let proof = Proof(eventName: "Previous", date: Date(), peersVerified: 2, eventCode: "PREVIOUS")
        XCTAssertTrue(ProofStore(fileURL: proofURL).add(proof))
        let parentBytes = try Data(contentsOf: proofURL)
        SelfProofCheckpointStore(fileURL: checkpointURL).save(
          SelfProofCheckpoint(proofId: proof.id, eventCode: "PREVIOUS", eninStart: 10, eninEnd: 11,
                              eventSigningPublicKey: cryptography.eventSigningPublicKey(eventCode: "PREVIOUS")))
        let checkpointBytes = try Data(contentsOf: checkpointURL)
        try FileManager.default.removeItem(at: proofURL)
        try FileManager.default.createDirectory(at: proofURL, withIntermediateDirectories: false)
        let parents = ProofStore(fileURL: proofURL)
        let engine = RecordingEventJoinControl()
        let sensing = recoveryCoordinator(
          directory: directory, store: SelfProofStore(fileURL: selfProofURL), checkpointURL: checkpointURL,
          cryptography: cryptography, eventJoinControl: engine, proofStore: parents)
        sensing.useDemoEventMode = false

        for _ in 0..<2 {
          attemptAdmission(entry, sensing: sensing)
          await sensing.waitForDemoSequenceToFinish()
          XCTAssertFalse(parents.hasReadableProofs)
          XCTAssertTrue(parents.isPersistenceSuspended)
          XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
          XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0)
          XCTAssertEqual(try Data(contentsOf: checkpointURL), checkpointBytes,
                         "an unreadable parent must never authorize checkpoint removal")
          XCTAssertTrue(SelfProofStore(fileURL: selfProofURL).records.isEmpty)
        }

        try FileManager.default.removeItem(at: proofURL)
        try parentBytes.write(to: proofURL, options: .atomic)
        if useRetry {
          sensing.retrySessionAdmissionAfterStorageFailure()
        } else {
          attemptAdmission(entry, sensing: sensing)
        }
        await sensing.waitForDemoSequenceToFinish()

        XCTAssertTrue(parents.hasReadableProofs)
        XCTAssertFalse(parents.isPersistenceSuspended)
        XCTAssertEqual(parents.proof(withId: proof.id), proof)
        XCTAssertNotNil(SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: proof.id))
        XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
        XCTAssertNil(sensing.joinRefusalReasonKey)
        XCTAssertEqual(engine.requestJoinPermissionsCallCount, entry == "demo" ? 0 : 1)
        if entry == "demo" { XCTAssertNotNil(sensing.currentProofID) }
        _ = sensing.stopSensing()
      }
    }
  }

  func testEveryAdmissionPathRefusesPendingRecoveryAndRetriesTheOriginalRequest() async throws {
    for entry in ["typed", "nearby", "demo"] {
      let directory = makeTemporaryDirectory()
      let selfProofURL = directory.appendingPathComponent("self-proofs.json")
      let checkpointURL = directory.appendingPathComponent("checkpoint.json")
      let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-PENDING",
                                           eninStart: 10, eninEnd: 11,
                                           eventSigningPublicKey: DeterministicSensingCryptography()
                                             .eventSigningPublicKey(eventCode: "EXAMPLE-PENDING"))
      SelfProofCheckpointStore(fileURL: checkpointURL).save(checkpoint)
      var shouldFail = true
      let store = SelfProofStore(fileURL: selfProofURL, writeData: { data, url in
        if shouldFail { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: .atomic)
      })
      let engine = RecordingEventJoinControl()
      var diagnostics: [String] = []
      let sensing = recoveryCoordinator(
        directory: directory, store: store, checkpointURL: checkpointURL,
        eventJoinControl: engine, joinDiagnosticLog: { diagnostics.append($0) })
      sensing.useDemoEventMode = false
      attemptAdmission(entry, sensing: sensing)
      await sensing.waitForDemoSequenceToFinish()
      XCTAssertEqual(sensing.phase, .idle, entry)
      XCTAssertNil(sensing.currentProofID, entry)
      XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required", entry)
      XCTAssertNil(sensing.joinRefusal, "a storage failure is not a registry refusal")
      XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0, entry)
      XCTAssertFalse(engine.didJoin, entry)
      XCTAssertEqual(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint, checkpoint, entry)
      #if DEBUG
      XCTAssertTrue(diagnostics.contains { $0.contains("outcome=blocked_storage_recovery") }, entry)
      #endif

      shouldFail = false
      sensing.retrySessionAdmissionAfterStorageFailure()
      await sensing.waitForDemoSequenceToFinish()
      XCTAssertNotNil(SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: checkpoint.proofId), entry)
      XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint, entry)
      XCTAssertNil(sensing.joinRefusalReasonKey, entry)
      XCTAssertEqual(engine.requestJoinPermissionsCallCount, entry == "demo" ? 0 : 1, entry)
      _ = sensing.stopSensing()
    }
  }

  func testDetectionCannotBypassRecoveryAfterAnEarlierAdmissionCheck() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let checkpoints = SelfProofCheckpointStore(fileURL: checkpointURL)
    let store = SelfProofStore(fileURL: selfProofURL,
                              writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let sensing = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL,
                                     checkpointStore: checkpoints)
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-NEXT")
    let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-PENDING",
                                         eninStart: 10, eninEnd: 11,
                                         eventSigningPublicKey: DeterministicSensingCryptography()
                                           .eventSigningPublicKey(eventCode: "EXAMPLE-PENDING"))
    checkpoints.save(checkpoint)
    for index in 0..<BeidConfig.eventConfirmThreshold {
      sensing.handleDetection(enin: 20, rpid: "example-peer-\(index)",
                              detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    XCTAssertEqual(sensing.phase, .idle)
    XCTAssertNil(sensing.currentProofID)
    XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint, checkpoint)
  }

  func testRetryPreservesTheTypedEventSelectedBeforeStorageRefusedAdmission() {
    let directory = makeTemporaryDirectory()
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    SelfProofCheckpointStore(fileURL: checkpointURL).save(
      SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-PENDING", eninStart: 10, eninEnd: 11,
                          eventSigningPublicKey: DeterministicSensingCryptography()
                            .eventSigningPublicKey(eventCode: "EXAMPLE-PENDING")))
    var shouldFail = true
    let store = SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json"),
                              writeData: { data, url in
      if shouldFail { throw CocoaError(.fileWriteNoPermission) }
      try data.write(to: url, options: .atomic)
    })
    let sensing = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL,
                                     eventJoinControl: RecordingEventJoinControl())
    sensing.useDemoEventMode = false
    XCTAssertTrue(sensing.joinEvent("EXAMPLE-SELECTED"))
    sensing.startSensing()
    XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
    XCTAssertTrue(sensing.joinEvent("EXAMPLE-OTHER"))
    shouldFail = false
    sensing.retrySessionAdmissionAfterStorageFailure()
    sensing.handleDetection(enin: 20, rpid: "example-peer", detectedDisplayId: DetectionFixture.displayId(device: 0))
    switch sensing.phase {
    case .eventFound(let event), .recording(let event, _): XCTAssertEqual(event.id, "EXAMPLE-SELECTED")
    default: XCTFail("retry must use the event selected when the request was refused")
    }
  }

  func testLoadingDefersEveryAdmissionUntilTheRealCheckpointHasBeenRecovered() async throws {
    for entry in ["typed", "nearby", "demo"] {
      for storageUnavailable in [false, true] {
        let directory = makeTemporaryDirectory()
        let selfProofURL = directory.appendingPathComponent("self-proofs.json")
        let checkpointURL = directory.appendingPathComponent("self-proof-checkpoint.json")
        let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-PENDING",
                                             eninStart: 10, eninEnd: 11,
                                             eventSigningPublicKey: DeterministicSensingCryptography()
                                               .eventSigningPublicKey(eventCode: "EXAMPLE-PENDING"))
        SelfProofCheckpointStore(fileURL: checkpointURL).save(checkpoint)
        if storageUnavailable {
          try FileManager.default.createDirectory(at: selfProofURL, withIntermediateDirectories: false)
        }
        let engine = RecordingEventJoinControl()
        let sensing = SensingCoordinator(loadingFromDirectory: directory,
                                         sensingCryptography: DeterministicSensingCryptography(),
                                         eventJoinControl: engine)
        sensing.useDemoEventMode = false
        attemptAdmission(entry, sensing: sensing)
        XCTAssertTrue(sensing.isLedgerLoading)
        XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_loading", entry)
        XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0, entry)
        XCTAssertNil(sensing.currentProofID, entry)
        XCTAssertEqual(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint, checkpoint, entry)
        await sensing.waitForLedgerLoadToFinish()
        await sensing.waitForDemoSequenceToFinish()
        XCTAssertFalse(sensing.isLedgerLoading)
        if storageUnavailable {
          XCTAssertEqual(sensing.phase, .idle, entry)
          XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required", entry)
          XCTAssertNil(sensing.currentProofID, entry)
          XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0, entry)
          XCTAssertEqual(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint, checkpoint, entry)
        } else {
          XCTAssertNotNil(SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: checkpoint.proofId), entry)
          XCTAssertNil(sensing.joinRefusalReasonKey, entry)
          XCTAssertEqual(engine.requestJoinPermissionsCallCount, entry == "demo" ? 0 : 1, entry)
        }
        _ = sensing.stopSensing()
      }
    }
  }

  func testStopResetOrLeaveCancelsAdmissionDeferredDuringLoading() async {
    for entry in ["typed", "nearby", "demo"] {
      for cancellation in ["stop", "reset", "leave"] {
        let directory = makeTemporaryDirectory()
        let engine = RecordingEventJoinControl()
        let sensing = SensingCoordinator(loadingFromDirectory: directory,
                                         sensingCryptography: DeterministicSensingCryptography(),
                                         eventJoinControl: engine)
        sensing.useDemoEventMode = false
        attemptAdmission(entry, sensing: sensing)
        switch cancellation {
        case "stop": _ = sensing.stopSensing()
        case "reset": _ = sensing.reset()
        default: sensing.leaveEvent()
        }
        await sensing.waitForLedgerLoadToFinish()
        await sensing.waitForDemoSequenceToFinish()
        XCTAssertEqual(sensing.phase, .idle, entry)
        XCTAssertNil(sensing.currentProofID, entry)
        XCTAssertNil(sensing.joinRefusalReasonKey, entry)
        XCTAssertEqual(engine.requestJoinPermissionsCallCount, 0, entry)
        XCTAssertFalse(engine.didJoin, entry)
      }
    }
  }

  private func attemptAdmission(_ entry: String, sensing: SensingCoordinator) {
    switch entry {
    case "typed": sensing.startSensing(eventCode: "EXAMPLE-NEXT")
    case "nearby": sensing.joinNearbyEvent(eventCodeHashHex: String(repeating: "ab", count: 32))
    case "demo": sensing.runDemoScenario(.appReviewGolden, stepDelayNanos: 0)
    default: XCTFail("unknown admission entry")
    }
  }

  func testNextSessionPreservesFailedSelfProofAfterStopWhenWriterRecovers() throws {
    try assertFailedSessionRecoverySurvivesNextSession(writerRecovers: true, endWithReset: false)
  }

  func testNextSessionPreservesFailedSelfProofAfterStopWhileWriterStillFails() throws {
    try assertFailedSessionRecoverySurvivesNextSession(writerRecovers: false, endWithReset: false)
  }

  func testNextSessionPreservesFailedSelfProofAfterResetWhenWriterRecovers() throws {
    try assertFailedSessionRecoverySurvivesNextSession(writerRecovers: true, endWithReset: true)
  }

  func testNextSessionPreservesFailedSelfProofAfterResetWhileWriterStillFails() throws {
    try assertFailedSessionRecoverySurvivesNextSession(writerRecovers: false, endWithReset: true)
  }

  private func assertFailedSessionRecoverySurvivesNextSession(
    writerRecovers: Bool,
    endWithReset: Bool
  ) throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    var shouldFail = true
    let store = SelfProofStore(fileURL: selfProofURL, writeData: { data, url in
      if shouldFail { throw CocoaError(.fileWriteNoPermission) }
      try data.write(to: url, options: .atomic)
    })
    let sensing = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
    sensing.useDemoEventMode = false

    func recordSession(eventCode: String, firstWindow: Int) {
      sensing.startSensing(eventCode: eventCode)
      for index in 0..<BeidConfig.eventConfirmThreshold {
        sensing.handleDetection(
          enin: firstWindow, rpid: "example-peer-\(index)",
          detectedDisplayId: DetectionFixture.displayId(device: index))
      }
      sensing.handleDetection(
        enin: firstWindow + 1, rpid: "example-later-peer",
        detectedDisplayId: DetectionFixture.displayId(device: BeidConfig.eventConfirmThreshold))
    }

    func endSession() -> SelfProofRecord? {
      endWithReset ? sensing.reset() : sensing.stopSensing()
    }

    func assertRecoverable(_ proofID: UUID, checkpoint expectedCheckpoint: SelfProofCheckpoint? = nil) {
      let durable = SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: proofID)
      let checkpoint = SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint
      XCTAssertTrue(durable != nil || checkpoint?.proofId == proofID,
                    "each ended session needs its durable self-proof or its own recovery input")
      if durable == nil, let expectedCheckpoint {
        XCTAssertEqual(checkpoint, expectedCheckpoint, "a pending session's saved range must survive intact")
      }
    }

    recordSession(eventCode: "EXAMPLE-SESSION-A", firstWindow: 10)
    let firstID = try XCTUnwrap(sensing.currentProofID)
    XCTAssertNil(endSession())
    XCTAssertNil(sensing.currentProofID)
    XCTAssertNil(SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: firstID))
    let firstCheckpoint = try XCTUnwrap(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
    XCTAssertEqual(firstCheckpoint.proofId, firstID)
    XCTAssertEqual(firstCheckpoint.eninStart, 10)
    XCTAssertEqual(firstCheckpoint.eninEnd, 11)

    // Attempt the next session on the same live object, without launch recovery.
    shouldFail = !writerRecovers
    recordSession(eventCode: "EXAMPLE-SESSION-B", firstWindow: 20)
    var secondID = sensing.currentProofID
    if writerRecovers {
      XCTAssertNotNil(secondID, "a healthy writer must allow the next session after preserving the first")
      XCTAssertNil(sensing.joinRefusalReasonKey)
    } else {
      XCTAssertNil(secondID, "storage failure must refuse the next session before recording")
      XCTAssertEqual(sensing.phase, .idle)
      XCTAssertEqual(sensing.joinRefusalReasonKey, "storage_recovery_required")
    }
    if let secondID { XCTAssertNotEqual(secondID, firstID) }
    assertRecoverable(firstID, checkpoint: firstCheckpoint)
    _ = endSession()
    assertRecoverable(firstID, checkpoint: firstCheckpoint)
    if let secondID {
      assertRecoverable(secondID)
    }

    shouldFail = false
    if secondID == nil {
      // A refused session can be attempted again once persistence recovers.
      recordSession(eventCode: "EXAMPLE-SESSION-B", firstWindow: 20)
      secondID = try XCTUnwrap(sensing.currentProofID)
      XCTAssertNotNil(endSession())
    }
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL)
    let reopened = SelfProofStore(fileURL: selfProofURL)
    XCTAssertNotNil(reopened.durableRecord(forProofId: firstID))
    if let secondID { XCTAssertNotNil(reopened.durableRecord(forProofId: secondID)) }
    XCTAssertEqual(Set(reopened.records.map(\.proofId)).count, reopened.records.count)
  }

  func testInjectedSaveFailuresKeepRecoveryInputUntilDurableRetry() throws {
    for failEncoding in [true, false] {
      for hasExisting in [true, false] {
        let directory = makeTemporaryDirectory()
        let selfProofURL = directory.appendingPathComponent("self-proofs.json")
        let checkpointURL = directory.appendingPathComponent("checkpoint.json")
        if hasExisting {
          SelfProofCheckpointStore(fileURL: checkpointURL).save(
            SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-OLD", eninStart: 1, eninEnd: 2,
                                eventSigningPublicKey: DeterministicSensingCryptography()
                                  .eventSigningPublicKey(eventCode: "EXAMPLE-OLD")))
          _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                                  checkpointURL: checkpointURL)
        }
        let existing = SelfProofStore(fileURL: selfProofURL).records
        let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-RETRY",
                                             eninStart: 3, eninEnd: 4,
                                             eventSigningPublicKey: DeterministicSensingCryptography()
                                               .eventSigningPublicKey(eventCode: "EXAMPLE-RETRY"))
        SelfProofCheckpointStore(fileURL: checkpointURL).save(checkpoint)
        var shouldFail = true
        let store = SelfProofStore(
          fileURL: selfProofURL,
          encodeRecords: { records in
            if shouldFail && failEncoding { throw CocoaError(.coderInvalidValue) }
            return try RecordSchemaEnvelope.encodeRecords(records)
          },
          writeData: { data, url in
            if shouldFail && !failEncoding { throw CocoaError(.fileWriteNoPermission) }
            try data.write(to: url, options: .atomic)
          }
        )
        for _ in 0..<2 {
          _ = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
          XCTAssertNotNil(store.lastPersistenceError)
          XCTAssertEqual(store.records, existing)
          XCTAssertEqual(SelfProofStore(fileURL: selfProofURL).records, existing)
          XCTAssertEqual(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint?.proofId,
                         checkpoint.proofId)
        }
        shouldFail = false
        _ = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
        XCTAssertNil(store.lastPersistenceError)
        let saved = try XCTUnwrap(store.record(forProofId: checkpoint.proofId))
        XCTAssertTrue(store.add(saved))
        XCTAssertTrue(store.add(saved))
        XCTAssertEqual(SelfProofStore(fileURL: selfProofURL).records.count, existing.count + 1)
        XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
      }
    }
  }

  func testSuspendedStoreCannotClearCheckpointUsingItsInMemoryFallback() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    try FileManager.default.createDirectory(at: selfProofURL, withIntermediateDirectories: false)
    let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "EXAMPLE-SUSPENDED",
                                         eninStart: 1, eninEnd: 2,
                                         eventSigningPublicKey: DeterministicSensingCryptography()
                                           .eventSigningPublicKey(eventCode: "EXAMPLE-SUSPENDED"))
    SelfProofCheckpointStore(fileURL: checkpointURL).save(checkpoint)
    let store = SelfProofStore(fileURL: selfProofURL)
    for _ in 0..<2 {
      _ = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
      XCTAssertTrue(store.isPersistenceSuspended)
      XCTAssertNotNil(store.lastPersistenceError)
      XCTAssertEqual(store.records.count, 1)
      XCTAssertNil(store.durableRecord(forProofId: checkpoint.proofId))
      XCTAssertNotNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
    }
    try FileManager.default.removeItem(at: selfProofURL)
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL)
    XCTAssertEqual(SelfProofStore(fileURL: selfProofURL).records.count, 1)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
  }

  func testFinalizationFailureKeepsCheckpointAndDoesNotReturnASavedRecord() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let store = SelfProofStore(fileURL: selfProofURL,
                              writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let sensing = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-STOP")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      sensing.handleDetection(enin: 1, rpid: "peer-\(index)",
                              detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    XCTAssertNil(sensing.stopSensing())
    XCTAssertNotNil(store.lastPersistenceError)
    XCTAssertNotNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL)
    XCTAssertEqual(SelfProofStore(fileURL: selfProofURL).records.count, 1)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
  }
  func testMissingUnsavedRecordDismissesWithoutSealedClaimAndKeepsSelfRecovery() throws {
    for suspended in [false, true] {
      try checkUnsavedRecord(suspended: suspended, requireParent: false)
    }
  }

  func testUnsavedParentDismissesWithoutSealedClaimOrOrphanRecovery() throws {
    for suspended in [false, true] {
      try checkUnsavedRecord(suspended: suspended, requireParent: true)
    }
  }

  private func checkUnsavedRecord(suspended: Bool, requireParent: Bool) throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let proofURL = directory.appendingPathComponent("proofs.json")
    if suspended {
      try FileManager.default.createDirectory(at: proofURL, withIntermediateDirectories: false)
    }
    let proofStore = ProofStore(fileURL: proofURL,
                                writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let selfStore = SelfProofStore(fileURL: selfProofURL,
                                   writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let sensing = recoveryCoordinator(directory: directory, store: selfStore, checkpointURL: checkpointURL,
                                      proofStore: requireParent ? proofStore : nil)
    let suiteName = "beid.persistence-test.\(UUID().uuidString)"
    let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
    defer { defaults.removePersistentDomain(forName: suiteName) }
    let app = AppCoordinator(proofStore: proofStore, sensingCoordinator: sensing,
                             registryClient: nil, userDefaults: defaults)
    app.scanPresented = true
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-UNSAVED")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      sensing.handleDetection(enin: 1, rpid: "peer-\(index)",
                              detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    let proofID = try XCTUnwrap(sensing.currentProofID)
    guard case .recording(let event, _) = sensing.phase else {
      return XCTFail("Expected active participation before requesting STOP")
    }
    XCTAssertNil(proofStore.proof(withId: proofID))
    XCTAssertNotNil(proofStore.lastPersistenceError)
    app.requestScanClose()
    let confirmation = try XCTUnwrap(app.stopConfirmSnapshot)
    XCTAssertTrue(app.scanPresented)
    XCTAssertEqual(confirmation.proofID, proofID)
    XCTAssertEqual(confirmation.event.sessionID, event.sessionID)
    XCTAssertEqual(sensing.currentProofID, proofID)
    XCTAssertNil(app.sealedSnapshot)

    app.confirmStopSensing()
    XCTAssertNil(app.stopConfirmSnapshot)
    XCTAssertFalse(app.scanPresented)
    XCTAssertNil(app.sealedSnapshot)

    let checkpoint = SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint
    if requireParent {
      XCTAssertNil(checkpoint)
    } else {
      XCTAssertEqual(checkpoint?.proofId, proofID)
    }
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL,
                            proofStore: requireParent ? ProofStore(fileURL: proofURL) : nil)
    let records = SelfProofStore(fileURL: selfProofURL).records
    if requireParent {
      XCTAssertTrue(records.isEmpty)
    } else {
      XCTAssertEqual(records.first?.proofId, proofID)
    }
  }

  func testOwnerIdentityAndLegacyRecordLinkageSurviveReconstruction() throws {
    let directory = makeTemporaryDirectory()
    let seedURL = directory.appendingPathComponent("example-seed")
    try Data((0..<32).map(UInt8.init)).write(to: seedURL, options: .atomic)
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let proofURL = directory.appendingPathComponent("proofs.json")
    let bindingURL = directory.appendingPathComponent("bindings.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let proof = Proof(eventName: "Example event", date: Date(timeIntervalSince1970: 123),
                      peersVerified: 2, eventCode: "EXAMPLE-RESTART")
    XCTAssertTrue(ProofStore(fileURL: proofURL).add(proof))
    let before = BarnardBackedSelfProofCryptography(keyStorage: FileSeedKeyStorage(fileURL: seedURL))
    let ownerKey = try before.ownerPublicKey()
    let eventKey = before.eventSigningPublicKey(eventCode: "EXAMPLE-RESTART")
    let binding = BindingRecord(
      proofId: proof.id, eventCode: "EXAMPLE-RESTART",
      walletAddress: "0x" + String(repeating: "00", count: 20),
      eventSigningPublicKey: eventKey, ownerPublicKey: ownerKey, chainId: 1,
      nonce: Data(repeating: 0, count: 16), issuedAt: "2000-01-01T00:00:00Z",
      walletSignatureHex: String(repeating: "00", count: 65),
      deviceSignature: BarnardCoreRecoverableSignature(
        r: [UInt8](repeating: 1, count: 32), s: [UInt8](repeating: 2, count: 32), v: 0))
    BindingRecordStore(fileURL: bindingURL).add(binding)
    SelfProofCheckpointStore(fileURL: checkpointURL).save(
      SelfProofCheckpoint(proofId: proof.id, eventCode: "EXAMPLE-RESTART", eninStart: 1, eninEnd: 2,
                          eventSigningPublicKey: eventKey))
    let after = BarnardBackedSelfProofCryptography(keyStorage: FileSeedKeyStorage(fileURL: seedURL))
    XCTAssertEqual(try after.ownerPublicKey(), ownerKey)
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL, cryptography: after)
    let restored = try XCTUnwrap(SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: proof.id))
    XCTAssertEqual(ProofStore(fileURL: proofURL).proofs, [proof])
    XCTAssertEqual(BindingRecordStore(fileURL: bindingURL).record(forProofId: proof.id), binding)
    XCTAssertEqual(restored.ownerPublicKeyHex, binding.ownerPublicKeyHex)
    XCTAssertEqual(restored.eventSigningPublicKeyHex, binding.eventSigningPublicKeyHex)
    XCTAssertTrue(BarnardCoreSigning.verifySelfProof(
      eventIdHash: Array(bytesFromHex(restored.eventIdHashHex)),
      eventSigningPublicKey: bytesFromHex(restored.eventSigningPublicKeyHex),
      eninStart: restored.eninStart, eninEnd: restored.eninEnd,
      ownerPublicKey: bytesFromHex(restored.ownerPublicKeyHex),
      signature: BarnardCoreRecoverableSignature(r: bytesFromHex(restored.signatureRHex),
                                               s: bytesFromHex(restored.signatureSHex),
                                               v: restored.signatureV)))
  }
  func testFailedReconciliationKeepsCheckpointAcrossReopenAndRepeatedRetries() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let checkpoint = SelfProofCheckpoint(proofId: UUID(), eventCode: "RECOVERY", eninStart: 1, eninEnd: 2,
                                         eventSigningPublicKey: DeterministicSensingCryptography()
                                           .eventSigningPublicKey(eventCode: "RECOVERY"))
    SelfProofCheckpointStore(fileURL: checkpointURL).save(checkpoint)
    let store = SelfProofStore(fileURL: selfProofURL)
    try FileManager.default.createDirectory(at: selfProofURL, withIntermediateDirectories: false)
    for _ in 0..<2 {
      _ = recoveryCoordinator(directory: directory, store: store, checkpointURL: checkpointURL)
      XCTAssertNotNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint,
                      "a failed save must keep the sole durable recovery input, even after retry")
    }
    try FileManager.default.removeItem(at: selfProofURL)
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: selfProofURL),
                            checkpointURL: checkpointURL)
    let reloaded = SelfProofStore(fileURL: selfProofURL)
    XCTAssertEqual(reloaded.records.count, 1)
    XCTAssertEqual(reloaded.records.first?.proofId, checkpoint.proofId)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
  }

  private func recoveryCoordinator(directory: URL, store: SelfProofStore,
                                   checkpointURL: URL,
                                   cryptography: any SensingCryptography = DeterministicSensingCryptography(),
                                   checkpointStore: SelfProofCheckpointStore? = nil,
                                   scheduler: (any ReportSubmissionRetryScheduler)? = nil,
                                   eventJoinControl: (any EventJoinControlling)? = nil,
                                   joinDiagnosticLog: @escaping (String) -> Void = { _ in },
                                   proofStore: ProofStore? = nil,
                                   reportProofLinkStore: ReportProofLinkStore? = nil)
    -> SensingCoordinator {
    SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: store,
      selfProofCheckpointStore: checkpointStore ?? SelfProofCheckpointStore(fileURL: checkpointURL),
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("aggregates.json")),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: cryptography,
      reportProofLinkStore: reportProofLinkStore,
      eventJoinControl: eventJoinControl ?? RecordingEventJoinControl(),
      windowCloseScheduler: scheduler,
      joinDiagnosticLog: joinDiagnosticLog,
      proofStore: proofStore
    )
  }

  func testFailedRotationRetriesOnDetectionInTheSameWindow() throws {
    try checkRotationRetry(background: false, retryInterval: 0)
  }

  func testFailedRotationIsNotWrittenAgainOnEveryDetection() throws {
    try checkRotationRetry(background: false, retryInterval: 3_600)
  }

  func testFailedRotationRetriesWhenBackgroundedWithoutAnotherDetection() throws {
    try checkRotationRetry(background: true)
  }

  private func checkRotationRetry(background: Bool, retryInterval: TimeInterval = 3_600) throws {
    let directory = makeTemporaryDirectory()
    let folder = directory.appendingPathComponent("checkpoints", isDirectory: true)
    let moved = directory.appendingPathComponent("offline", isDirectory: true)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
    let url = folder.appendingPathComponent("checkpoint.json")
    let signatures = directory.appendingPathComponent("signatures.json")
    let store = SelfProofCheckpointStore(fileURL: url, retryInterval: retryInterval)
    let live = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                   checkpointURL: url, checkpointStore: store)
    live.useDemoEventMode = false
    live.startSensing(eventCode: "RECOVERY")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      live.handleDetection(enin: 100, rpid: "peer-\(index)",
                           detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    let id = try XCTUnwrap(live.currentProofID)
    try FileManager.default.moveItem(at: folder, to: moved)
    live.handleDetection(enin: 101, rpid: "late", detectedDisplayId: DetectionFixture.displayId(device: 10))
    XCTAssertEqual(store.checkpoint?.eninEnd, 101)
    XCTAssertEqual(live.currentProofID, id)
    try FileManager.default.moveItem(at: moved, to: folder)
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: url).checkpoint?.eninEnd, 100)

    if background {
      live.checkpointOpenWindowForBackgrounding()
    } else {
      live.handleDetection(enin: 101, rpid: "later", detectedDisplayId: DetectionFixture.displayId(device: 11))
      if retryInterval > 0 {
        XCTAssertEqual(SelfProofCheckpointStore(fileURL: url).checkpoint?.eninEnd, 100)
        live.checkpointOpenWindowForBackgrounding()
      }
    }
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: url).checkpoint?.eninEnd, 101)
    XCTAssertEqual(live.currentProofID, id)
    _ = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures), checkpointURL: url)
    let record = try XCTUnwrap(SelfProofStore(fileURL: signatures).durableRecord(forProofId: id))
    XCTAssertEqual(record.eninStart, 100)
    XCTAssertEqual(record.eninEnd, 101)
  }

  func testWrongSummaryTypePreservesCheckpointButWrongRangeDoesNot() throws {
    let url = makeTemporaryDirectory().appendingPathComponent("checkpoint.json")
    let checkpoint = SelfProofCheckpoint(
      proofId: UUID(), eventCode: "RECOVERY", eninStart: 10, eninEnd: 11,
      eventSigningPublicKey: Data([1, 2])
    )
    var fields = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(checkpoint)) as? [String: Any])
    fields["aggregateSnapshot"] = [1]
    try JSONSerialization.data(withJSONObject: fields).write(to: url)
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: url).checkpoint, checkpoint)
    fields["eninEnd"] = "bad"
    try JSONSerialization.data(withJSONObject: fields).write(to: url)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: url).checkpoint)
  }

  func testSameWindowSummaryCoalescesChangesAndFlushesBeforeBackgroundClose() throws {
    let directory = makeTemporaryDirectory()
    let input = directory.appendingPathComponent("checkpoint.json")
    let signatures = directory.appendingPathComponent("signatures.json")
    let scheduler = ManualReportSubmissionRetryScheduler()
    let live = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                   checkpointURL: input, scheduler: scheduler)
    live.useDemoEventMode = false
    live.startSensing(eventCode: "RECOVERY")
    func hear(_ device: Int) {
      live.handleDetection(enin: 100, rpid: "peer-\(device)",
                           detectedDisplayId: DetectionFixture.displayId(device: device))
    }
    hear(1)
    let id = try XCTUnwrap(live.currentProofID)
    hear(2)
    let first = try Data(contentsOf: input)
    let saved = try XCTUnwrap(SelfProofCheckpointStore(fileURL: input).checkpoint?.aggregateSnapshot)
    let restored = BeidSharedKit.aggregation.decodeSessionAggregateSnapshot(encoded: saved)
    XCTAssertEqual(restored.aggregate?.deviceCount, 2)
    for _ in 0..<50 { hear(3) }
    XCTAssertEqual(try Data(contentsOf: input), first)
    scheduler.advance(by: 1)
    XCTAssertNotEqual(try Data(contentsOf: input), first)
    hear(4)
    live.checkpointOpenWindowForBackgrounding()
    let recovered = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                       checkpointURL: input)
    let summary = try XCTUnwrap(recovered.sessionAggregateSnapshot(forProofId: id))
    XCTAssertEqual(Int(summary.deviceCount), 4)
    XCTAssertEqual(Int(summary.windowCount), 1)
    scheduler.advance(by: 1)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
  }

  func testFirstWindowSurvivesRelaunchWithItsSummary() throws {
    try checkRecovery(afterWindows: 1)
  }

  func testRotationIncludesTheDetectionThatOpenedTheNextWindow() throws {
    try checkRecovery(afterWindows: 2)
  }

  private func checkRecovery(afterWindows count: Int) throws {
    let directory = makeTemporaryDirectory()
    let parents = directory.appendingPathComponent("proofs.json")
    let signatures = directory.appendingPathComponent("signatures.json")
    let input = directory.appendingPathComponent("checkpoint.json")
    let id: UUID
    do {
      let store = ProofStore(fileURL: parents)
      let live = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                     checkpointURL: input, proofStore: store)
      live.onProofCollected = { proof in
        XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
        XCTAssertTrue(store.add(proof))
      }
      live.useDemoEventMode = false
      live.startSensing(eventCode: "RECOVERY")
      for index in 0..<count {
        live.handleDetection(enin: index + 1, rpid: "peer-\(index)",
                             detectedDisplayId: DetectionFixture.displayId(device: index))
      }
      id = try XCTUnwrap(live.currentProofID)
      XCTAssertTrue(ProofStore(fileURL: parents).hasPersistedProof(withId: id))
      XCTAssertNil(live.sessionAggregateSnapshot(forProofId: id))
      XCTAssertTrue(SelfProofStore(fileURL: signatures).records.isEmpty)
      XCTAssertEqual(SelfProofCheckpointStore(fileURL: input).checkpoint?.proofId, id)
    }
    // No Stop. Reconstruct every store from disk, then repeat to catch duplicate recovery.
    for _ in 0..<2 {
      let relaunched = recoveryCoordinator(
        directory: directory, store: SelfProofStore(fileURL: signatures), checkpointURL: input,
        proofStore: ProofStore(fileURL: parents))
      let records = SelfProofStore(fileURL: signatures).records
      XCTAssertEqual(records.map(\.proofId), [id])
      XCTAssertEqual(records.first?.eninStart, 1)
      XCTAssertEqual(records.first?.eninEnd, UInt64(count))
      XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
      let summary = try XCTUnwrap(relaunched.sessionAggregateSnapshot(forProofId: id))
      XCTAssertEqual(Int(summary.deviceCount), count)
      XCTAssertEqual(Int(summary.windowCount), count)
    }
  }

  func testLeavingAndRejoiningTheSameEventRecoversThePreviousRecordBeforeStartingAnother() throws {
    let directory = makeTemporaryDirectory()
    let input = directory.appendingPathComponent("checkpoint.json")
    let parents = ProofStore(fileURL: directory.appendingPathComponent("proofs.json"))
    let signatures = directory.appendingPathComponent("signatures.json")
    let live = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                   checkpointURL: input, proofStore: parents)
    live.onProofCollected = { proof in XCTAssertTrue(parents.add(proof)) }
    live.useDemoEventMode = false
    let code = "LEAVE-AND-REJOIN"
    XCTAssertTrue(live.joinEvent(code))
    live.startSensing(eventCode: code)
    live.handleDetection(enin: 1, rpid: "first", detectedDisplayId: DetectionFixture.displayId(device: 0))
    let first = try XCTUnwrap(live.currentProofID)
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: input).checkpoint?.proofId, first)

    live.leaveEvent()
    XCTAssertTrue(live.joinEvent(code))
    live.startSensing(eventCode: code)
    XCTAssertNil(live.joinRefusalReasonKey)
    XCTAssertEqual(live.phase, .sensing)
    XCTAssertEqual(SelfProofStore(fileURL: signatures).records.map(\.proofId), [first])
    XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
    XCTAssertEqual(live.sessionAggregateSnapshot(forProofId: first)?.windowCount, 1)

    live.handleDetection(enin: 2, rpid: "second", detectedDisplayId: DetectionFixture.displayId(device: 1))
    let second = try XCTUnwrap(live.currentProofID)
    XCTAssertNotEqual(second, first)
    XCTAssertEqual(SelfProofCheckpointStore(fileURL: input).checkpoint?.proofId, second)
    XCTAssertEqual(SelfProofStore(fileURL: signatures).records.map(\.proofId), [first])
  }

  func testFailedRecordWriteLeavesNoRecoveryInput() throws {
    let directory = makeTemporaryDirectory()
    let input = directory.appendingPathComponent("checkpoint.json")
    let parents = ProofStore(fileURL: directory.appendingPathComponent("proofs.json"),
                             writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let signatures = SelfProofStore(fileURL: directory.appendingPathComponent("signatures.json"))
    let live = recoveryCoordinator(directory: directory, store: signatures, checkpointURL: input, proofStore: parents)
    live.onProofCollected = { proof in XCTAssertFalse(parents.add(proof)) }
    live.useDemoEventMode = false
    live.startSensing(eventCode: "FAILED-WRITE")
    for index in 0..<2 {
      live.handleDetection(enin: index + 1, rpid: "peer-\(index)",
                           detectedDisplayId: DetectionFixture.displayId(device: index))
      XCTAssertNotNil(live.currentProofID)
      XCTAssertNotNil(parents.lastPersistenceError)
      XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
    }
  }

  func testPendingLegacyCheckpointSurvivesAnotherStartAndRecoversWithoutASummary() throws {
    let directory = makeTemporaryDirectory()
    let input = directory.appendingPathComponent("checkpoint.json")
    let parents = ProofStore(fileURL: directory.appendingPathComponent("proofs.json"))
    let signatures = directory.appendingPathComponent("signatures.json")
    let old = Proof(eventName: "Previous", date: Date(), peersVerified: 1, eventCode: "OLD")
    XCTAssertTrue(parents.add(old))
    let key = DeterministicSensingCryptography().eventSigningPublicKey(eventCode: "OLD")
    let bytes = Data("""
      {"schemaVersion":1,"record":{"proofId":"\(old.id)","eventCode":"OLD",
       "eninStart":4,"eninEnd":5,"eventSigningPublicKey":"\(key.base64EncodedString())"}}
      """.utf8)
    try bytes.write(to: input)
    let failing = SelfProofStore(fileURL: signatures, writeData: { _, _ in throw CocoaError(.fileWriteNoPermission) })
    let blocked = recoveryCoordinator(directory: directory, store: failing, checkpointURL: input, proofStore: parents)
    blocked.useDemoEventMode = false
    blocked.startSensing(eventCode: "NEXT")
    XCTAssertEqual(blocked.joinRefusalReasonKey, "storage_recovery_required")
    XCTAssertEqual(try Data(contentsOf: input), bytes)

    let reopened = recoveryCoordinator(directory: directory, store: SelfProofStore(fileURL: signatures),
                                       checkpointURL: input, proofStore: parents)
    XCTAssertEqual(SelfProofStore(fileURL: signatures).records.map(\.proofId), [old.id])
    XCTAssertNil(reopened.sessionAggregateSnapshot(forProofId: old.id))
    XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
  }

  func testReconciliationRecoversASelfProofAfterASimulatedCrashMidSession() throws {
    let directory = makeTemporaryDirectory()
    let windowReportFileURL = directory.appendingPathComponent("window-reports.json")
    let selfProofFileURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointFileURL = directory.appendingPathComponent("self-proof-checkpoint.json")
    let ledgerFileURL = directory.appendingPathComponent("ledger.snapshot")
    let cryptography = BarnardBackedSelfProofCryptography()
    let eventCode = "TEST-CHECKPOINT-RECOVERY"

    // Before the crash: a real session reaches .recording (a wallet binding
    // would ordinarily follow, but nothing about reconciliation depends on
    // that — only on activeProofId/currentBindingEvent, which .recording
    // alone already sets) and crosses one window boundary, then is
    // abandoned without ever calling stopSensing()/reset() — simulating a
    // device kill after the point self-proof state becomes checkpointable.
    do {
      let coordinator = SensingCoordinator(
        windowReportStore: WindowReportStore(fileURL: windowReportFileURL),
        selfProofStore: SelfProofStore(fileURL: selfProofFileURL),
        selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: checkpointFileURL),
        bindingRecordStore: BindingRecordStore(
          fileURL: directory.appendingPathComponent("binding-records.json")
        ),
        sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
          fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
        ),
        unsentWindowLedgerFileURL: ledgerFileURL,
        sensingCryptography: cryptography,
        eventJoinControl: RecordingEventJoinControl()
      )
      coordinator.useDemoEventMode = false
      coordinator.startSensing(eventCode: "TEST-CHECKPOINT-RECOVERY")

      let threshold = BeidConfig.eventConfirmThreshold
      for index in 0..<threshold {
        coordinator.handleDetection(
          enin: 1,
          rpid: "peer-\(index)",
          detectedDisplayId: DetectionFixture.displayId(device: index)
        )
      }
      guard case .recording(let session, _) = coordinator.phase else {
        XCTFail("expected .recording phase before the simulated crash, got \(coordinator.phase)")
        return
      }
      XCTAssertEqual(session.id, eventCode)

      // Rotate into a second window so eninEnd advances past eninStart —
      // this is the write this test is really about: it happens from
      // inside advanceWindowBookkeepingIfNeeded/openNewWindowState, on the
      // real detection path, with no new lifecycle hook.
      coordinator.handleDetection(
        enin: 2,
        rpid: "peer-late",
        detectedDisplayId: DetectionFixture.displayId(device: threshold)
      )
      // Deliberately no stopSensing()/reset() call here.
    }

    XCTAssertTrue(
      FileManager.default.fileExists(atPath: checkpointFileURL.path),
      "a checkpoint must have been written mid-session, before the simulated crash"
    )
    XCTAssertTrue(
      SelfProofStore(fileURL: selfProofFileURL).records.isEmpty,
      "no self-proof exists yet — the simulated crash happened before session end"
    )

    // After relaunch: a fresh SensingCoordinator over the same on-device
    // files reconciles the surviving checkpoint at init.
    _ = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: windowReportFileURL),
      selfProofStore: SelfProofStore(fileURL: selfProofFileURL),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: checkpointFileURL),
      bindingRecordStore: BindingRecordStore(
        fileURL: directory.appendingPathComponent("binding-records.json")
      ),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
      ),
      unsentWindowLedgerFileURL: ledgerFileURL,
      sensingCryptography: cryptography
    )

    let recoveredStore = SelfProofStore(fileURL: selfProofFileURL)
    guard let record = recoveredStore.records.first else {
      XCTFail("expected reconciliation to recover a self-proof from the surviving checkpoint")
      return
    }
    XCTAssertEqual(recoveredStore.records.count, 1)
    XCTAssertEqual(record.eventCode, eventCode)
    XCTAssertEqual(record.eninStart, 1)
    XCTAssertEqual(record.eninEnd, 2)

    XCTAssertTrue(
      BarnardCoreSigning.verifySelfProof(
        eventIdHash: Array(bytesFromHex(record.eventIdHashHex)),
        eventSigningPublicKey: bytesFromHex(record.eventSigningPublicKeyHex),
        eninStart: record.eninStart,
        eninEnd: record.eninEnd,
        ownerPublicKey: bytesFromHex(record.ownerPublicKeyHex),
        signature: BarnardCoreRecoverableSignature(
          r: bytesFromHex(record.signatureRHex),
          s: bytesFromHex(record.signatureSHex),
          v: record.signatureV
        )
      ),
      "the reconciled self-proof must verify via Barnard's own verifier, not beid's re-derivation"
    )
    XCTAssertFalse(
      FileManager.default.fileExists(atPath: checkpointFileURL.path),
      "the checkpoint must be cleared once reconciliation produces the real record"
    )
  }

  func testReconciliationIsANoOpWhenNoCheckpointExists() {
    let directory = makeTemporaryDirectory()
    let selfProofFileURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointFileURL = directory.appendingPathComponent("self-proof-checkpoint.json")

    XCTAssertFalse(FileManager.default.fileExists(atPath: checkpointFileURL.path))

    _ = SensingCoordinator(
      windowReportStore: WindowReportStore(
        fileURL: directory.appendingPathComponent("window-reports.json")
      ),
      selfProofStore: SelfProofStore(fileURL: selfProofFileURL),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: checkpointFileURL),
      bindingRecordStore: BindingRecordStore(
        fileURL: directory.appendingPathComponent("binding-records.json")
      ),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
      ),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography()
    )

    XCTAssertTrue(
      SelfProofStore(fileURL: selfProofFileURL).records.isEmpty,
      "no checkpoint ever existed — reconciliation must not fabricate a record"
    )
  }

  func testReconciliationIsANoOpWhenAMatchingSelfProofRecordAlreadyExists() {
    let directory = makeTemporaryDirectory()
    let selfProofFileURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointFileURL = directory.appendingPathComponent("self-proof-checkpoint.json")
    let proofId = UUID()
    let eventCode = "TEST-ALREADY-RECONCILED"

    // Simulates a graceful session end that already produced the real
    // record, immediately followed by a crash before the checkpoint's own
    // clear() write could land — the exact race finalizeSelfProofIfNeeded()
    // clearing the checkpoint is meant to make vanishingly rare, not
    // impossible.
    let existingRecord = SelfProofRecord(
      proofId: proofId,
      eventCode: eventCode,
      eventIdHash: Data(repeating: 0xAB, count: 32),
      eventSigningPublicKey: Data(bytesFromHex(
        "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
      )),
      eninStart: 1,
      eninEnd: 2,
      ownerPublicKey: Data(bytesFromHex(
        "03879beac8b548009124867a99a358aeb34ff42f957f868bbc83339568b16d9c67"
      )),
      signature: BarnardCoreRecoverableSignature(
        r: [UInt8](repeating: 1, count: 32),
        s: [UInt8](repeating: 2, count: 32),
        v: 0
      )
    )
    SelfProofStore(fileURL: selfProofFileURL).add(existingRecord)
    SelfProofCheckpointStore(fileURL: checkpointFileURL).save(
      SelfProofCheckpoint(proofId: proofId, eventCode: eventCode, eninStart: 1, eninEnd: 2)
    )

    _ = SensingCoordinator(
      windowReportStore: WindowReportStore(
        fileURL: directory.appendingPathComponent("window-reports.json")
      ),
      selfProofStore: SelfProofStore(fileURL: selfProofFileURL),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: checkpointFileURL),
      bindingRecordStore: BindingRecordStore(
        fileURL: directory.appendingPathComponent("binding-records.json")
      ),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
      ),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography()
    )

    let store = SelfProofStore(fileURL: selfProofFileURL)
    XCTAssertEqual(
      store.records.count, 1,
      "a matching record already existed — reconciliation must not add a duplicate"
    )
    XCTAssertEqual(store.records.first?.id, existingRecord.id)
  }

  func testStopSensingClearsTheCheckpointAfterProducingTheRealSelfProof() {
    let directory = makeTemporaryDirectory()
    let checkpointFileURL = directory.appendingPathComponent("self-proof-checkpoint.json")
    let coordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(
        fileURL: directory.appendingPathComponent("window-reports.json")
      ),
      selfProofStore: SelfProofStore(
        fileURL: directory.appendingPathComponent("self-proofs.json")
      ),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: checkpointFileURL),
      bindingRecordStore: BindingRecordStore(
        fileURL: directory.appendingPathComponent("binding-records.json")
      ),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(
        fileURL: directory.appendingPathComponent("session-aggregate-snapshots.json")
      ),
      unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
      sensingCryptography: DeterministicSensingCryptography(),
      eventJoinControl: RecordingEventJoinControl()
    )
    coordinator.useDemoEventMode = false
    coordinator.startSensing(eventCode: "TEST-CHECKPOINT-CLEAR")

    let threshold = BeidConfig.eventConfirmThreshold
    for index in 0..<threshold {
      coordinator.handleDetection(
        enin: 1,
        rpid: "peer-\(index)",
        detectedDisplayId: DetectionFixture.displayId(device: index)
      )
    }
    coordinator.handleDetection(
      enin: 2,
      rpid: "peer-late",
      detectedDisplayId: DetectionFixture.displayId(device: threshold)
    )
    XCTAssertTrue(
      FileManager.default.fileExists(atPath: checkpointFileURL.path),
      "a checkpoint must exist mid-session, after a window rotation past .recording"
    )

    XCTAssertNotNil(coordinator.stopSensing())
    XCTAssertFalse(
      FileManager.default.fileExists(atPath: checkpointFileURL.path),
      "a graceful session end must clear the checkpoint so it is never reconciled"
    )
  }

  private func makeTemporaryDirectory() -> URL {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("self-proof-checkpoint-test-\(UUID().uuidString)", isDirectory: true)
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    } catch {
      preconditionFailure("Unable to create test directory: \(error)")
    }
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    return directory
  }
}

/// A `SensingCryptography` facade whose owner-key half is backed by a real
/// `OwnerKeyProvider` over a fixed seed, so `signSelfProof` produces
/// signatures Barnard's own `BarnardCoreSigning.verifySelfProof` accepts —
/// unlike `DeterministicSensingCryptography`, which returns fabricated,
/// non-cryptographic signature bytes. `eventSigningPublicKey(eventCode:)`
/// returns a fixed, arbitrary compressed-key-shaped byte string: the
/// self-proof message embeds it as opaque data (`SelfProofMessageLayoutTests`)
/// rather than verifying it against any real signing key, so a real
/// `BarnardIdentity` is unnecessary here.
private final class BarnardBackedSelfProofCryptography: SensingCryptography {
  private let ownerKeyProvider: OwnerKeyProvider

  init(keyStorage: any OwnerKeySeedResolving = FixedSeedKeyStorage(seed: Data((0..<32).map(UInt8.init)))) {
    ownerKeyProvider = OwnerKeyProvider(keyStorage: keyStorage, randomSource: NeverCalledRandomSource())
  }
  private let fixedEventSigningPublicKey = Data(bytesFromHex(
    "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
  ))

  func eventSigningPublicKey(eventCode: String) -> Data {
    fixedEventSigningPublicKey
  }

  func ownerPublicKey() throws -> Data {
    try ownerKeyProvider.publicKeyCompressed()
  }

  func signWindowReport(eventCode: String, bytes: Data) -> SensingRecoverableSignature {
    SensingRecoverableSignature(r: Data(repeating: 0, count: 32), s: Data(repeating: 0, count: 32), v: 0)
  }

  func signSelfProof(
    eventIdHash: Data,
    eventSigningPublicKey: Data,
    eninStart: UInt64,
    eninEnd: UInt64
  ) throws -> SensingRecoverableSignature? {
    try ownerKeyProvider.signSelfProof(
      eventIdHash: eventIdHash,
      eventSigningPublicKey: eventSigningPublicKey,
      eninStart: eninStart,
      eninEnd: eninEnd
    ).map { SensingRecoverableSignature(barnardCore: $0) }
  }

  func signWalletAcknowledgement(
    walletAddress: Data,
    walletSignature: Data
  ) throws -> SensingRecoverableSignature? {
    nil
  }
}

private struct FileSeedKeyStorage: OwnerKeySeedResolving {
  let fileURL: URL

  func bytes(forKey key: String) -> [UInt8]? {
    (try? Data(contentsOf: fileURL)).map(Array.init)
  }

  func setBytes(_ bytes: [UInt8], forKey key: String) {
    XCTFail("the example seed is already stored")
  }

  func resolveSeed(forKey key: String, randomSource: any OwnerKeyRandomBytesGenerating) throws -> [UInt8] {
    Array(try Data(contentsOf: fileURL))
  }
}

private struct FixedSeedKeyStorage: OwnerKeySeedResolving {
  let seed: Data

  func bytes(forKey key: String) -> [UInt8]? {
    Array(seed)
  }

  func setBytes(_ bytes: [UInt8], forKey key: String) {}
  func resolveSeed(forKey key: String, randomSource: any OwnerKeyRandomBytesGenerating) throws -> [UInt8] { Array(seed) }
}

private struct NeverCalledRandomSource: BarnardCoreRandomSource, OwnerKeyRandomBytesGenerating {
  func randomBytes(count: Int) -> [UInt8] {
    XCTFail("randomSource must not be used when a seed is already stored")
    return [UInt8](repeating: 0, count: count)
  }
}

private func bytesFromHex(_ hex: String) -> [UInt8] {
  stride(from: 0, to: hex.count, by: 2).map { offset in
    let start = hex.index(hex.startIndex, offsetBy: offset)
    let end = hex.index(start, offsetBy: 2)
    return UInt8(hex[start..<end], radix: 16)!
  }
}

// MARK: - Clock moves back, and window signing failures

final class FailingWindowSignatureCryptography: SensingCryptography {
  private let inner: any SensingCryptography
  var failsWindowSignature = false
  private(set) var signedWindowPayloads: [Data] = []
  private(set) var failedWindowSignatures = 0

  init(inner: any SensingCryptography = BarnardBackedSelfProofCryptography()) { self.inner = inner }

  func eventSigningPublicKey(eventCode: String) throws -> Data { try inner.eventSigningPublicKey(eventCode: eventCode) }
  func ownerPublicKey() throws -> Data { try inner.ownerPublicKey() }
  func signWindowReport(eventCode: String, bytes: Data) throws -> SensingRecoverableSignature {
    if failsWindowSignature {
      failedWindowSignatures += 1
      throw CocoaError(.fileReadNoPermission)
    }
    signedWindowPayloads.append(bytes)
    return try inner.signWindowReport(eventCode: eventCode, bytes: bytes)
  }
  func signSelfProof(
    eventIdHash: Data, eventSigningPublicKey: Data, eninStart: UInt64, eninEnd: UInt64
  ) throws -> SensingRecoverableSignature? {
    try inner.signSelfProof(eventIdHash: eventIdHash, eventSigningPublicKey: eventSigningPublicKey,
                            eninStart: eninStart, eninEnd: eninEnd)
  }
  func signWalletAcknowledgement(walletAddress: Data, walletSignature: Data) throws -> SensingRecoverableSignature? {
    nil
  }
}

extension SelfProofCheckpointRecoveryTests {
  func testClockMovingForwardSavesTheSelfProofAndAdmitsTheNextJoin() throws {
    try assertNextJoinIsAdmitted(windows: [100, 101], expectedRange: (100, 101))
  }

  func testClockSetBackSavesTheSelfProofAndAdmitsTheNextJoin() throws {
    try assertNextJoinIsAdmitted(windows: [100, 99], expectedRange: (99, 100))
  }

  func testClockSetBackAfterALaterWindowKeepsEveryWindowInTheRange() throws {
    try assertNextJoinIsAdmitted(windows: [100, 101, 99], expectedRange: (99, 101))
    try assertNextJoinIsAdmitted(windows: [100, 99, 100], expectedRange: (99, 100))
  }

  /// A phone that an earlier version left with a reversed range has to recover after an update.
  func testStoredCheckpointWithAReversedRangeIsRepairedAndTheNextJoinIsAdmitted() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let cryptography = BarnardBackedSelfProofCryptography()
    let proofID = UUID()
    SelfProofCheckpointStore(fileURL: checkpointURL).save(
      SelfProofCheckpoint(proofId: proofID, eventCode: "EXAMPLE-FIRST", eninStart: 100, eninEnd: 99,
                          eventSigningPublicKey: cryptography.eventSigningPublicKey(eventCode: "EXAMPLE-FIRST")))

    let sensing = recoveryCoordinator(
      directory: directory, store: SelfProofStore(fileURL: selfProofURL), checkpointURL: checkpointURL,
      cryptography: cryptography)

    let records = SelfProofStore(fileURL: selfProofURL).records
    XCTAssertEqual(records.map(\.proofId), [proofID])
    XCTAssertEqual(records.first?.eninStart, 99)
    XCTAssertEqual(records.first?.eninEnd, 100)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-NEXT")
    XCTAssertNil(sensing.joinRefusalReasonKey)
    _ = sensing.stopSensing()
  }

  func testOrderedLegacyCheckpointIncludesTheLinkedWindowBeforeAClockRollback() throws {
    let directory = makeTemporaryDirectory()
    let input = directory.appendingPathComponent("checkpoint.json")
    let signatures = directory.appendingPathComponent("self-proofs.json")
    let cryptography = BarnardBackedSelfProofCryptography()
    let proofID = UUID()
    // The first and last observations were 100 and 101, with 102 in between.
    SelfProofCheckpointStore(fileURL: input).save(
      SelfProofCheckpoint(proofId: proofID, eventCode: "EXAMPLE-FIRST", eninStart: 100, eninEnd: 101,
                          eventSigningPublicKey: cryptography.eventSigningPublicKey(eventCode: "EXAMPLE-FIRST")))
    let windows = WindowReportStore(fileURL: directory.appendingPathComponent("windows.json"))
    let links = ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json"))
    for (enin, owner) in [(102, proofID), (99, UUID())] {
      let id = UUID()
      _ = try windows.add(WindowReport(
        id: id, eventCode: "EXAMPLE-FIRST", enin: enin, peerCount: 1, commit: Data([0]),
        signature: SensingRecoverableSignature(r: Data([1]), s: Data([1]), v: 0)))
      try links.add(windowId: id, proofId: owner)
    }

    _ = recoveryCoordinator(
      directory: directory, store: SelfProofStore(fileURL: signatures), checkpointURL: input,
      cryptography: cryptography, reportProofLinkStore: links)

    let record = try XCTUnwrap(SelfProofStore(fileURL: signatures).durableRecord(forProofId: proofID))
    XCTAssertEqual(record.eninStart, 100)
    XCTAssertEqual(record.eninEnd, 102)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: input).checkpoint)
  }

  func testReversedCheckpointRecoversEverySavedWindowOfItsOwnProof() throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let cryptography = BarnardBackedSelfProofCryptography()
    let proofID = UUID()
    SelfProofCheckpointStore(fileURL: checkpointURL).save(
      SelfProofCheckpoint(proofId: proofID, eventCode: "EXAMPLE-FIRST", eninStart: 100, eninEnd: 94,
                          eventSigningPublicKey: cryptography.eventSigningPublicKey(eventCode: "EXAMPLE-FIRST")))
    let windows = WindowReportStore(fileURL: directory.appendingPathComponent("windows.json"))
    let links = ReportProofLinkStore(fileURL: directory.appendingPathComponent("links.json"))
    // 106 belongs to this Proof, 120 to another one, 130 to none.
    for (enin, owner) in [(106, proofID), (120, UUID()), (130, nil)] as [(Int, UUID?)] {
      let id = UUID()
      _ = try windows.add(WindowReport(
        id: id, eventCode: "EXAMPLE-FIRST", enin: enin, peerCount: 1, commit: Data([0]),
        signature: SensingRecoverableSignature(r: Data([1]), s: Data([1]), v: 0)))
      if let owner { try links.add(windowId: id, proofId: owner) }
    }

    _ = recoveryCoordinator(
      directory: directory, store: SelfProofStore(fileURL: selfProofURL), checkpointURL: checkpointURL,
      cryptography: cryptography, reportProofLinkStore: links)

    let record = SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: proofID)
    XCTAssertEqual(record?.eninStart, 94)
    XCTAssertEqual(record?.eninEnd, 106)
    XCTAssertNil(SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint)
  }

  private func assertNextJoinIsAdmitted(windows: [Int], expectedRange: (UInt64, UInt64)) throws {
    let directory = makeTemporaryDirectory()
    let selfProofURL = directory.appendingPathComponent("self-proofs.json")
    let checkpointURL = directory.appendingPathComponent("checkpoint.json")
    let sensing = recoveryCoordinator(
      directory: directory, store: SelfProofStore(fileURL: selfProofURL), checkpointURL: checkpointURL,
      cryptography: BarnardBackedSelfProofCryptography())
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-FIRST")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      sensing.handleDetection(enin: windows[0], rpid: "example-peer-\(index)",
                              detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    let proofID = try XCTUnwrap(sensing.currentProofID, "setup: the session must be recording")
    for (offset, window) in windows.dropFirst().enumerated() {
      sensing.handleDetection(
        enin: window, rpid: "example-later-peer-\(offset)",
        detectedDisplayId: DetectionFixture.displayId(device: BeidConfig.eventConfirmThreshold + offset))
    }
    _ = sensing.stopSensing()

    let record = SelfProofStore(fileURL: selfProofURL).durableRecord(forProofId: proofID)
    XCTAssertNotNil(record, "the ended session needs its self-proof")
    XCTAssertEqual(record?.eninStart, expectedRange.0, "the range starts at the lowest window")
    XCTAssertEqual(record?.eninEnd, expectedRange.1, "the range ends at the highest window")
    let left = SelfProofCheckpointStore(fileURL: checkpointURL).checkpoint
    XCTAssertNil(left, "no checkpoint may be left, found \(String(describing: left.map { ($0.eninStart, $0.eninEnd) }))")

    sensing.startSensing(eventCode: "EXAMPLE-NEXT")
    XCTAssertNil(sensing.joinRefusalReasonKey, "next join on the same run")
    XCTAssertEqual(sensing.phase, .sensing)
    _ = sensing.stopSensing()

    let relaunched = recoveryCoordinator(
      directory: directory, store: SelfProofStore(fileURL: selfProofURL), checkpointURL: checkpointURL,
      cryptography: BarnardBackedSelfProofCryptography())
    relaunched.useDemoEventMode = false
    relaunched.startSensing(eventCode: "EXAMPLE-NEXT")
    XCTAssertNil(relaunched.joinRefusalReasonKey, "next join after a relaunch")
    _ = relaunched.stopSensing()
  }

  func testSignedWindowHoldsOnlyItsOwnPeers() throws {
    try assertSecondWindowHoldsOnlyItsOwnPeers(signingFailsAtBoundary: false)
  }

  func testFailedWindowSignatureDoesNotMovePeersIntoTheNextWindow() throws {
    try assertSecondWindowHoldsOnlyItsOwnPeers(signingFailsAtBoundary: true)
  }

  private func assertSecondWindowHoldsOnlyItsOwnPeers(signingFailsAtBoundary: Bool) throws {
    let directory = makeTemporaryDirectory()
    let cryptography = FailingWindowSignatureCryptography()
    let sensing = recoveryCoordinator(
      directory: directory,
      store: SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json")),
      checkpointURL: directory.appendingPathComponent("checkpoint.json"), cryptography: cryptography)
    sensing.useDemoEventMode = false
    sensing.startSensing(eventCode: "EXAMPLE-WINDOWS")
    for index in 0..<BeidConfig.eventConfirmThreshold {
      sensing.handleDetection(enin: 100, rpid: "first-window-peer-\(index)",
                              detectedDisplayId: DetectionFixture.displayId(device: index))
    }
    _ = try XCTUnwrap(sensing.currentProofID, "setup: the session must be recording")
    cryptography.failsWindowSignature = signingFailsAtBoundary
    sensing.handleDetection(enin: 101, rpid: "second-window-peer",
                            detectedDisplayId: DetectionFixture.displayId(device: BeidConfig.eventConfirmThreshold))
    cryptography.failsWindowSignature = false
    _ = sensing.stopSensing()

    let last = try XCTUnwrap(cryptography.signedWindowPayloads.last)
    let text = String(decoding: last, as: UTF8.self)
    XCTAssertEqual(cryptography.signedWindowPayloads.count, signingFailsAtBoundary ? 1 : 2)
    XCTAssertTrue(text.contains("second-window-peer"))
    XCTAssertFalse(text.contains("first-window-peer"), "window 101 is signed with peers of window 100")
  }
}
