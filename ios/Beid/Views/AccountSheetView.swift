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
/// sharing choices, privacy and support precede the organizer-only section.
struct AccountSheetView: View {
  private enum Destination: Hashable {
    case organizerTools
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
          NavigationLink("About sensing", value: Destination.aboutSensing)
            .accessibilityIdentifier("account.aboutSensing")
            .accessibilityLabel("About sensing")

          Link(.SharedTexts.accountPrivacyPolicyButton, destination: URL(string: "https://levarac.org/privacy")!)
            .accessibilityIdentifier("account.privacy-policy")
        }
        Section {
          ObservationSendingRow(sensing: coordinator.sensingCoordinator)
          if let diagnostics {
            DiagnosticsDisclosureLink(diagnostics: diagnostics)
          }
        }
        // beid#466: export a frozen snapshot only after the user's action.
        Section {
          Button(.SharedTexts.accountSupportShare) {
            supportShareItem = SupportShareItem(text: coordinator.supportDiagnostics.exportJson())
          }
          .accessibilityIdentifier("account.support.share")
        } footer: {
          Text(.SharedTexts.accountSupportDescription)
            .foregroundStyle(DS.Color.textSecondary)
        }
        Section {
          NavigationLink(organizerToolsLabel, value: Destination.organizerTools)
            .accessibilityLabel("Organizer tools")
        }
      }
      .listStyle(.insetGrouped)
      .toolbarBackground(.hidden, for: .navigationBar)
      .environment(\.defaultMinListRowHeight, AccountSheetHitTarget.minimum)
      .navigationTitle(.SharedTexts.accountTitle)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar(.visible, for: .navigationBar)
      .toolbar {
        if path.isEmpty {
          ToolbarItem(placement: .topBarLeading) {
            Button(role: .close, action: dismissAccount)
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
          .background(DS.Color.accountBackground)
      }
      .navigationDestination(for: Destination.self) { destination in
        switch destination {
        case .organizerTools:
          OrganizerToolsView(blocksSheetDismissal: $venueBroadcastBlocksDismissal)
            .beidScreenBackground(DS.Color.surfaceCanvas)
            .navigationTitle(organizerToolsLabel)
        case .aboutSensing:
          AboutSensingView()
        }
      }
    }
    .background(DS.Color.accountBackground)
    .presentationDetents([.large])
    .interactiveDismissDisabled(venueBroadcastBlocksDismissal)
    .sheet(item: $supportShareItem) { item in
      SupportShareSheet(item: item)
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

private struct ObservationSendingRow: View {
  @ObservedObject var sensing: SensingCoordinator
  @State private var showingNotice = false

  var body: some View {
    if sensing.canConfigureReportSending {
      Toggle("Send observations", isOn: Binding(
        get: { sensing.hasReportSendingPermission },
        set: { requested in
          if requested {
            showingNotice = true
          } else {
            sensing.withdrawSendingPermission()
          }
        }
      ))
      .accessibilityIdentifier("account.observations.toggle")
      .sheet(isPresented: $showingNotice) {
        FirstUploadNoticeView(joining: false) { allow in
          if allow { sensing.resolveSendingChoiceAtJoin(allow: true) }
          showingNotice = false
        }
      }
    }
  }
}

struct DiagnosticsDisclosureLink: View {
  @ObservedObject var diagnostics: DiagnosticsController

  var body: some View {
    if diagnostics.canUpload || diagnostics.isOptedIn {
      NavigationLink {
        List { ShareDiagnosticsSection(diagnostics: diagnostics) }
          .navigationTitle("Share diagnostics")
          .navigationBarTitleDisplayMode(.inline)
      } label: {
        HStack {
          Text("Share diagnostics")
          Spacer()
          if diagnostics.isOptedIn { Text("On") } else { Text("Off") }
        }
      }
      .accessibilityIdentifier("diagnostics.details")
    }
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
      Text("When you turn sharing on or reopen beid, it asks Levarac for the current UTC hour’s key. It checks again each hour while sharing is on and retries about every 30 seconds while beid is open and no period is available. Beid collects reports only after enrollment succeeds. Everyone sharing in the same UTC hour gets the same key. The diagnostics service uses it to compare temporary names across diagnostic reports. These names are based on rotating Bluetooth IDs, including for nearby devices whose owners have sharing off. The service does not connect diagnostic reports to signed event-observation records. Levarac schedules the key for deletion 24 hours after the hour ends. Cloudflare recovery copies may remain for up to 30 more days.")
        .accessibilityIdentifier("account.diagnostics.disclosure")
      Text("Reports include this hour’s diagnostic ID and temporary names for this device’s Bluetooth ID and nearby devices’ Bluetooth IDs. They include validity times only for this device’s names. Nearby devices are included even when their owners have sharing off. Beid reports when you join or leave an event, start or stop scanning or broadcasting, or tap Stop. It records nearby-device appearances and disappearances, signal strength, Bluetooth read results, and relay, recording and radar activity.")
      Text("Reports also include the device model, system version, app build and, when available, source version, device-clock offset and uncertainty, whether beid is in the foreground or background, and counts of missed events. While diagnostics are active, beid asks the observation operator for the time every few minutes, even outside events and sometimes during background Bluetooth activity. The observation operator receives your request IP address. Cloudflare uses it for rate limiting; it is not included in stored reports.")
      Text("Your sharing preference stays on until you turn it off, but beid collects reports only during an available hourly period. Each period uses new diagnostic IDs and temporary names. A diagnostic ID covers one UTC hour, not one event, so reports from different events in that hour can show that they came from the same device. Public observations from the same event may let others connect reports from different hours. Beid stops starting uploads for that period when it ends and clears unsent reports then if it is running, or when you next open it. It discards reports over 24 hours old when it checks the queue.")
      Text("Turning sharing off clears pending reports and your diagnostic ID from this device, but it does not delete reports Levarac has already received. A request already in flight may still arrive. If sharing was active in the current period, turning it back on takes effect in the next period. Beid keeps a hash of each period ID you shared on this device for at least a day and checks for expired hashes when it enrolls later; until removed, the hashes can show which hours you shared. Levarac schedules each report for deletion 90 days after first receipt; cleanup failures can delay deletion.")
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
      .foregroundStyle(DS.Color.textSecondary)
    }
  }

  private var statusRow: some View {
    HStack(spacing: DS.Space.s) {
      Text(.SharedTexts.accountBluetoothLabel)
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

#Preview {
  AccountSheetView().environmentObject(AppCoordinator())
}
