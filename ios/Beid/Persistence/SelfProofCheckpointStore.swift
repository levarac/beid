// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// Each recording owns one file. The former single file is only read for recovery.
@MainActor
final class SelfProofCheckpointStore {
  private(set) var pendingCheckpoint: SelfProofCheckpoint?
  /// A transient failure leaves the latest range available for the next save.
  private(set) var lastSaveError: Error?

  /// Detections can arrive many times a second. While the disk stays full, they
  /// must not each encode and write the checkpoint again.
  var isRetryDue: Bool {
    guard let lastFailureUptime else { return false }
    return ProcessInfo.processInfo.systemUptime - lastFailureUptime >= retryInterval
  }

  private var lastFailureUptime: TimeInterval?
  private let retryInterval: TimeInterval
  private let fileURL: URL
  private let removeFile: (URL) throws -> Void

  init(
    fileURL: URL? = nil,
    retryInterval: TimeInterval = 10,
    removeFile: @escaping (URL) throws -> Void = { try FileManager.default.removeItem(at: $0) }
  ) {
    self.fileURL = fileURL ?? Self.defaultFileURL()
    self.retryInterval = retryInterval
    self.removeFile = removeFile
  }

  private nonisolated static func defaultFileURL() -> URL {
    let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    return dir.appendingPathComponent("self-proof-checkpoint.json")
  }

  private nonisolated static func sessionDirectory(for fileURL: URL) -> URL {
    fileURL.deletingPathExtension().appendingPathExtension("sessions")
  }

  private nonisolated static func sessionFiles(for fileURL: URL) throws -> [URL] {
    try FileManager.default.contentsOfDirectory(at: sessionDirectory(for: fileURL), includingPropertiesForKeys: nil)
      .filter { $0.pathExtension == "json" && UUID(uuidString: $0.deletingPathExtension().lastPathComponent) != nil }
  }

  /// A checkpoint is evidence of an earlier recording even if its contents cannot be read.
  nonisolated static func hasCheckpointFiles(at fileURL: URL?) -> Bool {
    let legacy = fileURL ?? defaultFileURL()
    if FileManager.default.fileExists(atPath: legacy.path) { return true }
    do {
      return try !sessionFiles(for: legacy).isEmpty
    } catch {
      return FileManager.default.fileExists(atPath: sessionDirectory(for: legacy).path)
    }
  }

  var hasCheckpointFiles: Bool { Self.hasCheckpointFiles(at: fileURL) }

  private func sessionFile(for proofId: UUID) -> URL {
    Self.sessionDirectory(for: fileURL).appendingPathComponent("\(proofId.uuidString).json")
  }

  /// A failed update leaves the last complete range in place.
  @discardableResult
  func save(_ checkpoint: SelfProofCheckpoint) -> Bool {
    do {
      try FileManager.default.createDirectory(at: Self.sessionDirectory(for: fileURL), withIntermediateDirectories: true)
      let data = try RecordSchemaEnvelope.encodeRecord(checkpoint)
      try data.write(to: sessionFile(for: checkpoint.proofId), options: .atomic)
      pendingCheckpoint = nil
      lastSaveError = nil
      lastFailureUptime = nil
      return true
    } catch {
      pendingCheckpoint = checkpoint
      lastSaveError = error
      lastFailureUptime = ProcessInfo.processInfo.systemUptime
      return false
    }
  }

  /// Read one input at a time. An unreadable file stays at its original path
  /// for the next launch, even if other recordings finish successfully.
  func forEachCheckpoint(_ recover: (SelfProofCheckpoint, URL) -> Void) {
    let sessions = (try? Self.sessionFiles(for: fileURL)) ?? []
    for url in [fileURL] + sessions {
      guard let data = try? Data(contentsOf: url),
            let checkpoint = try? RecordSchemaEnvelope.decodeRecord(SelfProofCheckpoint.self, from: data),
            url == fileURL || UUID(uuidString: url.deletingPathExtension().lastPathComponent) == checkpoint.proofId
      else { continue }
      recover(checkpoint, url)
    }
  }

  /// Only recovery can remove the legacy file. A live recording always uses its own ID.
  func clearDurably(for proofId: UUID, recoveredFrom source: URL? = nil) throws {
    let url = source ?? sessionFile(for: proofId)
    do {
      try removeFile(url)
    } catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSFileNoSuchFileError {
      // A completed removal is also safe when repeated.
    }
    if pendingCheckpoint?.proofId == proofId {
        pendingCheckpoint = nil
        lastSaveError = nil
        lastFailureUptime = nil
      }
    }
}
