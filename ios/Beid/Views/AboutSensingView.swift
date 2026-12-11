// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

/// Shared explanation presented from Welcome, Home, Account, and sensing.
struct AboutSensingView: View {
  private let submissionEnabled: Bool

  init(submissionEnabled: Bool? = nil) {
    #if DEBUG
    let debugBuild = true
    #else
    let debugBuild = false
    #endif
    self.submissionEnabled = Self.submissionCapability(
      explicit: submissionEnabled,
      actual: ReportSubmissionRuntime.isSubmissionEnabled(),
      arguments: ProcessInfo.processInfo.arguments,
      debugBuild: debugBuild
    )
  }

  /// Resolves display capability only; it never configures or starts the sender.
  static func submissionCapability(
    explicit: Bool?, actual: Bool, arguments: [String], debugBuild: Bool
  ) -> Bool {
    if let explicit { return explicit }
    #if DEBUG
    guard debugBuild, arguments.contains("-beid-ui-test") else { return actual }
    let options = arguments.indices.filter { arguments[$0] == "-beid-about-sending" }
    guard options.count == 1, let index = options.first,
      arguments.indices.contains(index + 1) else { return actual }
    switch arguments[index + 1] {
    case "on": return true
    case "off": return false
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
          SensingExplainerSectionLabel("HOW IT WORKS")
            .padding(.top, DS.Space.l)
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
            Text(sendingStatus)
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

  private var sendingStatus: String {
    if submissionEnabled {
      return String(localized: "aboutSensing.submission.enabled", defaultValue: "Sending is on.")
    }
    return String(localized: "dailySummary.submission.disabledForBuild")
  }
}

/// Flat 2b frame 16. The final Figma line is a designer instruction and is
/// intentionally absent from the production screen.
struct WhatWeSendView: View {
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
            title: "The time window",
            detail: "The five-minute window this record covers, and the time this device closed that window. The last window closes when the session ends or beid goes to the background."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "The rotating IDs of the devices near you",
            detail: "Each device announces an ID that changes every five minutes. It is not a name, an account, or a device serial."
          )
          SensingExplainerRule()
          SensingExplainerDetail(
            title: "Your own rotating ID for that window",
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
          if ReportSubmissionRuntime.isSubmissionEnabled() {
            SensingExplainerDetail(
              title: "Anything you have not recorded",
              detail: "Saved observations are sent to the event operator.",
              identifier: "whatWeSend.finalRow"
            )
          } else {
            SensingExplainerDetail(
              title: "Anything you have not recorded",
              detail: "Sending is off in this version. Records stay on this device.",
              identifier: "whatWeSend.finalRow"
            )
          }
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
  NavigationStack { AboutSensingView() }
}

#Preview("What we send") {
  NavigationStack { WhatWeSendView() }
}
