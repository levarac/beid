// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// The seven Now states whose card treatment DESIGN.md "Now guidance
/// exception (iOS, #930)" decides (beid#916). Found and Joining share one
/// treatment: an event is chosen and nothing is recorded yet.
enum NowStateCard: CaseIterable {
  case listening
  case foundOrJoining
  case sensing
  case signalLost
  case notFoundYet
  case sealed
  case bluetoothOff

  var style: NowStateCardStyle {
    switch self {
    case .listening: NowStateCardStyle(fill: .none, border: .dashed)
    case .foundOrJoining: NowStateCardStyle(fill: .none, border: .ink)
    case .sensing: NowStateCardStyle(fill: .ink, border: .none)
    // Amber means the person's attention is needed.
    case .signalLost, .notFoundYet: NowStateCardStyle(fill: .amber, border: .none)
    case .sealed: NowStateCardStyle(fill: .green, border: .none)
    case .bluetoothOff: NowStateCardStyle(fill: .red, border: .none)
    }
  }
}

/// A pure description of one Now state card: what fills it, what outlines it
/// and which text colors sit on it. Views read it and tests pin it.
///
/// The fill is never the only signal: the state headline, the status label
/// and the status symbol name the state in every case. Text and symbols on a
/// semantic fill are always ink; `bg` and `sub` fail AA there (white on red
/// is 3.41:1, sub on green about 2.5:1).
struct NowStateCardStyle: Equatable {
  enum Fill: Equatable {
    case none, ink, amber, green, red
  }

  enum Border: Equatable {
    case none, dashed, ink
  }

  let fill: Fill
  let border: Border

  var fillColor: Color? {
    switch fill {
    case .none: nil
    case .ink: DS.Color.textPrimary
    case .amber: DS.Color.statusPending
    case .green: DS.Color.statusOn
    case .red: DS.Color.statusOff
    }
  }

  /// Text and symbols that carry the card's content.
  var foreground: Color {
    fill == .ink ? DS.Color.labelOnActionPrimary : DS.Color.textPrimary
  }

  /// Supporting text: dimmed on the page and on ink, ink on a semantic fill.
  var secondary: Color {
    switch fill {
    case .none: DS.Color.textSecondary
    case .ink: DS.Color.textSecondaryOnInk
    case .amber, .green, .red: DS.Color.textPrimary
    }
  }
}

extension View {
  /// Applies a Now state card's text color, fill and outline. The card's
  /// padding and size stay with the caller, so a card grows with its content.
  func nowStateCard(_ state: NowStateCard) -> some View {
    modifier(NowStateCardSurface(style: state.style))
  }
}

private struct NowStateCardSurface: ViewModifier {
  let style: NowStateCardStyle

  func body(content: Content) -> some View {
    let shape = RoundedRectangle(cornerRadius: DS.Radius.nowCard)
    content
      .foregroundStyle(style.foreground)
      .background {
        if let fill = style.fillColor { shape.fill(fill) }
      }
      .overlay {
        switch style.border {
        case .none: EmptyView()
        case .dashed:
          shape.stroke(DS.Color.strokeEmptyState, style: StrokeStyle(lineWidth: 2, dash: [5, 4]))
        case .ink: shape.stroke(DS.Color.textPrimary, lineWidth: 2)
        }
      }
  }
}
