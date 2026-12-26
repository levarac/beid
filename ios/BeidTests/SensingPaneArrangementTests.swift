// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import XCTest
@testable import Beid

final class SensingPaneArrangementTests: XCTestCase {
  func testDeviceLabelsAreSingularOnlyAtOne() {
    for count in [0, 1, 2] {
      let detail = SensingMetric.devicesHeard(count)
      let home = SensingMetric.devicesHeard(count, total: true)
      XCTAssertEqual(detail.value, String(count))
      XCTAssertEqual(home.value, String(count))
      XCTAssertEqual(String(localized: detail.label), count == 1 ? "DEVICE HEARD" : "DEVICES HEARD")
      XCTAssertEqual(String(localized: home.label), count == 1 ? "TOTAL DEVICE HEARD" : "TOTAL DEVICES HEARD")
    }
  }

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

/// The live Sensing panel grows only when the window has room in both
/// directions above Stop (beid#1160).
final class SensingPanelSizeTests: XCTestCase {
  private func resolve(_ width: CGFloat, _ height: CGFloat, isRegularWidth: Bool = true) -> SensingPanelSize {
    SensingPanelSize.resolve(isRegularWidth: isRegularWidth, available: CGSize(width: width, height: height))
  }

  /// Heights are the full-screen window less at least 100 points of bars and
  /// Stop, and at most 200.
  func testFullScreenWindows() {
    for barsAndStop: CGFloat in [100, 200] {
      XCTAssertEqual(resolve(1032, 1376 - barsAndStop), .large, "13-inch portrait")
      XCTAssertEqual(resolve(1376, 1032 - barsAndStop), .large, "13-inch landscape")
      XCTAssertEqual(resolve(744, 1133 - barsAndStop), .large, "iPad mini portrait")
      XCTAssertEqual(resolve(1133, 744 - barsAndStop), .standard, "iPad mini landscape")
    }
  }

  func testBothThresholdsAreInclusiveAndBothAreNeeded() {
    XCTAssertEqual(resolve(744, 700), .large)
    XCTAssertEqual(resolve(743.5, 2000), .standard)
    XCTAssertEqual(resolve(2000, 699.5), .standard)
  }

  func testCompactWidthNeverGrows() {
    XCTAssertEqual(resolve(2000, 2000, isRegularWidth: false), .standard)
  }

  func testStandardSizeIsUnchanged() {
    let standard = SensingPanelSize.standard
    XCTAssertEqual(standard.columnWidth - 2 * DS.Space.pageMargin, 552)
    XCTAssertEqual(standard.radarField, 240)
    XCTAssertEqual(standard.numberStyle.size, 40)
    XCTAssertEqual(standard.numberScale, 1)
  }

  func testLargeSizeGrowsEveryPartByAtLeastAQuarter() {
    let large = SensingPanelSize.large
    let panelWidth = large.columnWidth - 2 * DS.Space.pageMargin
    XCTAssertGreaterThanOrEqual(panelWidth, 690)
    XCTAssertGreaterThanOrEqual(panelWidth / 552, 1.25)
    XCTAssertGreaterThanOrEqual(large.radarField / 240, 1.25)
    XCTAssertGreaterThanOrEqual(large.numberStyle.size / 40, 1.25)
    XCTAssertEqual(large.numberStyle.textStyle, .largeTitle, "The numbers keep their Dynamic Type curve")
    XCTAssertTrue(large.numberStyle.usesMonospacedDigits)
  }

  /// From 100 minutes the time is wider than half of the pane. It must keep
  /// its size, and still leave room for a count of three digits.
  @MainActor
  func testLongElapsedTimeKeepsItsSizeInTheLargePane() {
    let large = SensingPanelSize.large
    let pane = (large.columnWidth - 2 * (DS.Space.pageMargin + DS.Space.m) - DS.Space.l) / 2
    func width(_ view: some View, offered: CGFloat) -> CGFloat {
      UIHostingController(rootView: view.dynamicTypeSize(.large))
        .sizeThatFits(in: CGSize(width: offered, height: 1000)).width
    }
    func metrics(_ values: String...) -> SensingMetricsView {
      SensingMetricsView(
        items: values.map { SensingMetric(value: $0, label: LocalizedStringResource(stringLiteral: $0)) },
        numberStyle: large.numberStyle, keepsNumbersOnOneLine: true
      )
    }
    let time = width(Text(verbatim: "100:00").beidTextStyle(large.numberStyle).fixedSize(), offered: pane)
    XCTAssertGreaterThan(time, pane / 2, "The case this test is about")
    XCTAssertGreaterThanOrEqual(width(metrics("100:00"), offered: pane / 2), time - 0.5)
    XCTAssertEqual(width(metrics("999", "100:00"), offered: pane), pane, accuracy: 0.5)
  }

  /// At the default text size the large radar and facts still stand side by
  /// side, and the height threshold holds a two-line heading with a venue.
  func testLargePanelKeepsItsPanesSideBySideAtTheThreshold() {
    let large = SensingPanelSize.large
    let columnMinimum = max(large.radarField, 224 * large.numberScale)
    let twoLineHeader: CGFloat = 14 + 16 + 2 * 25 + 16 + 21
    XCTAssertEqual(
      SensingPaneArrangement.resolve(
        isRegularWidth: true, isAccessibilityTextSize: false,
        contentWidth: large.columnWidth - 2 * (DS.Space.pageMargin + DS.Space.m),
        columnMinimumWidth: columnMinimum, supportsIndependentScroll: true,
        availableHeight: DS.Layout.largeSensingMinimumHeight, headerHeight: twoLineHeader,
        paneHeight: large.radarField + 16 + 2 * 16,
        minimumSupportingViewport: SensingPaneArrangement.minimumSupportingViewport(textLineHeight: 19)
      ),
      .independentScroll
    )
  }

  func testLabelsAreAtLeastElevenPointsInRegularWidthOnly() {
    let regular = SensingPanelLabels.resolve(isRegularWidth: true)
    XCTAssertGreaterThanOrEqual(regular.caption.size, 11)
    XCTAssertGreaterThanOrEqual(regular.time.size, 11)
    let compact = SensingPanelLabels.resolve(isRegularWidth: false)
    XCTAssertEqual(compact.caption.size, 10)
    XCTAssertEqual(compact.time.size, 10)
  }

  /// A larger field scales the drawing; a peer keeps its ring and direction.
  func testRadarKeepsRingAndDirectionInTheLargeField() {
    let sizes = [SensingPanelSize.standard.radarField, SensingPanelSize.large.radarField]
    for dBm in [-45.0, -70.0, -95.0] {
      let peer = SensingRadarPeer(id: "peer-a", signalStrength: .measured(dBm: dBm))
      let nodes = sizes.compactMap { SensingRadarProjection.project([peer], size: $0).nodes.first }
      XCTAssertEqual(nodes.count, 2)
      XCTAssertEqual(nodes[0].angleDegrees, nodes[1].angleDegrees)
      XCTAssertEqual(nodes[1].radius / nodes[0].radius, sizes[1] / sizes[0], accuracy: 0.0001)
    }
  }
}
