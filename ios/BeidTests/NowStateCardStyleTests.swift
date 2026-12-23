// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit
import XCTest
@testable import Beid

/// WCAG 2.x relative luminance and contrast of SwiftUI colors, resolved to
/// 8-bit sRGB the way the screen renders them. Written out here so a contrast
/// claim in a test never reads its ratio from the code under test.
enum WCAGContrast {
  static func srgb(_ color: Color) -> (r: Double, g: Double, b: Double) {
    let resolved = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: .light))
    let space = CGColorSpace(name: CGColorSpace.sRGB)!
    let converted = resolved.cgColor.converted(to: space, intent: .defaultIntent, options: nil)!
    let c = converted.components!
    return (
      (c[0] * 255).rounded() / 255, (c[1] * 255).rounded() / 255, (c[2] * 255).rounded() / 255
    )
  }

  static func hex(_ color: Color) -> String {
    let c = srgb(color)
    return String(format: "#%02X%02X%02X", Int((c.r * 255).rounded()), Int((c.g * 255).rounded()), Int((c.b * 255).rounded()))
  }

  static func luminance(_ color: Color) -> Double {
    func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
    let c = srgb(color)
    return 0.2126 * linear(c.r) + 0.7152 * linear(c.g) + 0.0722 * linear(c.b)
  }

  static func ratio(_ a: Color, _ b: Color) -> Double {
    let (hi, lo) = (max(luminance(a), luminance(b)), min(luminance(a), luminance(b)))
    return (hi + 0.05) / (lo + 0.05)
  }
}

/// Pins the per-state card treatment decided in beid#916 (DESIGN.md "Now
/// guidance exception (iOS, #930)"). Expected values are literals from the
/// decision, never read back from `NowStateCardStyle`.
final class NowStateCardStyleTests: XCTestCase {
  private let ink = "#0B0B0F"
  private let sub = "#6E6E78"
  private let bg = "#FFFFFF"
  private let onInkSub = "#8E8E96"

  private let expected: [(state: NowStateCard, fill: NowStateCardStyle.Fill, border: NowStateCardStyle.Border)] = [
    (.listening, .none, .dashed),
    (.foundOrJoining, .none, .ink),
    (.sensing, .ink, .none),
    (.signalLost, .amber, .none),
    (.notFoundYet, .amber, .none),
    (.sealed, .green, .none),
    (.bluetoothOff, .red, .none),
  ]

  func testTableCoversEverySevenStatesOnce() {
    XCTAssertEqual(NowStateCard.allCases.count, 7)
    XCTAssertEqual(expected.count, 7)
    for state in NowStateCard.allCases {
      XCTAssertEqual(expected.filter { $0.state == state }.count, 1, "\(state)")
    }
  }

  func testEveryStateHasTheDecidedFillAndBorder() {
    for row in expected {
      XCTAssertEqual(row.state.style.fill, row.fill, "\(row.state) fill")
      XCTAssertEqual(row.state.style.border, row.border, "\(row.state) border")
    }
  }

  func testSemanticFillsUseTheLibraryColorsExactly() throws {
    let hexByFill: [(NowStateCardStyle.Fill, String)] = [
      (.ink, ink), (.amber, "#FF9F0A"), (.green, "#30D158"), (.red, "#FF453A"),
    ]
    for (fill, hex) in hexByFill {
      let style = NowStateCardStyle(fill: fill, border: .none)
      XCTAssertEqual(WCAGContrast.hex(try XCTUnwrap(style.fillColor, "\(fill)")), hex, "\(fill)")
    }
    XCTAssertNil(NowStateCardStyle(fill: .none, border: .none).fillColor)
  }

  func testTextAndSymbolsOnSemanticFillsAreInkNeverSubOrBg() {
    for row in expected where [.amber, .green, .red].contains(row.fill) {
      let style = row.state.style
      XCTAssertEqual(WCAGContrast.hex(style.foreground), ink, "\(row.state) foreground")
      XCTAssertEqual(WCAGContrast.hex(style.secondary), ink, "\(row.state) secondary")
      XCTAssertNotEqual(WCAGContrast.hex(style.secondary), sub, "\(row.state) must not use sub")
      XCTAssertNotEqual(WCAGContrast.hex(style.foreground), bg, "\(row.state) must not use bg")
    }
  }

  func testPlainAndInkCardsKeepTheirShippedTextColors() {
    for state in [NowStateCard.listening, .foundOrJoining] {
      XCTAssertEqual(WCAGContrast.hex(state.style.foreground), ink, "\(state)")
      XCTAssertEqual(WCAGContrast.hex(state.style.secondary), sub, "\(state)")
    }
    XCTAssertEqual(WCAGContrast.hex(NowStateCard.sensing.style.foreground), bg)
    XCTAssertEqual(WCAGContrast.hex(NowStateCard.sensing.style.secondary), onInkSub)
  }

  /// Every text color a card uses must clear AA (4.5:1) on that card's own
  /// ground: its fill, or the white page when the card has no fill.
  func testEveryStateTextClearsAAOnItsOwnGround() {
    for state in NowStateCard.allCases {
      let style = state.style
      let ground = style.fillColor ?? DS.Color.surfaceCanvas
      XCTAssertGreaterThanOrEqual(WCAGContrast.ratio(style.foreground, ground), 4.5, "\(state) foreground")
      XCTAssertGreaterThanOrEqual(WCAGContrast.ratio(style.secondary, ground), 4.5, "\(state) secondary")
    }
  }
}
