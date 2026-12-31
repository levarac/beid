// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import SwiftUI

/// Every place a record's Sigil is drawn, with its size and both grounds.
///
/// The grounds were measured from the Flat 2b Figma exports (beid#653 OD-6),
/// not chosen: 07 and 09 draw the Sigil on a filled ink disc; 04, 04c, 06, 08
/// and 12 draw it with no ground, and 04's active card and 06 sit on an ink
/// page. The variant (full or mini) is not decided here: `layoutSigil` picks it
/// from the size, so 04's past rows (60), 08's rows (48) and 12's rows (40) are
/// minis.
enum RecordSigilPlacement: CaseIterable {
  /// Frame 04, the in-progress card (node 183:13).
  case homeActiveCard
  /// Frames 04 / 04c, a past event row (nodes 183:54, 203:47).
  case homePastRow
  /// The saved-record grid uses an ink disc on the canvas.
  case recordsGrid
  /// Frame 06, Sensing — Sealed (node 184:65).
  case sensingSealed
  /// Frame 08, an Event Detail session row (node 184:266).
  case eventDetailRow
  /// Frame 09, Proof Detail (node 204:36).
  case proofDetail
  /// Frame 12, a Report Detail session-proof row (nodes 206:174, 206:213;
  /// 40×40, no ground, `#0B0B0F` strokes).
  case reportDetailRow

  var size: CGFloat {
    switch self {
    case .homeActiveCard: 84
    case .homePastRow: 60
    case .recordsGrid: DS.Size.recordsGridSigil
    case .sensingSealed: DS.Size.sensingSealedSigil
    case .eventDetailRow: DS.Size.proofRowMinHeight - DS.Space.l
    case .proofDetail: DS.Size.proofDetailSigil
    case .reportDetailRow: 40
    }
  }

  var page: RecordSigilSlot.Ground {
    switch self {
    case .homeActiveCard, .sensingSealed: .ink
    case .homePastRow, .recordsGrid, .eventDetailRow, .proofDetail, .reportDetailRow: .canvas
    }
  }

  var sigilGround: BeidSharedKit.sigil.SigilGround {
    switch self {
    case .proofDetail, .recordsGrid: .DISC
    case .homeActiveCard, .homePastRow, .sensingSealed, .eventDetailRow, .reportDetailRow: .NONE
    }
  }
}

/// A record's Sigil (beid#653), or the neutral ring when the record has no
/// Sigil data.
///
/// `input` comes from `SensingCoordinator.sigilInput(forProofId:)` (stored)
/// or `liveSigilInput` (frame 04's in-progress card). `nil` is the only "no
/// data" signal: records from before #653, killed sessions, sessions over
/// 1,024 peers and restored records all have no row. They keep the ring.
/// Nothing is inferred from counts.
///
/// With data, the real Sigil is drawn by `BeidSigilView` and carries its
/// VoiceOver summary (DESIGN.md §13). Presence 2 (mutual) never exists on the
/// device, so a mini (≤ 60) is the centre dot alone. That is the shared
/// layout's own output for measured data, not a placeholder (OD-3).
struct RecordSigilSlot: View {
  /// The page the slot sits on.
  enum Ground {
    case canvas
    case ink

    fileprivate var ringColor: SwiftUI.Color {
      switch self {
      case .canvas: DS.Color.strokeHairline
      case .ink: DS.Color.strokeHairlineOnInk
      }
    }

    var sigilPage: SigilPage {
      switch self {
      case .canvas: .canvas
      case .ink: .ink
      }
    }
  }

  /// What the slot draws for a given input. Pure, so the "no data → ring"
  /// rule can be pinned by a test.
  enum Artwork {
    case neutralRing
    case sigil(BeidSharedKit.sigil.SigilInput)
  }

  static func artwork(for input: BeidSharedKit.sigil.SigilInput?) -> Artwork {
    guard let input else { return .neutralRing }
    return .sigil(input)
  }

  /// How much sensing one drawn ring stands for. A long Record puts several
  /// signing windows on one ring. Nil when no Sigil with rings is drawn.
  static func minutesPerRing(input: BeidSharedKit.sigil.SigilInput?, placement: RecordSigilPlacement) -> Int? {
    guard case let .sigil(input) = artwork(for: input) else { return nil }
    let layout = BeidSharedKit.sigil.layoutSigil(
      input: input, size: Double(placement.size), ground: placement.sigilGround
    )
    guard layout.isSuccess, !layout.isMini else { return nil }
    return Int(layout.windowsPerRing) * Int(ClockPreflightController.barnardEngineEninSeconds) / 60
  }

  /// Accessibility text for the exact Sigil layout drawn by a placement.
  static func accessibilitySummary(
    input: BeidSharedKit.sigil.SigilInput?,
    placement: RecordSigilPlacement,
    isDeviceRecord: Bool,
    hasSealedRecord: Bool = false
  ) -> String? {
    guard case let .sigil(input) = artwork(for: input) else {
      return missingArtworkSummary(for: placement, hasSealedRecord: hasSealedRecord)
    }
    let layout = BeidSharedKit.sigil.layoutSigil(
      input: input,
      size: Double(placement.size),
      ground: placement.sigilGround
    )
    guard !SigilDrawing.isAccessibilityHidden(for: layout) else { return nil }
    return isDeviceRecord
      ? SigilDrawing.recordAccessibilitySummary(for: layout)
      : SigilDrawing.accessibilitySummary(for: layout)
  }

  static var noArtwork: String {
    String(
      localized: "record.sigil.noArtwork",
      defaultValue: "No artwork for this record",
      comment: "VoiceOver description of a saved record without a device pattern."
    )
  }

  private static func missingArtworkSummary(
    for placement: RecordSigilPlacement, hasSealedRecord: Bool
  ) -> String? {
    switch placement {
    case .homeActiveCard:
      nil
    case .sensingSealed:
      hasSealedRecord ? noArtwork : nil
    case .homePastRow, .recordsGrid, .eventDetailRow, .proofDetail, .reportDetailRow:
      noArtwork
    }
  }

  let input: BeidSharedKit.sigil.SigilInput?
  let placement: RecordSigilPlacement
  var isDeviceRecord = false
  // The sealed placement can also render a live drawing.
  var hasSealedRecord = false

  var body: some View {
    switch Self.artwork(for: input) {
    case .neutralRing:
      let ring = Circle()
        .strokeBorder(placement.page.ringColor, lineWidth: DS.Size.hairline)
        .frame(width: placement.size, height: placement.size)
      // Tiles and detail links have explicit labels and carry their own value.
      if let summary = Self.missingArtworkSummary(for: placement, hasSealedRecord: hasSealedRecord),
         placement == .proofDetail || placement == .homePastRow || placement == .sensingSealed {
        ring.accessibilityElement(children: .ignore)
          .accessibilityLabel(Text(verbatim: summary))
      } else {
        ring.accessibilityHidden(true)
      }
    case let .sigil(input):
      BeidSigilView(
        input: input,
        size: placement.size,
        ground: placement.sigilGround,
        page: placement.page.sigilPage,
        style: placement == .sensingSealed ? .sealedOnInk : .standard,
        isDeviceRecord: isDeviceRecord
      )
    }
  }
}
