// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// Exact acquisition inputs. A link's handoff stays pinned to its fragment;
/// renewal must never synthesize a replacement digest from fetched bytes.
enum VenueRefreshSource: Codable, Equatable {
  case paired(bundle: URL, handoff: URL)
  case link(bundle: URL, handoff: Data)
}

/// The two public byte sequences a venue device was last given, plus where
/// they came from, so a restart can offer the same source again.
///
/// This record holds PUBLIC SOURCE INPUTS ONLY, and that is a rule rather than
/// an omission. There is deliberately no field for an import receipt, a
/// permit, a display name, a digest verdict or a deadline: restoring any of
/// those would let a device resume serving on last run's verification, and a
/// stored verdict cannot notice that the lease it was granted under has since
/// expired. Everything in this file must be re-imported and re-evaluated
/// before it can authorize anything. Optional refresh URLs and a link's pinned
/// handoff bytes are acquisition inputs, never verification authority.
struct VenuePublicArtifactRecord: Codable, Equatable {
  let bundleBytes: Data
  let handoffBytes: Data
  /// Human-readable origin for the UI, e.g. a file name or an https URL.
  /// Never used to re-fetch automatically and never treated as trusted.
  let sourceDescription: String
  let storedAt: Date
  let refreshSource: VenueRefreshSource?

  init(bundleBytes: Data, handoffBytes: Data, sourceDescription: String, storedAt: Date,
       refreshSource: VenueRefreshSource? = nil) {
    self.bundleBytes = bundleBytes
    self.handoffBytes = handoffBytes
    self.sourceDescription = sourceDescription
    self.storedAt = storedAt
    self.refreshSource = refreshSource
  }

  var artifact: VenuePublicArtifact {
    VenuePublicArtifact(bundleBytes: bundleBytes, handoffBytes: handoffBytes)
  }
}

/// Local pack availability and provenance for Organizer tools and Venue broadcast.
/// Verification results live only in the current broadcast session.
enum SavedPackRowState: Equatable {
  /// Nothing stored, and no stored file failed to load.
  case none
  /// A stored file exists that could not be read, whether it was set aside
  /// (quarantined) or left in place with writes suspended.
  case unreadable
  case saved(source: String, storedAt: Date)
  /// A pack is held in memory but did not reach disk (the 14g condition).
  case notSaved(source: String)

  var hasPack: Bool {
    switch self {
    case .saved, .notSaved: return true
    case .none, .unreadable: return false
    }
  }

  /// Order is S3 → S2 → S1 → S0. `notSaved` is decided before `saved` because
  /// the store assigns `record` before it writes, so a failed write still has a
  /// record; checking `saved` first would claim a save that did not happen.
  static func resolve(
    record: VenuePublicArtifactRecord?,
    persistenceFailed: Bool,
    persistenceSuspended: Bool,
    quarantined: Bool
  ) -> SavedPackRowState {
    if let record, persistenceFailed || persistenceSuspended { return .notSaved(source: record.sourceDescription) }
    if let record { return .saved(source: record.sourceDescription, storedAt: record.storedAt) }
    if quarantined || persistenceSuspended { return .unreadable }
    return .none
  }
}

/// On-device JSON store for the venue device's current public artifact —
/// same pattern as `VenueDeviceAssignmentStore`/`ProofStore` (flat JSON,
/// atomic write, quarantine on corruption).
///
/// Holds at most one record: a venue device serves one event's bundle at a
/// time, and keeping a history of supplied bundles would invite restoring
/// an older one.
@MainActor
final class VenuePublicArtifactStore: ObservableObject {
  @Published private(set) var record: VenuePublicArtifactRecord?
  @Published private(set) var persistenceWriteFailure: Error?

  /// Set when `load()` preserved a file that failed to decode, so the event
  /// is not invisible. Same contract as `VenueDeviceAssignmentStore`'s.
  private(set) var quarantinedFileURL: URL?

  /// Set when the existing file could neither be read nor preserved; this
  /// instance stops writing and keeps the record in memory only.
  private(set) var persistenceSuspensionReason: Error?

  var isPersistenceSuspended: Bool { persistenceSuspensionReason != nil }

  var savedPack: SavedPackRowState {
    SavedPackRowState.resolve(
      record: record,
      persistenceFailed: persistenceWriteFailure != nil,
      persistenceSuspended: isPersistenceSuspended,
      quarantined: quarantinedFileURL != nil
    )
  }

  private let fileURL: URL

  init(fileURL: URL? = nil) {
    self.fileURL = fileURL ?? Self.defaultFileURL()
    load()
  }

  private static func defaultFileURL() -> URL {
    let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    return dir.appendingPathComponent("venue-public-artifact.json")
  }

  func store(_ record: VenuePublicArtifactRecord) {
    self.record = record
    save()
  }

  func clear() {
    record = nil
    save()
  }

  private func load() {
    guard FileManager.default.fileExists(atPath: fileURL.path) else { return }
    do {
      let data = try Data(contentsOf: fileURL)
      record = try RecordSchemaEnvelope.decodeRecords(VenuePublicArtifactRecord.self, from: data).first
    } catch {
      let outcome = CorruptStoreQuarantine.resolve(
        loadFailure: error,
        fileURL: fileURL,
        storeDescription: "venue public artifact store"
      )
      quarantinedFileURL = outcome.quarantinedFileURL
      persistenceSuspensionReason = outcome.persistenceSuspensionReason
    }
  }

  private func save() {
    if let reason = persistenceSuspensionReason {
      persistenceWriteFailure = reason
      return
    }
    do {
      let data = try RecordSchemaEnvelope.encodeRecords(record.map { [$0] } ?? [])
      try data.write(to: fileURL, options: .atomic)
      persistenceWriteFailure = nil
    } catch {
      // Keep the selected public bytes in memory, but expose failed durability.
      persistenceWriteFailure = error
    }
  }
}
