// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import XCTest
@testable import Beid

@MainActor
final class LocalizationContractTests: XCTestCase {
  func testDesignSystemCopyUsesLocalizedTypes() {
    let hero = BeidHeroHeader(title: "Title", subtitle: "Subtitle")
    let primaryButton = BeidPrimaryButton(.SharedTexts.bluetoothDeniedOpenSettingsButton) {}
    let secondaryButton = BeidSecondaryButton(title: "Secondary") {}
    let textControl = BeidTextControlLabel("Copy")
    let status = BeidStatusLayout(title: "Status", message: "Message")
    let metric = BeidMetricRow(label: "Label", value: "Value")
    let dynamicMetric = BeidMetricRow(label: "Label", verbatimValue: "runtime-value")

    XCTAssertEqual(typeName(of: hero.title), "SwiftUI.LocalizedStringKey")
    XCTAssertEqual(typeName(of: hero.subtitle), "Swift.Optional<SwiftUI.LocalizedStringKey>")
    XCTAssertEqual(typeName(of: primaryButton.title), "Foundation.LocalizedStringResource")
    XCTAssertEqual(String(localized: primaryButton.title), "Open Settings")
    XCTAssertEqual(typeName(of: secondaryButton.title), "SwiftUI.LocalizedStringKey")
    XCTAssertEqual(typeName(of: textControl.title), "Foundation.LocalizedStringResource")
    XCTAssertEqual(typeName(of: status.title), "SwiftUI.LocalizedStringKey")
    XCTAssertEqual(typeName(of: status.message), "SwiftUI.LocalizedStringKey")
    XCTAssertEqual(typeName(of: metric.label), "SwiftUI.LocalizedStringKey")
    XCTAssertEqual(typeName(of: metric.value), "SwiftUI.Text")
    XCTAssertEqual(typeName(of: dynamicMetric.value), "SwiftUI.Text")
  }

  func testSharedRecordAccessibilityText() {
    XCTAssertEqual(String(localized: .SharedTexts.recordsHomeRecordAccessibility("Expo")), "Record for Expo")
    XCTAssertEqual(
      String(localized: .SharedTexts.sigilRecordAccessibilitySummary(3, 7)),
      "Devices heard: 3. Window 7. Mutual check not available yet."
    )
  }

  private func typeName<T>(of value: T) -> String {
    String(reflecting: T.self)
  }
}
