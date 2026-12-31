// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI
import UIKit

private struct OptionalAccessibilityValue: ViewModifier {
  let value: Text?

  @ViewBuilder func body(content: Content) -> some View {
    if let value {
      content.accessibilityValue(value)
    } else {
      content
    }
  }
}

private struct StoppedGroupAccessibilityLabel: ViewModifier {
  let status: String?
  let isStored: Bool
  let artworkSummary: String?
  let eventName: String
  let sessionCaption: String
  let accessibilityIdentifier: String

  @ViewBuilder func body(content: Content) -> some View {
    if let status {
      let parts = [isStored ? status : nil, artworkSummary, eventName, sessionCaption].compactMap { $0 }
      content
        .accessibilityLabel(Text(verbatim: parts.joined(separator: ", ")))
        .modifier(OptionalAccessibilityValue(value: isStored ? nil : Text(verbatim: status)))
        .accessibilityIdentifier(accessibilityIdentifier)
    } else {
      content
    }
  }
}

/// Now owns current participation; Records owns stored records and events.
struct CollectionHomeView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass

  var body: some View {
    homeContent
      .sheet(isPresented: $coordinator.accountSheetPresented, onDismiss: {
        if !coordinator.accountSheetPresented { coordinator.accountSheetUntilDismissed = false }
      }) {
        AccountSheetView()
          .environmentObject(coordinator)
          .environment(\.windowHasRegularWidth, horizontalSizeClass == .regular)
          .presentationDragIndicator(.visible)
          .tint(DS.Color.actionPrimary)
          .presentationBackground(DS.Color.textPrimary)
          .beidFormSheetSizing()
      }
      .sheet(isPresented: $coordinator.homeEventCodeSheetPresented, onDismiss: {
        if !coordinator.homeEventCodeSheetPresented { coordinator.homeEventCodeSheetUntilDismissed = false }
      }) {
        HomeEventCodeEntrySheet()
          .environmentObject(coordinator)
          .beidFormSheetSizing()
      }
  }

  @ViewBuilder
  private var homeContent: some View {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    if UIDevice.current.userInterfaceIdiom == .pad,
       arguments.contains("-beid-ui-test"),
       arguments.contains("-beid-now-audit-without-tabs") {
      nowContent
    } else {
      tabs
    }
    #else
    tabs
    #endif
  }

  private var nowContent: some View {
    NowHomeView(sensing: coordinator.sensingCoordinator, bluetooth: coordinator.bluetoothMonitor)
  }

  private var tabs: some View {
    TabView(selection: $coordinator.selectedHomeTab) {
      nowContent
        .tabItem { Label("home.now.title", systemImage: "antenna.radiowaves.left.and.right") }
        .tag(HomeTab.now)
      RecordsHomeView(
        proofStore: coordinator.proofStore, sensing: coordinator.sensingCoordinator,
        submissionStore: coordinator.reportSubmissionStore, linkStore: coordinator.reportProofLinkStore
      )
        .tabItem { Label(.SharedTexts.recordsTitle, systemImage: "square.grid.2x2") }
        .tag(HomeTab.records)
    }
  }
}

private struct HomeAccountToolbar: ViewModifier {
  @EnvironmentObject private var coordinator: AppCoordinator
  let title: LocalizedStringResource
  let iconColor: Color
  var hidesTitle = false

  func body(content: Content) -> some View {
    content
      .navigationTitle(title)
      .navigationBarTitleDisplayMode(hidesTitle ? .inline : .large)
      .modifier(NowToolbarTitleVisibility(hidesTitle: hidesTitle))
      .toolbar {
        ToolbarItem(placement: .topBarTrailing) {
          Button("home.account.title", systemImage: "person.crop.circle") {
            coordinator.accountSheetPresented = true
          }
          .tint(iconColor)
          .accessibilityIdentifier("home.account")
        }
      }
  }
}

private struct NowToolbarTitleVisibility: ViewModifier {
  let hidesTitle: Bool

  @ViewBuilder func body(content: Content) -> some View {
    if hidesTitle {
      content.toolbar(removing: .title)
    } else {
      content
    }
  }
}

private struct NowHomeView: View {
  @StateObject private var sendingChoice = JoinObservationChoice()
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @ObservedObject var sensing: SensingCoordinator
  @ObservedObject var bluetooth: BluetoothMonitor
  @State private var isRootVisible = false
  @State private var showAboutSensing = false
  @State private var showWhatWeSend = false
  @State private var showsClockInstructions = false
  @State private var clockInstructionsForNetwork = false
  /// Columns of nearby cards that fit Now's content width, before text size.
  @State private var fittingNearbyColumns = 1
  #if DEBUG
  @State private var didAdvanceNowCaptureClock = false
  #endif

  private var isIdle: Bool {
    if case .idle = sensing.phase { return true }
    return false
  }

  private let foreground = DS.Color.textPrimary
  private let secondary = DS.Color.textSecondary

  /// In a wide window everything on Now is one group in the middle of the
  /// screen. Compact width and accessibility text sizes keep the leading column.
  private var centersContent: Bool {
    horizontalSizeClass == .regular && !dynamicTypeSize.isAccessibilitySize
  }

  var body: some View {
    NavigationStack {
      TimelineView(.periodic(from: .now, by: 1)) { context in
        ScrollView {
          NowContentGroup(isCentered: centersContent) {
            VStack(alignment: .leading, spacing: DS.Space.l) {
              HomeUnsentNotice(
                store: coordinator.reportSubmissionStore,
                now: coordinator.unsentNoticeNow(context.date), isSessionActive: !isIdle
              )
              #if DEBUG
              if coordinator.isPendingRecordFixture {
                Button("Advance pending fixture clock 60 seconds") {
                  coordinator.advancePendingRecordClockForUITesting(by: 60)
                }
                .accessibilityIdentifier("home.pending-fixture.advance60")
                Button("Advance pending fixture clock 1 second") {
                  coordinator.advancePendingRecordClockForUITesting(by: 1)
                }
                .accessibilityIdentifier("home.pending-fixture.advance1")
                Button("Accept pending fixture record") { coordinator.acceptPendingRecordForUITesting() }
                  .accessibilityIdentifier("home.pending-fixture.accept")
              }
              #endif
              nowContent(now: context.date)
              #if DEBUG
              if coordinator.isHomeStandbyFixture && !isNowCaptureFixture { standbyFixtureControls }
              if coordinator.stopOutcomeUITestFixture != nil {
                Button("Repeat STOP confirmation") { coordinator.confirmStopSensing() }
                  .accessibilityIdentifier("stop.fixture.repeat-confirmation")
              }
              #endif
            }
            .padding(.vertical, DS.Space.s)
            .frame(maxWidth: .infinity)
            // Measured on the content that is always here, not on the cards,
            // so the count is known before the first card appears. This is the
            // width inside the group, which is the width the cards get.
            .onGeometryChange(for: Int.self) { proxy in
              NearbyCardColumns.columnCount(
                fitting: proxy.size.width, minimumWidth: DS.Layout.nearbyCardMinimumWidth, gutter: DS.Space.l
              )
            } action: { fittingNearbyColumns = $0 }
          }
        }
        .accessibilityIdentifier("home.now")
        .background(DS.Color.surfaceCanvas, ignoresSafeAreaEdges: .bottom)
      }
      .beidScreenBackground(DS.Color.surfaceCanvas)
      .modifier(HomeAccountToolbar(title: "home.now.title", iconColor: DS.Color.textPrimary, hidesTitle: true))
      .toolbarBackground(DS.Color.surfaceCanvas, for: .tabBar)
      // The ink panel scrolls under the bar; the bar keeps a light ground.
      .toolbarBackground(DS.Color.surfaceCanvas, for: .navigationBar)
      .toolbarColorScheme(.light, for: .navigationBar)
      .toolbarColorScheme(.light, for: .tabBar)
      .navigationDestination(isPresented: $showAboutSensing) { AboutSensingView() }
      .navigationDestination(isPresented: $showWhatWeSend) { WhatWeSendView() }
      .navigationDestination(isPresented: $coordinator.scanPresented) {
        let routeID = coordinator.scanRouteID
        ScanFlowView(sensing: sensing, bluetooth: bluetooth)
          .environmentObject(coordinator)
          .onDisappear { coordinator.scanRouteDidDisappear(routeID) }
          .id(routeID)
      }
      .navigationDestination(item: $coordinator.selectedProof) { proof in
        HomeRecordDetail(proof: proof)
      }
      .onAppear {
        isRootVisible = true
        refreshStandby()
      }
      .onDisappear { isRootVisible = false; refreshStandby() }
      .observationChoice(sendingChoice, sensing: sensing)
      .task { await coordinator.checkClockOnHome() }
      .alert(clockInstructionsTitle, isPresented: $showsClockInstructions) {
        Button(.SharedTexts.clockPreflightRetry) { Task { await coordinator.clockPreflight.check(force: true) } }
        Button("Close", role: .cancel) {}
      } message: {
        if clockInstructionsForNetwork {
          Text("Connect to the network, then check the clock again before joining an event.")
        } else {
          Text("Open Settings, choose General, then Date & Time, and check the time settings.")
        }
      }
    }
    .onChange(of: scenePhase) { _, phase in
      if !coordinator.scanPresented {
        if phase == .background { sensing.checkpointOpenWindowForBackgrounding() }
        if phase == .active { sensing.retryPendingSubmissionsOnForeground() }
      }
      refreshStandby()
    }
    .onChange(of: coordinator.selectedHomeTab) { _, _ in refreshStandby() }
    .onChange(of: coordinator.scanPresented) { _, isPresented in
      if !isPresented, coordinator.stopConfirmSnapshot != nil {
        coordinator.keepSensing()
      }
      refreshStandby()
    }
    .onChange(of: coordinator.accountSheetPresented) { _, _ in refreshStandby() }
    .onChange(of: coordinator.homeEventCodeSheetPresented) { _, _ in refreshStandby() }
    .onChange(of: bluetooth.state) { _, _ in refreshStandby() }
    .onChange(of: sensing.isAdvertising) { _, _ in refreshStandby() }
    .onChange(of: sensing.phase) { _, _ in refreshStandby() }
    .onChange(of: sensing.nearbyEventCandidates.candidateCount) { _, _ in refreshStandby() }
    // Joinability can change with the count unchanged (registry resolution
    // completes, a definition's validity expires), and the code-entry timer
    // follows joinability.
    .onChange(of: nearby.cards.compactMap(\.joinActionEventCodeHashHex)) { _, _ in refreshStandby() }
    .onChange(of: sensing.homeDemoEventAvailable) { _, _ in refreshStandby() }
    #if DEBUG
    .onChange(of: coordinator.homeStandbyFixtureHasCandidate) { _, _ in refreshStandby() }
    #endif
  }

  private var clockInstructionsTitle: String {
    if clockInstructionsForNetwork {
      return String(localized: "home.clock.networkInstructions.title", defaultValue: "Check your connection")
    }
    return String(localized: "home.clock.timeInstructions.title", defaultValue: "Check your device's time")
  }

  private func refreshStandby() {
    coordinator.updateHomeStandby(isVisible: isRootVisible, isSceneActive: scenePhase == .active)
    #if DEBUG
    if isNowCaptureFixture && !didAdvanceNowCaptureClock && coordinator.homeStandby.listeningStartedAt != nil {
      didAdvanceNowCaptureClock = true
      coordinator.advanceHomeStandbyFixture(by: 30)
    }
    #endif
  }

  private var nearby: NearbyEventCardListPresentation {
    NearbyEventCardListPresentation(
      candidates: sensing.nearbyEventCandidates,
      nowEpochSeconds: Int64(Date().timeIntervalSince1970.rounded(.down))
    )
  }

  @ViewBuilder
  private func nowContent(now: Date) -> some View {
    let saved = isIdle ? coordinator.sealedSnapshot : nil
    let codeStyle = coordinator.homeStandby.codeEntryStyle(at: coordinator.homeStandbyNow)
    let state = BeidSharedKit.nowstate.resolveNowState(
      phase: sensing.currentPhaseKind,
      isBluetoothOff: coordinator.homeBluetoothIsOff,
      offersCodeEntry: codeStyle == .PRIMARY,
      hasJoinableCandidate: isIdle && nearby.cards.contains { $0.joinActionEventCodeHashHex != nil },
      hasSavedRecord: saved?.recordID.flatMap { coordinator.proofStore.proof(withId: $0) } != nil,
      isStopped: coordinator.homeDiscoveryHeldAfterStop,
      isAdvertising: sensing.isAdvertising,
      isRadioPaused: sensing.isRadioPaused
    )
    if state.kind == .SAVED, let saved {
      savedSummary(saved)
    } else if state.kind == .STOPPED {
      stoppedWithoutRecordSummary
    } else if state.kind == .SENSING_CONTINUES || state.kind == .SENSING_CONTINUES_PAUSED {
      continuingSummary(state)
    } else if state.kind == .JOINING {
      joiningSummary
    } else if state.kind == .EVENT_FOUND || state.kind == .RECORDING
      || state.kind == .RECORDING_PAUSED || state.kind == .SIGNAL_LOST {
      if let event = sensing.currentEventSession {
        activeSummary(event: event, now: now, state: state)
      }
    } else {
      standbyContent(state, compactCodeEntry: codeStyle == .COMPACT)
    }
  }

  private func standbyContent(_ state: BeidSharedKit.nowstate.NowState, compactCodeEntry: Bool) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.l) {
      HomeClockWarning(preflight: coordinator.clockPreflight) { stateKey in
        clockInstructionsForNetwork = stateKey != "overTolerance"
        showsClockInstructions = true
      }
      let prominent = state.kind == .NOT_FOUND_YET
      let hasJoinable = state.card == .FOUND_OR_JOINING
      stateHeading(
        prominent
          ? "Not found yet."
          : (state.kind == .EVENT_NEARBY
            ? "Event found."
            : (state.kind == .LISTENING_PAUSED ? "Listening paused." : "Listening."))
      )
      if state.showsBluetoothWarning {
        bluetoothWarning
      } else if !hasJoinable {
        listeningStrip(prominent: prominent)
      }
      if coordinator.homeHasDemoCandidate {
        instructionTile(
          title: "Try sensing with a demo event.",
          body: "Tap JOIN to start the demo."
        )
        demoCandidate
      } else {
        if prominent {
          instructionTile(title: "At the venue with a code? Enter it here.", body: "Otherwise, head to the venue and keep the app open.")
          codeEntryButton(prominent: true)
        } else if hasJoinable {
          Text("Choose your event to join.").beidTextStyle(DS.Font.Library.title19)
        } else if state.showsBluetoothWarning {
          Text("Keep the app open and head to the venue.").beidTextStyle(DS.Font.Library.title19)
        } else {
          instructionTile(title: "Keep the app open and head to the venue.", body: "beid listens for nearby events over Bluetooth. Tap Join when your event appears.")
          if compactCodeEntry {
            codeEntryButton(prominent: false)
          }
        }
        if !nearby.cards.isEmpty { nearbyCards }
      }
      if nearby.hasOmittedEvents {
        Text("Some nearby events are not shown.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
      }
      if !prominent && !hasJoinable {
        BeidTextControl("How sensing works", glyph: .trailing("→", announcing: "How sensing works")) {
          showAboutSensing = true
        }
        .accessibilityIdentifier("home.aboutSensing")
      }
      #if DEBUG
      if NearbyJoinUITestFixture.isEnabled && !ProcessInfo.processInfo.arguments.contains("-beid-now-capture") {
        NearbyJoinUITestReceipt()
      }
      #endif
    }
    .foregroundStyle(DS.Color.textPrimary)
  }

  private func codeEntryButton(prominent: Bool) -> some View {
    let openSheet = { coordinator.homeEventCodeSheetPresented = true }
    return Group {
      if prominent {
        BeidPrimaryButton("Enter event code", action: openSheet)
      } else {
        BeidTextControl("Enter event code", accessibilityLabel: "Enter event code", action: openSheet)
      }
    }
    .accessibilityIdentifier("home.enter-code")
  }

  private func listeningStrip(prominent: Bool) -> some View {
    let state: NowStateCard = prominent ? .notFoundYet : .listening
    let symbol = Image(systemName: prominent ? "magnifyingglass" : "dot.radiowaves.left.and.right")
      .accessibilityHidden(true)
    let status = Text(prominent ? "STILL LISTENING" : "LISTENING FOR EVENTS NEARBY")
      .beidTextStyle(DS.Font.Library.labelMono10)
      .accessibilityIdentifier("home.listening")
    let elapsed = coordinator.homeStandby.elapsed(at: coordinator.homeStandbyNow)
    let timer = Text(elapsedString(elapsed))
      .beidTextStyle(DS.Font.Library.labelMono10)
      .foregroundStyle(state.style.secondary)

    return ViewThatFits(in: .horizontal) {
      HStack(spacing: DS.Space.s) {
        symbol
        status.fixedSize(horizontal: true, vertical: false)
        Spacer(minLength: 0)
        timer.fixedSize(horizontal: true, vertical: false)
      }
      HStack(alignment: .top, spacing: DS.Space.s) {
        symbol
        VStack(alignment: .leading, spacing: DS.Space.xs) {
          status.fixedSize(horizontal: false, vertical: true)
          timer
        }
      }
    }
    .padding(DS.Space.m)
    .frame(maxWidth: .infinity, alignment: .leading)
    .nowStateCard(state)
  }

  private var bluetoothWarning: some View {
    HStack(alignment: .top, spacing: DS.Space.s) {
      Image(systemName: "exclamationmark.triangle.fill")
        .accessibilityHidden(true)
      VStack(alignment: .leading, spacing: DS.Space.xs) {
        Text(.SharedTexts.bluetoothOffTitle).beidTextStyle(DS.Font.Library.title16)
        Text("Turn it on in Settings > Bluetooth.")
          .beidTextStyle(DS.Font.Library.body13)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
    .padding(DS.Space.m)
    .frame(maxWidth: .infinity, alignment: .leading)
    .nowStateCard(.bluetoothOff)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("home.bluetooth.warning")
  }

  private func candidateCard(_ card: NearbyEventCard, isAdditional: Bool = false) -> some View {
    let period = coordinator.homeRegistration(for: card).map(registrationPeriod)
    let canJoin = card.joinActionEventCodeHashHex != nil
    let identifier = isAdditional ? "home.nearby.additional.\(card.eventCodeHashHex)" : "home.nearby.join.\(card.eventCodeHashHex)"
    return VStack(alignment: .leading, spacing: DS.Space.m) {
      Text(verbatim: candidateName(card))
        .beidTextStyle(DS.Font.Library.title19)
        .fixedSize(horizontal: false, vertical: true)
      if let period {
        Text(verbatim: period)
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
      }
      if !canJoin {
        Text(candidateRegistrationStatus(card))
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
      }
      BeidPrimaryButton("Join") {
        sendingChoice.ask(sensing) { coordinator.joinNearbyEventFromHome(card) }
      }
      .disabled(!canJoin)
      .opacity(canJoin ? 1 : 0.5)
      .accessibilityLabel(candidateAccessibilityLabel(card))
      .accessibilityValue(Text(verbatim: period ?? ""))
      .accessibilityIdentifier(identifier)
    }
    .padding(DS.Space.l)
    .frame(maxWidth: .infinity, alignment: .leading)
    .nowStateCard(.foundOrJoining)
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("home.nearby.card.\(card.eventCodeHashHex)")
  }

  /// Every card shares one container, so a column change moves the cards
  /// without replacing them. ALSO NEARBY separates the first card from the
  /// others only in one column; side by side, all cards are equal choices.
  /// In the centered group a single card spans the group, like the cards of
  /// the other states, and a last row that is not full is centered.
  private var nearbyCards: some View {
    let cards = nearby.cards
    let fitting = dynamicTypeSize.isAccessibilitySize ? 1 : fittingNearbyColumns
    let columnCount = centersContent ? max(1, min(fitting, cards.count)) : fitting
    return NearbyCardColumns(
      columnCount: columnCount, gutter: DS.Space.l, rowSpacing: DS.Space.m, centersShortRows: centersContent
    ) {
      if let first = cards.first { candidateCard(first) }
      if columnCount == 1 && cards.count > 1 {
        Text("ALSO NEARBY")
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
          // The heading sits DS.Space.l below the first card.
          .padding(.top, DS.Space.l - DS.Space.m)
      }
      ForEach(Array(cards.dropFirst())) { card in
        candidateCard(card, isAdditional: true)
      }
    }
  }

  private var demoCandidate: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      Text("DEMO EVENT · SAMPLE DATA")
        .beidTextStyle(DS.Font.Library.labelMono10)
      Text("Demo event").beidTextStyle(DS.Font.Library.title19)
      Text("Sample devices and records. No Bluetooth event is joined.")
        .beidTextStyle(DS.Font.Library.body13)
      BeidTextControl("now.join.action", labelColor: DS.Color.labelOnActionPrimary, haptic: true) {
        coordinator.joinDemoEventFromHome()
      }
      .accessibilityIdentifier("home.demo.join")
    }
    .foregroundStyle(DS.Color.labelOnActionPrimary)
    .padding(DS.Space.l)
    .frame(maxWidth: .infinity, alignment: .leading)
    .background(DS.Color.textPrimary, in: RoundedRectangle(cornerRadius: DS.Radius.nowCard))
  }

  private func continuingSummary(_ state: BeidSharedKit.nowstate.NowState) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.l) {
      stateHeading(state.kind == .SENSING_CONTINUES_PAUSED ? "Sensing paused." : "Sensing.")
      if state.showsBluetoothWarning { bluetoothWarning }
      BeidLiveSessionPanel {
        VStack(alignment: .leading, spacing: DS.Space.m) {
          if state.kind == .SENSING_CONTINUES_PAUSED {
            HStack {
              Image(systemName: "circle.fill")
                .foregroundStyle(DS.Color.textSecondaryOnInk)
                .accessibilityHidden(true)
              Text("SENSING PAUSED").beidTextStyle(DS.Font.Library.labelMono11)
            }
            .accessibilityIdentifier("collection.continuous-sensing")
          } else {
            Text("Sensing continues")
              .beidTextStyle(DS.Font.Library.title19)
              .accessibilityAddTraits(.isHeader)
              .accessibilityIdentifier("collection.continuous-sensing")
          }
          openDetails
        }
      }
      .accessibilityIdentifier("home.live-panel")
      if state.kind == .SENSING_CONTINUES {
        instructionTile(title: "now.keep-open.title", body: "Nearby devices can keep observing each other.")
      }
    }
    .foregroundStyle(foreground)
  }

  private var joiningSummary: some View {
    VStack(alignment: .leading, spacing: DS.Space.l) {
      stateHeading("Joining.")
      outlinedJoiningCard {
        VStack(alignment: .leading, spacing: DS.Space.m) {
          if let registration = coordinator.nowEventRegistration {
            Text("JOINING").beidTextStyle(DS.Font.Library.labelMono11)
            Text(verbatim: registration.name).beidTextStyle(DS.Font.Library.title19)
          } else {
            Text("Joining event…").beidTextStyle(DS.Font.Library.title19)
          }
          detailsButton(onInk: false)
        }
      }
      .accessibilityIdentifier("home.live-panel")
      instructionTile(title: "now.keep-open.title", body: "beid is starting sensing for the event you chose.")
    }
    .foregroundStyle(foreground)
  }

  private func activeSummary(event: EventSession, now: Date, state: BeidSharedKit.nowstate.NowState) -> some View {
    let isRecordingPaused = state.isRecordingPaused
    let activePanelState: NowStateCard = state.card == .SIGNAL_LOST ? .signalLost : .sensing
    return VStack(alignment: .leading, spacing: DS.Space.l) {
      stateHeading(activeHeadline(state))
      if state.showsBluetoothWarning { bluetoothWarning }
      if state.kind == .EVENT_FOUND {
        outlinedJoiningCard {
          VStack(alignment: .leading, spacing: DS.Space.m) {
            Label("JOINING", systemImage: "diamond.fill")
              .beidTextStyle(DS.Font.Library.labelMono11)
            Text(verbatim: event.name).beidTextStyle(DS.Font.Library.title19)
            detailsButton(onInk: false)
          }
        }
        .accessibilityIdentifier("home.live-panel")
      } else {
        let panel = activePanelState.style
        BeidLiveSessionPanel(state: activePanelState) {
        VStack(alignment: .leading, spacing: DS.Space.m) {
          HStack {
            Image(systemName: state.kind == .SIGNAL_LOST ? "exclamationmark.triangle.fill" : "circle.fill")
              .foregroundStyle(isRecordingPaused ? panel.secondary : panel.foreground)
              .accessibilityHidden(true)
            Text(activeStatusTitle(state)).beidTextStyle(DS.Font.Library.labelMono11)
          }
          .foregroundStyle(panel.foreground)
          Text(verbatim: event.name)
            .beidTextStyle(DS.Font.Library.title19)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
          Group {
            if recordCreated { recordCreatedMark(panel: panel, isRecordingPaused: isRecordingPaused) }
          }
          .animation(reduceMotion ? nil : DS.Motion.standard, value: recordCreated)
          let metricLayout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.l))
            : AnyLayout(HStackLayout(alignment: .top, spacing: DS.Space.xl))
          metricLayout {
            if state.kind == .RECORDING,
               let recent = sensing.recentlyDetectedDeviceCount(at: sensing.sensingPresentationNow(now)) {
              metric(panel: panel, value: "\(recent)", label: "LAST 5 MINUTES")
            }
            if let total = activeTotalCount {
              let heard = SensingMetric.devicesHeard(total, total: true)
              metric(panel: panel, value: heard.value, label: heard.label)
            }
            metric(panel: panel, value: elapsedString(sensing.firstSightingAt.map {
              sensing.sensingPresentationNow(now).timeIntervalSince($0)
            } ?? 0), label: "ELAPSED")
          }
          if state.card == .SENSING { openDetails }
        }
      }
      .accessibilityIdentifier("home.live-panel")
      }
      if state.kind == .SIGNAL_LOST {
        Text("Move closer, then open sensing details to try again.")
          .beidTextStyle(DS.Font.Library.title19)
        BeidPrimaryButton("Open details to try again") { coordinator.scanPresented = true }
          .accessibilityIdentifier("home.open-details")
      } else if state.kind == .EVENT_FOUND {
        instructionTile(title: "Stay where you are.", body: "beid is starting sensing for the event you chose.")
      } else if !isRecordingPaused {
        instructionTile(
          title: recordCreated ? "You can stop or keep sensing." : "Stay nearby. Keep the app open.",
          body: "Keeping beid open helps nearby devices observe each other and keep signed records."
        )
        if recordFinished {
          BeidTextControl("Stop sensing") { coordinator.requestHomeStopSensing() }
            .accessibilityIdentifier("home.stop-sensing")
        }
      }
    }
    .foregroundStyle(foreground)
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("home.active-event")
  }

  /// The session's Record is stored. It states that the Record exists, not how
  /// much it holds, so it never changes with the device count.
  private var recordCreated: Bool { sensing.currentRecordIsStored }

  /// The opening of this session is over. Sensing itself goes on.
  private var recordFinished: Bool { recordCreated && sensing.arrival.isFinished }

  private func recordCreatedMark(panel: NowStateCardStyle, isRecordingPaused: Bool) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.xs) {
      HStack {
        Image(systemName: "checkmark.circle.fill")
          .accessibilityHidden(true)
        Text(recordFinished ? "home.record-saved.title" : "RECORD CREATED").beidTextStyle(DS.Font.Library.labelMono11)
          .fixedSize(horizontal: false, vertical: true)
      }
      .foregroundStyle(panel.foreground)
      if !(recordFinished && isRecordingPaused) {
        Text(recordFinished ? "home.record-saved.body" : "Anything more adds to it.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(panel.secondary)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .transition(.opacity)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(recordMarkAccessibilityLabel(isRecordingPaused: isRecordingPaused))
    .accessibilityIdentifier("home.record-created")
  }

  private func recordMarkAccessibilityLabel(isRecordingPaused: Bool) -> LocalizedStringKey {
    guard recordFinished else { return "Record created. Devices heard from now on are added to it." }
    return isRecordingPaused ? "Record saved" : "home.record-saved.accessibility"
  }

  private var stoppedWithoutRecordSummary: some View {
    // Completion content keeps the readable state column in regular width.
    BeidAdaptiveContent(alignment: .leading) {
      VStack(alignment: .leading, spacing: DS.Space.l) {
        Text("home.stopped.title", comment: "Now after an explicit Stop: the session has ended and nothing is being recorded.")
          .beidTextStyle(headingStyle)
          .accessibilityAddTraits(.isHeader)
          .accessibilityIdentifier("home.stopped.title")
        if coordinator.periodEndedWithoutRecord {
          Text("sensing.period.ended")
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(secondary)
        }
        if let recordID = coordinator.stoppedSessionRecordID,
          let record = coordinator.proofStore.proof(withId: recordID) {
          Text("home.stopped.body.record", comment: "Now after Stop when a Record was saved. A Record is kept in the Records tab on this device.")
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(secondary)
          if let picture = coordinator.proofStore.firstRings(for: recordID) {
            stoppedPicture(picture)
          }
          BeidTextControl("View record", glyph: .trailing("→", announcing: "View record")) {
            coordinator.openProof(record)
          }
          .accessibilityIdentifier("home.saved.view-record")
        } else {
          Text("home.stopped.body.noRecord", comment: "Now after Stop when no Record was created during the session.")
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(secondary)
        }
        BeidTextControl("What we send", glyph: .trailing("→", announcing: "What we send")) {
          showWhatWeSend = true
        }
        .accessibilityIdentifier("home.saved.what-was-sent")
        lookForEventsButton
      }
      .foregroundStyle(foreground)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("home.stopped")
    }
  }

  private var lookForEventsButton: some View {
    BeidPrimaryButton("home.look-for-events.title") {
      coordinator.lookForEvents()
      refreshStandby()
    }
    .accessibilityIdentifier("home.look-for-events")
  }

  private func stoppedPicture(_ picture: FirstRingsPicture) -> some View {
    VStack(spacing: DS.Space.s) {
      FirstMomentsCaption()
      let drawing = FirstRingsView(picture: picture)
        .aspectRatio(1, contentMode: .fit)
        .frame(maxWidth: DS.Size.liveSessionRadarField)
      if !dynamicTypeSize.isAccessibilitySize {
        // Use the viewport between the bars even in a wide window. Reserve
        // both actions and their gaps, then give the drawing up to a third
        // of the remaining height. Keep a legible thumbnail on short screens.
        drawing.containerRelativeFrame(.vertical) { height, _ in
          let actions = 2 * DS.Size.primaryButtonMinHeight + 3 * DS.Space.l
          let side = max(DS.Size.recordsGridSigil, (height - actions) / 3)
          return min(DS.Size.liveSessionRadarField, side)
        }
      } else {
        drawing
      }
    }
    .frame(maxWidth: .infinity)
  }

  private func savedSummary(_ snapshot: SensingSealedSnapshot) -> some View {
    BeidAdaptiveContent(alignment: .leading) {
      VStack(alignment: .leading, spacing: DS.Space.l) {
        stateHeading("You're done.")
        VStack(alignment: .leading, spacing: DS.Space.m) {
          HStack {
            Image(systemName: "checkmark.circle.fill").accessibilityHidden(true)
            Text("RECORD SAVED").beidTextStyle(DS.Font.Library.labelMono11)
          }
          Text(verbatim: snapshot.event.name)
            .beidTextStyle(DS.Font.Library.title19)
            .fixedSize(horizontal: false, vertical: true)
          Text("home.stopped.title", comment: "Now after an explicit Stop: the session has ended and nothing is being recorded.")
            .beidTextStyle(DS.Font.Library.labelMono11)
            .accessibilityIdentifier("home.stopped.title")
        }
        .padding(DS.Space.l)
        .frame(maxWidth: .infinity, alignment: .leading)
        .nowStateCard(.sealed)
        Text("You can close the app.").beidTextStyle(DS.Font.Library.title19)
        if let picture = snapshot.firstRingsPicture {
          stoppedPicture(picture)
        }
        if let recordID = snapshot.recordID, let record = coordinator.proofStore.proof(withId: recordID) {
          BeidPrimaryButton("View record") {
            coordinator.openProof(record)
          }
          .accessibilityIdentifier("home.saved.view-record")
        }
        BeidPrimaryButton("home.look-for-events.title", tone: .inverse) {
          coordinator.lookForEvents()
          refreshStandby()
        }
        .overlay { Capsule().stroke(DS.Color.textPrimary, lineWidth: 1) }
        .accessibilityIdentifier("home.look-for-events")
        BeidTextControl("What we send", glyph: .trailing("→", announcing: "What we send")) {
          showWhatWeSend = true
        }
        .accessibilityIdentifier("home.saved.what-was-sent")
      }
      .foregroundStyle(foreground)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("home.saved-record")
    }
  }

  private func metric(panel: NowStateCardStyle, value: String, label: LocalizedStringResource) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.xs) {
      Text(verbatim: value).beidTextStyle(DS.Font.Library.displayNumber40)
      Text(label).beidTextStyle(DS.Font.Library.labelMono10).foregroundStyle(panel.foreground)
        .fixedSize(horizontal: false, vertical: true)
    }
  }

  private func activeStatusTitle(_ state: BeidSharedKit.nowstate.NowState) -> LocalizedStringKey {
    let kind = state.kind
    if state.isRecordingPaused { return "SENSING PAUSED" }
    if kind == .SIGNAL_LOST { return "Signal lost" }
    if kind == .EVENT_FOUND { return "Joining" }
    return "Sensing"
  }

  private var activeTotalCount: Int? {
    switch sensing.phase {
    case .signalLost(_, let count): return count
    case .recording: return sensing.sessionAggregate == nil ? nil : sensing.devicesVerified
    default: return nil
    }
  }

  private func activeHeadline(_ state: BeidSharedKit.nowstate.NowState) -> LocalizedStringKey {
    let kind = state.kind
    if state.isRecordingPaused { return "Sensing paused." }
    if kind == .SIGNAL_LOST { return "Signal lost." }
    if kind == .EVENT_FOUND { return "Joining." }
    return "Sensing."
  }

  /// Depends on the width alone. If accessibility text sizes went back to the
  /// smaller style, the first of them would make the heading smaller.
  private var headingStyle: DS.Font.Style {
    horizontalSizeClass == .regular ? DS.Font.Library.display60 : DS.Font.Library.display46
  }

  private func stateHeading(_ title: LocalizedStringKey) -> some View {
    Text(title)
      .beidTextStyle(headingStyle)
      .fixedSize(horizontal: false, vertical: true)
      .accessibilityAddTraits(.isHeader)
  }

  private var openDetails: some View {
    detailsButton(onInk: true)
  }

  private func detailsButton(onInk: Bool) -> some View {
    Button {
      coordinator.scanPresented = true
    } label: {
      HStack {
        Text("Sensing details")
        Spacer(minLength: DS.Space.m)
        Image(systemName: "chevron.forward")
          .accessibilityHidden(true)
      }
      .frame(maxWidth: .infinity, minHeight: DS.Size.minHitTarget, alignment: .leading)
      .contentShape(Rectangle())
    }
    .font(DS.Font.Library.title16.font)
    .buttonStyle(.plain)
    .foregroundStyle(onInk ? DS.Color.labelOnActionPrimary : DS.Color.textPrimary)
    .accessibilityIdentifier("home.open-details")
  }

  private func outlinedJoiningCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
    content()
      .padding(DS.Space.l)
      .frame(maxWidth: .infinity, alignment: .leading)
      .nowStateCard(.foundOrJoining)
      .accessibilityElement(children: .contain)
  }

  private func instructionTile(title: LocalizedStringKey, body: LocalizedStringKey) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      Text(title).beidTextStyle(DS.Font.Library.title19)
      Text(body).beidTextStyle(DS.Font.Library.body13).foregroundStyle(secondary)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
  }

  private func registrationPeriod(_ registration: HomeEventRegistration) -> String {
    String(
      localized: "now.organizer.dates",
      defaultValue: "\(registration.startsAt.formatted(date: .abbreviated, time: .shortened)) – \(registration.endsAt.formatted(date: .abbreviated, time: .shortened))",
      comment: "The start and end dates in the event's registration."
    )
  }

  private func candidateAccessibilityLabel(_ card: NearbyEventCard) -> String {
    let format = String(
      localized: "now.nearby.join.accessibilityLabel",
      defaultValue: "Join %@",
      comment: "VoiceOver label for the Join button for a nearby event. %@ is the event name."
    )
    return String(format: format, locale: Locale.current, arguments: [candidateName(card)])
  }

  private func candidateRegistrationStatus(_ card: NearbyEventCard) -> LocalizedStringResource {
    let candidates = sensing.nearbyEventCandidates
    for index in 0..<candidates.candidateCount {
      guard let candidate = candidates.candidateAt(index: index),
        candidate.eventCodeHashHex == card.eventCodeHashHex,
        let validUntil = candidate.definitionValidUntilEpochSeconds else { continue }
      if validUntil < Int64(Date().timeIntervalSince1970.rounded(.down)) {
        return "This event is no longer available."
      }
    }
    return "Checking event availability…"
  }

  private func candidateName(_ card: NearbyEventCard) -> String {
    if card.hasDisplayNameConflict { return String(localized: "nearbyEvent.beaconName.conflict", defaultValue: "Multiple names reported nearby") }
    return card.beaconDisplayName ?? String(localized: "nearbyEvent.beaconName.missing", defaultValue: "This event didn't send a name")
  }

  private func elapsedString(_ seconds: TimeInterval) -> String {
    ElapsedTimeFormat.minutesSeconds(seconds)
  }

  #if DEBUG
  private var isNowCaptureFixture: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return coordinator.isHomeStandbyFixture && arguments.contains("-beid-now-capture-not-found")
  }

  private var standbyFixtureControls: some View {
    VStack {
      Button("Advance 29 seconds") { coordinator.advanceHomeStandbyFixture(by: 29) }
        .accessibilityIdentifier("fixture.now.advance29")
      Button("Advance one second") { coordinator.advanceHomeStandbyFixture(by: 1) }
        .accessibilityIdentifier("fixture.now.advance1")
      Button("Add candidate") { coordinator.setHomeStandbyFixtureCandidate(true) }
        .accessibilityIdentifier("fixture.now.add-candidate")
      Button("Remove candidate") { coordinator.setHomeStandbyFixtureCandidate(false) }
        .accessibilityIdentifier("fixture.now.remove-candidate")
    }
    .buttonStyle(.bordered)
  }
  #endif
}

/// Places Now's content: one group in the middle of the visible area, or the
/// leading column of a large-title screen. Both arrangements are values of the
/// same views, so a resize moves the content without replacing it.
private struct NowContentGroup<Content: View>: View {
  let isCentered: Bool
  @ViewBuilder let content: Content

  var body: some View {
    ZStack(alignment: isCentered ? .center : .top) {
      // As tall as the scroll view between its bars, so a shorter group sits
      // in the middle. A taller group sets the height itself, starts at the
      // top and scrolls.
      Spacer(minLength: 0)
        .containerRelativeFrame(.vertical) { length, _ in isCentered ? length : 0 }
      BeidLargeTitleContent(
        regularMaxWidth: isCentered ? DS.Layout.stateContentMaxWidth : DS.Layout.collectionContentMaxWidth,
        alignment: isCentered ? .center : .leading
      ) {
        content
      }
      // The content always gets its full height. With the height of the stack
      // offered to it, a text without a fixed height could be cut off.
      .fixedSize(horizontal: false, vertical: true)
    }
  }
}

/// Places nearby event cards row-major in equal columns. A few cards at most,
/// so every card stays in the hierarchy, and the same container keeps each
/// card's identity when the column count changes.
private struct NearbyCardColumns: Layout {
  let columnCount: Int
  let gutter: CGFloat
  let rowSpacing: CGFloat
  /// Centers a row with fewer cards than columns instead of leading it.
  let centersShortRows: Bool

  /// `max(1, floor((U + G) / (M + G)))` for usable width `U`, gutter `G` and
  /// minimum card width `M`.
  static func columnCount(fitting width: CGFloat, minimumWidth: CGFloat, gutter: CGFloat) -> Int {
    max(1, Int((width + gutter) / (minimumWidth + gutter)))
  }

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let width = proposal.replacingUnspecifiedDimensions().width
    let heights = rowHeights(subviews, width: width)
    return CGSize(width: width, height: heights.reduce(0, +) + CGFloat(max(0, heights.count - 1)) * rowSpacing)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let cardWidth = columnWidth(bounds.width)
    var y = bounds.minY
    for (row, height) in rowHeights(subviews, width: bounds.width).enumerated() {
      let emptyColumns = max(0, (row + 1) * columnCount - subviews.count)
      let inset = centersShortRows ? CGFloat(emptyColumns) * (cardWidth + gutter) / 2 : 0
      for column in 0..<(columnCount - emptyColumns) {
        subviews[row * columnCount + column].place(
          at: CGPoint(x: bounds.minX + inset + CGFloat(column) * (cardWidth + gutter), y: y),
          anchor: .topLeading, proposal: ProposedViewSize(width: cardWidth, height: nil)
        )
      }
      y += height + rowSpacing
    }
  }

  private func columnWidth(_ width: CGFloat) -> CGFloat {
    max(0, (width - CGFloat(columnCount - 1) * gutter) / CGFloat(columnCount))
  }

  private func rowHeights(_ subviews: Subviews, width: CGFloat) -> [CGFloat] {
    let proposal = ProposedViewSize(width: columnWidth(width), height: nil)
    return stride(from: 0, to: subviews.count, by: columnCount).map { start in
      subviews[start..<min(start + columnCount, subviews.count)].map { $0.sizeThatFits(proposal).height }.max() ?? 0
    }
  }
}

/// Marks the row whose record or event is open beside the list. The mark is
/// drawn behind the row and past its edges, so it moves nothing. The outline
/// carries it in grayscale; the fill alone is too close to the page.
private struct OpenRowMark: ViewModifier {
  let isShown: Bool
  /// Negative keeps the mark inside the row, clear of its divider.
  let verticalOutset: CGFloat

  func body(content: Content) -> some View {
    content.background {
      if isShown {
        let shape = RoundedRectangle(cornerRadius: DS.Radius.card, style: .continuous)
        shape
          .fill(DS.Color.surfaceTile)
          .overlay { shape.strokeBorder(DS.Color.textPrimary, lineWidth: DS.Size.hairline) }
          .padding(.horizontal, -DS.Space.s)
          .padding(.vertical, -verticalOutset)
          .accessibilityHidden(true)
      }
    }
  }
}

/// Which record or event stands open in Records, and who opened it (beid#1158).
/// The app's own choice is never stored: it follows the list, the grouping and
/// the width, so it cannot outlive a change in any of them.
struct RecordsOpening {
  enum Grouping: Hashable {
    case allRecords, byEvent
  }

  enum Item: Hashable {
    case record(UUID)
    case event(UUID)

    @MainActor
    func proof(in store: ProofStore) -> Proof? {
      store.proofs.first { $0.id == proofID }
    }

    var proofID: UUID {
      switch self {
      case .record(let id), .event(let id): id
      }
    }
  }

  private enum Choice: Equatable {
    case app
    case person(Item)
    case closedByPerson
  }

  private var choice = Choice.app
  private var listIsVisible = false
  private var rejoin: (task: Task<Void, Never>, onCancel: () -> Void)?

  var isLeftToApp: Bool { choice == .app }

  /// A person can open any listed record. Only automatic selection requires a saved record.
  func item(
    in records: [UUID], grouping: Grouping, showsDetailBesideList: Bool,
    isStored: (UUID) -> Bool = { _ in true }
  ) -> Item? {
    switch choice {
    case .closedByPerson:
      return nil
    case .person(let item) where records.contains(item.proofID):
      return item
    case .app, .person:
      guard showsDetailBesideList, let newest = records.first(where: isStored) else { return nil }
      return grouping == .byEvent ? .event(newest) : .record(newest)
    }
  }

  mutating func trackRejoin(_ task: Task<Void, Never>, onCancel: @escaping () -> Void) {
    rejoin?.task.cancel()
    rejoin = (task, onCancel)
  }

  mutating func finishRejoin() { rejoin = nil }

  private mutating func cancelRejoin() {
    guard let rejoin else { return }
    self.rejoin = nil
    rejoin.task.cancel()
    rejoin.onCancel()
  }

  mutating func open(_ item: Item) {
    if choice != .person(item) { cancelRejoin() }
    choice = .person(item)
  }

  mutating func close() {
    cancelRejoin()
    choice = .closedByPerson
  }

  // Popping an inner page can change the preferred column while the event
  // still covers the list. Back needs both signals, in either order.
  mutating func listAppeared(compactColumn: NavigationSplitViewColumn?) {
    listIsVisible = true
    if compactColumn == .sidebar { cancelRejoin() }
  }

  mutating func listDisappeared() { listIsVisible = false }

  mutating func compactColumnChanged(from old: NavigationSplitViewColumn?, to new: NavigationSplitViewColumn?) {
    if listIsVisible && old == .detail && new == .sidebar { cancelRejoin() }
  }

  /// Leaving the tab ends a close. An opened record stays, unless the person
  /// had already gone back from it to a list that fills the window. Decided
  /// here because the window can have another width when they come back.
  mutating func leaveTab(showsOnlyList: Bool) {
    cancelRejoin()
    if choice == .closedByPerson || showsOnlyList { choice = .app }
  }
}

private struct OnPersonUsesRecordKey: EnvironmentKey {
  static let defaultValue: () -> Void = {}
}

extension EnvironmentValues {
  /// Records sets this to learn that the person opens a page or a sheet from
  /// the open record, which then belongs to them. The record or the event reads
  /// it for every page it links to: a page that a stack has pushed gets only
  /// the default value.
  var onPersonUsesRecord: () -> Void {
    get { self[OnPersonUsesRecordKey.self] }
    set { self[OnPersonUsesRecordKey.self] = newValue }
  }
}

private struct RecordsHomeView: View {
  private struct EventGroup: Identifiable {
    let representative: Proof
    let members: [Proof]
    var id: UUID { representative.id }

    init?(members: [Proof]) {
      guard let representative = members.first else { return nil }
      self.representative = representative
      self.members = members
    }
  }

  private typealias Grouping = RecordsOpening.Grouping

  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @ObservedObject var proofStore: ProofStore
  @ObservedObject var sensing: SensingCoordinator
  @ObservedObject var submissionStore: ReportSubmissionStore
  @ObservedObject var linkStore: ReportProofLinkStore
  @State private var grouping: Grouping = .allRecords
  @State private var opening = RecordsOpening()
  @State private var columnVisibility = NavigationSplitViewVisibility.all
  @State private var compactColumn = NavigationSplitViewColumn.sidebar
  @State private var gridWidth: CGFloat = 0
  @State private var gridAnchor: UUID?
  @ScaledMetric(relativeTo: .headline) private var eventRowTextMinimumWidth: CGFloat = DS.Layout.eventRowTextMinimumWidth

  // The native split sidebar uses an inline centered toolbar title on iPad.
  // The regular-width pane keeps its title on the same leading edge as its content.
  private var showsPaneTitle: Bool { horizontalSizeClass == .regular }
  /// The split view collapses in compact width, where the detail covers the list.
  private var showsDetailBesideList: Bool { horizontalSizeClass == .regular }
  private var eventGroups: [EventGroup] {
    EventGrouping.homeGroups(from: proofStore.proofs, activeEventCode: nil)
      .compactMap(EventGroup.init(members:))
  }
  private var openItem: RecordsOpening.Item? { itemShown(besideList: showsDetailBesideList) }
  private func itemShown(besideList: Bool) -> RecordsOpening.Item? {
    opening.item(
      in: eventGroups.flatMap(\.members).map(\.id), grouping: grouping, showsDetailBesideList: besideList,
      isStored: { proofStore.hasPersistedProof(withId: $0) }
    )
  }
  private var columns: [GridItem] {
    let minimum = horizontalSizeClass == .regular
      ? DS.Layout.regularGridCardMinimumWidth : DS.Layout.compactGridCardMinimumWidth
    let gutter = DS.Space.l
    let count = dynamicTypeSize.isAccessibilitySize ? 1 : max(1, Int((gridWidth + gutter) / (minimum + gutter)))
    return Array(repeating: GridItem(.flexible(), spacing: gutter), count: count)
  }

  var body: some View {
    let openItem = self.openItem
    NavigationSplitView(columnVisibility: $columnVisibility, preferredCompactColumn: $compactColumn) {
      records(openItem)
        .onAppear { opening.listAppeared(compactColumn: horizontalSizeClass == .compact ? compactColumn : nil) }
        .onDisappear { opening.listDisappeared() }
    } detail: {
      // The stack owns its inner links for this item. Width and grouping
      // changes keep the identity of an item the person opened; another root
      // discards the history.
      NavigationStack {
        detail(openItem)
      }
      .id(openItem)
      // Going on from the record the app opened makes it the person's, so
      // that no later change takes the page or the sheet away.
      .environment(\.onPersonUsesRecord, {
        if opening.isLeftToApp, let openItem { select(openItem) }
      })
    }
    .navigationSplitViewStyle(.balanced)
    #if DEBUG
    .safeAreaInset(edge: .bottom, spacing: 0) { RecordsRejoinFixtureControl() }
    #endif
    .onChange(of: coordinator.selectedHomeTab) { left, _ in
      guard left == .records else { return }
      opening.leaveTab(showsOnlyList: !showsDetailBesideList && compactColumn == .sidebar)
    }
    .onChange(of: horizontalSizeClass == .compact ? compactColumn : nil) { old, new in
      opening.compactColumnChanged(from: old, to: new)
    }
    // Widening shows the person's record again, so narrowing must keep it,
    // also after they had gone back from it to the list.
    .onChange(of: showsDetailBesideList) { _, isBesideList in
      if isBesideList { compactColumn = itemShown(besideList: false) == nil ? .sidebar : .detail }
    }
  }

  private func records(_ openItem: RecordsOpening.Item?) -> some View {
    ScrollView {
      BeidLargeTitleContent(regularMaxWidth: DS.Layout.recordsContentMaxWidth) {
        VStack(alignment: .leading, spacing: DS.Space.l) {
          if eventGroups.isEmpty {
            // Beside the list, the detail pane carries the one message.
            if !showsDetailBesideList { emptyRecords }
          } else if grouping == .byEvent {
            eventList(openItem)
          } else {
            LazyVGrid(columns: columns, alignment: .leading, spacing: DS.Space.l) {
              ForEach(eventGroups) { group in
                recordTile(group.representative, group: group.members, isOpen: isOpen(group.members, openItem))
              }
            }
            .scrollTargetLayout()
            .frame(maxWidth: .infinity, alignment: .leading)
            // This is the width after the primary pane's margins and cap.
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { gridWidth = $0 }
          }
        }
        .padding(.vertical, DS.Space.s)
      }
    }
    .scrollPosition(id: $gridAnchor, anchor: .top)
    .accessibilityIdentifier(grouping == .byEvent ? "records.events" : "records.grid")
    .safeAreaInset(edge: .top, spacing: 0) {
      if showsPaneTitle {
        BeidLargeTitleContent(regularMaxWidth: DS.Layout.recordsContentMaxWidth) {
          Text(.SharedTexts.recordsTitle)
            .beidTextStyle(DS.Font.Library.display46)
            .foregroundStyle(DS.Color.textPrimary)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier("records.primary.title")
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.bottom, DS.Space.s)
        }
        .background(DS.Color.surfaceCanvas)
      }
    }
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .modifier(HomeAccountToolbar(title: .SharedTexts.recordsTitle, iconColor: DS.Color.textPrimary, hidesTitle: showsPaneTitle))
    .toolbar {
      ToolbarItem(placement: .topBarLeading) {
        Menu {
          Picker("Record grouping", selection: $grouping) {
            Text("All records").tag(Grouping.allRecords)
              .accessibilityIdentifier("records.grouping.all")
            Text("By event").tag(Grouping.byEvent)
              .accessibilityIdentifier("records.grouping.event")
          }
          .pickerStyle(.inline)
        } label: {
          // The title is the native menu title (overflow, expanded display,
          // VoiceOver); the bar shows only the symbol.
          Label("Record view options", systemImage: "rectangle.grid.1x2")
            .labelStyle(.iconOnly)
            .frame(minWidth: DS.Size.minHitTarget, minHeight: DS.Size.minHitTarget)
        }
        .accessibilityIdentifier("records.grouping")
      }
      #if DEBUG
      if coordinator.isRecordSaveFixture {
        ToolbarItem(placement: .topBarLeading) {
          Button { coordinator.saveRecordForUITesting() } label: { Text(verbatim: "Save") }
            .accessibilityIdentifier("records.fixture.save")
        }
      }
      #endif
    }
    .toolbarBackground(.hidden, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
  }

  private var emptyRecords: some View {
    BeidEmptyState(text: Text("No records yet"), description: Text(.SharedTexts.recordsHomeEmpty)) {
      Text("record.explainer", comment: "One-line explanation of what a Record is, shown where people first meet one.")
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .accessibilityIdentifier("records.explainer")
    }
  }

  @ViewBuilder private func detail(_ openItem: RecordsOpening.Item?) -> some View {
    if let openItem, let proof = openItem.proof(in: proofStore) {
      Group {
        switch openItem {
        case .record:
          HomeRecordDetail(proof: proof)
        case .event:
          EventDetailView(representative: proof, sensing: sensing, proofStore: proofStore,
                          submissionStore: coordinator.reportSubmissionStore, rejoin: rejoin)
        }
      }
      .toolbar {
        if horizontalSizeClass == .regular {
          ToolbarItem(placement: .topBarTrailing) {
            Button("Back to Records", systemImage: "xmark") {
              opening.close()
              compactColumn = .sidebar
            }
            .labelStyle(.iconOnly)
            .accessibilityIdentifier("records.detail.back")
          }
        }
      }
    } else if eventGroups.isEmpty {
      ScrollView {
        BeidAdaptiveContent {
          emptyRecords
            .padding(DS.Space.pageMargin)
        }
      }
      // Centered while it fits; larger text scrolls from the top.
      .defaultScrollAnchor(.center, for: .alignment)
      .accessibilityIdentifier("records.empty")
      .beidScreenBackground(DS.Color.surfaceCanvas)
    } else {
      ScrollView {
        BeidAdaptiveContent(alignment: .leading) {
          BeidEmptyState(grouping == .byEvent ? "Select an event" : "Select a record") {}
            .padding(DS.Space.pageMargin)
        }
      }
      .beidScreenBackground(DS.Color.surfaceCanvas)
    }
  }

  private func rejoin(code: String) {
    let task = Task { @MainActor in
      await coordinator.rejoinPastEventResolvingCanonicalId(code: code)
      if !Task.isCancelled { opening.finishRejoin() }
    }
    opening.trackRejoin(task, onCancel: sensing.endSendingDeferralIfIdle)
  }

  private func select(_ item: RecordsOpening.Item) {
    opening.open(item)
    compactColumn = .detail
  }

  /// True for the row whose record or event is open beside the list. Any of
  /// the event's sessions counts: the open one stays marked after a grouping
  /// change and after a newer session becomes the row's representative.
  private func isOpen(_ group: [Proof], _ openItem: RecordsOpening.Item?) -> Bool {
    guard showsDetailBesideList, let openItem else { return false }
    return group.contains { $0.id == openItem.proofID }
  }

  private func recordTile(_ proof: Proof, group: [Proof], isOpen: Bool) -> some View {
    let marker = recordMarker(for: proof, group: group)
    let sigilInput = sensing.sigilInput(forProofId: proof.id)
    let artworkSummary = RecordSigilSlot.accessibilitySummary(
      input: sigilInput,
      placement: .recordsGrid,
      isDeviceRecord: true
    )
    let accessibilityParts = [marker, artworkSummary].compactMap { $0 }
    let accessibilityValue = accessibilityParts.isEmpty
      ? nil
      : Text(verbatim: accessibilityParts.joined(separator: ", "))
    return Button {
      select(.record(proof.id))
    } label: {
      VStack(alignment: .leading, spacing: DS.Space.s) {
        SavedRecordArtwork(
          proofStore: proofStore, proofID: proof.id, input: sigilInput, placement: .recordsGrid
        )
        Text(verbatim: proof.eventName)
          .beidTextStyle(DS.Font.Library.title17)
          .fixedSize(horizontal: false, vertical: true)
        if let marker {
          Text(verbatim: marker)
            .beidTextStyle(DS.Font.Library.labelMono10Tight)
            .foregroundStyle(DS.Color.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(String(localized: .SharedTexts.recordsHomeRecordAccessibility(proof.eventName)))
    .modifier(OptionalAccessibilityValue(value: accessibilityValue))
    .accessibilityAddTraits(isOpen ? .isSelected : [])
    .accessibilityIdentifier("records.record.\(proof.id.uuidString)")
    .modifier(OpenRowMark(isShown: isOpen, verticalOutset: DS.Space.s))
  }

  private func eventList(_ openItem: RecordsOpening.Item?) -> some View {
    LazyVStack(alignment: .leading, spacing: 0) {
      ForEach(eventGroups) { group in
        let proof = group.representative
        let isOpen = self.isOpen(group.members, openItem)
        let anchor = EventGrouping.orderedSessions(for: proof, in: group.members).first ?? proof
        let marker = recordMarker(for: anchor, group: group.members)
        let sigilInput = sensing.sigilInput(forProofId: proof.id)
        let artworkSummary = RecordSigilSlot.accessibilitySummary(
          input: sigilInput, placement: .homePastRow, isDeviceRecord: true
        )
        let sessionCaptionValue = String(
          localized: "home.past.sessionCaption",
          defaultValue: "\(proof.date.formatted(.dateTime.month(.abbreviated).day())) · \(group.members.count) sessions",
          comment: "Latest saved session date and count of stored sessions for this event."
        )
        let rowText = VStack(alignment: .leading, spacing: DS.Space.xs) {
          Text(verbatim: proof.eventName)
            .beidTextStyle(DS.Font.Library.title17)
            .frame(maxWidth: .infinity, alignment: .leading)
            .fixedSize(horizontal: false, vertical: true)
          Text(verbatim: sessionCaptionValue)
            .beidTextStyle(DS.Font.Library.labelMono10)
            .foregroundStyle(DS.Color.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
          if let marker {
            Text(verbatim: marker)
              .beidTextStyle(DS.Font.Library.labelMono10Tight)
              .foregroundStyle(DS.Color.textPrimary)
              .fixedSize(horizontal: false, vertical: true)
          }
        }
        let arrow = Text(verbatim: "→")
          .beidTextStyle(DS.Font.Library.labelMono10Tight)
          .accessibilityHidden(true)
        let sigil = SavedRecordArtwork(
          proofStore: proofStore, proofID: proof.id, input: sigilInput, placement: .homePastRow,
          rowSummary: marker == nil ? artworkSummary : nil
        )
        Button {
          select(.event(proof.id))
        } label: {
          // The row's own width and text size choose the arrangement: the text
          // moves below the Sigil when too little width is left beside it.
          ViewThatFits(in: .horizontal) {
            HStack(spacing: DS.Space.m) {
              sigil
              rowText
                .frame(
                  minWidth: eventRowTextMinimumWidth, idealWidth: eventRowTextMinimumWidth,
                  maxWidth: .infinity, alignment: .leading
                )
              arrow
            }
            VStack(alignment: .leading, spacing: DS.Space.xs) {
              HStack(spacing: DS.Space.m) {
                sigil
                Spacer(minLength: 0)
                arrow
              }
              rowText
            }
          }
          .padding(.vertical, DS.Space.m)
          .frame(minHeight: DS.Size.listRowMinHeight)
          .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .modifier(StoppedGroupAccessibilityLabel(
          status: marker,
          isStored: proofStore.hasPersistedProof(withId: anchor.id),
          artworkSummary: artworkSummary,
          eventName: proof.eventName,
          sessionCaption: sessionCaptionValue,
          accessibilityIdentifier: "home.past-event.\(proof.eventCode ?? proof.id.uuidString)"
        ))
        .accessibilityAddTraits(isOpen ? .isSelected : [])
        .accessibilityIdentifier("home.past-event.\(proof.eventCode ?? proof.id.uuidString)")
        .modifier(OpenRowMark(isShown: isOpen, verticalOutset: -DS.Space.xs))
        Divider()
      }
    }
  }

  private func recordMarker(for proof: Proof, group: [Proof]) -> String? {
    guard proofStore.hasPersistedProof(withId: proof.id) else { return String(localized: "Not saved") }
    return stoppedReportMarker(for: group)
  }

  /// Reads only reports explicitly linked to these Proof IDs. Unreadable
  /// link or submission state omits the marker instead of inferring a zero.
  private func stoppedReportMarker(for proofs: [Proof]) -> String? {
    var linkedRecords: [UUID: ReportSubmissionRecord] = [:]
    for proof in proofs {
      guard case .success(let reports) = ReportProofLinkPresentation.readReports(
        for: proof, submissionStore: submissionStore,
        linkStore: linkStore, proofStore: proofStore
      ) else { return nil }
      for report in reports {
        if report.record.isTerminal || linkedRecords[report.record.id] == nil {
          linkedRecords[report.record.id] = report.record
        }
      }
    }
    return RecordSendingLadderPresentation.stoppedReportMarker(records: Array(linkedRecords.values))
  }
}

private struct HomeRecordDetail: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  let proof: Proof

  var body: some View {
    #if DEBUG
    ItemDetailView(proof: proof, presentationOverride: coordinator.proofDetailScreenshotPresentation)
    #else
    ItemDetailView(proof: proof)
    #endif
  }
}

private struct HomeUnsentNotice: View {
  @ObservedObject var store: ReportSubmissionStore
  let now: Date
  let isSessionActive: Bool

  var body: some View {
    if store.hasRecordsWaitingToSend(at: now, isSessionActive: isSessionActive) {
      VStack(alignment: .leading, spacing: DS.Space.s) {
        hairline
        HStack(spacing: DS.Space.s) {
          Circle()
            .fill(DS.Color.statusPending)
            .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
            .accessibilityHidden(true)
          Text("home.unsent.title")
            .beidTextStyle(DS.Font.Library.labelMono11)
            .foregroundStyle(DS.Color.textPrimary)
            .accessibilityAddTraits(.isHeader)
        }
        Text("home.unsent.message")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
        hairline
      }
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("home.unsent-notice")
    }
  }

  private var hairline: some View {
    Rectangle()
      .fill(DS.Color.strokeHairline)
      .frame(height: DS.Size.hairline)
  }
}

private struct HomeClockWarning: View {
  @ObservedObject var preflight: ClockPreflightController
  let onFix: (String) -> Void

  @ViewBuilder
  var body: some View {
    if let stateKey = preflight.stateKey, stateKey != "withinTolerance" {
      VStack(alignment: .leading, spacing: 0) {
        hairline
        HStack(spacing: DS.Space.s) {
          Circle()
            .fill(DS.Color.statusPending)
            .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
            .accessibilityHidden(true)
          if stateKey == "overTolerance" {
            Text("CLOCK OUT OF SYNC")
              .beidTextStyle(DS.Font.Library.labelMono11)
              .foregroundStyle(DS.Color.textPrimary)
              .accessibilityAddTraits(.isHeader)
          } else {
            Text("CLOCK CHECK UNAVAILABLE")
              .beidTextStyle(DS.Font.Library.labelMono11)
              .foregroundStyle(DS.Color.textPrimary)
              .accessibilityAddTraits(.isHeader)
          }
        }
        .padding(.top, DS.Space.m)
        if stateKey == "overTolerance" {
          Text("Records need an accurate clock. Check Date & Time in Settings.")
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.leading, DS.Space.m)
            .padding(.top, DS.Space.s)
            .padding(.bottom, DS.Space.s)
        } else {
          Text("beid couldn't compare the clock with the network. Check your connection, then try again.")
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.leading, DS.Space.m)
            .padding(.top, DS.Space.s)
            .padding(.bottom, DS.Space.s)
        }
        hairline
      }
      .padding(.top, DS.Space.m)
      .overlay(alignment: .topTrailing) {
        BeidTextControl("Fix", glyph: .trailing("→", announcing: "Clock help")) {
          onFix(stateKey)
        }
        .padding(.top, DS.Space.m)
      }
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("home.clock-warning")
    }
  }

  private var hairline: some View {
    Rectangle()
      .fill(DS.Color.strokeHairline)
      .frame(height: DS.Size.hairline)
  }
}

/// Home's post-onboarding event-code action has a separate sheet flag from
/// Account's, so their private wrappers never compete for one presentation.
private struct HomeEventCodeEntrySheet: View {
  @EnvironmentObject private var coordinator: AppCoordinator

  var body: some View {
    NavigationStack {
      EventCodeEntryView(mode: .home)
        .navigationTitle("Enter event code")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Cancel", role: .cancel) {
              coordinator.cancelPendingAccountSheetJoinAttempt()
              coordinator.homeEventCodeSheetPresented = false
            }
          }
        }
    }
    .tint(DS.Color.actionPrimary)
  }
}
