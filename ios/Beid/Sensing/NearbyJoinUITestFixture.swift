// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

#if DEBUG
import Barnard
import BarnardCore
import BeidSharedKit
import Security
import SwiftUI

/// Permit only a fixture's saved configuration. Never query the live registry.
final class SavedRecordsOnlyFixtureProvider: EventDefinitionContextProvider {
  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    completion(nil, nil)
  }
}

/// A seeded receiver snapshot and recording native effects for beid#579.
/// The card, Button, tap helper, permission callback, and shared issuer remain
/// production code. This fixture does not exercise BLE or registry transport.
@MainActor
enum NearbyJoinUITestFixture {
  static var isEnabled: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && arguments.contains("-beid-nearby-join-fixture")
  }

  static let engine = NearbyJoinUITestEngine()
  static let eventId = "5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195"
  static let hash = "9adc61d60dda843e"

  static func makeCoordinator() -> SensingCoordinator {
    let arguments = ProcessInfo.processInfo.arguments
    let now = Int64(Date().timeIntervalSince1970)
    let store = ExportedKotlinPackages.org.levarac.parallax.discovery.createNearbyEventDiscoveryStore()
    _ = ExportedKotlinPackages.org.levarac.parallax.discovery.recordNearbyEventRadioSelfVerifiedEnvelopeFromHex(
      store: store, peripheralId: "nearby-ui-fixture", eventDisplayName: "Sample gathering",
      eventCodeHashHex: hash, rawContainerHex: "03000004",
      relayHopCount: 0, relayExpiresAtEnin: 10, eninSeconds: 300,
      agreesWithRegistry: false,
      additionalNamesOmitted: false, additionalEventsOmitted: false, observedAtEpochMillis: now * 1_000
    )
    if !arguments.contains("-beid-nearby-unverified-fixture") {
      guard let attempt = ExportedKotlinPackages.org.levarac.parallax.discovery
        .beginNearbyEventRegistryResolutionFromHex(store: store, eventCodeHashHex: hash)
      else { preconditionFailure("Expected fixture registry resolution") }
      _ = ExportedKotlinPackages.org.levarac.parallax.discovery.completeNearbyEventRegistryResolutionFromHex(
        store: store, attempt: attempt, result: .VERIFIED,
        resolvedEventIdHex: eventId, verifiedDefinitionJoinMode: .OPEN,
        verifiedDefinitionEventIdHex: eventId, verifiedDefinitionEventCodeHashHex: hash,
        envelopeAgreesWithRegistry: true,
        verifiedDefinitionHashHex: String(repeating: "ab", count: 32),
        registryBlockHashHex: String(repeating: "cd", count: 32),
        verifiedDefinitionValidFromEpochSeconds: now - 60,
        verifiedDefinitionValidUntilEpochSeconds: now + 3_600
      )
    }
    // Candidates are listed by ascending code hash, so these follow the first.
    let additionalEvents = [
      (name: "Second sample event", hash: "eba7269617297b3b", id: String(repeating: "23", count: 32)),
      (name: "Third sample event", hash: "eec83231388ba5f6", id: String(repeating: "71", count: 32)),
      (name: "Fourth sample event", hash: "ef10d747dfd582f6", id: String(repeating: "d1", count: 32))
    ]
    let additionalCount = arguments.contains("-beid-nearby-four-fixture") ? 3
      : arguments.contains("-beid-nearby-three-fixture") ? 2
      : arguments.contains("-beid-nearby-multiple-fixture") ? 1 : 0
    for other in additionalEvents.prefix(additionalCount) {
      _ = ExportedKotlinPackages.org.levarac.parallax.discovery.recordNearbyEventRadioSelfVerifiedEnvelopeFromHex(
        store: store, peripheralId: "sample-\(other.hash)", eventDisplayName: other.name,
        eventCodeHashHex: other.hash, rawContainerHex: "03000004",
        relayHopCount: 0, relayExpiresAtEnin: 10, eninSeconds: 300,
        agreesWithRegistry: false,
        additionalNamesOmitted: false, additionalEventsOmitted: false, observedAtEpochMillis: now * 1_000
      )
      guard let otherAttempt = ExportedKotlinPackages.org.levarac.parallax.discovery
        .beginNearbyEventRegistryResolutionFromHex(store: store, eventCodeHashHex: other.hash)
      else { preconditionFailure("Expected sample registration request") }
      _ = ExportedKotlinPackages.org.levarac.parallax.discovery.completeNearbyEventRegistryResolutionFromHex(
        store: store, attempt: otherAttempt, result: .VERIFIED,
        resolvedEventIdHex: other.id, verifiedDefinitionJoinMode: .OPEN,
        verifiedDefinitionEventIdHex: other.id, verifiedDefinitionEventCodeHashHex: other.hash,
        envelopeAgreesWithRegistry: true,
        verifiedDefinitionHashHex: String(repeating: "ab", count: 32),
        registryBlockHashHex: String(repeating: "cd", count: 32),
        verifiedDefinitionValidFromEpochSeconds: now - 60,
        verifiedDefinitionValidUntilEpochSeconds: now + 3_600
      )
    }
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("nearby-ui-\(UUID().uuidString)")
    let deviceSecretStore: DeviceSecretKeychainStore
    if arguments.contains("-beid-device-key-unavailable-fixture") {
      deviceSecretStore = DeviceSecretKeychainStore(keychain: UnavailableUITestDeviceSecretKeychain())
    } else {
      deviceSecretStore = .shared
    }
    let cryptography = BarnardSensingCryptography(deviceSecretStore: deviceSecretStore)
    var submission: ReportSubmissionRuntime?
    if arguments.contains("-beid-nearby-sending-choice") {
      guard let defaults = UserDefaults(suiteName: "nearby-ui-\(UUID().uuidString)") else {
        preconditionFailure("Expected isolated sending permission")
      }
      submission = ReportSubmissionRuntime.makeIfEnabled(
        eventSigningCryptography: cryptography, definitionProvider: SavedRecordsOnlyFixtureProvider(),
        fileURL: directory.appendingPathComponent("submissions.json"), noticeDefaults: defaults
      )
    }
    let coordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: SelfProofStore(fileURL: directory.appendingPathComponent("proofs.json")),
      selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json")),
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("aggregate.json")),
      unsentWindowLedgerRuntime: nil,
      sensingCryptography: cryptography,
      reportSubmissionRuntime: submission,
      eventJoinControl: engine,
      nearbyDiscoveryStore: store,
      participantRelayControl: engine
    )
    coordinator.useDemoEventMode = false
    return coordinator
  }
}

/// Fails before any device-secret bytes can be read or generated.
private struct UnavailableUITestDeviceSecretKeychain: BeidKeychainAccessing {
  func read(service: String, account: String) -> BeidKeychainReadResult {
    .failure(errSecInteractionNotAllowed)
  }
  func add(_ write: BeidKeychainWrite) -> OSStatus { errSecInteractionNotAllowed }
  func write(_ write: BeidKeychainWrite) -> OSStatus { errSecInteractionNotAllowed }
  func remove(service: String, account: String) -> OSStatus { errSecInteractionNotAllowed }
  func attributes(service: String, account: String) -> BeidKeychainItemAttributes? { nil }
}

/// Records only actual native join calls; no phase or tap callback writes this receipt.
final class NearbyJoinUITestEngine: ObservableObject, EventJoinControlling, ParticipantRelayControlling {
  @Published private(set) var receipt = "joins=0 event=none"
  private var joinCount = 0
  private var eventCode: String?
  var onEvent: ((BarnardEvent) -> Void)?
  var onDebugEvent: ((BarnardDebugEvent) -> Void)?

  func requestJoinPermissions(_ completion: @escaping (Bool, Bool) -> Void) { completion(true, true) }
  func startDiscoveryScan() {}
  func stopDiscoveryScan() {}
  func joinAndStart(_ context: ExportedKotlinPackages.org.levarac.parallax.discovery.RegistryVerifiedJoinContext) {
    joinCount += 1
    eventCode = context.joinCode
    receipt = "joins=\(joinCount) event=\(context.joinCode)"
  }
  func resumeAutomaticOperation(
    for context: ExportedKotlinPackages.org.levarac.parallax.discovery.RegistryVerifiedJoinContext
  ) {}
  func leaveJoinedEvent() { eventCode = nil }
  func stopAutomaticOperation() {}
  func currentJoinedEventCode() -> String? { eventCode }
  func setParticipantRelayVerifier(_ verifier: (any BarnardRelayVerifier)?) {}
  func advanceParticipantRelay() {}
}

@MainActor
struct NearbyJoinUITestReceipt: View {
  @ObservedObject private var engine = NearbyJoinUITestFixture.engine

  var body: some View {
    Text(verbatim: engine.receipt)
      .font(DS.Font.meta)
      .accessibilityIdentifier("fixture.nearby-join.receipt")
  }
}
#endif
