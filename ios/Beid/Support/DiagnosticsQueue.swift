// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import CryptoKit
import Foundation

struct DiagnosticsQueuedBatch: Equatable {
  let id: UUID
  let body: Data
}

/// Owned by the diagnostics controller and called serially on the main actor.
final class DiagnosticsQueue {
  enum Failure: Error {
    case invalidTrialCode
    case revokedTrial
    case uploadUnavailable
    case inactiveTrial
  }

  private struct Consent: Codable {
    let trial: DiagnosticsTrial
    let debugID: UUID
    // Local only. A new trial must not expose the same boot-relative clock.
    var monotonicOrigin: Int64
    // Unlike the wire clock origin, this local timestamp survives a reboot.
    var enabledAtWall: Int64?
    var nextSequence: Int64 = 1
    var dropped: Int64 = 0
    // The consent marker contains only rotation boundaries. No radio IDs.
    var selfAliasRotationStarts: [Int64]?
  }

  private struct StoredBatch {
    let batch: DiagnosticsQueuedBatch
    let createdAt: Int64
    let firstSequence: Int64
    let eventCount: Int
    let previouslyDropped: Int64
    let releaseAfterUTC: Int64?
  }

  private struct Draft {
    var wire: DiagnosticsWireBatch
    let envelopeBytes: Int
    var eventBytes = 0

    func fits(eventSize: Int, limit: Int) -> Bool {
      envelopeBytes + eventBytes + wire.events.count + eventSize <= limit
    }
  }

  static let batchByteLimit = 32 * 1024
  static let queueByteLimit = 2 * 1024 * 1024
  static let maxAgeMilliseconds: Int64 = 24 * 60 * 60 * 1_000

  private let directory: URL
  private let metadata: DiagnosticsMetadata
  private let batchByteLimit: Int
  private let queueByteLimit: Int
  private let maxAgeMilliseconds: Int64
  private let clock: () -> DiagnosticsTimestamp
  private let encoder = JSONEncoder()
  private let files: FileManager
  private var consent: Consent?
  private var pending: [StoredBatch] = []
  private var draft: Draft?
  private(set) var clockCorrection: DiagnosticsClockCorrection?
  var draftAnchor: DiagnosticsTimestamp? { draft?.wire.anchor }

  var isEnabled: Bool { consent != nil }
  var generation: UUID? { consent?.debugID }
  var hasSealedBatch: Bool { !pending.isEmpty }
  private var consentURL: URL { directory.appendingPathComponent("consent.json") }

  // Keep only the hash of the run ID, outside the queue erased on opt-out.
  private var revokedDirectory: URL { directory.appendingPathExtension("revoked") }

  private func marker(for trial: DiagnosticsTrial) -> URL {
    let digest = SHA256.hash(data: Data(trial.runID.uuidString.utf8))
    return revokedDirectory.appendingPathComponent(digest.map { String(format: "%02x", $0) }.joined())
  }

  // Reserve the hash while storage works. Both names block a new enrollment.
  // Only the final name also prevents restoring an existing consent.
  private func reservation(for trial: DiagnosticsTrial) -> URL {
    marker(for: trial).appendingPathExtension("reserved")
  }

  private func reserve(_ trial: DiagnosticsTrial) throws {
    let url = reservation(for: trial)
    guard !files.fileExists(atPath: url.path) else { return }
    try prepareDirectory(revokedDirectory)
    try write(Data(), to: url)
  }

  private func markRevoked(_ trial: DiagnosticsTrial) throws {
    try files.moveItem(at: reservation(for: trial), to: marker(for: trial))
  }

  func alias(forRpid rpid: String) -> DiagnosticsAlias? { consent?.trial.alias(forRpid: rpid) }

  var consentStartedAt: Int64? { consent?.enabledAtWall }

  func recordSelfAlias(
    payload: Data, rotationStart: Int64, validFrom: Int64, validUntil: Int64, at timestamp: DiagnosticsTimestamp
  ) -> Bool {
    guard let current = consent, payload.count == 17, payload.first == 1,
      validFrom > 0, validUntil > validFrom,
      !(current.selfAliasRotationStarts ?? []).contains(rotationStart),
      (current.selfAliasRotationStarts ?? []).count < 4_096
    else { return false }

    let rpid = payload.map { String(format: "%02x", $0) }.joined()
    guard let alias = alias(forRpid: rpid) else { return false }
    // Keep this delayed batch separate so ordinary events can drain immediately.
    seal()
    guard record(.selfAlias(alias, validFrom: validFrom, validUntil: validUntil), at: timestamp)
    else { return false }

    // `record` mutates the current consent sequence. Add the marker to that fresh
    // state so the next normal batch seal persists both in one allocation.
    guard var updated = consent else { return false }
    updated.selfAliasRotationStarts = (updated.selfAliasRotationStarts ?? []) + [rotationStart]
    consent = updated
    guard seal() else {
      consent?.selfAliasRotationStarts?.removeAll { $0 == rotationStart }
      saveConsent()
      return false
    }
    return true
  }

  init(
    directory: URL, metadata: DiagnosticsMetadata = .init(),
    batchByteLimit: Int = DiagnosticsQueue.batchByteLimit,
    queueByteLimit: Int = DiagnosticsQueue.queueByteLimit,
    maxAgeMilliseconds: Int64 = DiagnosticsQueue.maxAgeMilliseconds,
    fileManager: FileManager = .default,
    clock: @escaping () -> DiagnosticsTimestamp = DiagnosticsTimestamp.now
  ) {
    self.directory = directory
    self.metadata = metadata
    self.batchByteLimit = batchByteLimit
    self.queueByteLimit = queueByteLimit
    self.maxAgeMilliseconds = maxAgeMilliseconds
    self.clock = clock
    files = fileManager
    encoder.outputFormatting = [.sortedKeys]
    if let data = try? Data(contentsOf: consentURL),
      var saved = try? JSONDecoder().decode(Consent.self, from: data),
      saved.monotonicOrigin >= 0,
      !files.fileExists(atPath: marker(for: saved.trial).path)
    {
      // Older grants lack a wall time. Their original reservation was made at opt-in,
      // before the first consent write. Never start a new 32-hour window on restore.
      if saved.enabledAtWall == nil {
        let created = try? reservation(for: saved.trial).resourceValues(forKeys: [.creationDateKey]).creationDate
        saved.enabledAtWall = created.map { Int64($0.timeIntervalSince1970 * 1_000) } ?? -1
        try? persist(saved)
      }
      // Earlier experimental builds saved consent without reserving its hash.
      do { try reserve(saved.trial) } catch { return }
      let now = clock()
      // A reboot can move the local clock behind the previous origin.
      if now.monotonic < saved.monotonicOrigin {
        saved.monotonicOrigin = now.monotonic
        try? persist(saved)
      }
      consent = saved
      restoreBatches(for: saved.debugID)
      prune(now: now.wall, incomingBytes: 0)
    }
  }

  var runID: UUID? { consent?.trial.runID }
  var now: DiagnosticsTimestamp { clock() }

  var verificationTimeRemaining: Duration {
    let now = clock()
    guard let consent, let start = consent.enabledAtWall, start >= 0,
      now.wall >= start, now.monotonic >= consent.monotonicOrigin
    else { return .zero }
    let age = max(now.wall - start, now.monotonic - consent.monotonicOrigin)
    // At most eight hours of capture followed by 24 hours for delivery.
    return .milliseconds(max(0, 32 * 60 * 60 * 1_000 - age))
  }

  func validatedTrial(code: String) throws -> DiagnosticsTrial {
    guard let trial = DiagnosticsTrial(code: code) else { throw Failure.invalidTrialCode }
    guard !files.fileExists(atPath: marker(for: trial).path),
      !files.fileExists(atPath: reservation(for: trial).path), consent?.trial.runID != trial.runID
    else {
      throw Failure.revokedTrial
    }
    return trial
  }

  func enable(code: String) throws {
    let trial = try validatedTrial(code: code)
    try revoke()
    try prepareDirectory(directory)
    let now = clock()
    let newConsent = Consent(
      trial: trial, debugID: UUID(), monotonicOrigin: now.monotonic, enabledAtWall: now.wall
    )
    try reserve(trial)
    do {
      try persist(newConsent)
    } catch {
      try? removeIfPresent(reservation(for: trial))
      throw error
    }
    consent = newConsent
  }

  private func prepareDirectory(_ directory: URL) throws {
    try files.createDirectory(at: directory, withIntermediateDirectories: true)
    var storage = directory
    var properties = URLResourceValues()
    properties.isExcludedFromBackup = true
    try storage.setResourceValues(properties)
  }

  func revoke() throws {
    let previous = consent?.trial
    consent = nil
    draft = nil
    pending.removeAll()
    clockCorrection = nil
    // A failed marker write must never prevent local cleanup.
    let markerResult = Result { if let previous { try markRevoked(previous) } }
    // Remove the authority to restore the trial before removing its batches.
    do {
      try removeIfPresent(consentURL)
    } catch {
      // The directory can refuse unlinking even when the file is writable.
      // Empty the consent record so a restart cannot decode the old grant.
      let file = try FileHandle(forWritingTo: consentURL)
      defer { try? file.close() }
      try file.truncate(atOffset: 0)
      try file.synchronize()
      throw error
    }
    try removeIfPresent(directory)
    try markerResult.get()
  }

  func setClockCorrection(_ correction: DiagnosticsClockCorrection?) {
    guard isEnabled, correction != clockCorrection else { return }
    seal()
    clockCorrection = correction
  }

  @discardableResult
  func record(_ observation: DiagnosticsObservation, at instant: DiagnosticsTimestamp? = nil) -> Bool {
    guard let current = consent else { return false }
    let timestamp = instant ?? clock()
    if let correction = clockCorrection, !correction.isUsable(at: timestamp) {
      setClockCorrection(nil)
    }
    guard timestamp.monotonic >= current.monotonicOrigin else { return false }
    let elapsed = timestamp.monotonic - current.monotonicOrigin
    guard let event = DiagnosticsWireEvent(
      observation, sequence: current.nextSequence, wall: timestamp.wall, elapsed: elapsed, trial: current.trial
    ), let encodedEvent = try? encoder.encode(event) else { return false }
    if let draft,
      timestamp.needsNewAnchor(relativeTo: draft.wire.anchor) || !draft.fits(eventSize: encodedEvent.count, limit: batchByteLimit)
    {
      seal()
    }
    guard let current = consent else { return false }
    if draft == nil {
      let batch = DiagnosticsWireBatch(
        runID: current.trial.runID, debugID: current.debugID, metadata: metadata,
        anchor: timestamp, elapsed: elapsed, correction: clockCorrection, droppedEvents: current.dropped
      )
      guard let envelope = try? encoder.encode(batch) else { return false }
      // Reserve space for the largest nonnegative count after queue eviction.
      let reservedBytes = String(Int64.max).count - String(current.dropped).count
      draft = Draft(wire: batch, envelopeBytes: envelope.count + reservedBytes)
    }
    consent?.nextSequence += 1
    guard draft?.fits(eventSize: encodedEvent.count, limit: batchByteLimit) == true else {
      consent?.dropped += 1
      return false
    }
    draft?.wire.events.append(event)
    draft?.eventBytes += encodedEvent.count
    return true
  }

  func noteDroppedObservation() {
    consent?.dropped += 1
  }

  func nextBatch(sealingDraft: Bool = true, throughUTC: Int64 = .min) -> DiagnosticsQueuedBatch? {
    guard isEnabled else { return nil }
    if sealingDraft { seal() }
    let now = clock().wall
    prune(now: now, incomingBytes: 0)
    return pending.first { entry in
      now - entry.createdAt < maxAgeMilliseconds && (entry.releaseAfterUTC ?? .min) <= throughUTC
    }?.batch
  }

  @discardableResult
  func removeBatch(_ id: UUID) -> Bool {
    guard let index = pending.firstIndex(where: { $0.batch.id == id }) else { return true }
    do {
      try removeIfPresent(batchURL(id))
      pending.remove(at: index)
      return true
    } catch {
      // A later request can retry the exact same bytes.
      return false
    }
  }

  @discardableResult
  func seal() -> Bool {
    guard var batch = draft?.wire, let first = batch.events.first else { return false }
    draft = nil
    guard consent != nil else { return false }
    let now = clock().wall
    guard now - batch.anchor.wall < maxAgeMilliseconds,
      let estimated = try? encoder.encode(batch), estimated.count <= queueByteLimit
    else {
      consent?.dropped += Int64(batch.events.count)
      saveConsent()
      return false
    }
    let reserved = String(Int64.max).count - String(batch.droppedEvents).count
    prune(now: now, incomingBytes: estimated.count + reserved)
    guard var updated = consent else { return false }
    batch.droppedEvents = updated.dropped
    do {
      let body = try encoder.encode(batch)
      guard body.count <= batchByteLimit, body.count <= queueByteLimit,
        pending.reduce(body.count, { $0 + $1.batch.body.count }) <= queueByteLimit
      else {
        updated.dropped += Int64(batch.events.count)
        consent = updated
        saveConsent()
        return false
      }
      // Persist the allocation before a new batch can survive a crash.
      try persist(updated)
      try write(body, to: batchURL(batch.batchID))
      pending.append(StoredBatch(
        batch: DiagnosticsQueuedBatch(id: batch.batchID, body: body), createdAt: batch.anchor.wall,
        firstSequence: first.seq, eventCount: batch.events.count, previouslyDropped: batch.droppedEvents,
        releaseAfterUTC: Self.releaseTime(
          ends: batch.events.compactMap(\.valid_until_ms), offset: batch.correction?.offset
        )
      ))
      updated.dropped = 0
      consent = updated
      saveConsent()
      return true
    } catch {
      consent?.dropped += Int64(batch.events.count)
      saveConsent()
      return false
    }
  }

  func pruneExpiredBatches() {
    prune(now: clock().wall, incomingBytes: 0)
  }

  private func prune(now: Int64, incomingBytes: Int) {
    let currentCount = pending.count
    var bytes = pending.reduce(incomingBytes, { $0 + $1.batch.body.count })
    var index = 0
    while index < pending.count {
      let stored = pending[index]
      if bytes <= queueByteLimit && now - stored.createdAt < maxAgeMilliseconds {
        index += 1
        continue
      }
      do {
        try removeIfPresent(batchURL(stored.batch.id))
        pending.remove(at: index)
        bytes -= stored.batch.body.count
        consent?.dropped += Int64(stored.eventCount) + stored.previouslyDropped
      } catch {
        // An unreadable/undeletable expired batch is never sent.
        index += 1
      }
    }
    if pending.count != currentCount { saveConsent() }
  }

  private func restoreBatches(for debugID: UUID) {
    let urls = (try? files.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.fileSizeKey])) ?? []
    pending = urls.compactMap { url in
      let name = url.deletingPathExtension().lastPathComponent
      guard url.pathExtension == "json", let id = UUID(uuidString: name),
        let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= batchByteLimit,
        let data = try? Data(contentsOf: url),
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
        json["batch_id"] as? String == id.uuidString.lowercased(),
        json["debug_id"] as? String == debugID.uuidString.lowercased(),
        let clock = json["clock_sync"] as? [String: Any], let wall = clock["wall_ms"] as? Int64,
        let events = json["events"] as? [[String: Any]],
        let first = events.first?["seq"] as? Int64,
        let dropped = json["dropped_events"] as? Int64
      else { return nil }
      return StoredBatch(
        batch: DiagnosticsQueuedBatch(id: id, body: data), createdAt: wall, firstSequence: first,
        eventCount: events.count, previouslyDropped: dropped,
        releaseAfterUTC: Self.releaseTime(
          ends: events.filter { $0["kind"] as? String == "self_alias" }.map { $0["valid_until_ms"] as? Int64 ?? .max },
          offset: clock["offset_ms"] as? Int64
        )
      )
    }.sorted { $0.firstSequence < $1.firstSequence }
  }

  // An opt-out must still be able to discard a name covering any future time.
  // Recompute the same deadline from the sealed bytes on restart.
  private static func releaseTime(ends: [Int64], offset: Int64?) -> Int64? {
    guard let end = ends.max() else { return nil }
    guard let offset, end > 0, end <= 9_007_199_254_740_991 else { return .max }
    let (utc, overflow) = end.addingReportingOverflow(offset)
    return overflow ? .max : utc
  }

  private func batchURL(_ id: UUID) -> URL {
    directory.appendingPathComponent(id.uuidString.lowercased()).appendingPathExtension("json")
  }

  private func saveConsent() {
    guard let consent else { return }
    try? persist(consent)
  }

  private func persist(_ consent: Consent) throws {
    try write(encoder.encode(consent), to: consentURL)
  }

  private func write(_ data: Data, to url: URL) throws {
    #if os(iOS)
    try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    #else
    try data.write(to: url, options: .atomic)
    #endif
  }

  private func removeIfPresent(_ url: URL) throws {
    do {
      try files.removeItem(at: url)
    } catch let error as CocoaError where error.code == .fileNoSuchFile {
      return
    }
  }
}
