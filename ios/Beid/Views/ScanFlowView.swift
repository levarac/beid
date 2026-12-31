// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Sensing details are pushed from Now. Back preserves participation.
struct ScanFlowView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @ObservedObject private var sensing: SensingCoordinator
  @ObservedObject private var bluetooth: BluetoothMonitor
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @AppStorage("beid.sensing.firstTimeHintShown") private var hasShownFirstTimeHint = false
  // Latch eligibility for this navigation lifetime, including phase changes
  // and returning from About sensing. Only a later visit reads persistence.
  @State private var showsFirstTimeHint: Bool?
  // This destination has its own scanRouteID. Keep sensing acknowledges the opening
  // before the navigation controller finishes sliding this page away.
  @State private var displayedFinish = false

  init(sensing: SensingCoordinator, bluetooth: BluetoothMonitor) {
    self.sensing = sensing
    self.bluetooth = bluetooth
  }

  var body: some View {
    VStack(spacing: 0) {
      if sensing.newDeviceKeyNoticeID != nil, sensing.phase != .idle, sensing.joinRefusalReasonKey == nil {
        newDeviceKeyNotice
      }
      content
      if showsFinish {
        finishFooter
          .modifier(SavedControlFade())
          .layoutPriority(1)
      } else if showsStopControl {
        stopFooter
          .layoutPriority(1)
      }
    }
      .animation(showsFinish ? DS.Motion.recordReveal : nil) { page in
        page.modifier(ScanPageReveal(light: isDark ? 0 : 1, saved: showsFinish))
      }
      .onChange(of: showsFinish, initial: true) { _, finished in
        if coordinator.scanPresented { displayedFinish = finished }
      }
      .environment(\.sensingPause, pause)
      .onChange(of: pause) { _, reason in
        guard coordinator.scanPresented, coordinator.sealedSnapshot == nil,
              coordinator.stopOutcome == nil, showsStopControl || showsArrival else { return }
        let status: LocalizedStringResource
        if let reason {
          status = reason.title
        } else if case .signalLost = sensing.phase {
          status = "Signal lost"
        } else {
          status = "Sensing"
        }
        AccessibilityNotification.Announcement(String(localized: status)).post()
      }
      .environment(\.showsFirstSensingHint, showsFirstTimeHint ?? false)
      .onAppear {
        if showsFirstTimeHint == nil { showsFirstTimeHint = !hasShownFirstTimeHint }
      }
      .animation(phaseAnimation, value: sensing.phase)
      .navigationTitle(statusTitle)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar(.hidden, for: .tabBar)
      .toolbar {
        if coordinator.sealedSnapshot != nil || isSealedScreenshotFixture {
          ToolbarItem(placement: .confirmationAction) {
            Button(role: .confirm, action: finishSealedScan)
          }
        }
        #if DEBUG
        if sensing.isDemoAdvanceEnabled, let token = sensing.demoAdvanceToken,
           coordinator.stopConfirmSnapshot == nil, coordinator.sealedSnapshot == nil {
          ToolbarItem(placement: .topBarTrailing) {
            Button("Advance demo") { sensing.advanceDemo(token: token) }
              .accessibilityIdentifier("demo.advance.\(token.uuidString)")
              .accessibilityValue(String(describing: ScanFlowContent.route(for: sensing.phase)))
          }
        }
        #endif
      }
      #if DEBUG
      .safeAreaInset(edge: .top) {
        if NearbyJoinUITestFixture.isEnabled { NearbyJoinUITestReceipt() }
      }
      .safeAreaInset(edge: .bottom) {
        if coordinator.stopOutcomeUITestFixture != nil {
          Button("Repeat STOP confirmation") { coordinator.confirmStopSensing() }
            .accessibilityIdentifier("stop.fixture.repeat-confirmation")
        }
      }
      #endif
      .modifier(EventSigningKeyFailurePresenter(
        sensingCoordinator: sensing,
        isActive: coordinator.scanPresented
      ))
      .onChange(of: scenePhase) { _, newPhase in
        if newPhase == .background { sensing.checkpointOpenWindowForBackgrounding() }
        if newPhase == .active { sensing.retryPendingSubmissionsOnForeground() }
      }
  }

  /// Observe the monitor directly: its changes do not publish on AppCoordinator.
  /// Initial denial has its own screen. A later denial is not a power-off.
  private var pause: SensingPause? {
    if coordinator.homeBluetoothIsOff { return .poweredOff }
    return bluetooth.state == .denied ? .denied : nil
  }

  private var showsArrival: Bool {
    if !coordinator.scanPresented && displayedFinish && sensing.arrival.isAcknowledged { return true }
    return sensing.showsArrival && pause == nil
  }

  /// The opening is dark until its Record is saved. The bar above and the
  /// button below belong to the same page.
  private var isDark: Bool {
    coordinator.sealedSnapshot == nil && coordinator.stopOutcome == nil && showsArrival && !sensing.arrival.isFinished
  }

  /// An open Stop confirmation keeps its button, and so the alert, in place.
  private var showsFinish: Bool {
    guard coordinator.sealedSnapshot == nil, coordinator.stopOutcome == nil,
          coordinator.stopConfirmSnapshot == nil else { return false }
    return showsArrival && sensing.arrival.isFinished
  }

  /// Lives above the phase content so detection and recording never replace it.
  private var newDeviceKeyNotice: some View {
    BeidAdaptiveContent {
      HStack(alignment: .top, spacing: DS.Space.m) {
        let message = Text("sensing.newDeviceKey")
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(DS.Color.textPrimary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityIdentifier("scan.new-device-key")
        ViewThatFits(in: .vertical) {
          message
          ScrollView { message }
        }
        .frame(minHeight: DS.Size.minHitTarget)
        BeidTextControl("Close") { sensing.dismissNewDeviceKeyNotice() }
          .fixedSize()
          .accessibilityIdentifier("scan.new-device-key.close")
      }
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.vertical, DS.Space.s)
    }
    .background(DS.Color.surfaceTile)
  }

  /// Stop clears the live counters synchronously. Do not keep the outgoing
  /// live view mounted for a crossfade while it observes the reset values.
  private var phaseAnimation: Animation? {
    if case .idle = sensing.phase { return nil }
    return reduceMotion ? nil : DS.Motion.screenTransition
  }

  /// Keep sensing returns to Now without stopping the session.
  private var finishFooter: some View {
    BeidAdaptiveContent {
      BeidPrimaryButton("sensing.arrival.done") {
        sensing.acknowledgeSensingFinish()
        coordinator.scanPresented = false
      }
      .accessibilityIdentifier("scan.arrival.done")
      .padding(.horizontal, DS.Space.pageMargin)
    }
    .padding(.vertical, DS.Space.s)
  }

  private var stopFooter: some View {
    BeidAdaptiveContent {
      BeidPrimaryButton("Stop sensing", tone: isDark ? .inverse : .primary) {
        coordinator.requestScanClose()
      }
      .accessibilityIdentifier("scan.stop-sensing")
      .padding(.horizontal, DS.Space.pageMargin)
    }
    .alert(
      "Stop sensing?",
      isPresented: stopConfirmationPresented,
      presenting: coordinator.stopConfirmSnapshot
    ) { snapshot in
      Button(LocalizedStringKey(snapshot.copy.stopTitle)) {
        coordinator.confirmStopSensing()
      }
      Button("Cancel", role: .cancel) {
        coordinator.keepSensing()
      }
    } message: { snapshot in
      Text(verbatim: snapshot.copy.body)
    }
    .padding(.vertical, DS.Space.s)
  }

  private func finishSealedScan() {
    if coordinator.sealedSnapshot != nil {
      coordinator.doneWithSealedRecord()
    } else {
      coordinator.finishScan()
    }
  }

  private var showsStopControl: Bool {
    // Keep the stop control mounted while it presents its confirmation alert.
    guard coordinator.sealedSnapshot == nil,
      coordinator.stopOutcome == nil else { return false }
    #if DEBUG
    if let fixture = sensing.sensingScreenshotFixture {
      switch fixture {
      case .sensing, .detecting, .detectingLong, .detectingFirstTime, .stopConfirm: return true
      case .cantJoin, .sealed: return false
      }
    }
    #endif
    return Self.showsStopControl(phase: sensing.phase, joinedEventCode: sensing.joinedEventCode)
  }

  private var stopConfirmationPresented: Binding<Bool> {
    Binding(
      get: { coordinator.stopConfirmSnapshot != nil },
      set: { isPresented in
        if !isPresented { coordinator.keepSensing() }
      }
    )
  }

  /// After JOIN the phase stays `.sensing` until the first detection. A
  /// participant whose event is not nearby must still be able to end, so the
  /// control shows in `.sensing` once an event has been joined.
  static func showsStopControl(phase: ScanPhase, joinedEventCode: String?) -> Bool {
    switch phase {
    case .eventFound, .recording, .signalLost: return true
    case .sensing: return joinedEventCode != nil
    case .idle: return false
    }
  }

  private var statusTitle: LocalizedStringKey {
    if coordinator.stopOutcome != nil { return "stop.outcome.title" }
    if coordinator.sealedSnapshot != nil || isSealedScreenshotFixture { return "Record saved" }
    if sensing.joinRefusalReasonKey != nil { return "Can't join" }
    #if DEBUG
    if sensing.sensingScreenshotFixture == .cantJoin { return "Can't join" }
    #endif
    return "Sensing"
  }

  private var isSealedScreenshotFixture: Bool {
    #if DEBUG
    return sensing.sensingScreenshotFixture == .sealed
    #else
    return false
    #endif
  }

  @ViewBuilder private var content: some View {
    if coordinator.stopOutcome != nil {
      stopOutcomeView
    } else if let sealed = coordinator.sealedSnapshot {
      SensingSealedView(snapshot: sealed, sigilInput: sealed.recordID.flatMap { sensing.sigilInput(forProofId: $0) })
    } else if showsArrival {
      SensingArrivalView(sensing: sensing, onRetryVerification: { sensing.retryEventIdentityVerification() })
    } else {
      ScanFlowContent.view(phase: sensing.phase, sensing: sensing, clockPreflight: coordinator.clockPreflight)
    }
  }

  private var stopOutcomeView: some View {
    ScrollView {
      BeidAdaptiveContent(regularMaxWidth: DS.Layout.collectionContentMaxWidth) {
        VStack(spacing: DS.Space.l) {
          BeidEmptyState(
            "stop.outcome.title", description: "stop.outcome.message",
            descriptionIdentifier: "stop.outcome.message"
          ) {
            BeidPrimaryButton("stop.outcome.action") { coordinator.dismissStopOutcome() }
              .accessibilityIdentifier("stop.outcome.action")
          }
        }
        .padding(DS.Space.pageMargin)
      }
    }
    .background(DS.Color.surfaceCanvas.ignoresSafeArea())
  }
}

extension EnvironmentValues {
  @Entry var sensingSaveProgress: Double = 1
}

private struct SavedControlFade: ViewModifier {
  @Environment(\.sensingSaveProgress) private var progress

  func body(content: Content) -> some View {
    content.opacity(progress)
  }
}

/// The bar and the entire page share a single fade, also with Reduce Motion.
/// Only the new message and button fade. The drawing stays opaque.
private struct ScanPageReveal: ViewModifier, Animatable {
  var light: Double
  let saved: Bool

  var animatableData: Double {
    get { light }
    set { light = newValue }
  }

  func body(content: Content) -> some View {
    let ground = DS.Color.actionPrimary.mix(with: DS.Color.surfaceCanvas, by: light)
    content
      .environment(\.sensingSaveProgress, saved ? light : 1)
      .beidScreenBackground(ground)
      // Keep the bar's foreground scheme while letting the page paint
      // through it. A second opaque ground animates on UIKit's own clock.
      .toolbarBackground(saved || light < 1 ? DS.Color.surfaceCanvas.opacity(0) : ground, for: .navigationBar)
      .toolbarBackground(.visible, for: .navigationBar)
      .toolbarColorScheme(light < 0.5 ? .dark : .light, for: .navigationBar)
      .transaction { transaction in
        // light is already interpolated. Animating the background again
        // makes the field switch to dark ink while the page is still dark.
        if saved {
          transaction.animation = nil
          transaction.disablesAnimations = true
        }
      }
  }
}

/// The sole production router for scan-phase content. Keeping the route next
/// to the actual view construction means preview scenarios exercise the same
/// Sensing/Event Found/Recording/Signal Lost views as the app, not a reduced
/// card or diagnostic placeholder.
enum ScanFlowContent {
  enum Route: Equatable {
    case sensing
    case eventFound
    case recording
    case signalLost
  }

  static func route(for phase: ScanPhase) -> Route {
    switch phase {
    case .idle, .sensing:
      .sensing
    case .eventFound:
      .eventFound
    case .recording:
      .recording
    case .signalLost:
      .signalLost
    }
  }

  @MainActor
  @ViewBuilder
  static func view(
    phase: ScanPhase,
    sensing: SensingCoordinator,
    clockPreflight: ClockPreflightController? = nil
  ) -> some View {
    #if DEBUG
    if ProcessInfo.processInfo.arguments.contains("-beid-ui-test"),
      let fixture = sensing.sensingScreenshotFixture,
      let event = sensing.sensingScreenshotEvent {
      screenshotView(fixture: fixture, event: event, sensing: sensing)
    } else {
      productionView(
        phase: phase,
        sensing: sensing,
        clockPreflight: clockPreflight
      )
    }
    #else
    productionView(
      phase: phase,
      sensing: sensing,
      clockPreflight: clockPreflight
    )
    #endif
  }

  @ViewBuilder
  private static func productionView(
    phase: ScanPhase,
    sensing: SensingCoordinator,
    clockPreflight: ClockPreflightController?
  ) -> some View {
    switch phase {
    case .idle, .sensing:
      if let clockPreflight {
        SensingPrejoinRouter(sensing: sensing, clockPreflight: clockPreflight)
      } else {
        SensingView(sensing: sensing)
      }
    case .eventFound(let event):
      EventFoundView(
        sensing: sensing,
        event: event,
        onRetryVerification: { sensing.retryEventIdentityVerification() }
      )
    case .recording(let event, _):
      RecordingView(
        sensing: sensing,
        event: event,
        onRetryVerification: { sensing.retryEventIdentityVerification() }
      )
    case .signalLost(let event, let peersVerified):
      SignalLostView(
        event: event,
        peersVerified: peersVerified,
        onRetryVerification: { sensing.retryEventIdentityVerification() }
      )
    }
  }

  #if DEBUG
  @MainActor
  @ViewBuilder
  private static func screenshotView(
    fixture: SensingScreenshotFixture,
    event: EventSession,
    sensing: SensingCoordinator
  ) -> some View {
    switch fixture {
    case .sensing:
      SensingSessionSurface(
        sensing: sensing, event: event, presentation: .steady, recordCreated: sensing.currentRecordIsStored)
    case .detecting:
      SensingSessionSurface(sensing: sensing, event: event, presentation: .detecting)
    case .detectingLong:
      SensingSessionSurface(sensing: sensing, event: event, presentation: .detectingLong)
    case .detectingFirstTime:
      SensingSessionSurface(sensing: sensing, event: event, presentation: .detectingFirstTime)
    case .cantJoin:
      // 05d is reached only by a join refusal: a clock notice never blocks.
      SensingCantJoinView(
        reason: .refused("event_not_active"),
        code: event.id,
        event: event,
        candidate: NearbyEventCard(
          beaconDisplayName: event.name,
          eventIdHex: "fixture-event-id",
          displayValidFromEpochSeconds: nil,
          displayValidUntilEpochSeconds: nil,
          eventCodeHashHex: "fixture-hash"
        )
      )
    case .stopConfirm:
      SensingSessionSurface(
        sensing: sensing, event: event, presentation: .steady, recordCreated: sensing.currentRecordIsStored)
    case .sealed:
      SensingSealedView(snapshot: SensingSealedSnapshot(
        recordID: nil,
        event: event,
        aggregate: sensing.sessionAggregate,
        detectedDeviceCount: sensing.devicesVerified,
        firstSightingAt: sensing.firstSightingAt,
        sealedAt: sensing.sensingPresentationNow(Date())
      ))
    }
  }
  #endif
}

/// A thin preview-only state observer. It deliberately delegates every phase
/// to `ScanFlowContent`, so preview scenarios exercise the same production
/// views and routing as a real scan flow.
struct ScanFlowPreviewHarness: View {
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    ScanFlowContent.view(
      phase: sensing.phase,
      sensing: sensing
    )
  }
}

#Preview("Sensing") {
  let coordinator = AppCoordinator()
  return ScanFlowView(sensing: coordinator.sensingCoordinator, bluetooth: coordinator.bluetoothMonitor)
    .environmentObject(coordinator)
}

#Preview("Signal Lost scenario") {
  let coordinator = AppCoordinator()
  let sensing = coordinator.sensingCoordinator
  sensing.runDemoScenario(.signalLostMidway, stepDelayNanos: 0)
  return ScanFlowPreviewHarness(sensing: sensing)
    .environmentObject(coordinator)
    .task { await sensing.waitForDemoScenarioPreviewToSettle() }
}
