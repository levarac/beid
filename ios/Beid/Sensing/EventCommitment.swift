// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import Foundation

/// `commit = H(event signing key ‖ owner key ‖ salt)` — the opaque
/// per-event identity commitment carried on peer sightings (whitepaper
/// §3.2, `docs/specs/scan-protocol-model.md` §5). No wallet address ever
/// appears in it; contents are revealed only to a later verifier.
///
/// The 32-byte result is sent. `SensingCoordinator.closeWindow` passes it to
/// `ReportSubmissionRuntime`, which puts it in every submitted observation as
/// payload field 5 (`MutualSensingObservation.kt`); the per-window report
/// queue keeps it too. The salt is not sent. The exact input byte layout
/// (salt derivation/length, field order) is still not finalized —
/// `docs/specs/scan-slice2-redesign.md` §11.
enum EventCommitment {
  static func compute(eventSigningKey: Data, ownerKey: Data, salt: Data) -> Data {
    let message = Array(eventSigningKey) + Array(ownerKey) + Array(salt)
    return Data(BarnardCoreCrypto.sha256(message))
  }
}
