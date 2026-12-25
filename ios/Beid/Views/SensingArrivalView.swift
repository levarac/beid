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
/// One view for every stage, so the drawing carries over from one to the next:
/// each device that is heard arrives as a point, and at the end the points give
/// way to the Record's own Sigil. Sensing goes on after the last stage.
struct SensingArrivalView: View {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @ObservedObject var sensing: SensingCoordinator
  var onRetryVerification: () -> Void = {}
  @State private var pulse = false
  /// Set once, when the Record is stored while this view is on screen.
  @State private var ripple = false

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
        let isRegularWidth = horizontalSizeClass == .regular
        let size = SensingPanelSize.resolve(isRegularWidth: isRegularWidth, available: geometry.size)
        ScrollView {
          BeidAdaptiveContent(regularMaxWidth: size.columnWidth) {
            VStack(alignment: .leading, spacing: DS.Space.m) {
              BeidLiveSessionPanel {
                VStack(alignment: .leading, spacing: DS.Space.l) {
                  if let event {
                    Text(verbatim: event.name)
                      .beidTextStyle(DS.Font.Library.body15)
                      .foregroundStyle(DS.Color.textSecondaryOnInk)
                      .fixedSize(horizontal: false, vertical: true)
                      .accessibilityIdentifier("scan.arrival.event")
                  }
                  drawing(stage: stage, now: now, field: size.radarField)
                    .frame(maxWidth: .infinity)
                  message(stage: stage)
                }
              }
              if let event, EventIdentityVerificationPresentation.forStatus(event.identityVerification) != nil {
                BeidPanel {
                  EventIdentityVerificationRow(status: event.identityVerification, onRetry: onRetryVerification)
                }
              }
            }
            .padding(.horizontal, DS.Space.pageMargin)
            .padding(.vertical, DS.Space.m)
          }
        }
        .accessibilityIdentifier("scan.arrival")
      }
      .sensoryFeedback(trigger: stage) { old, new in
        Self.marksRecord(from: old, to: new) ? .success : nil
      }
      .onChange(of: stage) { old, new in
        if Self.marksRecord(from: old, to: new) { ripple = true }
        if new != .looking { announce(new) }
      }
    }
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .onAppear { pulse = !reduceMotion }
  }

  /// The one touch of the opening: the Record came into being on this screen.
  /// Coming back to a Record that already exists gives none.
  static func marksRecord(from old: SensingArrival.Stage, to new: SensingArrival.Stage) -> Bool {
    (old == .looking || old == .nobodyYet) && new == .recordCreated
  }

  private func message(stage: SensingArrival.Stage) -> some View {
    let copy = SensingArrivalCopy(stage: stage)
    return ZStack(alignment: .topLeading) {
      VStack(alignment: .leading, spacing: DS.Space.s) {
        Text(copy.title)
          .beidTextStyle(DS.Font.Library.displayAddress34)
          .foregroundStyle(DS.Color.labelOnActionPrimary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityAddTraits(.isHeader)
          .accessibilityIdentifier("scan.arrival.title")
        Text(copy.body)
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(DS.Color.textSecondaryOnInk)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityIdentifier("scan.arrival.body")
      }
      .id(stage)
      .transition(.opacity)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .animation(DS.Motion.standard, value: stage)
  }

  private func drawing(stage: SensingArrival.Stage, now: Date, field: CGFloat) -> some View {
    ZStack {
      if stage == .finished {
        // Drawn at the field's size, so the points and the Sigil share one frame.
        RecordSigilSlot(input: sensing.liveSigilInput, placement: .sensingSealed, isDeviceRecord: true)
          .scaleEffect(field / DS.Size.sensingSealedSigil)
          .frame(width: field, height: field)
          .transition(reduceMotion ? .opacity : .scale(scale: 0.8).combined(with: .opacity))
      } else {
        ZStack {
          if !reduceMotion { waves(field: field) }
          SensingRadarView(
            peers: sensing.radarPeers(at: now), mutualDeviceCount: 0, observedWindowCount: 0,
            showsEdges: false, size: field, animatesArrivals: true
          )
        }
        .transition(reduceMotion ? .opacity : .scale(scale: 0.6).combined(with: .opacity))
      }
    }
    .frame(height: field)
    .animation(reduceMotion ? DS.Motion.standard : DS.Motion.proofResolve, value: stage == .finished)
  }

  /// Circles that leave the centre while the device listens, and one stronger
  /// circle when the Record is stored.
  private func waves(field: CGFloat) -> some View {
    ZStack {
      ForEach(0..<3, id: \.self) { index in
        Circle()
          .stroke(DS.Color.textSecondaryOnInk, lineWidth: DS.Size.hairline)
          .scaleEffect(pulse ? 1 : 0.16)
          .opacity(pulse ? 0 : 0.75)
          .animation(DS.Motion.sensingPulse.delay(Double(index) * DS.Motion.sensingPulsePeriod / 3), value: pulse)
      }
      Circle()
        .stroke(DS.Color.labelOnActionPrimary, lineWidth: 2)
        .scaleEffect(ripple ? 1 : 0.16)
        .opacity(ripple ? 0 : 1)
        .animation(ripple ? .easeOut(duration: DS.Motion.sensingPulsePeriod) : nil, value: ripple)
        .opacity(ripple ? 1 : 0)
    }
    .frame(width: field, height: field)
    .accessibilityHidden(true)
  }

  private func announce(_ stage: SensingArrival.Stage) {
    let copy = SensingArrivalCopy(stage: stage)
    AccessibilityNotification.Announcement(
      "\(String(localized: copy.title)). \(String(localized: copy.body))"
    ).post()
  }
}
