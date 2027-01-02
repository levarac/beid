// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// In-progress self-proof state (`docs/specs/session-end-finalization.md`
/// §7.1 Option B, §8.3), saved at recording start and on real window rotation
/// so a relaunch before a normal Stop can recover the self-proof
/// (`SensingCoordinator.reconcileSelfProofCheckpointIfNeeded()`).
///
/// Deliberately not added as fields on `SelfProofRecord` (spec §5) — this is
/// intermediate, in-progress state, cleared the moment a real
/// `SelfProofRecord` exists for `proofId`, either because the session ended
/// gracefully or because reconciliation itself just produced one.
struct SelfProofCheckpoint: Codable, Equatable {
  let proofId: UUID
  let eventCode: String
  let eninStart: UInt64
  let eninEnd: UInt64
  let eventSigningPublicKey: Data?
  /// The same portable aggregate used by the Record. Older checkpoints omit it.
  let aggregateSnapshot: String?

  init(from decoder: Decoder) throws {
    let fields = try decoder.container(keyedBy: CodingKeys.self)
    proofId = try fields.decode(UUID.self, forKey: .proofId)
    eventCode = try fields.decode(String.self, forKey: .eventCode)
    eninStart = try fields.decode(UInt64.self, forKey: .eninStart)
    eninEnd = try fields.decode(UInt64.self, forKey: .eninEnd)
    eventSigningPublicKey = try fields.decodeIfPresent(Data.self, forKey: .eventSigningPublicKey)
    aggregateSnapshot = try? fields.decode(String.self, forKey: .aggregateSnapshot)
  }

  init(
    proofId: UUID, eventCode: String, eninStart: UInt64, eninEnd: UInt64,
    eventSigningPublicKey: Data? = nil, aggregateSnapshot: String? = nil
  ) {
    self.proofId = proofId
    self.eventCode = eventCode
    self.eninStart = eninStart
    self.eninEnd = eninEnd
    self.eventSigningPublicKey = eventSigningPublicKey
    self.aggregateSnapshot = aggregateSnapshot
  }
}
