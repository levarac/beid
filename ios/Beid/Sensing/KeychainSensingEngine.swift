// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Barnard
import BarnardCore
import BeidSharedKit

/// Defers SDK construction until the device secret has been resolved. Both
/// sensing ports share the same checked storage and the same radio instance.
final class KeychainSensingEngine: EventJoinControlling, ParticipantRelayControlling {
  var onEvent: ((BarnardEvent) -> Void)? {
    didSet { engine?.onEvent = onEvent }
  }
  var onDebugEvent: ((BarnardDebugEvent) -> Void)? {
    didSet { engine?.onDebugEvent = onDebugEvent }
  }

  var onB002ReadResponse: ((BarnardB002ReadResponse) -> Void)? {
    didSet { engine?.onB002ReadResponse = onB002ReadResponse }
  }

  private let store: DeviceSecretKeychainStore
  private var storage: ResolvedDeviceSecretStorage?
  private var engine: BarnardEngine?

  init(store: DeviceSecretKeychainStore) {
    self.store = store
  }

  func prepare() throws {
    prepare(storage: try store.resolve())
  }

  func prepare(storage resolved: ResolvedDeviceSecretStorage) {
    guard storage != resolved else { return }
    engine?.onB002ReadResponse = nil
    engine?.stopAutomaticOperation()
    let engine = BarnardEngine(keyStorage: resolved)
    engine.onEvent = onEvent
    engine.onDebugEvent = onDebugEvent
    engine.onB002ReadResponse = onB002ReadResponse
    self.engine = engine
    storage = resolved
  }

  func requestJoinPermissions(_ completion: @escaping (Bool, Bool) -> Void) {
    engine?.requestJoinPermissions(completion)
  }

  func startDiscoveryScan() { engine?.startDiscoveryScan() }
  func stopDiscoveryScan() { engine?.stopDiscoveryScan() }

  func joinAndStart(
    _ context: ExportedKotlinPackages.org.levarac.parallax.discovery.RegistryVerifiedJoinContext
  ) {
    engine?.joinAndStart(context)
  }

  func resumeAutomaticOperation(
    for context: ExportedKotlinPackages.org.levarac.parallax.discovery.RegistryVerifiedJoinContext
  ) {
    engine?.resumeAutomaticOperation(for: context)
  }

  func leaveJoinedEvent() { engine?.leaveJoinedEvent() }
  func stopAutomaticOperation() { engine?.stopAutomaticOperation() }
  func currentJoinedEventCode() -> String? { engine?.currentJoinedEventCode() }

  func setParticipantRelayVerifier(_ verifier: (any BarnardRelayVerifier)?) {
    engine?.setParticipantRelayVerifier(verifier)
  }

  func advanceParticipantRelay() { engine?.advanceParticipantRelay() }
}
