// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI

/// What the opening says at one stage. It has no number: no seconds, no time
/// left, no device count and no goal.
struct SensingArrivalCopy {
  let title: LocalizedStringResource
  let body: LocalizedStringResource

  init(stage: SensingArrival.Stage) {
    switch stage {
    case .looking:
      title = "sensing.arrival.looking.title"
      body = "sensing.arrival.looking.body"
    case .nobodyYet:
      title = "sensing.arrival.nobody.title"
      body = "sensing.arrival.nobody.body"
    case .recordCreated:
      title = "sensing.arrival.created.title"
      body = "sensing.arrival.created.body"
    case .finished:
      title = "sensing.arrival.finished.title"
      body = "sensing.arrival.finished.body"
    }
  }
}

/// The first minute of a session, from joining to "Record saved".
///
/// The screen is dark while devices are pulled in and turns light when the
/// Record is saved. The drawing keeps its place, so the picture that grew is
/// the picture that stays. Sensing goes on after that.
struct SensingArrivalView: View {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.sensingSaveProgress) private var saveProgress
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @ObservedObject var sensing: SensingCoordinator
  var onRetryVerification: () -> Void = {}

  private var event: EventSession? {
    switch sensing.phase {
    case .eventFound(let event), .recording(let event, _), .signalLost(let event, _): event
    case .idle, .sensing: nil
    }
  }

  var body: some View {
    TimelineView(.periodic(from: .now, by: 1)) { timeline in
      let now = sensing.sensingPresentationNow(timeline.date)
      let stage = sensing.arrival.stage(at: now, recordIsStored: sensing.currentRecordIsStored)
      GeometryReader { geometry in
        page(stage: stage, available: geometry.size)
      }
      .sensoryFeedback(trigger: stage) { old, new in
        Self.marksRecord(from: old, to: new) ? .success : nil
      }
      .onChange(of: stage) { _, new in
        if new != .looking { announce(new) }
      }
    }
  }

  /// The one touch of the opening: the Record came into being on this screen.
  /// Coming back to a Record that already exists gives none.
  static func marksRecord(from old: SensingArrival.Stage, to new: SensingArrival.Stage) -> Bool {
    (old == .looking || old == .nobodyYet) && new == .recordCreated
  }

  private func page(stage: SensingArrival.Stage, available: CGSize) -> some View {
    let saved = stage == .finished
    // Switch ink at the midpoint instead of fading the drawing into its own
    // background. Both renderers use the same geometry during the reveal.
    let palette: SensingGravityPalette = saved && saveProgress >= 0.5 ? .record : .sensing
    return ScrollView {
      BeidAdaptiveContent {
        ArrivalLayout(viewport: available) {
          ZStack(alignment: .topLeading) {
            // Reserve the last line in advance where it fits. At accessibility
            // sizes the actual message takes priority over a fixed position.
            if stage == .recordCreated && !dynamicTypeSize.isAccessibilitySize {
              message(stage: .finished, palette: .record).hidden().accessibilityHidden(true)
            }
            if saved {
              message(stage: .finished, palette: .record).opacity(saveProgress)
            } else {
              message(stage: stage, palette: .sensing)
            }
          }
          if saved, let picture = sensing.firstRingsPicture {
            FirstRingsView(picture: picture, palette: palette, fitsCover: false)
          } else {
            SensingGravityView(sensing: sensing, palette: palette, isStill: reduceMotion)
          }
          if let event, EventIdentityVerificationPresentation.forStatus(event.identityVerification) != nil {
            BeidPanel {
              EventIdentityVerificationRow(status: event.identityVerification, onRetry: onRetryVerification)
            }
          }
        }
        .padding(.horizontal, DS.Space.pageMargin)
      }
    }
    .scrollBounceBehavior(.basedOnSize)
    .accessibilityIdentifier("scan.arrival")
  }

  private func message(stage: SensingArrival.Stage, palette: SensingGravityPalette) -> some View {
    let copy = SensingArrivalCopy(stage: stage)
    return VStack(alignment: .leading, spacing: DS.Space.s) {
      if let event {
        Text(verbatim: event.name)
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(palette.secondary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityIdentifier("scan.arrival.event")
      }
      ZStack(alignment: .topLeading) {
        VStack(alignment: .leading, spacing: DS.Space.s) {
          Text(copy.title)
            .beidTextStyle(DS.Font.Library.display46)
            .foregroundStyle(palette.mark)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier("scan.arrival.title")
          Text(copy.body)
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(palette.secondary)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("scan.arrival.body")
        }
        .id(stage)
        .transition(.asymmetric(
          insertion: .opacity.animation(DS.Motion.recordReveal.speed(2).delay(0.3)),
          removal: .opacity.animation(DS.Motion.recordReveal.speed(2))
        ))
      }
      .animation(DS.Motion.recordReveal, value: stage)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
  }

  private func announce(_ stage: SensingArrival.Stage) {
    let copy = SensingArrivalCopy(stage: stage)
    AccessibilityNotification.Announcement(
      "\(String(localized: copy.title)). \(String(localized: copy.body))"
    ).post()
  }
}

/// Measure the wrapped message and optional verification panel at their actual
/// column width. The footer already sits outside this viewport. Only the picture
/// gives up space; when even a compact field cannot fit, the page scrolls.
private struct ArrivalLayout: Layout {
  let viewport: CGSize

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let width = proposal.width ?? viewport.width
    let space = measure(width: width, subviews: subviews)
    return CGSize(width: width, height: space.height)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let space = measure(width: bounds.width, subviews: subviews)
    let column = ProposedViewSize(width: bounds.width, height: nil)
    subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.minY + DS.Space.m), proposal: column)
    subviews[1].place(
      at: CGPoint(x: bounds.midX, y: bounds.minY + space.center), anchor: .center,
      proposal: ProposedViewSize(width: space.side, height: space.side)
    )
    if subviews.count > 2 {
      subviews[2].place(
        at: CGPoint(x: bounds.minX, y: bounds.maxY - DS.Space.s), anchor: .bottomLeading, proposal: column
      )
    }
  }

  private func measure(width: CGFloat, subviews: Subviews) -> (height: CGFloat, center: CGFloat, side: CGFloat) {
    let column = ProposedViewSize(width: width, height: nil)
    let top = DS.Space.m + subviews[0].sizeThatFits(column).height + DS.Space.s
    let bottom = DS.Space.s + (subviews.count > 2 ? subviews[2].sizeThatFits(column).height + DS.Space.s : 0)
    // Leave room for the 21-point center mark and rings on both sides.
    let minimum = min(width, 88)
    let height = max(viewport.height, top + minimum + bottom)
    let free = height - top - bottom
    let side = max(minimum, min(width, free, viewport.height * 0.6, DS.Size.sensingGravityFieldMax))
    return (height, top + free / 2, side)
  }
}
