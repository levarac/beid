// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import XCTest
@testable import Beid

/// Freezes what today's iOS venue verification decides, as data both apps and
/// the later Kotlin port read: `shared/src/commonTest/fixtures/golden/venue-verification-verdicts-v1.json`.
///
/// Every input comes from that file. This test recomputes each case with the
/// current iOS verification path (the production `ProductionVenueBundleVerifier` over the
/// production registry client and a loopback JSON-RPC server for the verifier
/// cases, and `VenueBundleVerificationLogic` for the pure cases) and requires
/// the recomputed outcome to equal the recorded one exactly. Refs beid#999.
@MainActor
final class GoldenVenueVerificationVerdictsTests: XCTestCase {
  private static let fixtureName = "venue-verification-verdicts-v1.json"

  func testVerifierVerdictsMatchTheGoldenFixture() async throws {
    let fixture = try GoldenFixture.load(Self.fixtureName)
    let recorded = try XCTUnwrap(fixture["verifierCases"] as? [[String: Any]])
    var actual: [[String: Any]] = []
    for item in recorded {
      var computed = item
      computed["expected"] = try await verifierOutcome(for: item, fixture: fixture)
      actual.append(computed)
    }
    var document = fixture
    document["verifierCases"] = actual
    let path = try GoldenFixture.writeActual(document, name: "verifier-" + Self.fixtureName, testCase: self)
    GoldenFixture.assertCasesEqual(recorded: recorded, actual: actual, section: "verifierCases", actualPath: path)
  }

  func testPureVerdictsMatchTheGoldenFixture() throws {
    let fixture = try GoldenFixture.load(Self.fixtureName)
    let logic = try XCTUnwrap(fixture["logicCases"] as? [String: [[String: Any]]])
    var actualLogic: [String: [[String: Any]]] = [:]
    for (section, cases) in logic {
      actualLogic[section] = try cases.map { item in
        var computed = item
        computed["expected"] = try pureOutcome(section: section, item: item)
        return computed
      }
    }
    var document = fixture
    document["logicCases"] = actualLogic
    let path = try GoldenFixture.writeActual(document, name: "logic-" + Self.fixtureName, testCase: self)
    for section in logic.keys.sorted() {
      GoldenFixture.assertCasesEqual(
        recorded: logic[section]!, actual: actualLogic[section]!, section: section, actualPath: path
      )
    }
    // A section added to the fixture without code here would be skipped by
    // the loop above only if pureOutcome ignored it; it throws instead.
    XCTAssertEqual(Set(logic.keys), Self.pureSections)
  }

  /// Every outcome enum the fixture speaks about must be reachable from it, so
  /// a case added to one of these enums shows up as a fixture gap.
  func testFixtureCoversEveryNativeOutcomeCase() throws {
    let fixture = try GoldenFixture.load(Self.fixtureName)
    let text = String(decoding: try GoldenFixture.serialized(fixture), as: UTF8.self)
    for failure in VenueImportFailure.allCases where failure != .unsupportedDeployment {
      // deployment_mismatch is reached by the pure table only (the recorded
      // registry serves the configured Sepolia deployment).
      XCTAssertTrue(text.contains("\"\(failure.rawValue)\""), "no case records \(failure.rawValue)")
    }
    for block in VenueServingBlock.allCases {
      XCTAssertTrue(text.contains("\"\(block.rawValue)\""), "no case records \(block.rawValue)")
    }
  }

  private static let pureSections: Set<String> = [
    "importFailureForIdentityCode", "servingBlockForCode", "definitionClassification",
    "barnardJoinMode", "floorDivMod", "overlap", "definitionEninWindow", "coverageGap",
    "coverageOutcome", "importFailureForProjection", "servingRejectionPairing"
  ]

  // MARK: - Verifier cases

  private func verifierOutcome(for item: [String: Any], fixture: [String: Any]) async throws -> [String: Any] {
    let name = try XCTUnwrap(item["name"] as? String)
    let (bundleBytes, handoffBytes) = try artifactPair(for: item, fixture: fixture)
    let registries = try XCTUnwrap(fixture["registries"] as? [String: [String: Any]])
    let importRegistry = try XCTUnwrap(item["importRegistry"] as? String)
    let mode = LockedRegistryMode(importRegistry)

    var server: LoopbackJSONRPCServer?
    var client: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient?
    if registries[importRegistry]?["noClient"] as? Bool != true {
      let started = try LoopbackJSONRPCServer { body in
        Self.registryResponse(for: body, registry: registries[mode.get()] ?? [:])
      }
      let endpoint = try await started.start()
      server = started
      client = try XCTUnwrap(
        ExportedKotlinPackages.org.levarac.parallax.registry.createSepoliaRegistryClientWithRpcEndpoints(
          readerAddressHex: try XCTUnwrap(fixture["readerAddressHex"] as? String),
          primaryEndpointUrl: endpoint.absoluteString,
          secondaryEndpointUrl: endpoint.absoluteString
        ), name
      )
    }
    defer {
      client?.close()
      server?.stop()
    }

    let verifier = ProductionVenueBundleVerifier(registryClient: client)
    var outcome: [String: Any] = [:]
    let imported: VenueImportedBundle?
    switch await verifier.importBundle(bundleBytes: bundleBytes, handoffBytes: handoffBytes) {
    case .rejected(let failure):
      outcome["import"] = ["result": "rejected", "failure": failure.rawValue]
      imported = nil
    case .imported(let receipt):
      outcome["import"] = [
        "result": "imported",
        "eventIdHex": receipt.identity.eventIdHex,
        "definitionSequence": receipt.identity.definitionSequence,
        "bundleDigestHex": receipt.identity.bundleDigestHex,
        "broadcastUntilUnixSeconds": GoldenFixture.value(receipt.broadcastUntilUnixSeconds),
        "registrarHex": GoldenFixture.value(receipt.registrarHex)
      ] as [String: Any]
      imported = receipt
    }

    let evaluations = try XCTUnwrap(item["evaluations"] as? [[String: Any]])
    var evaluated: [[String: Any]] = []
    if let imported {
      for step in evaluations {
        if let registry = step["registry"] as? String { mode.set(registry) }
        let clock: VenueClockReading = GoldenFixture.int64(step["clock"]).map { .available(unixSeconds: $0) } ?? .unavailable
        evaluated.append(Self.describe(await verifier.evaluate(imported, clock: clock)))
      }
    } else {
      XCTAssertTrue(evaluations.isEmpty, "\(name): evaluations listed for a case whose import is rejected")
    }
    outcome["evaluations"] = evaluated
    return outcome
  }

  private static func describe(_ decision: VenueServingDecision) -> [String: Any] {
    switch decision {
    case .blocked(let rejection):
      return [
        "result": "blocked",
        "reason": rejection.reason.rawValue,
        "recheckAtUnixSeconds": GoldenFixture.value(rejection.recheckAtUnixSeconds)
      ]
    case .permitted(let permit):
      return [
        "result": "permitted",
        "eventIdHex": permit.identity.eventIdHex,
        "currentEnin": permit.currentEnin,
        "startAtUnixSeconds": permit.startAtUnixSeconds,
        "stopAtUnixSeconds": permit.stopAtUnixSeconds,
        "displayName": permit.displayName,
        "payloadDigestHex": permit.payloadDigestHex,
        "containerSha256": GoldenFixture.sha256Hex(permit.container),
        "containerBytes": permit.container.count,
        "relayHopCount": permit.relayHopCount,
        "verificationScope": "currentLeaseOnly"
      ]
    }
  }

  private func artifactPair(for item: [String: Any], fixture: [String: Any]) throws -> (Data, Data) {
    let artifacts = try XCTUnwrap(fixture["artifacts"] as? [String: [String: String]])
    func load(_ key: String, inline: String) throws -> Data {
      if let hex = item[inline] as? String { return Data(try XCTUnwrap(GoldenFixture.bytes(hex: hex))) }
      let artifactName = try XCTUnwrap(item[key == "bundle" ? "bundle" : "handoff"] as? String)
      let fileName = try XCTUnwrap(artifacts[artifactName]?[key])
      return try Self.conformanceFile(fileName)
    }
    let bundle = try load("bundle", inline: "bundleHex")
    var handoff = try load("handoff", inline: "handoffHex")
    if let offset = GoldenFixture.int64(item["handoffFlipByteAt"]) {
      handoff[Int(offset)] ^= 0x01
    }
    return (bundle, handoff)
  }

  private static func conformanceFile(_ fileName: String) throws -> Data {
    let url = URL(fileURLWithPath: fileName)
    let fileURL = try XCTUnwrap(Bundle(for: GoldenVenueVerificationVerdictsTests.self).url(
      forResource: url.deletingPathExtension().lastPathComponent,
      withExtension: url.pathExtension,
      subdirectory: "venue-bundle-conformance"
    ), fileName)
    let data = try Data(contentsOf: fileURL)
    guard url.pathExtension == "hex" else { return data }
    let text = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
    return Data(try XCTUnwrap(GoldenFixture.bytes(hex: text)))
  }

  /// The two JSON-RPC calls the production registry client makes: a block
  /// pin, then the reader contract call that returns the registry context.
  nonisolated private static func registryResponse(for body: Data, registry: [String: Any]) -> Data {
    if registry["jsonRpcError"] as? Bool == true {
      return Data(#"{"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"unavailable"}}"#.utf8)
    }
    let text = String(decoding: body, as: UTF8.self)
    if text.contains("eth_getBlockByNumber") {
      let blockHash = registry["blockHash"] as? String ?? ""
      return Data(#"{"jsonrpc":"2.0","id":1,"result":{"number":"0x2a","hash":"\#(blockHash)"}}"#.utf8)
    }
    let context = registry["contextAbiHex"] as? String ?? ""
    return Data(#"{"jsonrpc":"2.0","id":2,"result":"0x\#(context)"}"#.utf8)
  }

  // MARK: - Pure cases

  private func pureOutcome(section: String, item: [String: Any]) throws -> Any {
    typealias Logic = VenueBundleVerificationLogic
    switch section {
    case "importFailureForIdentityCode":
      let code = try XCTUnwrap(item["code"] as? String)
      return GoldenFixture.value(Logic.importFailure(forIdentityCode: code)?.rawValue)
    case "servingBlockForCode":
      let code = try XCTUnwrap(item["code"] as? String)
      return GoldenFixture.value(Logic.servingBlock(forCode: code)?.rawValue)
    case "definitionClassification":
      let verdict = try classification(item["classification"] as? String)
      return [
        "projection": Self.name(Logic.definitionProjection(for: verdict)),
        "importFailure": GoldenFixture.value(Logic.importFailure(forProjection: verdict)?.rawValue)
      ]
    case "barnardJoinMode":
      let mode: ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode?
      switch item["mode"] as? String {
      case "OPEN": mode = .OPEN
      case "GATED": mode = .GATED
      case nil: mode = nil
      case let other?: throw GoldenCaseError.unknownInput(other)
      }
      return GoldenFixture.value(Logic.barnardJoinMode(mode).map { Int($0) })
    case "floorDivMod":
      let a = try XCTUnwrap(GoldenFixture.int64(item["a"]))
      let b = try XCTUnwrap(GoldenFixture.int64(item["b"]))
      return ["div": Logic.floorDiv(a, b), "mod": Logic.floorMod(a, b)]
    case "overlap":
      let intervals = try XCTUnwrap(item["intervals"] as? [[NSNumber]]).map {
        (start: $0[0].int64Value, end: $0[1].int64Value, eninSeconds: $0[2].int64Value)
      }
      return Logic.hasOverlappingEnvelopeIntervals(intervals)
    case "definitionEninWindow":
      let window = Logic.definitionEninWindow(
        validFromUnixSeconds: try XCTUnwrap(GoldenFixture.int64(item["validFrom"])),
        validUntilUnixSeconds: try XCTUnwrap(GoldenFixture.int64(item["validUntil"])),
        eninSeconds: try XCTUnwrap(GoldenFixture.int64(item["eninSeconds"]))
      )
      return GoldenFixture.value(window.map { [$0.start, $0.end] })
    case "coverageGap":
      let candidates = try XCTUnwrap(item["candidates"] as? [[NSNumber]]).map {
        (from: $0[0].int64Value, to: $0[1].int64Value)
      }
      return Logic.hasCoverageGap(
        candidates: candidates,
        requiredStart: try XCTUnwrap(GoldenFixture.int64(item["requiredStart"])),
        requiredEnd: try XCTUnwrap(GoldenFixture.int64(item["requiredEnd"]))
      )
    case "coverageOutcome":
      let intervals = try XCTUnwrap(item["intervals"] as? [[NSNumber]]).map {
        (from: $0[0].int64Value, to: $0[1].int64Value)
      }
      return Logic.coverageOutcome(
        referenceEninSeconds: GoldenFixture.int64(item["referenceEninSeconds"]).map { UInt16($0) },
        validFromUnixSeconds: try XCTUnwrap(GoldenFixture.int64(item["validFrom"])),
        validUntilUnixSeconds: try XCTUnwrap(GoldenFixture.int64(item["validUntil"])),
        coverageIntervals: intervals
      ).rawValue
    case "importFailureForProjection":
      let verdict: ExportedKotlinPackages.org.levarac.parallax.venue.VenueDefinitionClassification
      switch item["projection"] as? String {
      case "open": verdict = .OPEN_WITH_EVENT_CODE_HASH
      case "gatedUnsupported": verdict = .GATED_REQUIRES_EXTERNAL_HASH
      case "unusable": verdict = .NO_USABLE_JOIN_DECLARATION
      case let other: throw GoldenCaseError.unknownInput(String(describing: other))
      }
      return GoldenFixture.value(Logic.importFailure(forProjection: verdict)?.rawValue)
    case "servingRejectionPairing":
      let reason = try XCTUnwrap(VenueServingBlock(rawValue: try XCTUnwrap(item["reason"] as? String)))
      return VenueServingRejection(
        reason: reason, recheckAtUnixSeconds: GoldenFixture.int64(item["recheckAtUnixSeconds"])
      ) != nil
    default:
      throw GoldenCaseError.unknownSection(section)
    }
  }

  private func classification(
    _ name: String?
  ) throws -> ExportedKotlinPackages.org.levarac.parallax.venue.VenueDefinitionClassification {
    switch name {
    case "OPEN_WITH_EVENT_CODE_HASH": return .OPEN_WITH_EVENT_CODE_HASH
    case "GATED_REQUIRES_EXTERNAL_HASH": return .GATED_REQUIRES_EXTERNAL_HASH
    case "NO_USABLE_JOIN_DECLARATION": return .NO_USABLE_JOIN_DECLARATION
    default: throw GoldenCaseError.unknownInput(String(describing: name))
    }
  }

  private static func name(_ projection: VenueBundleVerificationLogic.DefinitionProjection) -> String {
    switch projection {
    case .open: "open"
    case .gatedUnsupported: "gatedUnsupported"
    case .unusable: "unusable"
    }
  }
}

enum GoldenCaseError: Error {
  case unknownSection(String)
  case unknownInput(String)
}

private final class LockedRegistryMode: @unchecked Sendable {
  private let lock = NSLock()
  private var value: String

  init(_ value: String) { self.value = value }

  func set(_ newValue: String) {
    lock.lock(); value = newValue; lock.unlock()
  }

  func get() -> String {
    lock.lock(); defer { lock.unlock() }
    return value
  }
}
