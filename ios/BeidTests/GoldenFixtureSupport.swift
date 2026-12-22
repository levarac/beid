// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import CryptoKit
import Foundation
import XCTest

/// Reads and checks the golden fixtures under
/// `shared/src/commonTest/fixtures/golden/` (copied into the test bundle as the
/// `golden` folder). Each fixture holds its inputs and the `expected` outcome
/// today's iOS code gives for them. A test recomputes every `expected` from the
/// inputs, compares, and always writes the recomputed document to
/// `NSTemporaryDirectory()/beid-golden/<name>` so a deliberate change can be
/// re-recorded by copying that file over the fixture (see the README there).
enum GoldenFixture {
  static func load(_ name: String, file: StaticString = #filePath, line: UInt = #line) throws -> [String: Any] {
    let bundle = Bundle(for: GoldenFixtureBundleToken.self)
    let url = try XCTUnwrap(
      bundle.url(forResource: name, withExtension: nil, subdirectory: "golden"),
      "golden/\(name) is missing from the test bundle", file: file, line: line
    )
    let object = try JSONSerialization.jsonObject(with: Data(contentsOf: url))
    return try XCTUnwrap(object as? [String: Any], file: file, line: line)
  }

  /// Writes `document`, attaches it to `testCase` (kept in the .xcresult, so
  /// it survives a deleted simulator) and returns its path for the failure
  /// message.
  @discardableResult
  static func writeActual(_ document: [String: Any], name: String, testCase: XCTestCase) throws -> String {
    let data = try serialized(document)
    let directory = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("beid-golden", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let url = directory.appendingPathComponent(name)
    try data.write(to: url)
    let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
    attachment.name = name
    attachment.lifetime = .keepAlways
    testCase.add(attachment)
    return url.path
  }

  static func serialized(_ document: Any) throws -> Data {
    var data = try JSONSerialization.data(
      withJSONObject: document,
      options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
    )
    data.append(0x0a)
    return data
  }

  /// Compares the `expected` values of two parallel case lists by their
  /// canonical JSON text, so number and null spellings compare exactly.
  static func assertCasesEqual(
    recorded: [[String: Any]],
    actual: [[String: Any]],
    section: String,
    actualPath: String,
    file: StaticString = #filePath,
    line: UInt = #line
  ) {
    XCTAssertEqual(recorded.count, actual.count, "\(section): case count", file: file, line: line)
    for (index, pair) in zip(recorded, actual).enumerated() {
      let label = (pair.0["name"] as? String) ?? "#\(index)"
      let recordedText = canonicalText(pair.0["expected"] ?? NSNull())
      let actualText = canonicalText(pair.1["expected"] ?? NSNull())
      XCTAssertEqual(
        recordedText, actualText,
        "\(section) \(label): today's code differs from the fixture. Recomputed file: \(actualPath)",
        file: file, line: line
      )
    }
  }

  static func canonicalText(_ value: Any) -> String {
    guard JSONSerialization.isValidJSONObject([value]),
          let data = try? JSONSerialization.data(withJSONObject: [value], options: [.sortedKeys])
    else { return "<invalid>" }
    return String(decoding: data, as: UTF8.self)
  }

  static func int64(_ value: Any?) -> Int64? {
    (value as? NSNumber)?.int64Value
  }

  static func hex(_ bytes: some Sequence<UInt8>) -> String {
    bytes.map { String(format: "%02x", $0) }.joined()
  }

  static func bytes(hex: String) -> [UInt8]? {
    let clean = hex.hasPrefix("0x") ? String(hex.dropFirst(2)) : hex
    guard clean.count.isMultiple(of: 2) else { return nil }
    var result: [UInt8] = []
    var index = clean.startIndex
    while index < clean.endIndex {
      let next = clean.index(index, offsetBy: 2)
      guard let byte = UInt8(clean[index..<next], radix: 16) else { return nil }
      result.append(byte)
      index = next
    }
    return result
  }

  static func sha256Hex(_ bytes: some DataProtocol) -> String {
    hex(SHA256.hash(data: Data(bytes)))
  }

  static func value(_ optional: Any?) -> Any { optional ?? NSNull() }
}

private final class GoldenFixtureBundleToken {}
