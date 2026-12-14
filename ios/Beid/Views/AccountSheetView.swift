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
  @State private var activation: Task<Void, Never>?
  @State private var enableFailed = false

  var body: some View {
    Section {
      disclosure

      Toggle(isOn: Binding(
        get: { diagnostics.isOptedIn },
        set: setSharing
      )) {
        Text("Share diagnostics", comment: "Account switch for sending optional diagnostics to Levarac.")
      }
      .disabled(!diagnostics.canUpload && !diagnostics.isOptedIn)
      .accessibilityIdentifier("account.diagnostics.toggle")

      status
        .foregroundStyle(DS.Color.textSecondary)
        .accessibilityIdentifier("account.diagnostics.status")

      reason
        .foregroundStyle(DS.Color.textSecondary)
        .accessibilityIdentifier("account.diagnostics.stop-reason")
    }
  }

  private var disclosure: some View {
    Group {
      Text("Sharing is optional and starts off. Levarac compares reports from devices with sharing on to understand what those devices observed over Bluetooth.")
      Text("While sharing is on, beid periodically asks Levarac for a key, even when reports are paused. Everyone sharing in the same one-hour period gets the same key. Periods start on the hour in UTC. Levarac can use it to match temporary names to the Bluetooth IDs it receives. Levarac schedules the key for deletion 24 hours after the period ends. Cloudflare backups can restore it for up to 30 more days.")
        .accessibilityIdentifier("account.diagnostics.disclosure")
      Text("Beid sends a diagnostic ID, temporary names for its own Bluetooth IDs and when each is valid, and temporary names for nearby devices’ Bluetooth IDs, even if those devices have sharing off. It reports when you join or leave an event, when scanning or broadcasting starts or stops, and when you tap Stop. Reports include when nearby devices appear or disappear, signal strength, Bluetooth read results, and details about relays, recording and the radar.")
      Text("Beid also sends the device model, system version, app build and version of its code, how far the device clock is off and how certain that estimate is, whether the app is in use or in the background, and counts of missed events. Cloudflare handles your IP address when you connect.")
      Text("Sharing continues until you turn it off. Each hourly period uses new diagnostic IDs and temporary names. Unsent reports expire on this device when the period ends or 24 hours after their first recorded event, whichever comes first.")
      Text("Turning sharing off clears pending reports and your diagnostic ID from this device. If sharing was active in the current period, turning it back on takes effect in the next period. For each period you shared in, beid keeps a hash of the period ID on this device for at least a day. Beid checks for expired hashes to remove when it registers for a later period. A report already being sent may still arrive. Levarac schedules reports for deletion 90 days after receiving them.")
    }
    .foregroundStyle(DS.Color.textSecondary)
  }

  @ViewBuilder
  private var status: some View {
    if !diagnostics.isOptedIn {
      Text(String(
        localized: "account.diagnostics.off",
        defaultValue: "Off",
        comment: "Account status when diagnostics sharing is turned off."
      ))
    } else if diagnostics.isEnabled {
      Text("On, sharing", comment: "Account status when diagnostics sharing is active.")
    } else {
      Text("On, no reports right now", comment: "Account status when diagnostics sharing is on but temporarily paused.")
    }
  }

  @ViewBuilder
  private var reason: some View {
    if case .cleanup? = diagnostics.stopReason {
      Text("Some diagnostics couldn’t be removed from this device.")
    } else if diagnostics.isOptedIn && !diagnostics.isEnabled {
      pauseReason
    } else if !diagnostics.canUpload {
      Text("Diagnostics sharing is unavailable in this build.")
    } else if enableFailed {
      Text("Couldn’t turn on diagnostics. Try again.")
    }
  }

  @ViewBuilder
  private var pauseReason: some View {
    if let resumeTime = diagnostics.resumeTime {
      Text(String(
        localized: "account.diagnostics.resumeTime",
        defaultValue: "Sharing resumes at \(resumeTime.formatted(date: .omitted, time: .shortened)).",
        comment: "The local time when sharing can resume after turning it off and back on in the same period."
      ))
    } else {
      switch diagnostics.stopReason {
      case .authorization: Text("This app build can’t send diagnostics.")
      case .idle: Text("Levarac isn’t collecting diagnostics right now.")
      case .unknownTrial: Text("Levarac stopped accepting reports for this period.")
      case .expired: Text("This sharing period ended.")
      case .limit: Text("This sharing period is full.")
      case .unavailable: Text("Beid couldn’t reach Levarac or check its reply.")
      case .cleanup, nil:
        if diagnostics.isChecking {
          Text("Checking with Levarac.")
        } else {
          Text("Waiting to check with Levarac.")
        }
      }
    }
  }

  private func setSharing(_ isOn: Bool) {
    activation?.cancel()
    activation = nil
    enableFailed = false
    if isOn {
      // The switch records a persistent preference even if Account closes immediately.
      activation = Task {
        do {
          try Task.checkCancellation()
          try await diagnostics.enable()
        } catch is CancellationError {
          // A later switch action can cancel this request.
        } catch {
          if !Task.isCancelled { enableFailed = !diagnostics.isOptedIn }
        }
      }
    } else {
      // The controller publishes cleanup failures while leaving sharing off.
      try? diagnostics.revoke()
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
