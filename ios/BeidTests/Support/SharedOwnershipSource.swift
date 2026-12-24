// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
import XCTest

/// App source prepared for the source-shape half of a shared ownership gate.
///
/// Reads the copy of the `Beid` tree that `ios/project.yml` puts in the test
/// bundle, because the checkout is not guaranteed to be on disk at test time.
/// Comments are removed and whitespace is collapsed, so a gate compares code.
struct SharedOwnershipSource {
  let code: String

  init(_ relativePath: String) throws {
    let resources = try XCTUnwrap(Bundle(for: BundleMarker.self).resourceURL)
    let source = try String(contentsOf: resources.appendingPathComponent(relativePath), encoding: .utf8)
    code = try Self.normalized(source)
  }

  /// The declaration starting at `signature`, through its closing brace.
  func declaration(_ signature: String) throws -> String {
    XCTAssertEqual(occurrences(of: signature), 1, "expected one declaration of \(signature)")
    let start = try XCTUnwrap(code.range(of: signature)).lowerBound
    var depth = 0
    for index in code.indices[start...] {
      if code[index] == "{" { depth += 1 }
      if code[index] == "}" {
        depth -= 1
        if depth == 0 { return String(code[start...index]) }
      }
    }
    throw UnclosedDeclaration(signature: signature)
  }

  func occurrences(of text: String) -> Int {
    code.components(separatedBy: text).count - 1
  }

  static func normalized(_ source: String) throws -> String {
    // String literals are matched first so that "//" inside one is kept.
    let pattern = try NSRegularExpression(pattern: #""(?:\\.|[^"\\\n])*"|//[^\n]*|/\*[\s\S]*?\*/"#)
    let whole = NSRange(source.startIndex..., in: source)
    var code = source
    for match in pattern.matches(in: source, range: whole).reversed() {
      guard let range = Range(match.range, in: source), source[range].hasPrefix("/") else { continue }
      code.replaceSubrange(range, with: " ")
    }
    return code.split(whereSeparator: \.isWhitespace).joined(separator: " ")
  }

  private struct UnclosedDeclaration: Error { let signature: String }
  private final class BundleMarker {}
}
