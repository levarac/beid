// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Shared explanation presented from Welcome, Home, Account, and sensing.
struct AboutSensingView: View {
  typealias SendingState = SensingCoordinator.ReportSendingState
  @EnvironmentObject private var coordinator: AppCoordinator

  static func shownState(_ actual: SendingState) -> SendingState {
    #if DEBUG
    let debugBuild = true
    #else
    let debugBuild = false
    #endif
    return resolveSendingState(
      actual: actual,
      arguments: ProcessInfo.processInfo.arguments,
      debugBuild: debugBuild
    )
  }

  /// Resolves the displayed state only; it never configures or starts the sender.
  static func resolveSendingState(
    actual: SendingState, arguments: [String], debugBuild: Bool
  ) -> SendingState {
    #if DEBUG
    guard debugBuild, arguments.contains("-beid-ui-test") else { return actual }
    let options = arguments.indices.filter { arguments[$0] == "-beid-about-sending" }
    guard options.count == 1, let index = options.first,
      arguments.indices.contains(index + 1) else { return actual }
    switch arguments[index + 1] {
    case "on": return .allowed
    case "not-allowed": return .notAllowed
    case "off": return .unavailable
    default: return actual
    }
    #else
    return actual
    #endif
  }

  var body: some View {
    ScrollView {
      BeidLargeTitleContent {
        VStack(alignment: .leading, spacing: 0) {
          // DESIGN.md §15, trust model: what cryptography guarantees, up front, in one sentence.
          Text("A signature lets a reader check whether a record was changed, but it doesn't prove who was there.")
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.top, DS.Space.l)
          SensingExplainerSectionLabel("HOW IT WORKS")
            .padding(.top, DS.Space.xl)
          SensingExplainerRule()

          SensingExplainerStep(
            number: "01",
            title: "sensing.explainer.chooseEvent.title",
            detail: "sensing.explainer.chooseEvent.detail"
          )
          SensingExplainerRule()
          SensingExplainerStep(
            number: "02",
            title: "IDs made for each event",
            detail: "Devices exchange IDs made for this event, not names or wallet addresses. One changes every five minutes; one stays the same for the whole event."
          )
          SensingExplainerRule()
          SensingExplainerStep(
            number: "03",
            title: "sensing.explainer.keepOpen.title",
            detail: "sensing.explainer.keepOpen.detail"
          )
          SensingExplainerRule()

          NavigationLink {
            WhatWeSendView()
          } label: {
            HStack {
              Text("What we send")
                .beidTextStyle(DS.Font.Library.title17)
              Spacer()
              Text(verbatim: "→")
                .beidTextStyle(DS.Font.Library.labelMono11)
                .accessibilityHidden(true)
            }
            .foregroundStyle(DS.Color.textPrimary)
            .frame(minHeight: DS.Space.xxl + DS.Space.m + DS.Space.xs)
            .contentShape(Rectangle())
          }
          .buttonStyle(.plain)
          .accessibilityIdentifier("aboutSensing.whatWeSend")
          SensingExplainerRule()

          SensingExplainerSectionLabel("SENDING STATUS")
            .padding(.top, DS.Space.xl)
          SensingExplainerRule()
          VStack(alignment: .leading, spacing: DS.Space.s) {
            Text("SENDING")
              .beidTextStyle(DS.Font.Library.labelMono10)
              .foregroundStyle(DS.Color.textSecondary)
            AboutSendingStatus(sensing: coordinator.sensingCoordinator)
              .beidTextStyle(DS.Font.Library.body13)
              .foregroundStyle(DS.Color.textPrimary)
              .fixedSize(horizontal: false, vertical: true)
            Text("aboutSensing.submission.detailsUnavailable")
              .beidTextStyle(DS.Font.Library.body13)
              .foregroundStyle(DS.Color.textSecondary)
              .fixedSize(horizontal: false, vertical: true)
          }
          .frame(maxWidth: .infinity, alignment: .leading)
          .padding(.vertical, DS.Space.m)
          .accessibilityElement(children: .combine)
          SensingExplainerRule()
        }
        .padding(.bottom, DS.Space.xxl)
      }
    }
    .accessibilityIdentifier("aboutSensing.scroll")
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .navigationBarTitleDisplayMode(.large)
    .toolbar(.visible, for: .navigationBar)
    .toolbarBackground(.hidden, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
    .navigationTitle("About sensing")
  }

  static func sendingStatus(_ state: SendingState) -> String {
    switch state {
    case .allowed: String(localized: "aboutSensing.submission.enabled", defaultValue: "Sending is on.")
    case .notAllowed: String(
      localized: "aboutSensing.submission.notAllowed",
      defaultValue: "Sending is off. You can turn it on in Account."
    )
    case .unavailable: String(localized: "dailySummary.submission.disabledForBuild")
    }
  }
}

private struct AboutSendingStatus: View {
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    Text(AboutSensingView.sendingStatus(AboutSensingView.shownState(sensing.reportSendingState)))
  }
}

/// Flat 2b frame 16. The final Figma line is a designer instruction and is
/// intentionally absent from the production screen.
struct WhatWeSendView: View {
  @EnvironmentObject private var coordinator: AppCoordinator

  static func savedObservationsDetail(_ state: AboutSensingView.SendingState) -> LocalizedStringKey {
    switch state {
    case .allowed: "Saved observations are sent to the event operator."
    case .notAllowed: "Sending is off. Saved observations stay on this device."
    case .unavailable: "Sending is off in this version. Records stay on this device."
    }
  }

  var body: some View {
    ScrollView {
      BeidLargeTitleContent {
        VStack(alignment: .leading, spacing: 0) {
          SensingExplainerSectionLabel("WHAT WE SEND")
            .padding(.top, DS.Space.l)
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "The event you joined",
            detail: "The event’s identifier, so the organizer knows which event this belongs to.",
            identifier: "whatWeSend.firstRow"
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "A fingerprint of the event’s details",
            detail: "A short value computed from the event’s signed details, so the record can be checked against the event you joined."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "A random record ID",
            detail: "A new random value for each record, so each record can be told apart."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "The time interval",
            detail: "The five-minute interval this record covers, and the time this device closed that interval. An interval usually closes within about 30 seconds after its five minutes end, or earlier when the session ends or beid goes to the background."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "The rotating IDs of the devices near you",
            detail: "Each device announces an ID that changes every five minutes. It is not a name, an account, or a device serial."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "Your own rotating ID for that interval",
            detail: "The same kind of ID, so the devices around you can be matched with this record."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "A commitment for this event",
            detail: "A one-way value made from keys on this device and a random value that beid does not keep or send. It does not include your wallet address."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "A signature from this device",
            detail: "A signature, and the public key that checks it, so a reader can tell whether the record has changed. The key stays the same within one event, so your records from that event can be linked to each other. Each event uses a different key."
          )
          SensingExplainerRule()

          SensingExplainerSectionLabel("WHAT WE DON’T SEND")
            .padding(.top, DS.Space.l + DS.Space.xs)
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "Your location",
            detail: "beid never reads GPS, and no position is recorded or sent."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "Your name, your account, or your wallet address",
            detail: "None of them are part of a record."
          )
          SensingExplainerRule()
          SavedObservationsRow(sensing: coordinator.sensingCoordinator)
          SensingExplainerRule()
        }
        .padding(.bottom, DS.Space.xxl)
      }
    }
    .accessibilityIdentifier("whatWeSend.scroll")
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .navigationBarTitleDisplayMode(.large)
    .toolbar(.visible, for: .navigationBar)
    .toolbarBackground(.hidden, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
    .navigationTitle("What we send")
  }
}

private struct SavedObservationsRow: View {
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    SensingExplainerDetail(
      title: "Anything you have not recorded",
      detail: WhatWeSendView.savedObservationsDetail(AboutSensingView.shownState(sensing.reportSendingState)),
      identifier: "whatWeSend.finalRow"
    )
  }
}

private struct SensingExplainerSectionLabel: View {
  let text: LocalizedStringKey

  init(_ text: LocalizedStringKey) {
    self.text = text
  }

  var body: some View {
    Text(text)
      .beidTextStyle(DS.Font.Library.labelMono10)
      .foregroundStyle(DS.Color.textSecondary)
      .fixedSize(horizontal: false, vertical: true)
      .padding(.bottom, DS.Space.s + DS.Space.xs)
      .accessibilityAddTraits(.isHeader)
  }
}

private struct SensingExplainerRule: View {
  var body: some View {
    DS.Color.strokeHairline
      .frame(height: DS.Size.hairline)
      .accessibilityHidden(true)
  }
}

private struct SensingExplainerStep: View {
  let number: String
  let title: LocalizedStringKey
  let detail: LocalizedStringKey

  var body: some View {
    HStack(alignment: .top, spacing: DS.Space.xl) {
      Text(verbatim: number)
        .beidTextStyle(DS.Font.Library.labelMono11)
        .foregroundStyle(DS.Color.textPrimary)
        .frame(width: DS.Space.m, alignment: .leading)
      VStack(alignment: .leading, spacing: DS.Space.xs) {
        Text(title)
          .beidTextStyle(DS.Font.Library.title15)
          .foregroundStyle(DS.Color.textPrimary)
        Text(detail)
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
      }
      .frame(maxWidth: .infinity, alignment: .leading)
    }
    .padding(.top, DS.Space.s + DS.Space.xs)
    .padding(.bottom, DS.Space.xs)
    .accessibilityElement(children: .combine)
  }
}

private struct SensingExplainerDetail: View {
  let title: LocalizedStringKey
  let detail: LocalizedStringKey
  let identifier: String?

  init(title: LocalizedStringKey, detail: LocalizedStringKey, identifier: String? = nil) {
    self.title = title
    self.detail = detail
    self.identifier = identifier
  }

  var body: some View {
    VStack(alignment: .leading, spacing: DS.Space.xs) {
      Text(title)
        .beidTextStyle(DS.Font.Library.title15)
        .foregroundStyle(DS.Color.textPrimary)
      Text(detail)
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .padding(.top, DS.Space.s + DS.Space.xs)
    .padding(.bottom, DS.Space.xs)
    .frame(minHeight: DS.Size.listRowMinHeight - DS.Space.m, alignment: .topLeading)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier(identifier ?? "")
  }
}

#Preview("About sensing") {
  NavigationStack { AboutSensingView() }.environmentObject(AppCoordinator())
}

#Preview("What we send") {
  NavigationStack { WhatWeSendView() }.environmentObject(AppCoordinator())
}
