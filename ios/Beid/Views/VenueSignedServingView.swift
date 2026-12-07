// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit

/// Flat 2b screen 14b and its link, camera, radio and persistence outcomes.
/// The view model remains the only owner of verification, effects and teardown.
struct VenueSignedServingView: View {
  @StateObject private var viewModel: VenueSignedServingViewModel
  @Environment(\.scenePhase) private var scenePhase
  @State private var requestTask: Task<Void, Never>?
  @StateObject private var lifecycleTasks = VenueLifecycleTaskOwner()
  @State private var venueLinkText = ""
  @State private var isScanning = false
  @State private var scannerStartFailure: String?
  @State private var scannerRefusal: VenueLinkScanner.Authorization?
  @State private var showsLinkInput = false
  @State private var fixtureStarted = false
  @State private var batteryPercent: Int?
  @State private var previouslyMonitoredBattery = false

  init(viewModel: @autoclosure @escaping () -> VenueSignedServingViewModel) {
    _viewModel = StateObject(wrappedValue: viewModel())
  }

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 0) {
        Text("Organizer tools · iOS only")
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
          .padding(.bottom, DS.Space.s)
        Text("Venue\nbroadcast")
          .beidTextStyle(DS.Font.Library.display52)
          .foregroundStyle(DS.Color.textPrimary)
          .fixedSize(horizontal: false, vertical: true)
        Text("Check the event in a saved or new pack before starting this device's broadcast.")
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(DS.Color.textSecondary)
          .padding(.top, DS.Space.m)
          .padding(.bottom, DS.Space.m)
        linkSection
        statusSection
      }
      .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.bottom, DS.Space.l)
      .frame(maxWidth: .infinity)
    }
    .background(DS.Color.surfaceCanvas)
    .navigationBarTitleDisplayMode(.inline)
    .toolbarBackground(DS.Color.surfaceCanvas, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
    .safeAreaInset(edge: .bottom) {
      VStack(alignment: .leading, spacing: 0) {
        if (isReady || isBroadcasting) && effectiveUnsavedArtifact {
          outcome(
            title: "Not saved",
            message: "This pack could not be saved. It stays on this device only until the app closes.",
            dotColor: DS.Color.statusPending
          )
          .padding(.bottom, DS.Space.m)
        }
        primaryControls
      }
      .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .padding(.bottom, DS.Space.l)
      .frame(maxWidth: .infinity)
      .background(DS.Color.surfaceCanvas)
    }
    .onAppear {
      previouslyMonitoredBattery = UIDevice.current.isBatteryMonitoringEnabled
      UIDevice.current.isBatteryMonitoringEnabled = true
      batteryPercent = Self.batteryPercent(for: UIDevice.current.batteryLevel)
      if let fixtureCode {
        showsLinkInput = ["14e", "14e2", "14e3"].contains(fixtureCode)
        switch fixtureCode {
        case "14e": venueLinkText = "https://organizer.eth/eth-tokyo-26"
        case "14e2": venueLinkText = "https://organizer.eth/#eth-tokyo-26"
        case "14e3": venueLinkText = "ftp://organizer.eth/eth-tokyo-26.pack"
        default: break
        }
      } else {
        viewModel.beginSession(isForeground: scenePhase != .background)
        viewModel.setScreenActive(scenePhase == .active)
        lifecycleTasks.start { await viewModel.checkSavedPackOnOpen() }
      }
    }
    .onDisappear {
      UIDevice.current.isBatteryMonitoringEnabled = previouslyMonitoredBattery
      guard fixtureCode == nil else { return }
      // The camera uses a sheet, which leaves this presenting route mounted.
      // A real route departure always ends the session and clears the radio.
      viewModel.endSession()
      requestTask?.cancel()
      lifecycleTasks.cancelAll()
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
    .sheet(isPresented: $isScanning) {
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
  }

  private enum PrimaryAction: Equatable {
    case scan, check, checkAgain, checking, start, stop
  }

  private var primaryAction: PrimaryAction {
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
      BeidPrimaryButton(primaryAction == .check ? "Check saved pack" : "Check again") {
        requestTask?.cancel()
        requestTask = Task { await viewModel.performPackAction() }
      }
      .accessibilityIdentifier("venue.checkSavedPack")
    case .checking:
      ProgressView { Text(statusLabel) }
        .frame(maxWidth: .infinity, minHeight: DS.Size.minHitTarget)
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
      Text("Leaving this screen or locking this device interrupts broadcasting. Keeping the screen awake uses more battery. Connect to power for long events.")
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityIdentifier("venue.broadcast.interruptionWarning")
        .padding(.top, DS.Space.s)
      BeidSecondaryButton(title: "Stop broadcasting") {
        guard fixtureCode == nil else { return }
        viewModel.stop()
        venueLinkText = ""
        requestTask?.cancel()
        lifecycleTasks.cancelAll()
      }
      .accessibilityIdentifier("Stop broadcasting")
      .padding(.top, DS.Space.s)
    }
  }

  private var linkSection: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      if primaryAction == .scan {
        BeidPrimaryButton("Scan QR code") { scan() }
          .accessibilityIdentifier("Scan QR code")
      } else {
        textAction("Scan QR code", identifier: "Scan QR code") { scan() }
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
      if showsLinkInput { pasteSection }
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
      TextField("Link", text: $venueLinkText, prompt: Text("Paste the link"), axis: .vertical)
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
      textAction("Use this link", identifier: "Use this link") {
        guard fixtureCode == nil else { return }
        supply(venueLinkText)
      }
      .disabled(venueLinkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
      .padding(.top, DS.Space.s)
    }
  }

  private func scan() {
    if fixtureCode != nil { isScanning = true; return }
    guard VenueLinkScanner.isSupported else {
      scannerRefusal = .unavailableAnyway
      return
    }
    scannerStartFailure = nil
    scannerRefusal = nil
    requestTask?.cancel()
    requestTask = Task {
      switch await VenueLinkScanner.authorize() {
      case .granted: isScanning = true
      case .denied: scannerRefusal = .denied
      case .unavailableAnyway: scannerRefusal = .unavailableAnyway
      }
    }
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
      HStack(spacing: DS.Space.xs) {
        Text("Status")
        Text(verbatim: "·")
        Text(statusLabel)
      }
      .beidTextStyle(DS.Font.Library.labelMono10)
      .foregroundStyle(DS.Color.textSecondary)
      .padding(.top, DS.Space.xl)
      .padding(.bottom, DS.Space.s)
      hairline
      switch effectiveStatus {
      case .serving(let displayName, let stopAtUnixSeconds), .ready(let displayName, let stopAtUnixSeconds):
        keyValueRow("Event") {
          Text(verbatim: displayName)
            .beidTextStyle(DS.Font.Library.labelMono11Time)
        }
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
        keyValueRow("Until") {
          // Current permit end: the exclusive stop of the permit that is ready
          // or on the radio. The loaded chain's end can be later, but the next
          // lease is installed only after it has been evaluated, and a new
          // chain only after it has been fetched and verified.
          Text(verbatim: fixtureCode != nil ? "THU 10/15 18:00 JST" : Self.instantText(stopAtUnixSeconds))
            .beidTextStyle(DS.Font.Library.labelMono11Time)
            .accessibilityIdentifier("venue.until")
        }
        keyValueRow("Remaining") {
          TimelineView(.periodic(from: .now, by: 1)) { context in
            Text(remainingText(at: context.date, until: stopAtUnixSeconds))
              .beidTextStyle(DS.Font.Library.labelMono11Time)
              .accessibilityIdentifier("venue.remaining")
          }
        }
        if fixtureCode == nil, let packEnd = viewModel.broadcastUntilUnixSeconds,
           packEnd > stopAtUnixSeconds {
          keyValueRow("Pack schedule ends") {
            Text(verbatim: Self.instantText(packEnd))
              .beidTextStyle(DS.Font.Library.labelMono11Time)
              .accessibilityIdentifier("venue.pack-schedule-end")
          }
        }
      case .idle:
        uncheckedPackDetails
      case .acquiring, .importing, .imported, .evaluating:
        EmptyView()
      case .blocked(let rejection):
        outcome(title: rejectionTitle(rejection.reason), message: message(for: rejection))
          .padding(.vertical, DS.Space.s)
      case .importRejected(let failure):
        outcome(
          title: failure == .registryUnavailable ? "Could not check pack" : "Pack rejected",
          message: message(for: failure)
        )
        .padding(.vertical, DS.Space.s)
      case .acquisitionFailed(let failure):
        outcome(title: "Pack unavailable", message: message(for: failure))
          .padding(.vertical, DS.Space.s)
      case .radioRefused(let failure):
        outcome(
          title: viewModel.didRequestBroadcast ? "Broadcast interrupted" : "Could not start broadcasting",
          message: message(for: failure)
        )
        .padding(.vertical, DS.Space.s)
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
      keyValueRow("Bluetooth") {
        HStack(spacing: DS.Space.s) {
          Circle()
            .fill(tint(for: effectiveRadio.state))
            .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
            .accessibilityHidden(true)
          Text(radioRowLabel(for: effectiveRadio.state))
            .beidTextStyle(DS.Font.Library.labelMono11)
            .accessibilityLabel(message(for: effectiveRadio.state))
            .accessibilityIdentifier("venue.bluetooth")
        }
      }
      if let failure = effectiveRefreshFailure {
        outcome(
          title: "Pack refresh failed",
          message: isBroadcasting
            ? "The pack could not be refreshed. Broadcasting can continue only until the time shown."
            : refreshStoppedMessage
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
      if effectiveRadio.state == .advertisingRequested {
        Text("The system has not confirmed it is on air.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
          .padding(.top, DS.Space.m)
      }
      Text("A saved pack is checked again every time it is loaded. The link carries the event's details itself. Use one the event's organizer gave you.")
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.top, effectiveRadio.state == .advertisingRequested ? DS.Space.s : DS.Space.m)
    }
  }

  @ViewBuilder
  private var uncheckedPackDetails: some View {
    if viewModel.didRequestBroadcast {
      outcome(title: "Broadcast interrupted", message: "Check the saved pack before starting again.")
        .padding(.vertical, DS.Space.s)
    }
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

  private func keyValueRow<Value: View>(_ key: LocalizedStringKey, @ViewBuilder value: () -> Value) -> some View {
    VStack(spacing: 0) {
      HStack(alignment: .center, spacing: DS.Space.s) {
        Text(key)
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
        Spacer(minLength: DS.Space.s)
        value()
          .foregroundStyle(DS.Color.textPrimary)
          .multilineTextAlignment(.trailing)
      }
      .frame(minHeight: DS.Size.keyValueRowMinHeight)
      hairline
    }
  }

  private func textAction(_ title: LocalizedStringKey, identifier: String, action: @escaping () -> Void) -> some View {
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

  private func statusMessage(_ message: LocalizedStringKey) -> some View {
    Text(message)
      .beidTextStyle(DS.Font.Library.body13)
      .foregroundStyle(DS.Color.textPrimary)
      .padding(.vertical, DS.Space.s)
  }

  private func outcome(
    title: LocalizedStringKey,
    message: LocalizedStringKey,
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

  private var statusLabel: LocalizedStringKey {
    switch effectiveStatus {
    case .idle: return viewModel.savedPack.hasPack ? "Unchecked pack" : "Not broadcasting"
    case .acquiring: return "Getting pack"
    case .importing: return "Checking pack"
    case .imported, .evaluating: return "Checking permission"
    case .ready: return "Ready to broadcast"
    case .serving: return "Asked to broadcast"
    case .blocked(let rejection): return rejectionTitle(rejection.reason)
    case .importRejected(.registryUnavailable): return "Could not check pack"
    case .importRejected: return "Pack rejected"
    case .acquisitionFailed: return "Pack unavailable"
    case .radioRefused: return "Radio stopped"
    }
  }

  private func linkFailureTitle(_ failure: VenueLinkFailure) -> LocalizedStringKey {
    switch failure {
    case .malformedLink: return "Not a venue link"
    case .missingBundleUrl: return "Link names no source"
    case .unsupportedBundleUrl: return "Source not supported"
    }
  }

  private func scannerRefusalTitle(_ refusal: VenueLinkScanner.Authorization) -> LocalizedStringKey {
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
    return ["14b", "14b-ready", "14b-refresh-failed", "14d", "14e", "14e2", "14e3", "14e-signature", "14e-event", "14e-expired", "14e-empty", "14e-refresh-ended", "14f", "14f2", "14f3", "14g"].contains(code) ? code : nil
    #else
    return nil
    #endif
  }

  private var effectiveStatus: VenueServingStatus {
    switch fixtureCode {
    case "14d": return .idle
    case "14e-signature": return .importRejected(.definitionRejected)
    case "14e-event": return .acquisitionFailed(.eventIdentityMismatch)
    case "14e-expired", "14e-refresh-ended": return .blocked(VenueServingRejection(reason: .expired)!)
    case "14e-empty": return .blocked(VenueServingRejection(reason: .noCurrentEnvelope)!)
    default: break
    }
    if fixtureCode == "14b-ready", !fixtureStarted { return .ready(displayName: "ETH Tokyo 2026", stopAtUnixSeconds: 0) }
    if fixtureCode != nil { return .serving(displayName: "ETH Tokyo 2026", stopAtUnixSeconds: 0) }
    return viewModel.status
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

  private var refreshStoppedMessage: LocalizedStringKey {
    if case .blocked(let rejection) = effectiveStatus,
      rejection.reason == .expired || rejection.reason == .noCurrentEnvelope {
      return "The lease ended and the pack could not be refreshed. Broadcasting stopped. Load a current pack."
    }
    return "The pack could not be refreshed. Load a current pack before restarting."
  }

  private func refreshFailureMessage(_ failure: VenueRefreshFailure) -> LocalizedStringKey {
    switch failure {
    case .noUpdateSource: return "This saved pack has no source for checking updates."
    case .acquisition(let reason): return message(for: reason)
    case .rejected(let reason): return message(for: reason)
    case .anotherEvent: return "The refreshed pack is for another event. The loaded pack was kept."
    case .blocked: return "The refreshed pack has no valid announcement for right now."
    }
  }

  private func rejectionTitle(_ reason: VenueServingBlock) -> LocalizedStringKey {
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

  private func message(for authorization: VenueLinkScanner.Authorization) -> LocalizedStringKey {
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

  private func message(for failure: VenueLinkFailure) -> LocalizedStringKey {
    switch failure {
    case .malformedLink:
      return "That is not a venue link. Paste the whole link, including everything after the #."
    case .missingBundleUrl:
      return "This link names an event but does not say where to get its pack."
    case .unsupportedBundleUrl:
      return "This link points somewhere this app cannot fetch from."
    }
  }

  private func message(for failure: VenueImportFailure) -> LocalizedStringKey {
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

  private func message(for rejection: VenueServingRejection) -> LocalizedStringKey {
    switch rejection.reason {
    case .clockUnavailable:
      return "This device needs a working clock to check when it can broadcast."
    case .notStarted:
      guard let start = rejection.recheckAtUnixSeconds else { return "This event has not started yet." }
      return LocalizedStringKey(String(
        localized: "venue.broadcast.starts-at",
        defaultValue: "Broadcasting can start at \(Self.instantText(start)).",
        comment: "When a checked venue pack first becomes valid to broadcast."
      ))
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
      return "The event record could not be reached, so it is unknown whether this may broadcast."
    }
  }

  private func message(for failure: VenueAcquisitionFailure) -> LocalizedStringKey {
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

  private func message(for state: VenueRadioState) -> LocalizedStringKey {
    switch state {
    case .stopped:
      return "Stopped."
    case .waitingForBluetooth:
      return "Waiting for Bluetooth."
    case .advertisingRequested:
      // The strongest honest claim. The SDK reports advertising before the
      // system confirms it and emits no success event, so this must never be
      // worded as confirmed, on air, or broadcasting.
      return "Asked to broadcast. The system has not confirmed it is on air."
    case .failed:
      return "The radio stopped."
    }
  }

  private func radioRowLabel(for state: VenueRadioState) -> LocalizedStringKey {
    switch state {
    case .stopped: return "Stopped"
    case .waitingForBluetooth: return "Waiting for Bluetooth"
    case .advertisingRequested: return "Asked to broadcast"
    case .failed: return "Radio stopped"
    }
  }

  private func message(for failure: VenueRadioFailure) -> LocalizedStringKey {
    switch failure {
    case .deviceKeyUnavailable:
      return LocalizedStringKey(EventSigningKeyFailure.unavailable.message)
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
    case .waitingForBluetooth:
      return DS.Color.statusPending
    case .advertisingRequested:
      return DS.Color.statusOn
    case .failed:
      return DS.Color.statusOff
    }
  }
}
