// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit

private struct DiagnosticsEnvironmentKey: EnvironmentKey {
  static let defaultValue: DiagnosticsController? = nil
}

extension EnvironmentValues {
  var diagnosticsController: DiagnosticsController? {
    get { self[DiagnosticsEnvironmentKey.self] }
    set { self[DiagnosticsEnvironmentKey.self] = newValue }
  }
}

/// Account screen 10. H1 removes all wallet rows in v1.1; Bluetooth,
/// Organizer tools, privacy, support and the existing sensing routes remain.
struct AccountSheetView: View {
  private enum Destination: Hashable {
    case organizerTools
    case pastEvents
    case aboutSensing
  }

  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.diagnosticsController) private var diagnostics
  @Environment(\.dismiss) private var dismiss
  @State private var path: [Destination] = []
  @State private var supportShareItem: SupportShareItem?
  @State private var venueBroadcastBlocksDismissal = false

  var body: some View {
    NavigationStack(path: $path) {
      List {
        AccountBluetoothRow(monitor: coordinator.bluetoothMonitor, relayNote: relayNoteText)
        Section {
          NavigationLink(organizerToolsLabel, value: Destination.organizerTools)
            .accessibilityLabel("Organizer tools")

          // Row removal is a separate decision in beid#852.
          NavigationLink(pastEventsLabel, value: Destination.pastEvents)
            .accessibilityLabel("Past events")

          NavigationLink("About sensing", value: Destination.aboutSensing)
            .accessibilityIdentifier("account.aboutSensing")
            .accessibilityLabel("About sensing")

          Link("Privacy Policy", destination: URL(string: "https://levarac.org/privacy")!)
            .accessibilityIdentifier("account.privacy-policy")
        }
        // Account Join retains the existing event-code route.
        // Sensing ends through STOP SENSING in the details opened from Now.
        EventMembershipSections(sensingCoordinator: coordinator.sensingCoordinator)
        if let diagnostics {
          ShareDiagnosticsSection(diagnostics: diagnostics)
        }
        // beid#466: export a frozen snapshot only after the user's action.
        Section {
          Button("Share support information") {
            supportShareItem = SupportShareItem(text: coordinator.supportDiagnostics.exportJson())
          }
          .accessibilityIdentifier("account.support.share")
        } footer: {
          Text("Includes app version, recent states and failure reasons from this app session. Choose who to share it with.")
        }
      }
      .listStyle(.insetGrouped)
      .environment(\.defaultMinListRowHeight, AccountSheetHitTarget.minimum)
      .navigationTitle("Account")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar(.visible, for: .navigationBar)
      .toolbar {
        if path.isEmpty {
          ToolbarItem(placement: .confirmationAction) {
            Button(role: .confirm, action: dismissAccount)
          }
        }
      }
      .safeAreaInset(edge: .bottom) {
        Text(verbatim: "beid \(AppVersion.displayString())")
          .beidTextStyle(DS.Font.Library.labelMono9)
          .foregroundStyle(DS.Color.textSecondary)
          .accessibilityIdentifier("account.version.value")
          .frame(maxWidth: .infinity)
          .padding(.vertical, DS.Space.s)
          .background(DS.Color.surfaceCanvas)
      }
      .navigationDestination(for: Destination.self) { destination in
        switch destination {
        case .organizerTools:
          OrganizerToolsView(blocksSheetDismissal: $venueBroadcastBlocksDismissal)
            .beidScreenBackground(DS.Color.surfaceCanvas)
            .navigationTitle(organizerToolsLabel)
        case .pastEvents:
          PastEventsView(
            sensingCoordinator: coordinator.sensingCoordinator,
            proofStore: coordinator.proofStore,
            onRejoin: { code in
              Task { @MainActor in
                await coordinator.rejoinPastEventResolvingCanonicalId(code: code)
              }
            }
          )
          .beidScreenBackground(DS.Color.surfaceCanvas)
        case .aboutSensing:
          AboutSensingView()
        }
      }
    }
    .background(DS.Color.surfaceCanvas)
    .presentationDetents([.large])
    .interactiveDismissDisabled(venueBroadcastBlocksDismissal)
    .sheet(item: $supportShareItem) { item in
      SupportShareSheet(item: item)
    }
    // A custom `Binding`, not `$coordinator.eventCodeEntrySheetPresented`
    // directly: swipe-to-dismiss writes `false` through whatever binding
    // `.sheet(isPresented:)` was given, and only this `set` closure runs
    // synchronously with that exact write. An `.onChange(of:)` observing the
    // same property instead reacts to the write *after* SwiftUI schedules
    // it — a stale lookup resuming on the main actor in that gap would still
    // see the old, not-yet-cancelled generation and could join anyway
    // (beid#258 P1-1 round-3 fix; the explicit Cancel button in
    // `EventCodeEntrySheetView` below cancels directly in its own action
    // closure instead, since it never writes through this binding at all).
    .sheet(isPresented: Binding(
      get: { coordinator.eventCodeEntrySheetPresented },
      set: { isPresented in
        if !isPresented {
          coordinator.cancelPendingAccountSheetJoinAttempt()
        }
        coordinator.eventCodeEntrySheetPresented = isPresented
      }
    )) {
      EventCodeEntrySheetView()
        .environmentObject(coordinator)
        .beidFormSheetSizing()
    }
  }

  private func dismissAccount() {
    BeidDesign.haptic()
    dismiss()
  }

  private var organizerToolsLabel: String {
    String(
      localized: "account.organizerTools.title",
      defaultValue: "Organizer tools",
      comment: "Account menu row and navigation title for the venue operator tools screen."
    )
  }

  private var pastEventsLabel: String {
    String(
      localized: "account.pastEvents.label",
      defaultValue: "Past events",
      comment: "Account row opening previously joined events, including the rejoin action."
    )
  }

  private var relayNoteText: String {
    String(
      localized: "account.bluetooth.relayNote",
      defaultValue:
        """
        While this device is at an event, beid can pass the event's details on to devices \
        nearby, so people across the venue can still find it.
        """
    )
  }


}

private struct ShareDiagnosticsSection: View {
  @ObservedObject var diagnostics: DiagnosticsController
  @State private var trialCode = ""
  @State private var activation: Task<Void, Never>?
  @State private var errorMessage: LocalizedStringKey?

  var body: some View {
    Section {
      LabeledContent {
        if diagnostics.isEnabled {
          Text("On")
        } else if diagnostics.isPaused {
          Text("Paused")
        } else {
          Text("Off")
        }
      } label: {
        Text("Share diagnostics")
      }
      .accessibilityIdentifier("account.diagnostics.status")

      if diagnostics.isPaused {
        if diagnostics.isChecking {
          Text("Beid is checking the trial with Levarac. It won’t record or send diagnostics until Levarac confirms the trial.")
        } else {
          Text("Beid couldn’t reach Levarac’s server or verify its reply. Until the server confirms it, beid won’t record or send diagnostics. Pending reports stay on this device. Turning sharing off deletes them right away.")
        }
      }

      Group {
        Text("Levarac uses diagnostics to compare Bluetooth activity across devices in your group. Sharing is optional and starts off.")
        Text("When you turn sharing on or reopen the app with sharing on, beid sends only the run ID to Levarac to check the trial dates. Your code’s secret key stays on this device. If sharing pauses, beid repeats this check when you return to the app and every 30 seconds while it’s open.")
        Text("While sharing is on, beid sends temporary names and IDs for this run, detection and stop times, signal strength, Bluetooth read results, relay status, recording windows and when devices appear on or leave the radar.")
        Text("It also sends your device model, OS version, app build and source revision, clock offset and uncertainty, whether the app is in the foreground or background, and counts of missing events. Cloudflare handles your IP address when you connect.")
        Text("Reports expire 24 hours after the first event in each report. Beid never sends expired reports. It deletes them the next time it checks for reports, including when you reopen the app.")
        Text("Turning sharing off clears pending reports and ends your diagnostic ID. An upload already in progress may still arrive. This device keeps a hash of the run ID to prevent reuse.")
        Text("Turning sharing off does not delete reports on the server. Levarac schedules each batch for deletion 90 days after it first receives that batch.")
        Text("Other devices can continue sharing. To rejoin, ask support for a new code for the whole group. The new trial uses new diagnostic IDs and temporary names.")
      }
      .foregroundStyle(DS.Color.textSecondary)
      if !diagnostics.canUpload {
        Text("Uploads are unavailable in this build.")
          .foregroundStyle(DS.Color.textSecondary)
      }

      if diagnostics.isEnabled || diagnostics.isPaused {
        Button("Turn off sharing", role: .destructive) { revoke() }
          .accessibilityIdentifier("account.diagnostics.revoke")
      } else if diagnostics.canUpload {
        SecureField("Trial code", text: $trialCode)
          .textInputAutocapitalization(.never)
          .autocorrectionDisabled()
          .accessibilityIdentifier("account.diagnostics.trial-code")
        Button("Turn on sharing") {
          activation = Task { await enable() }
        }
          .disabled(trialCode.isEmpty || diagnostics.isChecking)
          .accessibilityIdentifier("account.diagnostics.enable")
      }
      if let reason = diagnostics.stopReason {
        Group {
          switch reason {
          case .unavailable: Text("Sharing stopped. The trial window couldn’t be verified.")
          case .authorization: Text("Sharing stopped. This app build can’t send diagnostics.")
          case .unknownTrial: Text("Sharing stopped. The trial code is no longer valid.")
          case .expired: Text("Sharing stopped. The trial window has closed.")
          case .limit: Text("Sharing stopped. The trial has reached its upload limit.")
          case .cleanup: Text("Sharing stopped. Some diagnostics couldn’t be removed from this device.")
          }
        }
        .foregroundStyle(DS.Color.textSecondary)
        .accessibilityIdentifier("account.diagnostics.stop-reason")
      }
      if let errorMessage {
        Text(errorMessage)
          .foregroundStyle(DS.Color.textSecondary)
          .accessibilityIdentifier("account.diagnostics.error")
      }
    }
    .onDisappear {
      activation?.cancel()
      trialCode = ""
    }
  }

  private func enable() async {
    defer { trialCode = "" }
    do {
      try await diagnostics.enable(code: trialCode.trimmingCharacters(in: .whitespacesAndNewlines))
      errorMessage = nil
    } catch DiagnosticsQueue.Failure.inactiveTrial {
      errorMessage = "The trial isn’t active. Check the time and code with support."
    } catch DiagnosticsQueue.Failure.revokedTrial {
      errorMessage = "This run has ended on this device. Ask support for a new code for the whole group."
    } catch DiagnosticsQueue.Failure.invalidTrialCode {
      errorMessage = "Enter the complete trial code."
    } catch {
      errorMessage = "Couldn’t turn on diagnostics. Try again."
    }
  }

  private func revoke() {
    do {
      try diagnostics.revoke()
      errorMessage = nil
    } catch {
      errorMessage = "Couldn’t finish clearing diagnostics."
    }
  }
}

private enum AccountSheetHitTarget {
  // Keep rendered controls above 44pt after the system sheet's scaling.
  static let minimum = DS.Size.minHitTarget + DS.Space.xs
}

/// Observes the radio independently of AppCoordinator's published state, so
/// turning Bluetooth off while Account is open refreshes its status promptly.
private struct AccountBluetoothRow: View {
  @ObservedObject var monitor: BluetoothMonitor
  let relayNote: String

  private var isOff: Bool {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-ui-test"),
      arguments.contains("-beid-account-bluetooth-off-fixture")
    {
      return true
    }
    #endif
    return monitor.isPoweredOff
  }

  var body: some View {
    Section {
      if isOff {
        Button {
          UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!)
        } label: {
          statusRow
        }
        .accessibilityLabel("Open Bluetooth Settings")
        .accessibilityIdentifier("account.bluetooth.status")
      } else {
        statusRow
      }
    } footer: {
      VStack(alignment: .leading, spacing: DS.Space.s) {
        if isOff {
          Text("Sensing is paused until Bluetooth is on. Tap to open Settings.")
        }
        // DECISIONS 2026-09-26 (#642 Q2 / #644): keep relay disclosure visible.
        Text(verbatim: relayNote)
      }
    }
  }

  private var statusRow: some View {
    HStack(spacing: DS.Space.s) {
      Text("Bluetooth")
      Spacer()
      Circle()
        .fill(isOff ? DS.Color.statusOff : DS.Color.statusOn)
        .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
        .accessibilityHidden(true)
      if isOff {
        Text("Off · Fix")
      } else {
        Text("Active")
          .foregroundStyle(DS.Color.textSecondary)
          .accessibilityIdentifier("account.bluetooth.status")
      }
    }
    .frame(minHeight: AccountSheetHitTarget.minimum)
  }
}

/// Sheet wrapper around `EventCodeEntryView` (in `.accountSheet` mode) for
/// the Account sheet's "Join event" action. Unlike `EventCodeEntryView`'s
/// onboarding usage, success here just dismisses the sheet — it does not
/// advance `coordinator.screen`. This nested task uses a system title and
/// Cancel in its toolbar.
private struct EventCodeEntrySheetView: View {
  @EnvironmentObject private var coordinator: AppCoordinator

  var body: some View {
    NavigationStack {
      EventCodeEntryView(mode: .accountSheet)
        .navigationTitle("Enter event code")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Cancel", role: .cancel) {
              // Direct property write, not through AccountSheetView's
              // custom cancelling `Binding` — cancel synchronously here too
              // (beid#258 P1-1 round-3 fix).
              coordinator.cancelPendingAccountSheetJoinAttempt()
              coordinator.eventCodeEntrySheetPresented = false
            }
          }
        }
    }
    .tint(DS.Color.actionPrimary)
  }
}

/// "Join event" row for `AccountSheetView`. `AppCoordinator` holds its
/// sensing coordinator as a plain `let` and does not re-publish changes to
/// its state. Observe it here so the row follows `canSelectEventToJoin`:
/// enabled while idle and disabled during a live session. STOP enables it
/// again even though `joinedEventCode` remains set.
private struct EventMembershipSections: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @ObservedObject var sensingCoordinator: SensingCoordinator

  var body: some View {
    Section {
      Button(joinEventLabel) {
        BeidDesign.haptic()
        coordinator.openEventCodeEntryFromAccountSheet()
      }
      .disabled(!sensingCoordinator.canSelectEventToJoin)
    }
  }

  private var joinEventLabel: String {
    String(
      localized: "account.joinEvent.label",
      defaultValue: "Join event",
      comment: "Menu row in the Account sheet that opens the manual event-code entry form. Distinct from that form's own submit button, which is also labeled \"Join event\" in English but is a separate translation unit and may need different wording in other languages."
    )
  }

}

#Preview {
  AccountSheetView().environmentObject(AppCoordinator())
}
