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
  @ObservedObject var sensing: SensingCoordinator
  var onRetryVerification: () -> Void = {}
  @State private var field = SensingGravityFieldModel()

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
        ZStack {
          // One page over the other: the light one fades in on the same drawing.
          if stage == .finished {
            page(stage: stage, palette: .record, available: geometry.size).transition(.opacity)
          } else {
            page(stage: stage, palette: .sensing, available: geometry.size).transition(.opacity)
          }
        }
        .animation(DS.Motion.recordReveal, value: stage == .finished)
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

  private func page(stage: SensingArrival.Stage, palette: SensingGravityPalette, available: CGSize) -> some View {
    ScrollView {
      BeidAdaptiveContent {
        VStack(alignment: .leading, spacing: DS.Space.l) {
          message(stage: stage, palette: palette)
          Spacer(minLength: 0)
          SensingGravityView(sensing: sensing, field: field, palette: palette, isStill: reduceMotion)
            .frame(width: fieldSize(in: available), height: fieldSize(in: available))
            .frame(maxWidth: .infinity)
          Spacer(minLength: 0)
          if let event, EventIdentityVerificationPresentation.forStatus(event.identityVerification) != nil {
            BeidPanel {
              EventIdentityVerificationRow(status: event.identityVerification, onRetry: onRetryVerification)
            }
          }
        }
        .padding(.horizontal, DS.Space.pageMargin)
        .padding(.vertical, DS.Space.m)
        .frame(minHeight: available.height, alignment: .top)
      }
    }
    .scrollBounceBehavior(.basedOnSize)
    .background(palette.ground)
    .accessibilityIdentifier("scan.arrival")
  }

  /// Leaves room for the text above it, and stops growing on an iPad.
  private func fieldSize(in available: CGSize) -> CGFloat {
    let width = available.width - 2 * DS.Space.pageMargin
    return max(DS.Size.liveSessionRadarField, min(width, available.height * 0.6, DS.Size.sensingGravityFieldMax))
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
        .transition(.opacity)
      }
      .animation(DS.Motion.standard, value: stage)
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
