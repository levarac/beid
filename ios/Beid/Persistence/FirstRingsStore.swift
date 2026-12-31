// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation

/// One immutable drawing per Record. Version 1 contains only the version byte,
/// the Record UUID in ASCII and the checksummed picture. The UUID in the file
/// prevents displaying a valid drawing that was moved to another Record's path.
@MainActor
final class FirstRingsStore {
  private let directory: URL
  private var pictures: [UUID: FirstRingsPicture] = [:]
  private var missing: Set<UUID> = []

  init(proofFileURL: URL?) {
    if let proofFileURL {
      // An injected ProofStore (tests and demos) owns an isolated directory.
      directory = proofFileURL.appendingPathExtension("first-rings")
    } else {
      directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("FirstRings", isDirectory: true)
    }
  }

  func fileURL(for proofId: UUID) -> URL {
    directory.appendingPathComponent(proofId.uuidString + ".rings")
  }

  private func header(for proofId: UUID) -> Data {
    Data([1]) + Data(proofId.uuidString.utf8)
  }

  /// The list reads this on every refresh. Do not cache a protected-file error
  /// as a missing picture: the device may be unlocked on the next read.
  func picture(for proofId: UUID) -> FirstRingsPicture? {
    if let cached = pictures[proofId] { return cached }
    guard !missing.contains(proofId) else { return nil }
    do {
      let file = fileURL(for: proofId)
      let prefix = header(for: proofId)
      let limit = prefix.count + FirstRingsPicture.maximumDataSize
      let attributes = try file.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
      guard attributes.isRegularFile == true, let size = attributes.fileSize, size <= limit else { return nil }
      let bytes = try Data(contentsOf: file)
      guard bytes.starts(with: prefix),
            let picture = FirstRingsPicture(data: bytes.dropFirst(prefix.count)) else { return nil }
      pictures[proofId] = picture
      return picture
    } catch CocoaError.fileReadNoSuchFile {
      missing.insert(proofId)
      return nil
    } catch {
      return nil
    }
  }

  /// Publish the file only after marking it. The directory is already excluded
  /// before the first byte is written, including a write interrupted by a kill.
  func save(_ picture: FirstRingsPicture, for proofId: UUID) throws -> Bool {
    let manager = FileManager.default
    let file = fileURL(for: proofId)
    if manager.fileExists(atPath: file.path) {
      return self.picture(for: proofId) == picture
    }
    try manager.createDirectory(at: directory, withIntermediateDirectories: true)
    guard try directory.resourceValues(forKeys: [.isDirectoryKey]).isDirectory == true else { return false }
    try excludeFromBackup(directory)
    let pending = file.appendingPathExtension("pending")
    if manager.fileExists(atPath: pending.path) { try manager.removeItem(at: pending) }
    defer { try? manager.removeItem(at: pending) }
    try (header(for: proofId) + picture.data).write(to: pending, options: .withoutOverwriting)
    try excludeFromBackup(pending)
    try manager.moveItem(at: pending, to: file)
    missing.remove(proofId)
    pictures[proofId] = picture
    return true
  }

  private func excludeFromBackup(_ url: URL) throws {
    var marked = url
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try marked.setResourceValues(values)
    let fresh = URL(fileURLWithPath: url.path)
    guard try fresh.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true else {
      throw CocoaError(.fileWriteUnknown)
    }
  }

  func remove(proofId: UUID) throws {
    pictures[proofId] = nil
    missing.remove(proofId)
    let file = fileURL(for: proofId)
    for item in [file, file.appendingPathExtension("pending")] where FileManager.default.fileExists(atPath: item.path) {
      try FileManager.default.removeItem(at: item)
    }
  }

  func resetForUITesting() {
    pictures.removeAll()
    missing.removeAll()
    try? FileManager.default.removeItem(at: directory)
  }
}
