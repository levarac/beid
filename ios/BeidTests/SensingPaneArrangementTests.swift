// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import XCTest
@testable import Beid

final class SensingPaneArrangementTests: XCTestCase {
  // Default text size: a 240-point radar, a 16-point gap and a caption
  // wrapped to two 16-point lines.
  private let paneHeight: CGFloat = 240 + 16 + 2 * 16
  // Status line, gap and a one-line event heading.
  private let singleLineHeader: CGFloat = 14 + 16 + 24
  private var supportingViewport: CGFloat {
    SensingPaneArrangement.minimumSupportingViewport(textLineHeight: 19)
  }
  private var requiredHeight: CGFloat {
    SensingPaneArrangement.independentScrollChrome + singleLineHeader + paneHeight + supportingViewport
  }

  private func resolve(
    isRegularWidth: Bool = true,
    isAccessibilityTextSize: Bool = false,
    contentWidth: CGFloat = 640,
    supportsIndependentScroll: Bool = true,
    availableHeight: CGFloat,
    headerHeight: CGFloat?,
    paneHeight: CGFloat? = nil,
    minimumSupportingViewport: CGFloat? = nil
  ) -> SensingPaneArrangement {
    SensingPaneArrangement.resolve(
      isRegularWidth: isRegularWidth,
      isAccessibilityTextSize: isAccessibilityTextSize,
      contentWidth: contentWidth,
      columnMinimumWidth: 240,
      supportsIndependentScroll: supportsIndependentScroll,
      availableHeight: availableHeight,
      headerHeight: headerHeight,
      paneHeight: paneHeight ?? self.paneHeight,
      minimumSupportingViewport: minimumSupportingViewport ?? supportingViewport
    )
  }

  func testSupportingViewportHoldsGuidanceAndOneWholeControl() {
    XCTAssertEqual(supportingViewport, 2 * 19 + 16 + 44)
    XCTAssertEqual(SensingPaneArrangement.independentScrollChrome, 6 * 16)
    XCTAssertEqual(requiredHeight, 536)
  }

  func testTallWindowWithSingleLineHeaderScrollsPanesIndependently() {
    XCTAssertEqual(resolve(availableHeight: 900, headerHeight: singleLineHeader), .independentScroll)
  }

  func testBoundaryNeedsTheWholePanelAndSupportingViewport() {
    XCTAssertEqual(resolve(availableHeight: requiredHeight, headerHeight: singleLineHeader), .independentScroll)
    XCTAssertEqual(resolve(availableHeight: requiredHeight - 0.5, headerHeight: singleLineHeader), .sideBySide)
  }

  func testPreviousAllowanceNoLongerLeavesAnEmptySupportingViewport() {
    // The earlier guard accepted the panes plus 128 points (416 in all),
    // which the outer padding, panel padding and header already exceed.
    XCTAssertEqual(resolve(availableHeight: paneHeight + 128, headerHeight: singleLineHeader), .sideBySide)
  }

  func testWrappedHeadingAndVenueSubtitleKeepTheSharedScrollView() {
    // Status, a heading wrapped to two lines and a one-line venue subtitle.
    let tallHeader: CGFloat = 14 + 16 + 2 * 24 + 16 + 21
    XCTAssertEqual(resolve(availableHeight: requiredHeight, headerHeight: tallHeader), .sideBySide)
    XCTAssertEqual(
      resolve(availableHeight: requiredHeight - singleLineHeader + tallHeader, headerHeight: tallHeader),
      .independentScroll
    )
  }

  func testUnmeasuredHeaderKeepsTheSharedScrollView() {
    XCTAssertEqual(resolve(availableHeight: 2000, headerHeight: nil), .sideBySide)
  }

  func testLargerNonAccessibilityTextRaisesTheRequiredHeight() {
    // Scaled caption, guidance line and header at a larger standard size.
    let scaledPanes: CGFloat = 240 + 16 + 2 * 22
    let scaledViewport = SensingPaneArrangement.minimumSupportingViewport(textLineHeight: 26)
    let scaledHeader: CGFloat = 19 + 16 + 33
    XCTAssertEqual(
      resolve(
        availableHeight: requiredHeight + 24, headerHeight: scaledHeader,
        paneHeight: scaledPanes, minimumSupportingViewport: scaledViewport
      ),
      .sideBySide
    )
  }

  func testAccessibilityTextStacksInTheSharedScrollView() {
    XCTAssertEqual(
      resolve(isAccessibilityTextSize: true, availableHeight: 2000, headerHeight: singleLineHeader),
      .stacked
    )
  }

  func testCompactOrNarrowWidthsStack() {
    XCTAssertEqual(resolve(isRegularWidth: false, availableHeight: 2000, headerHeight: singleLineHeader), .stacked)
    XCTAssertEqual(
      resolve(contentWidth: 2 * 240 + 24 - 1, availableHeight: 2000, headerHeight: singleLineHeader),
      .stacked
    )
    XCTAssertEqual(
      resolve(contentWidth: 2 * 240 + 24, availableHeight: 2000, headerHeight: singleLineHeader),
      .independentScroll
    )
  }

  func testWithoutTheNativeSplitWideWindowsKeepPanesSideBySide() {
    // iOS 27.0 and earlier keep the AnyLayout path regardless of height.
    XCTAssertEqual(
      resolve(supportsIndependentScroll: false, availableHeight: 2000, headerHeight: singleLineHeader),
      .sideBySide
    )
    XCTAssertEqual(
      resolve(supportsIndependentScroll: false, availableHeight: 300, headerHeight: singleLineHeader),
      .sideBySide
    )
  }
}
