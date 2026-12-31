// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation

/// Local display metadata only. An earlier process left a real window open.
/// A signing checkpoint can survive a normal end and is independent of this.
struct RecordingWindowSaves: Hashable, Codable {
  static let launchID = UUID()
  var openLaunchID: UUID?
  // Without an explicit local-only marker a report cannot prove a capture was saved.
  var localReportsOnly: Bool?
  private(set) var saved: Set<UUID> = []
  private(set) var failed: Set<UUID> = []
  private(set) var enins: [UUID: Int]?

  // Backgrounding can close more than one capture in the same interval.
  // Keep the IDs for retries. Older recordings have only those IDs.
  var intervalCounts: (saved: Int, failed: Int) {
    let tally = BeidSharedKit.report.WindowSaveTally()
    func interval(_ id: UUID) -> String {
      enins?[id].map { String($0) } ?? id.uuidString
    }
    for id in saved { tally.record(windowId: interval(id), saved: true) }
    for id in failed { tally.record(windowId: interval(id), saved: false) }
    return (Int(tally.savedCount), Int(tally.failedCount))
  }

  var hasIntervalLoss: Bool { !failed.isEmpty && intervalCounts.failed > 0 }

  func mayBeMissingEnd(in launch: UUID = Self.launchID) -> Bool {
    guard let openLaunchID else { return false }
    return openLaunchID != launch
  }

  mutating func record(_ id: UUID, saved didSave: Bool, enin: Int? = nil) {
    if let enin {
      if enins == nil { enins = [:] }
      enins?[id] = enin
    }
    let tally = BeidSharedKit.report.WindowSaveTally()
    for window in saved { tally.record(windowId: window.uuidString, saved: true) }
    for window in failed { tally.record(windowId: window.uuidString, saved: false) }
    tally.record(windowId: id.uuidString, saved: didSave)
    saved = Set((0..<tally.savedCount).compactMap { tally.savedAt(index: $0).flatMap(UUID.init(uuidString:)) })
    failed = Set((0..<tally.failedCount).compactMap { tally.failedAt(index: $0).flatMap(UUID.init(uuidString:)) })
  }
}

/// A locally collected proof of attendance. No server or chain calls in this
/// slice — proofs live only in `ProofStore`'s on-device JSON file.
/// `signatureState` is optional enrichment (see `ProofSignatureState`): a
/// proof is stored the instant BLE evidence resolves, regardless of it.
struct Proof: Identifiable, Codable, Hashable {
  let id: UUID
  let eventName: String
  let date: Date
  let method: String
  /// `var`, not `let`: under the merged `.recording` phase this grows in
  /// place while a proof is being recorded — see `ProofStore
  /// .updatePeersVerified(for:to:)` and `docs/specs/scan-slice2-redesign.md`
  /// §4.6.
  var peersVerified: Int
  let gradientSeed: Int
  var signatureState: ProofSignatureState
  var windowSaves: RecordingWindowSaves?
  /// The event join code this proof was recorded under (beid#137, DECISIONS
  /// 2026-08-09 "#137 は履歴スコープを採り、Proof に eventCode を optional で追加
  /// する"). `nil` for any proof persisted before this field existed —
  /// `Proof.init(from:)` already tolerates a *missing field* the same way
  /// it does for `signatureState` below (`decodeIfPresent`, no schema
  /// version marker). This is deliberately `String?`, never a required
  /// field, and deliberately decoded with `decodeIfPresent`, never by
  /// adding a case to an existing enum: `Proof.init(from:)` tolerates a
  /// missing *field* today but not an unknown *enum case*, and this stays
  /// inside that documented tolerance rather than widening it. See beid#155
  /// for the still-open, general schema-versioning question this does not
  /// attempt to solve. Used by the "Recorded on device"
  /// row to filter `WindowReportStore.reports`; `nil` here means that row
  /// renders as "not yet available," the same honest-gap treatment as the
  /// rows that have no data source at all yet — never a false zero.
  let eventCode: String?
  var selfProofDiscardedForKeyChange: Bool
  var selfProofDiscardReason: EventSigningDiscardReason?
  var signingKeyChangeNoticeAcknowledged: Bool

  init(
    id: UUID = UUID(),
    eventName: String,
    date: Date,
    method: String = "Bluetooth Sensing",
    peersVerified: Int,
    gradientSeed: Int? = nil,
    signatureState: ProofSignatureState = .notRequested,
    eventCode: String? = nil,
    selfProofDiscardedForKeyChange: Bool = false,
    selfProofDiscardReason: EventSigningDiscardReason? = nil,
    signingKeyChangeNoticeAcknowledged: Bool = false
  ) {
    self.id = id
    self.eventName = eventName
    self.date = date
    self.method = method
    self.peersVerified = peersVerified
    self.gradientSeed = gradientSeed ?? Self.deterministicSeed(for: eventCode ?? eventName)
    self.signatureState = signatureState
    self.eventCode = eventCode
    self.selfProofDiscardedForKeyChange = selfProofDiscardedForKeyChange
    self.selfProofDiscardReason = selfProofDiscardReason
    self.signingKeyChangeNoticeAcknowledged = signingKeyChangeNoticeAcknowledged
  }

  /// Fixed, non-process-seeded hash (FNV-1a, 64-bit, over UTF-8 bytes) for
  /// the default `gradientSeed` derivation (beid#219). `String.hashValue`
  /// and `Hasher` are seeded per process (SE-0206) and must never be used
  /// here — that randomization is exactly what made pre-fix `gradientSeed`
  /// values unstable across app launches for the same event.
  private static func deterministicSeed(for input: String) -> Int {
    var hash: UInt64 = 0xcbf2_9ce4_8422_2325
    let prime: UInt64 = 0x100_0000_01b3
    for byte in input.utf8 {
      hash ^= UInt64(byte)
      hash = hash &* prime
    }
    return Int(bitPattern: UInt(hash))
  }

  private enum CodingKeys: String, CodingKey {
    case id, eventName, date, method, peersVerified, gradientSeed, signatureState, eventCode
    case selfProofDiscardedForKeyChange, signingKeyChangeNoticeAcknowledged
    case selfProofDiscardReason, windowSaves
  }

  /// Custom `init(from:)` so proofs persisted before `signatureState` or
  /// `eventCode` existed keep decoding instead of tripping
  /// `ProofStore.load()`'s broad `try?` and silently discarding every
  /// previously stored proof.
  init(from decoder: Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    id = try container.decode(UUID.self, forKey: .id)
    eventName = try container.decode(String.self, forKey: .eventName)
    date = try container.decode(Date.self, forKey: .date)
    method = try container.decode(String.self, forKey: .method)
    peersVerified = try container.decode(Int.self, forKey: .peersVerified)
    gradientSeed = try container.decode(Int.self, forKey: .gradientSeed)
    signatureState = try container.decodeIfPresent(ProofSignatureState.self, forKey: .signatureState) ?? .notRequested
    eventCode = try container.decodeIfPresent(String.self, forKey: .eventCode)
    selfProofDiscardedForKeyChange = try container.decodeIfPresent(Bool.self, forKey: .selfProofDiscardedForKeyChange) ?? false
    windowSaves = try? container.decode(RecordingWindowSaves.self, forKey: .windowSaves)
    selfProofDiscardReason = try container.decodeIfPresent(EventSigningDiscardReason.self, forKey: .selfProofDiscardReason)
    signingKeyChangeNoticeAcknowledged = try container.decodeIfPresent(Bool.self, forKey: .signingKeyChangeNoticeAcknowledged) ?? false
  }

  func encode(to encoder: Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(id, forKey: .id)
    try container.encode(eventName, forKey: .eventName)
    try container.encode(date, forKey: .date)
    try container.encode(method, forKey: .method)
    try container.encode(peersVerified, forKey: .peersVerified)
    try container.encode(gradientSeed, forKey: .gradientSeed)
    try container.encode(signatureState, forKey: .signatureState)
    try container.encodeIfPresent(eventCode, forKey: .eventCode)
    try container.encode(selfProofDiscardedForKeyChange, forKey: .selfProofDiscardedForKeyChange)
    try container.encodeIfPresent(windowSaves, forKey: .windowSaves)
    try container.encodeIfPresent(selfProofDiscardReason, forKey: .selfProofDiscardReason)
    try container.encode(signingKeyChangeNoticeAcknowledged, forKey: .signingKeyChangeNoticeAcknowledged)
  }
}
