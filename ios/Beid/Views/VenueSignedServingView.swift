// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit

/// Flat 2b screen 14b and its link, camera, radio and persistence outcomes.
/// The view model remains the only owner of verification, effects and teardown.
struct VenueSignedServingView: View {
  @StateObject private var viewModel: VenueSignedServingViewModel
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.windowHasRegularWidth) private var windowHasRegularWidth
  @State private var requestTask: Task<Void, Never>?
  @StateObject private var lifecycleTasks = VenueLifecycleTaskOwner()
  @State private var venueLinkText = ""
  @State private var isScanning = false
  /// Stays true until the scanner has left the screen.
  @State private var scannerIsOnScreen = false
  @State private var scannerStartFailure: String?
  @State private var scannerRefusal: VenueLinkScanner.Authorization?
  @State private var showsLinkInput = false
  @State private var fixtureStarted = false
  @State private var batteryPercent: Int?
  @State private var hasAppeared = false

  init(viewModel: @autoclosure @escaping () -> VenueSignedServingViewModel) {
    _viewModel = StateObject(wrappedValue: viewModel())
  }

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 0) {
        if showsStatusBeforeAcquisition {
          statusSection.padding(.bottom, DS.Space.l)
        } else {
          Text("Check the event in a saved or new pack before starting this device's broadcast.")
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(DS.Color.textSecondary)
            .padding(.bottom, DS.Space.m)
        }
        linkSection
        if !showsStatusBeforeAcquisition {
          statusSection.padding(.top, DS.Space.xl)
        }
        technicalDetails
      }
      .padding(.top, DS.Layout.utilityContentTopInset)
      .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.bottom, DS.Space.l)
      .frame(maxWidth: .infinity)
    }
    .accessibilityIdentifier("venue.content")
    .background(DS.Color.surfaceCanvas)
    .navigationTitle(.SharedTexts.venueTitle)
    .navigationBarTitleDisplayMode(.inline)
    .toolbarBackground(DS.Color.surfaceCanvas, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
    .safeAreaInset(edge: .bottom) {
      // The full screen above has its own controls. Hiding the sheet from
      // accessibility does not reach this inset.
      if !viewModel.showsFullScreen {
        primaryControls
          .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
          .padding(.horizontal, DS.Space.pageMargin)
          .padding(.bottom, DS.Space.l)
          .frame(maxWidth: .infinity)
          .background(DS.Color.surfaceCanvas)
      }
    }
    .accessibilityHidden(viewModel.showsFullScreen)
    // The scanner and the full screen have the same presenter, so one waits
    // until the other is gone.
    .onChange(of: windowHasRegularWidth && !scannerIsOnScreen, initial: true) { _, fits in
      viewModel.windowFitsFullScreen = fits
    }
    .onAppear {
      if let fixtureCode {
        startBatteryMonitoring()
        showsLinkInput = ["14e", "14e2", "14e3"].contains(fixtureCode)
        switch fixtureCode {
        case "14e": venueLinkText = "https://organizer.eth/eth-tokyo-26"
        case "14e2": venueLinkText = "https://organizer.eth/#eth-tokyo-26"
        case "14e3": venueLinkText = "ftp://organizer.eth/eth-tokyo-26.pack"
        default: break
        }
      } else {
        sheetDidAppear()
      }
    }
    .onDisappear {
      guard fixtureCode == nil else {
        UIDevice.current.isBatteryMonitoringEnabled = false
        return
      }
      // The camera uses a sheet, which leaves this presenting route mounted.
      // A real route departure always ends the session and clears the radio.
      screenDidDisappear(.sheet)
    }
    .onReceive(NotificationCenter.default.publisher(for: UIDevice.batteryLevelDidChangeNotification)) { _ in
      batteryPercent = Self.batteryPercent(for: UIDevice.current.batteryLevel)
    }
    .onChange(of: scenePhase) { _, phase in
      guard fixtureCode == nil else { return }
      viewModel.setScreenActive(phase == .active)
      switch phase {
      case .background:
        viewModel.sceneDidEnterBackground()
      case .active:
        lifecycleTasks.start { await viewModel.sceneWillEnterForeground() }
      case .inactive:
        break
      @unknown default:
        break
      }
    }
    .onReceive(NotificationCenter.default.publisher(for: .NSSystemClockDidChange)) { _ in
      guard fixtureCode == nil else { return }
      lifecycleTasks.start { await viewModel.systemClockDidChange() }
    }
    .sheet(isPresented: $isScanning, onDismiss: { scannerIsOnScreen = false }) {
      VenueScannerScreen(isFixture: fixtureCode != nil, onCancel: { isScanning = false }, onScan: { payload in
        isScanning = false
        guard fixtureCode == nil else { return }
        venueLinkText = payload
        supply(payload)
      }, onStartFailure: { description in
        isScanning = false
        scannerStartFailure = description
      })
      .presentationDetents([.large])
      .presentationDragIndicator(.hidden)
    }
    // Only Stop broadcasting and a narrow window close it.
    .fullScreenCover(isPresented: Binding(get: { viewModel.showsFullScreen }, set: { _ in })) {
      fullScreenBroadcast
        .interactiveDismissDisabled()
        .presentationBackground(DS.Color.surfaceCanvas)
        .onAppear { viewModel.screenDidAppear(.fullScreen) }
        .onDisappear { screenDidDisappear(.fullScreen) }
    }
  }

  private func startBatteryMonitoring() {
    UIDevice.current.isBatteryMonitoringEnabled = true
    batteryPercent = Self.batteryPercent(for: UIDevice.current.batteryLevel)
  }

  private func sheetDidAppear() {
    let isNew = !hasAppeared
    hasAppeared = true
    guard viewModel.sheetDidAppear(isNew: isNew, isForeground: scenePhase != .background) else { return }
    startBatteryMonitoring()
    viewModel.setScreenActive(scenePhase == .active)
    lifecycleTasks.start { await viewModel.checkSavedPackOnOpen() }
  }

  private func screenDidDisappear(_ screen: VenueSignedServingViewModel.BroadcastScreen) {
    let (model, request, tasks) = (viewModel, requestTask, lifecycleTasks)
    model.screenDidDisappear(screen) {
      UIDevice.current.isBatteryMonitoringEnabled = false
      request?.cancel()
      tasks.cancelAll()
    }
  }

  // MARK: - Full screen

  /// The started broadcast for staff who look at an unattended iPad from a few
  /// meters away. A problem takes the place and the size of the remaining time.
  private var fullScreenBroadcast: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: DS.Space.l) {
        Text(verbatim: viewModel.startedEventName ?? "")
          .beidTextStyle(DS.Font.Library.display60)
          .accessibilityAddTraits(.isHeader)
          .accessibilityIdentifier("venue.fullScreen.event")
        if case .serving(_, let stopAt) = effectiveStatus {
          TimelineView(.periodic(from: .now, by: 1)) { context in
            let remaining = remainingText(at: context.date, until: stopAt)
            Text(verbatim: remaining)
              .monospacedDigit()
              .beidTextStyle(DS.Font.Library.display52)
              .accessibilityLabel("Time remaining")
              .accessibilityValue(Text(verbatim: remaining))
              .accessibilityIdentifier("venue.fullScreen.remaining")
          }
        } else {
          Text(statusProblem?.title ?? statusLabel)
            .beidTextStyle(DS.Font.Library.display52)
            .accessibilityIdentifier("venue.fullScreen.problem")
          if let message = statusProblem?.message {
            fullScreenMessage(message).accessibilityIdentifier("venue.fullScreen.message")
          }
        }
        fullScreenMessage(message(for: effectiveRadio.state)).accessibilityIdentifier("venue.fullScreen.bluetooth")
        if let warning = unsavedWarning {
          VStack(alignment: .leading, spacing: DS.Space.s) {
            fullScreenMessage(warning.title).accessibilityIdentifier("venue.fullScreen.notSaved")
            fullScreenMessage(warning.message).accessibilityIdentifier("venue.fullScreen.notSavedMessage")
          }
        }
        if !isInterrupted, let failure = effectiveRefreshFailure {
          VStack(alignment: .leading, spacing: DS.Space.s) {
            fullScreenMessage("Pack refresh failed")
            fullScreenMessage(refreshFailureSummary)
            fullScreenMessage(refreshFailureMessage(failure))
          }
        }
        if isBroadcasting { interruptionWarning }
      }
      .foregroundStyle(DS.Color.textPrimary)
      .frame(maxWidth: DS.Layout.collectionContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.vertical, DS.Space.l)
      .frame(maxWidth: .infinity)
    }
    .defaultScrollAnchor(.center, for: .alignment)
    .scrollBounceBehavior(.basedOnSize)
    .accessibilityIdentifier("venue.fullScreen")
    .background(DS.Color.surfaceCanvas)
    .safeAreaInset(edge: .bottom) {
      Group {
        // After any other problem the sheet's action loads a pack, which would
        // end this broadcast. Here only Stop broadcasting does.
        if isBroadcasting || isInterrupted { primaryControls } else { stopButton }
      }
      .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
      .frame(maxWidth: DS.Layout.collectionContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.bottom, DS.Space.l)
      .frame(maxWidth: .infinity)
      .background(DS.Color.surfaceCanvas)
    }
  }

  private func fullScreenMessage(_ message: LocalizedStringResource) -> some View {
    Text(message).beidTextStyle(DS.Font.Library.displayAddress34)
  }

  private enum PrimaryAction: Equatable {
    case scan, check, checkAgain, checking, start, stop
  }

  private var primaryAction: PrimaryAction {
    if isRechecking { return .checking }
    switch effectiveStatus {
    case .idle, .radioRefused:
      return viewModel.savedPack.hasPack ? .check : .scan
    case .acquiring, .importing, .imported, .evaluating:
      return .checking
    case .ready:
      return .start
    case .serving:
      return .stop
    case .blocked(let rejection):
      if isInterrupted { return .checkAgain }
      switch rejection.reason {
      case .registryUnavailable, .clockUnavailable, .notStarted:
        return viewModel.savedPack.hasPack ? .checkAgain : .scan
      case .expired, .noCurrentEnvelope, .envelopeRejected, .staleDefinition:
        return .scan
      }
    case .importRejected(.registryUnavailable):
      return viewModel.savedPack.hasPack ? .checkAgain : .scan
    case .importRejected, .acquisitionFailed:
      return .scan
    }
  }

  @ViewBuilder
  private var primaryControls: some View {
    switch primaryAction {
    case .scan:
      EmptyView()
    case .check, .checkAgain:
      VStack(spacing: DS.Space.s) {
        BeidPrimaryButton(primaryAction == .check ? "Check saved pack" : "Check again") {
          requestTask?.cancel()
          if viewModel.isInterrupted {
            // Opening the scanner cancels `requestTask`, and that would end the
            // broadcast this check is meant to bring back.
            lifecycleTasks.start { await viewModel.performPackAction() }
          } else {
            requestTask = Task { await viewModel.performPackAction() }
          }
        }
        .accessibilityIdentifier("venue.checkSavedPack")
        if isInterrupted { stopButton }
      }
    case .checking:
      VStack(spacing: DS.Space.s) {
        ProgressView { Text(statusLabel).foregroundStyle(DS.Color.textSecondary) }
          .frame(maxWidth: .infinity, minHeight: DS.Size.minHitTarget)
        if isInterrupted { stopButton }
      }
    case .start:
      BeidPrimaryButton("Start broadcasting") {
        if fixtureCode != nil {
          fixtureStarted = true
          return
        }
        requestTask?.cancel()
        requestTask = Task { await viewModel.startBroadcasting() }
      }
      .accessibilityIdentifier("Start broadcasting")
    case .stop:
      stopButton
    }
  }

  private var stopButton: some View {
    BeidSecondaryButton(title: "Stop broadcasting") {
      guard fixtureCode == nil else { return }
      viewModel.stop()
      venueLinkText = ""
      requestTask?.cancel()
      lifecycleTasks.cancelAll()
    }
    .accessibilityIdentifier("Stop broadcasting")
  }

  private var linkSection: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      if primaryAction == .scan {
        BeidPrimaryButton(.SharedTexts.venueScan) { scan() }
          .accessibilityIdentifier("Scan QR code")
      } else {
        textAction(.SharedTexts.venueScan, identifier: "Scan QR code") { scan() }
      }
      Button {
        showsLinkInput.toggle()
      } label: {
        BeidTextControlLabel("Or paste a link", glyph: .trailing("→", announcing: "Or paste a link"))
          .foregroundStyle(DS.Color.textSecondary)
          .frame(maxWidth: .infinity)
      }
      .buttonStyle(.plain)
      .accessibilityIdentifier("venue.showLink")
      if showsLinkInput {
        pasteSection
      } else if let failure = linkFailure {
        outcome(title: linkFailureTitle(failure), message: message(for: failure))
      }
      scannerOutcome
    }
  }

  private var pasteSection: some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack {
        Text("Link")
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
        Spacer()
        Button {
          guard fixtureCode == nil else { return }
          if let pasted = UIPasteboard.general.string { venueLinkText = pasted }
        } label: {
          BeidTextControlLabel("Paste", accessibilityLabel: "Paste venue link")
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("Paste venue link")
      }
      TextField(
        "Link", text: $venueLinkText,
        prompt: Text("Paste the link").foregroundStyle(DS.Color.textSecondary), axis: .vertical
      )
        .beidTextStyle(DS.Font.Library.title17)
        .lineLimit(1...3)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .accessibilityIdentifier("Venue link")
        .frame(minHeight: DS.Size.minHitTarget)
      Rectangle()
        .fill(linkFailure != nil ? DS.Color.statusOff : DS.Color.textPrimary)
        .frame(height: DS.Size.hairline)
      if let failure = linkFailure {
        outcome(title: linkFailureTitle(failure), message: message(for: failure))
          .padding(.top, DS.Space.s)
      }
      textAction(.SharedTexts.venueUseLink, identifier: "Use this link") {
        guard fixtureCode == nil else { return }
        supply(venueLinkText)
      }
      .disabled(venueLinkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
      .padding(.top, DS.Space.s)
    }
  }

  private func scan() {
    if fixtureCode != nil { openScanner(); return }
    guard VenueLinkScanner.isSupported else {
      scannerRefusal = .unavailableAnyway
      return
    }
    scannerStartFailure = nil
    scannerRefusal = nil
    requestTask?.cancel()
    requestTask = Task {
      switch await VenueLinkScanner.authorize() {
      case .granted: openScanner()
      case .denied: scannerRefusal = .denied
      case .unavailableAnyway: scannerRefusal = .unavailableAnyway
      }
    }
  }

  private func openScanner() {
    scannerIsOnScreen = true
    isScanning = true
  }

  private var scannerOutcome: some View {
    VStack(alignment: .leading, spacing: 0) {
      if !VenueLinkScanner.isSupported && fixtureCode == nil {
        Text("This device cannot scan QR codes. Paste the link instead.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .padding(.vertical, DS.Space.s)
      }
      if let refusal = effectiveScannerRefusal {
        outcome(title: scannerRefusalTitle(refusal), message: message(for: refusal))
          .padding(.top, DS.Space.s)
        if refusal == .denied, let settings = URL(string: UIApplication.openSettingsURLString) {
          Link(destination: settings) {
            BeidTextControlLabel("Open Settings", glyph: .trailing("→", announcing: "Open Settings"))
              .frame(maxWidth: .infinity, alignment: .leading)
          }
          .accessibilityIdentifier("Open Settings")
        }
      }
      if let failure = effectiveScannerStartFailure {
        outcome(title: "Camera could not start", message: "The camera could not start. Paste the link instead.")
          .padding(.top, DS.Space.s)
        Text(verbatim: failure)
          .beidTextStyle(DS.Font.Library.labelMono9)
          .foregroundStyle(DS.Color.textSecondary)
      }
    }
  }

  private var statusSection: some View {
    VStack(alignment: .leading, spacing: 0) {
      switch effectiveStatus {
      case .serving(let name, let stopAt), .ready(let name, let stopAt):
        verifiedPermit(name: name, stopAt: stopAt)
      default:
        EmptyView()
      }
      if !isBroadcasting {
        Text(statusLabel)
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
          .padding(.vertical, DS.Space.s)
      }
      statusOutcome
      keyValueRow("Bluetooth", hidesKeyFromAccessibility: true) {
        HStack(spacing: DS.Space.s) {
          Circle()
            .fill(tint(for: effectiveRadio.state))
            .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
            .accessibilityHidden(true)
          Text(radioRowLabel(for: effectiveRadio.state))
            .beidTextStyle(DS.Font.Library.labelMono11)
        }
        .accessibilityRepresentation {
          Text(message(for: effectiveRadio.state))
            .accessibilityIdentifier("venue.bluetooth")
        }
      }
      if effectiveRadio.state == .advertisingRequested {
        Text("Reception is unconfirmed.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityHidden(true)
          .padding(.top, DS.Space.s)
      }
      if let warning = unsavedWarning {
        outcome(title: warning.title, message: warning.message, dotColor: DS.Color.statusPending)
          .padding(.top, DS.Space.m)
      }
      if isBroadcasting {
        interruptionWarning.padding(.top, DS.Space.m)
      }
      if isInterrupted {
        EmptyView()
      } else if let failure = effectiveRefreshFailure {
        outcome(
          title: "Pack refresh failed",
          message: refreshFailureSummary
        )
        .padding(.top, DS.Space.m)
        statusMessage(refreshFailureMessage(failure))
      } else if viewModel.isRefreshing {
        statusMessage("Refreshing the pack. The current valid announcement stays in use until its end.")
      } else if isBroadcasting && viewModel.noNewerPack {
        statusMessage("No newer pack is available.")
      }
      if isBroadcasting, viewModel.savedPack.hasPack, fixtureCode == nil {
        textAction("Check for pack update", identifier: "Refresh pack") {
          requestTask?.cancel()
          requestTask = Task { await viewModel.performPackAction() }
        }
      }
    }
  }

  /// The broadcast goes on, so this stands beside its state and replaces nothing.
  private var unsavedWarning: (title: LocalizedStringResource, message: LocalizedStringResource)? {
    guard (isReady || isBroadcasting) && effectiveUnsavedArtifact else { return nil }
    return (
      title: "Not saved",
      message: "This pack could not be saved. It stays on this device only until the app closes."
    )
  }

  private var interruptionWarning: some View {
    Text("Leaving this screen or locking this device interrupts broadcasting. Keeping the screen awake uses more battery. Connect to power for long events.")
      .beidTextStyle(DS.Font.Library.body13)
      .foregroundStyle(DS.Color.textSecondary)
      .fixedSize(horizontal: false, vertical: true)
      .accessibilityIdentifier("venue.broadcast.interruptionWarning")
  }

  @ViewBuilder
  private func verifiedPermit(name: String, stopAt: Int64) -> some View {
    Text(verbatim: name)
      .beidTextStyle(DS.Font.Library.title19)
      .foregroundStyle(DS.Color.textPrimary)
      .fixedSize(horizontal: false, vertical: true)
      .accessibilityAddTraits(.isHeader)
      .padding(.bottom, DS.Space.s)
    // The current permit can end before the loaded pack's schedule does.
    permitRow(
      "Current broadcast permit ends",
      value: fixtureCode != nil ? "THU 10/15 18:00 JST" : Self.instantText(stopAt),
      identifier: "venue.until"
    )
    TimelineView(.periodic(from: .now, by: 1)) { context in
      permitRow("Time remaining", value: remainingText(at: context.date, until: stopAt), identifier: "venue.remaining")
    }
  }

  private func permitRow(_ key: LocalizedStringKey, value: String, identifier: String) -> some View {
    keyValueRow(key, hidesKeyFromAccessibility: true) {
      Text(verbatim: value)
        .beidTextStyle(DS.Font.Library.labelMono11Time)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityLabel(Text(key))
        .accessibilityValue(Text(verbatim: value))
        .accessibilityIdentifier(identifier)
    }
  }

  @ViewBuilder
  private var statusOutcome: some View {
    if let problem = statusProblem {
      outcome(title: problem.title, message: problem.message)
        .padding(.vertical, DS.Space.s)
    }
    if case .idle = effectiveStatus { uncheckedPackDetails }
  }

  /// The sheet and the full screen say the same about a problem.
  private var statusProblem: (title: LocalizedStringResource, message: LocalizedStringResource)? {
    switch effectiveStatus {
    case .ready, .serving, .acquiring, .importing, .imported, .evaluating:
      return nil
    case .idle:
      guard viewModel.didRequestBroadcast else { return nil }
      return (title: "Broadcast interrupted", message: "Check the saved pack before starting again.")
    case .blocked where isFetchingForRecheck:
      return nil
    case .blocked(let rejection):
      return (title: blockedTitle(rejection.reason), message: message(for: rejection))
    case .importRejected(let failure):
      return (
        title: failure == .registryUnavailable ? "Could not check pack" : "Pack rejected",
        message: message(for: failure)
      )
    case .acquisitionFailed(let failure):
      return (title: "Pack unavailable", message: message(for: failure))
    case .radioRefused(let failure):
      return (
        title: viewModel.didRequestBroadcast ? "Broadcast interrupted" : "Could not start broadcasting",
        message: message(for: failure)
      )
    }
  }

  private var technicalDetails: some View {
    VStack(alignment: .leading, spacing: 0) {
      if isReady || isBroadcasting {
        if let eventId = effectiveEventId { keyValueRow("Event ID") { eventIdCopyControl(eventId) } }
        keyValueRow("Registrar") {
          Group {
            if let registrar = effectiveRegistrar {
              Text(verbatim: registrar)
            } else {
              Text("Not yet available")
            }
          }
          .beidTextStyle(DS.Font.Library.labelMono11Time)
          .accessibilityIdentifier("venue.registrar")
        }
        if let digest = effectiveDigest {
          keyValueRow("Pack digest") {
            Text(verbatim: shortEventId(digest))
              .beidTextStyle(DS.Font.Library.labelMono11Time)
              .accessibilityIdentifier("venue.digest")
              .accessibilityLabel(Text(verbatim: digest))
          }
        }
        if let hop = effectiveHopCount {
          keyValueRow("Delivery") {
            Text(hop == 0
              ? String(localized: "venue.delivery.direct", defaultValue: "Direct · hop 0", comment: "The event announcement is sent directly by this venue device.")
              : String(localized: "venue.delivery.relayed", defaultValue: "Relayed · hop \(hop)", comment: "How many relays the checked announcement has passed through."))
              .beidTextStyle(DS.Font.Library.labelMono11)
              .accessibilityIdentifier("venue.delivery")
          }
        }
        if fixtureCode == nil, let packEnd = viewModel.broadcastUntilUnixSeconds,
           let permitEnd, packEnd > permitEnd {
          keyValueRow("Pack schedule ends") {
            Text(verbatim: Self.instantText(packEnd))
              .beidTextStyle(DS.Font.Library.labelMono11Time)
              .accessibilityIdentifier("venue.pack-schedule-end")
          }
        }
      }
      keyValueRow("Battery") {
        if let batteryPercent {
          Text(verbatim: (Double(batteryPercent) / 100).formatted(.percent.precision(.fractionLength(0))))
            .beidTextStyle(DS.Font.Library.labelMono11Time)
            .accessibilityIdentifier("venue.battery")
        } else {
          Text("Not yet available")
            .beidTextStyle(DS.Font.Library.labelMono11)
            .accessibilityIdentifier("venue.battery")
        }
      }
      Text("A saved pack is checked again every time it is loaded. The link carries the event's details itself. Use one the event's organizer gave you.")
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.top, DS.Space.m)
    }
    .padding(.top, DS.Space.l)
  }

  @ViewBuilder
  private var uncheckedPackDetails: some View {
    switch viewModel.savedPack {
    case .none:
      BeidEmptyState(
        "No pack yet.",
        description: "Paste the link the organizer gave you, or scan its QR code."
      )
      .padding(.vertical, DS.Space.s)
    case .unreadable:
      outcome(title: "Saved pack unreadable", message: "Scan a new QR code or paste a new link.")
        .padding(.vertical, DS.Space.s)
    case .saved(let source, let storedAt):
      savedPackLabel("Saved on this device. Check the pack to continue.")
      packSourceRow(source)
      keyValueRow("Saved") {
        Text(verbatim: storedAt.formatted(date: .abbreviated, time: .shortened))
          .beidTextStyle(DS.Font.Library.labelMono11Time)
          .accessibilityIdentifier("venue.savedPack.storedAt")
      }
    case .notSaved(let source):
      savedPackLabel("This pack is held only in memory. Check the pack to continue.")
      packSourceRow(source)
    }
  }

  private func savedPackLabel(_ title: LocalizedStringKey) -> some View {
    Text(title)
      .beidTextStyle(DS.Font.Library.body13)
      .foregroundStyle(DS.Color.textPrimary)
      .accessibilityIdentifier("venue.savedPack.status")
      .padding(.vertical, DS.Space.s)
  }

  private func packSourceRow(_ source: String) -> some View {
    keyValueRow("Source") {
      Text(verbatim: source)
        .beidTextStyle(DS.Font.Library.labelMono11Time)
        .accessibilityIdentifier("venue.savedPack.source")
    }
  }

  private var hairline: some View {
    Rectangle().fill(DS.Color.strokeHairline).frame(height: DS.Size.hairline)
  }

  private func eventIdCopyControl(_ eventId: String) -> some View {
    Button {
      guard fixtureCode == nil else { return }
      UIPasteboard.general.string = eventId
    } label: {
      HStack(spacing: DS.Space.xs) {
        Text(verbatim: shortEventId(eventId))
          .beidTextStyle(DS.Font.Library.labelMono11Time)
        Text(verbatim: "·")
          .beidTextStyle(DS.Font.Library.labelMono11)
        Text("Copy")
          .beidTextStyle(DS.Font.Library.labelMono11)
      }
      .frame(minHeight: DS.Size.minHitTarget)
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel("Copy event ID")
    .accessibilityValue(Text(verbatim: eventId))
    .accessibilityIdentifier("Copy event ID")
  }

  private func keyValueRow<Value: View>(
    _ key: LocalizedStringKey,
    hidesKeyFromAccessibility: Bool = false,
    @ViewBuilder value: () -> Value
  ) -> some View {
    let usesStack = dynamicTypeSize.isAccessibilitySize
    let layout = usesStack
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.xs))
      : AnyLayout(HStackLayout(alignment: .center, spacing: DS.Space.s))
    return VStack(spacing: 0) {
      layout {
        Text(key)
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityHidden(hidesKeyFromAccessibility)
        if !usesStack { Spacer(minLength: DS.Space.s) }
        value()
          .foregroundStyle(DS.Color.textPrimary)
          .multilineTextAlignment(usesStack ? .leading : .trailing)
          .fixedSize(horizontal: false, vertical: usesStack)
      }
      .frame(maxWidth: .infinity, minHeight: DS.Size.keyValueRowMinHeight, alignment: .leading)
      .padding(.vertical, usesStack ? DS.Space.xs : 0)
      hairline
    }
  }

  private func textAction(_ title: LocalizedStringResource, identifier: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      HStack {
        Text(title)
          .beidTextStyle(DS.Font.Library.title15)
        Spacer()
        Text(verbatim: "→")
          .beidTextStyle(DS.Font.Library.labelMono11)
          .accessibilityHidden(true)
      }
      .foregroundStyle(DS.Color.textPrimary)
      .frame(minHeight: DS.Size.minHitTarget)
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(title)
    .accessibilityIdentifier(identifier)
    .overlay(alignment: .bottom) { hairline }
  }

  private func statusMessage(_ message: LocalizedStringResource) -> some View {
    Text(message)
      .beidTextStyle(DS.Font.Library.body13)
      .foregroundStyle(DS.Color.textPrimary)
      .padding(.vertical, DS.Space.s)
  }

  private func outcome(
    title: LocalizedStringResource,
    message: LocalizedStringResource,
    dotColor: Color = DS.Color.statusOff
  ) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      HStack(spacing: DS.Space.s) {
        Circle()
          .fill(dotColor)
          .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
          .accessibilityHidden(true)
        Text(title)
          .beidTextStyle(DS.Font.Library.labelMono10)
      }
      Text(message)
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
    }
    .foregroundStyle(DS.Color.textPrimary)
  }

  private var showsStatusBeforeAcquisition: Bool {
    switch effectiveStatus {
    case .ready, .serving, .radioRefused: return true
    default: return false
    }
  }

  private var permitEnd: Int64? {
    switch effectiveStatus {
    case .ready(_, let stopAt), .serving(_, let stopAt): return stopAt
    default: return nil
    }
  }

  private var isBroadcasting: Bool {
    if case .serving = effectiveStatus { return true }
    return false
  }

  private var isReady: Bool {
    if case .ready = effectiveStatus { return true }
    return false
  }

  private func supply(_ link: String) {
    requestTask?.cancel()
    requestTask = Task { await viewModel.supply(link: link) }
  }

  private static func instantText(_ unixSeconds: Int64) -> String {
    Date(timeIntervalSince1970: TimeInterval(unixSeconds)).formatted(
      .dateTime.weekday(.abbreviated).month(.twoDigits).day(.twoDigits).hour().minute().timeZone(.specificName(.short))
    )
  }

  private func remainingText(at date: Date, until end: Int64) -> String {
    let seconds = fixtureCode != nil ? 8_040 : max(0, end - Int64(date.timeIntervalSince1970.rounded(.up)))
    let duration = Duration.seconds(seconds).formatted(.units(allowed: [.hours, .minutes, .seconds], width: .abbreviated))
    return String(localized: "venue.remaining", defaultValue: "\(duration) left", comment: "Time left until the current permit end, the exclusive stop of the announcement that is ready or on the air. Not the end of the whole pack schedule.")
  }

  private func shortEventId(_ value: String) -> String {
    value.count > 12 ? "\(value.prefix(4))…\(value.suffix(4))" : value
  }

  private var statusLabel: LocalizedStringResource {
    if isFetchingForRecheck { return "Getting pack" }
    switch effectiveStatus {
    case .idle: return viewModel.savedPack.hasPack ? "Unchecked pack" : "Not broadcasting"
    case .acquiring: return "Getting pack"
    case .importing: return "Checking pack"
    case .imported, .evaluating: return "Checking permission"
    case .ready: return "Ready to broadcast"
    case .serving: return .SharedTexts.venueRequested
    case .blocked(let rejection): return blockedTitle(rejection.reason)
    case .importRejected(.registryUnavailable): return "Could not check pack"
    case .importRejected: return "Pack rejected"
    case .acquisitionFailed: return "Pack unavailable"
    case .radioRefused: return "Radio stopped"
    }
  }

  private func linkFailureTitle(_ failure: VenueLinkFailure) -> LocalizedStringResource {
    switch failure {
    case .malformedLink: return "Not a venue link"
    case .missingBundleUrl: return "Link names no source"
    case .unsupportedBundleUrl: return "Source not supported"
    }
  }

  private func scannerRefusalTitle(_ refusal: VenueLinkScanner.Authorization) -> LocalizedStringResource {
    switch refusal {
    case .granted: return "Camera ready"
    case .denied: return "No camera access"
    case .unavailableAnyway: return "Scanning unavailable"
    }
  }

  // A display-only, two-argument Debug gate. No fixture enters the verifier,
  // acquisition port or Barnard radio; no fixture is recognized in Release.
  private var fixtureCode: String? {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test"),
      let index = arguments.firstIndex(of: "-beid-venue-frame"),
      arguments.indices.contains(index + 1) else { return nil }
    let code = arguments[index + 1]
    return ["14b", "14b-ready", "14b-refresh-failed", "14d", "14e", "14e2", "14e3", "14e-signature", "14e-event", "14e-expired", "14e-empty", "14e-recheck", "14e-fetching", "14e-refresh-ended", "14f", "14f2", "14f3", "14g"].contains(code) ? code : nil
    #else
    return nil
    #endif
  }

  private var effectiveStatus: VenueServingStatus {
    switch fixtureCode {
    case "14d": return .idle
    case "14e-signature": return .importRejected(.definitionRejected)
    case "14e-event": return .acquisitionFailed(.eventIdentityMismatch)
    case "14e-expired", "14e-fetching", "14e-refresh-ended": return .blocked(VenueServingRejection(reason: .expired)!)
    case "14e-recheck": return .blocked(VenueServingRejection(reason: .registryUnavailable)!)
    case "14e-empty": return .blocked(VenueServingRejection(reason: .noCurrentEnvelope)!)
    default: break
    }
    if fixtureCode == "14b-ready", !fixtureStarted { return .ready(displayName: "ETH Tokyo 2026", stopAtUnixSeconds: 0) }
    if fixtureCode != nil { return .serving(displayName: "ETH Tokyo 2026", stopAtUnixSeconds: 0) }
    return viewModel.status
  }

  private var isInterrupted: Bool {
    fixtureCode == "14e-recheck" || fixtureCode == "14e-fetching" || viewModel.isInterrupted
  }

  /// The running check of an interrupted broadcast has no result yet.
  private var isRechecking: Bool {
    fixtureCode == "14e-fetching" || (isInterrupted && viewModel.isRechecking)
  }

  private var isFetchingForRecheck: Bool {
    guard isRechecking, case .blocked = effectiveStatus else { return false }
    return true
  }

  private var effectiveEventId: String? {
    if fixtureCode != nil { return "3d1a0000000000000000000000000000000000000000000000000000000077c2" }
    return viewModel.loadedIdentity?.eventIdHex
  }

  private var effectiveDigest: String? {
    if fixtureCode != nil { return "e31c1bf3777936e004b5f501fbbb1aa73ac01c42bf83a6256d98bd13242c7f21" }
    return viewModel.loadedIdentity?.bundleDigestHex
  }

  private var effectiveHopCount: Int? {
    fixtureCode != nil ? 0 : viewModel.relayHopCount
  }

  private var effectiveRegistrar: String? {
    fixtureCode != nil ? "0x1111…1111" : viewModel.registrarHex
  }

  private var effectiveRefreshFailure: VenueRefreshFailure? {
    if ["14b-refresh-failed", "14e-refresh-ended"].contains(fixtureCode ?? "") { return .acquisition(.transportFailure) }
    return viewModel.refreshFailure
  }

  private var refreshFailureSummary: LocalizedStringResource {
    if isBroadcasting {
      return "The pack could not be refreshed. Broadcasting can continue only until the time shown."
    }
    if case .blocked(let rejection) = effectiveStatus,
      rejection.reason == .expired || rejection.reason == .noCurrentEnvelope {
      return "The lease ended and the pack could not be refreshed. Broadcasting stopped. Load a current pack."
    }
    return "The pack could not be refreshed. Load a current pack before restarting."
  }

  private func refreshFailureMessage(_ failure: VenueRefreshFailure) -> LocalizedStringResource {
    switch failure {
    case .noUpdateSource: return "This saved pack has no source for checking updates."
    case .acquisition(let reason): return message(for: reason)
    case .rejected(let reason): return message(for: reason)
    case .anotherEvent: return "The refreshed pack is for another event. The loaded pack was kept."
    case .blocked: return "The refreshed pack has no valid announcement for right now."
    }
  }

  private func blockedTitle(_ reason: VenueServingBlock) -> LocalizedStringResource {
    if isInterrupted { return "Broadcast interrupted" }
    switch reason {
    case .expired: return "Lease ended"
    case .noCurrentEnvelope: return "No valid announcements"
    case .envelopeRejected: return "Announcement rejected"
    case .clockUnavailable, .notStarted, .staleDefinition, .registryUnavailable: return "Cannot broadcast"
    }
  }

  static func batteryPercent(for level: Float) -> Int? {
    guard level.isFinite, (0...1).contains(level) else { return nil }
    return Int((level * 100).rounded())
  }

  private var effectiveRadio: VenueRadioUpdate {
    if fixtureCode != nil {
      switch effectiveStatus {
      case .blocked, .importRejected, .acquisitionFailed: return VenueRadioUpdate(state: .stopped)!
      default: break
      }
    }
    if fixtureCode == "14b-ready", !fixtureStarted { return VenueRadioUpdate(state: .stopped)! }
    if fixtureCode != nil { return VenueRadioUpdate(state: .advertisingRequested)! }
    return viewModel.radio
  }

  private var linkFailure: VenueLinkFailure? {
    switch fixtureCode {
    case "14e": return .malformedLink
    case "14e2": return .missingBundleUrl
    case "14e3": return .unsupportedBundleUrl
    default: return viewModel.linkFailure
    }
  }

  private var effectiveScannerRefusal: VenueLinkScanner.Authorization? {
    switch fixtureCode {
    case "14f": return .denied
    case "14f2": return .unavailableAnyway
    default: return scannerRefusal
    }
  }

  private var effectiveScannerStartFailure: String? {
    if fixtureCode == "14f3" { return "AVCaptureSession could not start — the camera is in use by another app." }
    return scannerStartFailure
  }

  private var effectiveUnsavedArtifact: Bool {
    fixtureCode == "14g" || viewModel.hasUnsavedArtifact
  }

  // MARK: - Exhaustive outcome copy. No `default` in any of the seven.

  private func message(for authorization: VenueLinkScanner.Authorization) -> LocalizedStringResource {
    switch authorization {
    case .granted:
      // Not shown; the camera opens instead. Present so that adding an
      // authorization outcome later breaks this build rather than going unsaid.
      return "The camera is ready."
    case .denied:
      return "beid does not have camera access, so it cannot scan. Turn it on in Settings, or paste the link instead."
    case .unavailableAnyway:
      return "Camera access is on, but scanning is unavailable on this device — a Screen Time restriction can do this. Paste the link instead."
    }
  }

  private func message(for failure: VenueLinkFailure) -> LocalizedStringResource {
    switch failure {
    case .malformedLink:
      return .SharedTexts.venueLinkUnreadable
    case .missingBundleUrl:
      return .SharedTexts.venueAddressMissing
    case .unsupportedBundleUrl:
      return "This link points somewhere this app cannot fetch from."
    }
  }

  private func message(for failure: VenueImportFailure) -> LocalizedStringResource {
    switch failure {
    case .malformedOrOutOfBounds:
      return "This pack could not be read."
    case .handoffMismatch:
      return "The link and the pack do not agree. Ask the organizer for a current link."
    case .unsupportedDeployment:
      return "This pack is for a network this app does not support."
    case .registryUnavailable:
      return "The event record could not be reached, so the pack was not checked."
    case .registrySourceMismatch:
      return "This pack came from a different event record than the one this app is set up for."
    case .anchoredRecordMissing:
      return "This event isn't in the event registration list."
    case .definitionRejected:
      return "This pack's signature or event details did not check out."
    case .gatedEventUnsupported:
      return "This event needs an entry code. Broadcasting those is not supported yet."
    }
  }

  private func message(for rejection: VenueServingRejection) -> LocalizedStringResource {
    switch rejection.reason {
    case .clockUnavailable:
      return "This device needs a working clock to check when it can broadcast."
    case .notStarted:
      guard let start = rejection.recheckAtUnixSeconds else { return "This event has not started yet." }
      if isInterrupted {
        return LocalizedStringResource(
          "venue.broadcast.continues-at",
          defaultValue: "Broadcasting stopped. It continues by itself at \(Self.instantText(start)). Keep this screen open.",
          comment: "A started broadcast waits for the time from which its pack is valid again."
        )
      }
      return LocalizedStringResource(
        "venue.broadcast.starts-at",
        defaultValue: "Broadcasting can start at \(Self.instantText(start)).",
        comment: "When a checked venue pack first becomes valid to broadcast."
      )
    case .expired:
      return viewModel.didRequestBroadcast
        ? "The lease ended. Broadcasting stopped. Load a current pack."
        : "The pack has expired. Scan a current QR code or paste a current link."
    case .noCurrentEnvelope:
      return viewModel.didRequestBroadcast
        ? "No valid announcements remain. Broadcasting stopped. Load a current pack."
        : "This pack has no announcement valid now. Scan a current QR code or paste a current link."
    case .envelopeRejected:
      return viewModel.didRequestBroadcast
        ? "This announcement's signature or event details did not check out. Broadcasting stopped."
        : "This announcement's signature or event details did not check out. Ask the organizer for a current link."
    case .staleDefinition:
      return "This event has been updated. Ask the organizer for a current link."
    case .registryUnavailable:
      return isInterrupted
        ? "The event record could not be reached. Broadcasting stopped. beid checks again every 30 seconds and continues when a check passes. Keep this screen open."
        : "The event record could not be reached, so it is unknown whether this may broadcast."
    }
  }

  private func message(for failure: VenueAcquisitionFailure) -> LocalizedStringResource {
    switch failure {
    case .unsupportedScheme:
      return "This link points somewhere this app cannot fetch from."
    case .redirectRefused:
      return "That link redirects elsewhere, so beid didn't follow it."
    case .oversize:
      return "That file is larger than a pack may be."
    case .unreadable:
      return "That file could not be read."
    case .transportFailure:
      return "The pack could not be fetched."
    case .eventIdentityMismatch:
      return "The pack is not for the event this link named."
    case .timedOut:
      return "Fetching the pack took too long. Check the network and try again."
    }
  }

  private func message(for state: VenueRadioState) -> LocalizedStringResource {
    switch state {
    case .stopped:
      return "Bluetooth stopped."
    case .waitingForBluetooth:
      return "Waiting for Bluetooth."
    case .advertisingRequested:
      // The strongest honest claim. The SDK reports advertising before the
      // system confirms it and emits no success event, so this must never be
      // worded as confirmed, on air, or broadcasting.
      return "Asked to broadcast. Reception is unconfirmed."
    case .failed:
      return "Bluetooth failed."
    }
  }

  private func radioRowLabel(for state: VenueRadioState) -> LocalizedStringResource {
    switch state {
    case .stopped: return "Stopped"
    case .waitingForBluetooth: return "Waiting for Bluetooth"
    case .advertisingRequested: return .SharedTexts.venueRequested
    case .failed: return "Bluetooth failed"
    }
  }

  private func message(for failure: VenueRadioFailure) -> LocalizedStringResource {
    switch failure {
    case .deviceKeyUnavailable:
      return "\(EventSigningKeyFailure.unavailable.message)"
    case .containerInstallRejected:
      return "The radio refused this pack and nothing is going out."
    case .bluetoothUnavailable:
      return "Bluetooth is unavailable for this device."
    case .advertiseFailed:
      return "Broadcasting could not start."
    case .gattServiceFailed:
      return "The device could not publish its discovery service."
    }
  }

  private func tint(for state: VenueRadioState) -> Color {
    switch state {
    case .stopped:
      return DS.Color.statusOff
    case .waitingForBluetooth, .advertisingRequested:
      return DS.Color.statusPending
    case .failed:
      return DS.Color.statusOff
    }
  }
}
