// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BarnardCore
import Foundation
import Security

enum DeviceSecretError: Error, Equatable {
  case readFailed(OSStatus)
  case invalidLength(Int)
  case randomFailed(OSStatus)
  case invalidRandomByteCount(Int)
  case writeFailed(OSStatus)
  case verificationFailed
}

final class DeviceSecretKeychainStore {
  static let service = "org.levarac.beid.device-secret"
  static let deviceSecretKey = "barnard.rpidSeed"
  static let shared = DeviceSecretKeychainStore(
    notice: NewDeviceKeyNotice(directory: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0])
  )
  let notice: NewDeviceKeyNotice?

  private let keychain: any BeidKeychainAccessing
  private let randomSource: any OwnerKeyRandomBytesGenerating
  private let service: String

  init(
    keychain: any BeidKeychainAccessing = SystemBeidKeychainAccess(),
    randomSource: any OwnerKeyRandomBytesGenerating = SystemOwnerKeyRandomSource(),
    service: String = DeviceSecretKeychainStore.service,
    notice: NewDeviceKeyNotice? = nil
  ) {
    self.keychain = keychain
    self.randomSource = randomSource
    self.service = service
    self.notice = notice
  }

  func resolve() throws -> ResolvedDeviceSecretStorage {
    if let stored = try readSecret() {
      return ResolvedDeviceSecretStorage(secret: stored)
    }
    let generated: [UInt8]
    do {
      generated = try randomSource.randomBytes(count: 32)
    } catch OwnerKeyOperationError.randomFailed(let status) {
      throw DeviceSecretError.randomFailed(status)
    }
    guard generated.count == 32 else {
      throw DeviceSecretError.invalidRandomByteCount(generated.count)
    }
    // Recovery, discovery or venue mode may create the key before a join.
    // Leave the notice first, even if the app stops before the read-back.
    let previousNotice = notice?.pendingID
    notice?.prepareForCreation()
    let status = keychain.add(BeidKeychainWrite(
      service: service,
      account: Self.deviceSecretKey,
      data: Data(generated),
      accessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String,
      synchronizable: false
    ))
    if status != errSecSuccess {
      notice?.replace(with: previousNotice)
      guard status == errSecDuplicateItem else { throw DeviceSecretError.writeFailed(status) }
    }
    guard let stored = try readSecret(),
          status == errSecDuplicateItem || stored == generated else {
      throw DeviceSecretError.verificationFailed
    }
    return ResolvedDeviceSecretStorage(secret: stored)
  }

  private func readSecret() throws -> [UInt8]? {
    switch keychain.read(service: service, account: Self.deviceSecretKey) {
    case .found(let data):
      guard data.count == 32 else { throw DeviceSecretError.invalidLength(data.count) }
      return Array(data)
    case .notFound:
      return nil
    case .failure(let status):
      throw DeviceSecretError.readFailed(status)
    }
  }

  static func removeLegacyUserDefaultsCopy(from defaults: UserDefaults) {
    defaults.removeObject(forKey: deviceSecretKey)
  }
}

/// One random notice ID, independent of the secret. Closing an older session's
/// notice must not acknowledge a later replacement.
final class NewDeviceKeyNotice {
  private let directory: URL
  private let file: URL
  private var pendingInMemory: UUID?
  private var dismissedID: UUID?

  init(directory: URL) {
    self.directory = directory
    file = directory.appendingPathComponent("new-device-key-notice")
  }

  var pendingID: UUID? {
    if let pendingInMemory { return pendingInMemory }
    guard let data = try? Data(contentsOf: file) else { return nil }
    let saved = UUID(uuidString: String(decoding: data, as: UTF8.self))
    return saved == dismissedID ? nil : saved
  }

  fileprivate func prepareForCreation() {
    if hasEarlierData { replace(with: UUID()) }
  }

  fileprivate func replace(with id: UUID?) {
    let prior = pendingID
    guard id != prior else { return }
    pendingInMemory = nil
    guard let id else {
      dismissedID = prior
      if (try? file.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true {
        try? FileManager.default.removeItem(at: file)
      }
      return
    }
    dismissedID = nil
    do {
      try Data(id.uuidString.utf8).write(to: file, options: .atomic)
    } catch {
      // A failed write must not prevent joining or hide this session's notice.
      pendingInMemory = id
      return
    }
    // This notice belongs to the device that created the key. On migration
    // the destination makes its own decision from its Keychain and files.
    var marker = file
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try? marker.setResourceValues(values)
  }

  func dismiss(_ id: UUID) {
    if pendingID == id { replace(with: nil) }
  }

  private var hasEarlierData: Bool {
    let checkpoint = directory.appendingPathComponent("self-proof-checkpoint.json")
    if SelfProofCheckpointStore.hasCheckpointFiles(at: checkpoint) { return true }
    let records = ["proofs.json", "self-proofs.json"]
    let windows = "report-submissions.pending.json"
    if records.contains(where: { hasEntries(in: $0, enveloped: true) })
      || hasEntries(in: windows, enveloped: false) { return true }
    // A store may already have preserved a corrupt input under a sibling name.
    let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
    return (records + [checkpoint.lastPathComponent]).contains { name in
      names.contains { $0.hasPrefix(name + ".corrupt-") }
    }
  }

  /// Empty stores can remain after cleanup. Only inspect the array shape,
  /// without loading individual Records or observations.
  private struct Entry: Codable {}

  private func hasEntries(in name: String, enveloped: Bool) -> Bool {
    do {
      let data = try Data(contentsOf: directory.appendingPathComponent(name), options: .mappedIfSafe)
      if enveloped { return try !RecordSchemaEnvelope.decodeRecords(Entry.self, from: data).isEmpty }
      return try !JSONDecoder().decode([Entry].self, from: data).isEmpty
    } catch CocoaError.fileReadNoSuchFile {
      return false
    } catch {
      return true
    }
  }
}

/// A checked, immutable SDK input: its optional-only API cannot turn a later
/// Keychain failure into a request to regenerate. Resolve before each session
/// and retain the value for its radio and signing operations.
struct ResolvedDeviceSecretStorage: BarnardCoreKeyStorage, Equatable {
  fileprivate let secret: [UInt8]

  fileprivate init(secret: [UInt8]) {
    self.secret = secret
  }

  func bytes(forKey key: String) -> [UInt8]? { secret }
  func setBytes(_ bytes: [UInt8], forKey key: String) {}
}

enum EventSigningDiscardReason: String, Codable {
  case keyChanged
  case unverifiable

  var failure: EventSigningKeyFailure {
    self == .keyChanged ? .changed : .unverifiable
  }
}

/// The UI reports availability without exposing storage details.
enum EventSigningKeyFailure: String, Identifiable {
  case unavailable
  case changed
  case unverifiable
  case discardFailed

  var id: String { rawValue }
  var isDiscardNotice: Bool { self == .changed || self == .unverifiable }

  var title: String {
    switch self {
    case .changed, .unverifiable:
      return String(localized: "eventSigningKeyFailure.changed.title", defaultValue: "Earlier session not fully signed")
    case .discardFailed:
      return String(
        localized: "eventSigningKeyFailure.discardFailed.title", defaultValue: "Earlier record update failed"
      )
    case .unavailable:
      return String(localized: "eventSigningKeyFailure.title", defaultValue: "Recording unavailable")
    }
  }

  var message: String {
    switch self {
    case .unavailable:
      return String(
        localized: "eventSigningKeyFailure.unavailable",
        defaultValue: "The device signing key is unavailable. Unlock your device and try again."
      )
    case .changed:
      return String(
        localized: "eventSigningKeyFailure.changed",
        defaultValue: """
          This device's signing key changed, so part of an earlier session couldn't be signed. \
          Unsigned observations won't be sent. Any Record from that session stays in Records on this device.
          """
      )
    case .unverifiable:
      return String(
        localized: "eventSigningKeyFailure.unverifiable",
        defaultValue: """
          Part of an earlier session couldn't be checked against this device's signing key, so it won't be signed or sent. \
          Any Record from that session stays in Records on this device.
          """
      )
    case .discardFailed:
      return String(
        localized: "eventSigningKeyFailure.discardFailed",
        defaultValue: "Changes to a record from an earlier session could not be saved."
      )
    }
  }
}
