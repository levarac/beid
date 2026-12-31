// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI

/// The steady `.recording` phase. The sealed frame 06 is shown after a
/// successful stop.
struct RecordingView: View {
  @ObservedObject var sensing: SensingCoordinator
  let event: EventSession
  let onRetryVerification: () -> Void

  init(
    sensing: SensingCoordinator,
    event: EventSession,
    onRetryVerification: @escaping () -> Void = {}
  ) {
    self.sensing = sensing
    self.event = event
    self.onRetryVerification = onRetryVerification
  }

  @ViewBuilder var body: some View {
    // A navigation dismissal can outlive the recording even without a phase animation.
    if case .recording = sensing.phase {
      recording
    }
  }

  private var recording: some View {
    SensingSessionSurface(
      sensing: sensing,
      event: event,
      presentation: .steady,
      recordCreated: sensing.currentRecordIsStored,
      diagnosticCaption: diagnosticCaption,
      onRetryVerification: onRetryVerification
    )
    .safeAreaInset(edge: .bottom) {
      // Demo-mode-only affordance so the Signal Lost screen stays
      // reachable even though the golden EventSession path keeps
      // recording indefinitely otherwise.
      #if DEBUG
      if sensing.useDemoEventMode {
        Button("Simulate Signal Lost", role: .destructive) {
          BeidDesign.haptic(.medium)
          sensing.simulateSignalLost()
        }
        .font(DS.Font.meta)
      }
      #endif
    }
    .tint(DS.Color.actionPrimary)
  }

  private var diagnosticCaption: String? {
    #if DEBUG
    let identifiedCount = sensing.devicesVerified
    let unidentifiedCount = sensing.unidentifiedRpidCount
    return "Diagnostics: \(identifiedCount) identified · \(unidentifiedCount) unidentified"
    #else
    return nil
    #endif
  }

}

#Preview("Recording") {
  let coordinator = AppCoordinator()
  return SensingSessionSurface(sensing: coordinator.sensingCoordinator, event: .demoSample, presentation: .steady)
    .environmentObject(coordinator)
}

/// Immutable inputs for the terminal 06 surface. #655 supplies this only
/// after its stop/finalization path has actually sealed the record. The
/// Sigil itself is passed to `SensingSealedView` separately (beid#653): it is
/// read from the store the session end has just written.
struct SensingSealedSnapshot {
  let recordID: UUID?
  let event: EventSession
  let aggregate: BeidSharedKit.aggregation.SessionAggregate?
  let detectedDeviceCount: Int
  let firstSightingAt: Date?
  let sealedAt: Date?
  var isDemo = false
  var demoBarsFirstSightingAt: Date? = nil
  var periodEnded = false
  var firstRingsPicture: FirstRingsPicture? = nil
}

/// Frame 06. Routing and the DONE action belong to #655's closure flow.
/// Without an opening picture, use the record's stored Sigil or the neutral ring
/// when there is none (screenshot tours pass none). Neither path fabricates
/// nodes or strands from aggregate counts.
///
/// In regular width the Sigil sits beside the facts when the panel holds
/// both (beid#894); otherwise they stack in the readable column. One
/// `AnyLayout` keeps both views' identity across the change, and Done stays
/// in the navigation bar, outside either pane.
struct SensingSealedView: View {
  let snapshot: SensingSealedSnapshot
  /// This record's stored Sigil input; `nil` keeps the ring.
  var sigilInput: BeidSharedKit.sigil.SigilInput? = nil
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  /// The narrowest facts column placed beside the Sigil.
  @ScaledMetric(relativeTo: .body) private var factsMinimumWidth: CGFloat = 260

  var body: some View {
    GeometryReader { geometry in
      let sideBySide = Self.placesSigilBesideFacts(
        containerWidth: geometry.size.width,
        isRegularWidth: horizontalSizeClass == .regular,
        isAccessibilitySize: dynamicTypeSize.isAccessibilitySize,
        factsMinimumWidth: factsMinimumWidth
      )
      ScrollView {
        BeidAdaptiveContent(
          regularMaxWidth: sideBySide ? DS.Layout.collectionContentMaxWidth : DS.Layout.stateContentMaxWidth
        ) {
          BeidLiveSessionPanel {
            VStack(alignment: .leading, spacing: 0) {
              Text(verbatim: snapshot.event.name)
                .beidTextStyle(DS.Font.Library.title19)
                .foregroundStyle(DS.Color.labelOnActionPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)

              Text(verbatim: sealedSubtitle)
                .beidTextStyle(DS.Font.Library.body15)
                .foregroundStyle(DS.Color.textSecondaryOnInk)
                .padding(.top, DS.Space.s)

              if snapshot.periodEnded {
                Text("sensing.period.ended")
                  .beidTextStyle(DS.Font.Library.body15)
                  .foregroundStyle(DS.Color.textSecondaryOnInk)
                  .padding(.top, DS.Space.s)
              }

              let layout = sideBySide
                ? AnyLayout(HStackLayout(alignment: .top, spacing: DS.Space.l))
                : AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.l))
              layout {
                Group {
                  if let picture = snapshot.firstRingsPicture {
                    VStack(spacing: DS.Space.s) {
                      FirstMomentsCaption(palette: .sensing)
                      FirstRingsView(picture: picture, palette: .sensing)
                        .aspectRatio(1, contentMode: .fit)
                        .frame(maxWidth: DS.Size.sensingSealedSigil)
                    }
                  } else {
                    RecordSigilSlot(
                      input: sigilInput, placement: .sensingSealed, isDeviceRecord: true,
                      hasSealedRecord: snapshot.recordID != nil
                    )
                  }
                }
                .frame(maxWidth: sideBySide ? nil : .infinity)
                facts
                  .frame(maxWidth: .infinity, alignment: .leading)
              }
              .padding(.top, DS.Space.xl)
            }
          }
          .padding(.horizontal, DS.Space.pageMargin)
          .padding(.vertical, DS.Space.m)
        }
      }
    }
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .accessibilityIdentifier("scan.sealed")
  }

  /// Regular width and a panel, capped at the collection width less the page
  /// margin and panel inset on each side, that holds the Sigil, the gutter
  /// and the facts' minimum. Accessibility text sizes always stack.
  static func placesSigilBesideFacts(
    containerWidth: CGFloat, isRegularWidth: Bool, isAccessibilitySize: Bool, factsMinimumWidth: CGFloat
  ) -> Bool {
    guard isRegularWidth, !isAccessibilitySize else { return false }
    let paneWidth = min(containerWidth, DS.Layout.collectionContentMaxWidth) - 2 * (DS.Space.pageMargin + DS.Space.m)
    return paneWidth >= DS.Size.sensingSealedSigil + DS.Space.l + factsMinimumWidth
  }

  private var facts: some View {
    VStack(alignment: .leading, spacing: 0) {
      SensingWindowBars(
        aggregate: snapshot.aggregate,
        endsSession: true,
        firstSightingAt: snapshot.demoBarsFirstSightingAt,
        sealedDemo: snapshot.isDemo,
        lastDetection: snapshot.sealedAt
      )

      Rectangle()
        .fill(DS.Color.strokeHairlineOnInk)
        .frame(height: DS.Size.hairline)
        .padding(.top, DS.Space.l)

      metrics
        .padding(.top, DS.Space.m)

      VStack(alignment: .leading, spacing: DS.Space.s) {
        Text("DONE · YOU CAN CLOSE THE APP")
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.labelOnActionPrimary)
        Text("Your record is saved on this device. You'll find it in Records.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.labelOnActionPrimary)
        Text("record.explainer", comment: "One-line explanation of what a Record is, shown where people first meet one.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.labelOnActionPrimary)
          .accessibilityIdentifier("scan.sealed.explainer")
      }
      .padding(DS.Space.m)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(DS.Color.strokeHairlineOnInk, in: RoundedRectangle(cornerRadius: DS.Radius.card))
      .padding(.vertical, DS.Space.l)
      .padding(.top, DS.Space.m)
    }
  }

  private var observedWindowCount: Int {
    Int(snapshot.aggregate?.windowCount ?? 0)
  }

  private var sealedSubtitle: String {
    guard let firstSightingAt = snapshot.firstSightingAt, let sealedAt = snapshot.sealedAt else {
      return String(localized: "Record saved")
    }
    let range = ElapsedTimeFormat.range(from: firstSightingAt, to: sealedAt)
    return String(localized: "sensing.sealed.savedRange", defaultValue: "Record saved · \(range)")
  }

  private var metrics: some View {
    let elapsed = snapshot.firstSightingAt.flatMap { start in
      snapshot.sealedAt.map { max(0, Int($0.timeIntervalSince(start))) }
    }
    var items = [
      SensingMetric.devicesHeard(snapshot.detectedDeviceCount)
    ]
    if let elapsed {
      items.append(SensingMetric(value: ElapsedTimeFormat.minutesSeconds(TimeInterval(elapsed)), label: "ELAPSED"))
    }
    return SensingMetricsView(items: items)

  }
}
