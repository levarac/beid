// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Barnard
import BarnardCore
import Foundation
import XCTest
@testable import Beid

/// Freezes the exact bytes iOS signs today, as data both apps read:
/// `shared/src/commonTest/fixtures/golden/signed-messages-v1.json`.
///
/// For fixed inputs and the fixture's test-only keys this rebuilds every
/// signed message through the same calls the app makes (the legacy window
/// report payload, the owner-key self proof, the wallet binding text the
/// wallet signs, the owner-key wallet acknowledgement) and compares the
/// message bytes, their digest, the signer public key and the RFC 6979
/// signature byte for byte. The observation Sig_structure is already built in
/// shared and pinned by `ReportSubmissionGoldenBytesTests`; it is copied here
/// so the file is the single contract. Refs beid#999.
@MainActor
final class GoldenSignedMessagesTests: XCTestCase {
  private static let fixtureName = "signed-messages-v1.json"

  func testSignedMessagesMatchTheGoldenFixture() throws {
    let fixture = try GoldenFixture.load(Self.fixtureName)
    let keys = try XCTUnwrap(fixture["testKeys"] as? [String: String])
    let deviceSecret = try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(keys["deviceSecretHex"])))
    let ownerSeed = try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(keys["ownerSeedHex"])))
    let walletSecret = try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(keys["walletSecretHex"])))

    let identity = BarnardIdentity(keyStorage: GoldenDeviceSecretStorage(deviceSecret: deviceSecret))
    let owner = OwnerKeyProvider(keyStorage: GoldenOwnerSeedStorage(seed: ownerSeed))
    let ownerPublicKey = try owner.publicKeyCompressed()
    let wallet = BarnardCoreSigning.deriveOwnerKeyPair(accountSecret: walletSecret)
    let walletAddress = try XCTUnwrap(
      BarnardCoreSigning.ethereumAddress(publicKeyCompressed: wallet.publicKeyCompressed)
    )

    var document = fixture
    document["derivedKeys"] = [
      "ownerPublicKeyHex": GoldenFixture.hex(ownerPublicKey),
      "walletPublicKeyHex": GoldenFixture.hex(wallet.publicKeyCompressed),
      "walletAddressHex": GoldenFixture.hex(walletAddress)
    ]

    let windowReports = try XCTUnwrap(fixture["windowReport"] as? [[String: Any]])
    let actualWindowReports = try windowReports.map { item -> [String: Any] in
      let eventCode = try XCTUnwrap(item["eventCode"] as? String)
      let payload = SensingCoordinator.windowReportPayload(
        eventCode: eventCode,
        enin: Int(try XCTUnwrap(GoldenFixture.int64(item["enin"]))),
        peerRpids: Set(try XCTUnwrap(item["peerRpids"] as? [String])),
        commit: Data(try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(item["commitHex"] as? String))))
      )
      let signature = identity.sign(eventCode: eventCode, bytes: payload)
      var computed = item
      computed["expected"] = [
        "signingInputHex": GoldenFixture.hex(payload),
        "signedDigestSha256Hex": GoldenFixture.sha256Hex(payload),
        "signerPublicKeyHex": GoldenFixture.hex(identity.signingPublicKey(eventCode: eventCode)),
        "signature": Self.describe(r: Array(signature.r), s: Array(signature.s), v: signature.v)
      ]
      return computed
    }
    document["windowReport"] = actualWindowReports

    let selfProofs = try XCTUnwrap(fixture["selfProof"] as? [[String: Any]])
    let actualSelfProofs = try selfProofs.map { item -> [String: Any] in
      let eventCode = try XCTUnwrap(item["eventCode"] as? String)
      let eninStart = UInt64(try XCTUnwrap(GoldenFixture.int64(item["eninStart"])))
      let eninEnd = UInt64(try XCTUnwrap(GoldenFixture.int64(item["eninEnd"])))
      let eventIdHash = EventIdHash.compute(eventCode: eventCode)
      let eventSigningPublicKey = identity.signingPublicKey(eventCode: eventCode)
      let message = BarnardCoreSigning.buildSelfProofMessage(
        eventIdHash: Array(eventIdHash),
        eventSigningPublicKey: Array(eventSigningPublicKey),
        eninStart: eninStart,
        eninEnd: eninEnd,
        ownerPublicKey: Array(ownerPublicKey)
      )
      let signature = try owner.signSelfProof(
        eventIdHash: eventIdHash,
        eventSigningPublicKey: eventSigningPublicKey,
        eninStart: eninStart,
        eninEnd: eninEnd
      )
      var computed = item
      computed["expected"] = [
        "eventIdHashHex": GoldenFixture.hex(eventIdHash),
        "eventSigningPublicKeyHex": GoldenFixture.hex(eventSigningPublicKey),
        "signingInputHex": GoldenFixture.value(message.map { GoldenFixture.hex($0) }),
        "signedDigestSha256Hex": GoldenFixture.value(message.map { GoldenFixture.sha256Hex($0) }),
        "signerPublicKeyHex": GoldenFixture.hex(ownerPublicKey),
        "signature": GoldenFixture.value(signature.map { Self.describe(r: $0.r, s: $0.s, v: $0.v) })
      ] as [String: Any]
      return computed
    }
    document["selfProof"] = actualSelfProofs

    var walletSignatures: [String: [UInt8]] = [:]
    let bindings = try XCTUnwrap(fixture["accountBinding"] as? [[String: Any]])
    let actualBindings = try bindings.map { item -> [String: Any] in
      let message = BindingMessage(
        walletAddress: Data(walletAddress),
        ownerPublicKey: ownerPublicKey,
        chainId: UInt64(try XCTUnwrap(GoldenFixture.int64(item["chainId"]))),
        nonce: Data(try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(item["nonceHex"] as? String)))),
        issuedAt: try XCTUnwrap(item["issuedAt"] as? String)
      )
      var expected: [String: Any] = ["text": NSNull(), "walletMessageHex": NSNull()]
      if let text = message.canonicalText(), let messageHex = message.walletMessageHex() {
        let digest = BarnardCoreSigning.computeEip191Digest(messageBytes: Array(text.utf8))
        let signature = BarnardCoreSigning.signRecoverable(privateKey: wallet.privateKey, messageHash32: digest)
        let walletSignature = signature.r + signature.s + [UInt8(signature.v)]
        walletSignatures[try XCTUnwrap(item["name"] as? String)] = walletSignature
        expected = [
          "text": text,
          "walletMessageHex": messageHex,
          "eip191DigestHex": GoldenFixture.hex(digest),
          "testWalletSignatureHex": GoldenFixture.hex(walletSignature)
        ]
      }
      var computed = item
      computed["expected"] = expected
      return computed
    }
    document["accountBinding"] = actualBindings

    let acknowledgements = try XCTUnwrap(fixture["walletAcknowledgement"] as? [[String: Any]])
    let actualAcknowledgements = try acknowledgements.map { item -> [String: Any] in
      let walletSignature: [UInt8]
      if let source = item["walletSignatureFrom"] as? String {
        walletSignature = try XCTUnwrap(walletSignatures[source], "no binding named \(source)")
      } else {
        walletSignature = try XCTUnwrap(GoldenFixture.bytes(hex: try XCTUnwrap(item["walletSignatureHex"] as? String)))
      }
      let message = BarnardCoreSigning.buildWalletAcknowledgementMessage(
        walletAddress: walletAddress, walletSignature: walletSignature
      )
      let signature = try owner.signWalletAcknowledgement(
        walletAddress: Data(walletAddress), walletSignature: Data(walletSignature)
      )
      var computed = item
      computed["expected"] = [
        "signingInputHex": GoldenFixture.value(message.map { GoldenFixture.hex($0) }),
        "signedDigestSha256Hex": GoldenFixture.value(message.map { GoldenFixture.sha256Hex($0) }),
        "signerPublicKeyHex": GoldenFixture.hex(ownerPublicKey),
        "signature": GoldenFixture.value(signature.map { Self.describe(r: $0.r, s: $0.s, v: $0.v) })
      ] as [String: Any]
      return computed
    }
    document["walletAcknowledgement"] = actualAcknowledgements

    var observation = try XCTUnwrap(fixture["canonicalObservation"] as? [String: Any])
    observation["expected"] = ["signingInputHex": ReportSubmissionGoldenScenario.goldenSignatureInputHex]
    document["canonicalObservation"] = observation

    let path = try GoldenFixture.writeActual(document, name: Self.fixtureName, testCase: self)
    XCTAssertEqual(
      GoldenFixture.canonicalText(fixture["derivedKeys"] ?? NSNull()),
      GoldenFixture.canonicalText(document["derivedKeys"]!),
      "derivedKeys differ. Recomputed file: \(path)"
    )
    for section in ["windowReport", "selfProof", "accountBinding", "walletAcknowledgement"] {
      GoldenFixture.assertCasesEqual(
        recorded: fixture[section] as! [[String: Any]],
        actual: document[section] as! [[String: Any]],
        section: section,
        actualPath: path
      )
    }
    GoldenFixture.assertCasesEqual(
      recorded: [fixture["canonicalObservation"] as! [String: Any]],
      actual: [observation],
      section: "canonicalObservation",
      actualPath: path
    )
  }

  private static func describe(r: [UInt8], s: [UInt8], v: Int) -> [String: Any] {
    ["r": GoldenFixture.hex(r), "s": GoldenFixture.hex(s), "v": v]
  }
}

/// Holds the fixture's test-only DeviceSecret under Barnard's storage key.
private final class GoldenDeviceSecretStorage: BarnardCoreKeyStorage {
  private var values: [String: [UInt8]]

  init(deviceSecret: [UInt8]) {
    values = ["barnard.rpidSeed": deviceSecret]
  }

  func bytes(forKey key: String) -> [UInt8]? { values[key] }
  func setBytes(_ bytes: [UInt8], forKey key: String) {
    XCTFail("golden key storage must not be rewritten (\(key))")
  }
}

/// Resolves the fixture's test-only owner seed; never generates one.
private final class GoldenOwnerSeedStorage: OwnerKeySeedResolving {
  private let seed: [UInt8]

  init(seed: [UInt8]) { self.seed = seed }

  func bytes(forKey key: String) -> [UInt8]? { seed }
  func setBytes(_ bytes: [UInt8], forKey key: String) {
    XCTFail("golden owner seed must not be rewritten (\(key))")
  }

  func resolveSeed(forKey key: String, randomSource: any OwnerKeyRandomBytesGenerating) throws -> [UInt8] {
    seed
  }
}
