// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest

/// Source-level release checks also run as a host XCTest executable, without
/// loading the app or a Simulator. Comments and internal identifiers alone
/// do not establish that obsolete user-facing copy is still in use.
final class ReleaseStringCatalogTests: XCTestCase {
  private var iosDirectory: URL {
    URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
  }

  private func catalog() throws -> [String: Any] {
    let data = try Data(contentsOf: iosDirectory.appendingPathComponent("Beid/Localizable.xcstrings"))
    let root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    return try XCTUnwrap(root["strings"] as? [String: Any])
  }

  func testCatalogContainsNoUnreferencedBannedCopy() throws {
    let appDirectory = iosDirectory.appendingPathComponent("Beid")
    let files = try XCTUnwrap(FileManager.default.enumerator(at: appDirectory, includingPropertiesForKeys: nil))
    let sources = try files.compactMap { $0 as? URL }
      .filter { $0.pathExtension == "swift" }
      .map { try String(contentsOf: $0, encoding: .utf8) }
      .joined(separator: "\n")
    let banned = try NSRegularExpression(
      pattern: "\\b(proofs?|proves?|automatically|no taps|nothing to tap|attend\\w*|NFT|token|on-chain|gas|mint|airdrop|web3)\\b",
      options: .caseInsensitive
    )
    for (key, entry) in try catalog() {
      let copy = ([key] + stringValues(in: entry)).joined(separator: " ")
      guard banned.firstMatch(in: copy, range: NSRange(copy.startIndex..., in: copy)) != nil else { continue }
      let literal = key.replacingOccurrences(of: "\\", with: "\\\\")
        .replacingOccurrences(of: "\"", with: "\\\"")
        .replacingOccurrences(of: "\n", with: "\\n")
      XCTAssertTrue(sources.contains("\"\(literal)\""), "Unused banned catalog copy: \(key)")
    }
  }

  func testAccountWalletCopyIsRemovedFromCatalog() throws {
    let strings = try catalog()
    for key in [
      "Copied", "Copied address", "Copy address", "Disconnect", "Disconnect wallet", "Disconnect wallet?",
      "Keep connected", "Your records stay on this phone. Nothing is deleted.", "account.wallet.header"
    ] {
      XCTAssertNil(strings[key], key)
    }
  }

  func testRemovedAttendanceCopyStaysOutOfCatalog() throws {
    let strings = try catalog()
    for key in [
      "Attendance Record", "Attendance\nRecord",
      "Sensing runs quietly in the background. Nothing to tap.",
      "Connect a wallet to seal your attendance to this event."
    ] {
      XCTAssertNil(strings[key], key)
    }
  }

  func testEnglishCatalogDoesNotDescribeSupportedDevicesAsPhones() throws {
    let phone = try NSRegularExpression(pattern: "\\bphones?\\b", options: .caseInsensitive)
    for (key, entry) in try catalog() {
      let item = entry as? [String: Any]
      let localizations = item?["localizations"] as? [String: Any]
      let english = localizations?["en"] as? [String: Any]
      let stringUnit = english?["stringUnit"] as? [String: Any]
      let values = [key, stringUnit?["value"] as? String].compactMap { $0 }
      for value in values {
        XCTAssertNil(phone.firstMatch(in: value, range: NSRange(value.startIndex..., in: value)),
                     "Use device terminology in user-facing copy: \(key)")
      }
    }
  }

  func testSensingAndSavedPanelCopyIsInCatalog() throws {
    let strings = try catalog()
    let expected = [
      "DEVICE HEARD": "DEVICE HEARD",
      "TOTAL DEVICE HEARD": "TOTAL DEVICE HEARD",
      "TOTAL DEVICES HEARD": "TOTAL DEVICES HEARD",
      "DEVICES HEARD": "DEVICES HEARD",
      "ELAPSED": "ELAPSED",
      "NOW": "NOW",
      "END": "END",
      "sensing.event.venueSince": "%1$@ · since %2$@",
      "sensing.event.since": "Since %@",
      "sensing.sealed.savedRange": "Record saved · %@"
    ]
    for (key, value) in expected {
      let entry = try XCTUnwrap(strings[key], "Missing catalog entry: \(key)")
      XCTAssertEqual(stringValues(in: entry), [value], key)
    }
    XCTAssertNotNil(strings["Record saved"])
  }

  /// The opening says that the Record is saved, never that sensing ended, that
  /// the app can be closed, or that anything was verified.
  func testSensingArrivalCopyIsInCatalog() throws {
    let strings = try catalog()
    let expected = [
      "sensing.arrival.looking.title": "Looking for nearby devices",
      "sensing.arrival.looking.body": "Stay nearby. Keep the app open.",
      "sensing.arrival.nobody.title": "No devices nearby yet",
      "sensing.arrival.nobody.body":
        "You need another device nearby that has joined this event. Sensing continues.",
      "sensing.arrival.created.title": "Record created",
      "sensing.arrival.created.body": "Adding devices nearby.",
      "sensing.arrival.finished.title": "Record saved",
      "sensing.arrival.finished.body":
        "You don't need to watch the screen. Keep beid open to keep adding nearby devices.",
      "sensing.arrival.done": "Keep sensing",
      "home.record-saved.title": "RECORD SAVED",
      "home.record-saved.body": "Still sensing. Keep beid open to keep adding nearby devices.",
      "home.record-saved.accessibility":
        "Record saved. Still sensing. Keep beid open to keep adding nearby devices.",
      "record.sigil.minutesPerRing": "Each ring covers %lld minutes of sensing."
    ]
    for (key, value) in expected {
      let entry = try XCTUnwrap(strings[key], "Missing catalog entry: \(key)")
      XCTAssertEqual(stringValues(in: entry), [value], key)
    }
  }

  /// One device alone records nothing, so the explanation says how many are
  /// needed before the person taps the button.
  func testSuggestedEventCopyIsInCatalog() throws {
    let strings = try catalog()
    let expected = [
      "eventCode.suggestion.explanation":
        "Don't have a code? Try beid with two or more devices nearby. Tap this button on each one.",
      "eventCode.suggestion.join": "Join a practice event"
    ]
    for (key, value) in expected {
      let entry = try XCTUnwrap(strings[key], "Missing catalog entry: \(key)")
      XCTAssertEqual(stringValues(in: entry), [value], key)
    }
  }

  func testSensingAndBluetoothDeviceCopyIsInCatalog() throws {
    let strings = try catalog()
    for key in [
      "Listening for nearby devices…",
      "Keep the app open. Sensing starts when beid hears another device at this event.",
      "Keep the app open nearby to help devices observe each other and keep signed records.",
      "beid uses Bluetooth to find nearby events and hear nearby devices. Turn it on for beid in Settings."
    ] {
      XCTAssertNotNil(strings[key], "Missing catalog entry: \(key)")
    }
  }

  /// DESIGN.md §15 asks for one sentence on what cryptography guarantees.
  func testAboutSensingSaysWhatASignatureProves() throws {
    let strings = try catalog()
    for key in [
      "A signature lets a reader check whether a record was changed, but it doesn't prove who was there.",
      "DONE · YOU CAN CLOSE THE APP"
    ] {
      XCTAssertNotNil(strings[key], "Missing catalog entry: \(key)")
    }
  }

  /// The observation time sent with a record is the device clock when its
  /// five-minute window closes, so the copy must not say it hides when you
  /// arrived or left.
  func testWindowTimeCopyDescribesTheWindowCloseTime() throws {
    let strings = try catalog()
    XCTAssertNil(
      strings["Which five-minute stretch of the event this record covers, not the moment you arrived or left."]
    )
    // The last window no longer waits for the end of the session (beid#1121).
    XCTAssertNil(
      strings["The five-minute window this record covers, and the time this device closed that window. The last window closes when the session ends or beid goes to the background."]
    )
    XCTAssertNotNil(
      strings["The five-minute interval this record covers, and the time this device closed that interval. An interval usually closes within about 30 seconds after its five minutes end, or earlier when the session ends or beid goes to the background."]
    )
  }

  /// The signed observation carries a random record identifier, a digest of
  /// the event definition and the per-event signing public key, so the
  /// What we send list must name them. The privacy policy and the app text
  /// must say the same thing (docs/app-store/privacy-correspondence.md, C6).
  func testWhatWeSendListNamesEverySignedField() throws {
    let strings = try catalog()
    XCTAssertNil(strings["A signature lets a reader check whether the signed record has changed."])
    // The rotating IDs are read by any Bluetooth device in range and sit next
    // to a per-event key, so the list must not call them anonymous (C6).
    XCTAssertNil(strings["The anonymous IDs of the devices near you"])
    XCTAssertNil(strings["Each device announces an ID that changes on its own schedule. It is not a name, an account, or a device serial."])
    XCTAssertNil(strings["Your own anonymous ID for that window"])
    XCTAssertNil(strings["The same kind of rotating ID, so the devices around you can be matched with this record."])
    // The random value in the commitment is dropped, so nobody can open it later.
    XCTAssertNil(strings["A value derived from keys for this event. It can support a later ownership check without including your wallet address."])
    for key in [
      "The rotating IDs of the devices near you",
      "Each device announces an ID that changes every five minutes. It is not a name, an account, or a device serial.",
      "Your own rotating ID for that interval",
      "The same kind of ID, so the devices around you can be matched with this record.",
      "A commitment for this event",
      "A one-way value made from keys on this device and a random value that beid does not keep or send. It does not include your wallet address.",
      "A fingerprint of the event’s details",
      "A short value computed from the event’s signed details, so the record can be checked against the event you joined.",
      "A random record ID",
      "A new random value for each record, so each record can be told apart.",
      "A signature from this device",
      "A signature, and the public key that checks it, so a reader can tell whether the record has changed. The key stays the same within one event, so your records from that event can be linked to each other. Each event uses a different key."
    ] {
      XCTAssertNotNil(strings[key], "Missing catalog entry: \(key)")
    }
  }

  /// A joined device lets any Bluetooth device in range read a rotating
  /// identifier and a device identifier that stays the same for the whole
  /// event, so the About sensing step must not call the exchanged IDs
  /// "rotating" without the stable one (docs/app-store/privacy-correspondence.md, C7).
  func testAboutSensingStepNamesBothIdentifiers() throws {
    let strings = try catalog()
    XCTAssertNil(strings["Private by design"])
    XCTAssertNil(strings["Devices exchange rotating anonymous IDs, not names or wallet addresses."])
    XCTAssertNotNil(strings["IDs made for each event"])
    XCTAssertNotNil(strings["Devices exchange IDs made for this event, not names or wallet addresses. One changes every five minutes; one stays the same for the whole event."])
  }

  func testBluetoothOnboardingInstructionsAreInCatalog() throws {
    let strings = try catalog()
    for key in [
      "Allow Bluetooth access",
      "beid needs Bluetooth to find your event and exchange signals with nearby devices. These observations help create your Record.",
      "Your device may ask for permission.",
      "Turn on Bluetooth in Settings > Bluetooth, then return to beid."
    ] {
      XCTAssertNotNil(strings[key], "Missing catalog entry: \(key)")
    }
  }

  private func stringValues(in value: Any) -> [String] {
    if let dictionary = value as? [String: Any] {
      return dictionary.flatMap { key, value in
        key == "value" ? (value as? String).map { [$0] } ?? [] : stringValues(in: value)
      }
    }
    if let array = value as? [Any] { return array.flatMap { stringValues(in: $0) } }
    return []
  }
}
