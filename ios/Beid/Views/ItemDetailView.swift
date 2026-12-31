// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI

/// Frame 09's values and incomplete-record notice. Record existence and aggregate counts are
/// inputs so presentation never infers a signature from ProofSignatureState
/// or a connected wallet. The screenshot tour supplies only these display
/// values; it creates no durable signing or reporting artifact.
struct ProofDetailPresentation {
  let method: String
  let status: String
  let signature: String
  let withValue: String
  let incompleteReason: String?
  let isSealedOnDevice: Bool

  init(
    method: String,
    hasSelfProof: Bool,
    hasBinding _: Bool,
    deviceCount: Int?,
    windowCount: Int?,
    sessionCount: Int,
    selfProofDiscardedForKeyChange: Bool = false,
    hasWindowLoss: Bool = false
  ) {
    self.method = method == "Bluetooth Sensing"
      ? String(localized: "proofDetail.method.bluetooth", defaultValue: "Bluetooth sensing")
      : method
    isSealedOnDevice = hasSelfProof && !selfProofDiscardedForKeyChange
    incompleteReason = selfProofDiscardedForKeyChange
      ? String(
        localized: "proofDetail.incompleteReason",
        defaultValue: "This recording could not be signed because its signing key changed or could not be verified. The record is kept on this device.",
        comment: "Reason for an incomplete stored record after signing-key continuity failed. The record and its session/report evidence are retained."
      )
      : nil
    status = selfProofDiscardedForKeyChange
      ? String(localized: "proofDetail.status.incomplete", defaultValue: "Recording incomplete")
      : hasSelfProof
      ? String(localized: "Sealed")
      : String(
        localized: "proofDetail.status.recorded",
        defaultValue: "Recorded on device",
        comment: "Proof Detail status when a Proof is stored locally but no matching self-proof signature record exists. Do not imply sealing or third-party verification."
      )
    if selfProofDiscardedForKeyChange {
      signature = Self.signatureUnavailable
    } else if hasSelfProof {
      // A legacy binding's acknowledgement is not this recording's self-signature.
      signature = String(
        localized: "proofDetail.signature.selfSigned",
        defaultValue: "Self-signed on device",
        comment: "Record Detail signature value only when a matching on-device SelfProofRecord exists. This does not mean third-party verification."
      )
    } else {
      signature = Self.signatureUnavailable
    }
    if sessionCount > 1 {
      // A selected Proof is one session, never the entire event.
      withValue = String(
        localized: "proofDetail.with.multipleSessions",
        defaultValue: "See each session",
        comment: "Proof Detail WITH value for an event with multiple recording sessions. The participation summary below lists each session separately; never show one session's counts as event-wide."
      )
    } else if let deviceCount, let windowCount {
      let peers = String(
        localized: "proofDetail.with.peers",
        defaultValue: "^[\(deviceCount) devices](inflect: true)",
        comment: "Number of distinct nearby devices in this Proof's session aggregate; this does not imply mutual confirmation."
      )
      let windows = hasWindowLoss ? String(
        localized: "proofDetail.with.observedWindows",
        defaultValue: "^[\(windowCount) observed intervals](inflect: true)",
        comment: "Number of time windows with observations, including failed saves."
      ) : String(
        localized: "proofDetail.with.windows",
        defaultValue: "^[\(windowCount) intervals](inflect: true)",
        comment: "Number of observed time windows in this Proof's session aggregate."
      )
      withValue = String(
        localized: "proofDetail.with.counts",
        defaultValue: "\(peers) · \(windows)",
        comment: "Proof Detail WITH value for one session. Device count and observed window count come from this Proof's durable aggregate snapshot, not an event-wide sum."
      )
    } else {
      withValue = Self.unavailable
    }
  }

  private static var signatureUnavailable: String {
    String(
      localized: "proofDetail.signature.unavailable",
      defaultValue: "NOT AVAILABLE",
      comment: "Record Detail signature value when no matching on-device self-signature is available, including a discarded self-proof or a legacy binding alone. This does not imply a key change unless the record is flagged incomplete."
    )
  }

  private static var unavailable: String {
    String(
      localized: "proofDetail.value.unavailable",
      defaultValue: "Not yet available",
      comment: "Proof Detail value when no session aggregate snapshot exists. No missing count should appear as zero."
    )
  }
}

/// The same selected recording supplies both detail screens, including when
/// its summary could not be written. Keep each sentence a VoiceOver element.
struct WindowSaveNotice: View {
  let proofID: UUID
  @ObservedObject var proofStore: ProofStore

  static func messages(
    for saves: RecordingWindowSaves?, launch: UUID = RecordingWindowSaves.launchID
  ) -> [LocalizedStringResource] {
    guard let saves else { return [] }
    var lines: [LocalizedStringResource] = []
    let counts = saves.intervalCounts
    if counts.failed > 0 {
      lines.append(.SharedTexts.recordWindowsSaved(counts.saved))
      lines.append(.SharedTexts.recordWindowsNotSaved(counts.failed))
    }
    if saves.mayBeMissingEnd(in: launch) {
      lines.append("Up to five minutes may be missing from the end of this recording.")
    }
    return lines
  }

  var body: some View {
    let lines = Self.messages(for: proofStore.proof(withId: proofID)?.windowSaves)
    if !lines.isEmpty {
      VStack(alignment: .leading, spacing: DS.Space.xs) {
        ForEach(lines.indices, id: \.self) { index in
          Text(lines[index])
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
        }
      }
      .accessibilityElement(children: .contain)
      .padding(.vertical, DS.Space.m)
    }
  }
}

/// Use the same session as the link or detail. A different session of the
/// same event can have a picture even when this one has none.
struct SavedRecordArtwork: View {
  @ObservedObject var proofStore: ProofStore
  let proofID: UUID
  let input: BeidSharedKit.sigil.SigilInput?
  let placement: RecordSigilPlacement
  var rowSummary: String? = nil

  var accessibilitySummary: String? {
    if input == nil, proofStore.firstRings(for: proofID) != nil { return nil }
    return RecordSigilSlot.accessibilitySummary(input: input, placement: placement, isDeviceRecord: true)
  }

  var body: some View {
    if let picture = proofStore.firstRings(for: proofID) {
      let artwork = RecordCover(picture: picture, side: placement.size)
      if let rowSummary {
        artwork.accessibilityLabel(Text(verbatim: rowSummary))
      } else {
        // The parent button already describes this Record.
        artwork.accessibilityHidden(true)
      }
    } else {
      RecordSigilSlot(input: input, placement: placement, isDeviceRecord: true)
    }
  }
}

private struct RecordCover: View {
  let picture: FirstRingsPicture
  let side: CGFloat

  var body: some View {
    FirstRingsView(picture: picture)
      .frame(width: side, height: side)
      .contentShape(Rectangle())
  }
}

/// Only the history describes the full session. Its legend follows the same
/// layout as its disc, including the grouping of longer recordings.
private struct RecordDetailArtwork: View {
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @ObservedObject var proofStore: ProofStore
  let proof: Proof
  let summary: String
  let input: BeidSharedKit.sigil.SigilInput?

  var body: some View {
    if let picture = proofStore.firstRings(for: proof.id) {
      BeidAdaptiveContent {
        opening(picture)
          .frame(maxWidth: .infinity)
          .padding(.horizontal, DS.Space.pageMargin)
          .padding(.top, DS.Space.l)
      }
    } else {
      BeidAdaptiveContent {
        VStack(spacing: DS.Space.m) {
          RecordSigilSlot(input: input, placement: .proofDetail, isDeviceRecord: true)
          if let minutes = RecordSigilSlot.minutesPerRing(input: input, placement: .proofDetail) {
            legend(minutes).multilineTextAlignment(.center)
          }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, DS.Space.pageMargin)
        .padding(.top, DS.Space.l + DS.Space.xs)
      }
    }
  }

  private func opening(_ picture: FirstRingsPicture) -> some View {
    VStack(spacing: DS.Space.l) {
      VStack(spacing: DS.Space.m) {
        FirstMomentsCaption()
        FirstRingsView(picture: picture)
          .aspectRatio(1, contentMode: .fit)
          .frame(maxWidth: horizontalSizeClass == .regular ? DS.Size.radarField : DS.Size.liveSessionRadarField)
      }
      VStack(spacing: DS.Space.xs) {
        Text(verbatim: proof.eventName)
          .beidTextStyle(DS.Font.Library.title19)
          .foregroundStyle(DS.Color.textPrimary)
        Text(verbatim: summary)
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(DS.Color.textSecondary)
      }
      .multilineTextAlignment(.center)
      .fixedSize(horizontal: false, vertical: true)

      // Use the same small disc for History on both devices. Its legend must
      // describe the layout at the actual drawing size.
      if let minutes = RecordSigilSlot.minutesPerRing(input: input, placement: .recordsGrid) {
        history(minutes: minutes)
          .padding(.top, DS.Space.l)
          .overlay(alignment: .top) {
            Rectangle().fill(DS.Color.strokeHairline).frame(height: DS.Size.hairline)
          }
      }
    }
  }

  @ViewBuilder
  private func history(minutes: Int) -> some View {
    let title = Text("record.opening.history", comment: "The pattern for the five-minute intervals in this Record.")
      .beidTextStyle(DS.Font.Library.title17)
      .foregroundStyle(DS.Color.textPrimary)
      .accessibilityAddTraits(.isHeader)
    let disc = RecordSigilSlot(input: input, placement: .recordsGrid, isDeviceRecord: true)
    if dynamicTypeSize.isAccessibilitySize {
      VStack(alignment: .leading, spacing: DS.Space.m) {
        title
        disc
        legend(minutes)
      }
      .frame(maxWidth: .infinity, alignment: .leading)
    } else {
      HStack(spacing: DS.Space.m) {
        disc
        VStack(alignment: .leading, spacing: DS.Space.xs) {
          title
          legend(minutes)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
      }
    }
  }

  private func legend(_ minutes: Int) -> some View {
    Text(String(
      localized: "record.sigil.minutesPerRing",
      defaultValue: "Each ring covers \(minutes) minutes of sensing."
    ))
    .beidTextStyle(DS.Font.Library.body13)
    .foregroundStyle(DS.Color.textSecondary)
    .fixedSize(horizontal: false, vertical: true)
    .accessibilityIdentifier("record.sigil.minutes-per-ring")
  }
}

/// Flat 2b frame 09, backed by the selected Proof's own durable data.
/// The native NavigationStack owns the back button and interactive pop.
struct ItemDetailView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.onPersonUsesRecord) private var onPersonUsesRecord
  let proof: Proof
  var presentationOverride: ProofDetailPresentation? = nil

  /// Event Detail can open any selected session's Proof; Daily Summary can
  /// also pass one directly. Grouping informs the WITH value and summary route.
  private var groupSessions: [Proof] {
    EventGrouping.sessions(for: proof, in: coordinator.proofStore.proofs)
  }

  private var presentation: ProofDetailPresentation {
    if let presentationOverride { return presentationOverride }
    let sensing = coordinator.sensingCoordinator
    let aggregate = sensing.sessionAggregateSnapshot(forProofId: proof.id)
    return ProofDetailPresentation(
      method: proof.method,
      hasSelfProof: sensing.selfProofRecord(forProofId: proof.id) != nil,
      hasBinding: sensing.bindingRecord(forProofId: proof.id) != nil,
      deviceCount: aggregate.map { Int($0.deviceCount) },
      windowCount: aggregate.map { Int($0.windowCount) },
      sessionCount: groupSessions.count,
      selfProofDiscardedForKeyChange: coordinator.proofStore.proof(withId: proof.id)?.selfProofDiscardedForKeyChange
        ?? proof.selfProofDiscardedForKeyChange,
      hasWindowLoss: coordinator.proofStore.proof(withId: proof.id)?.windowSaves?.hasIntervalLoss == true
    )
  }

  var body: some View {
    let presentation = presentation
    let sigilInput = coordinator.sensingCoordinator.sigilInput(forProofId: proof.id)
    ScrollView {
      VStack(spacing: 0) {
        RecordDetailArtwork(
          proofStore: coordinator.proofStore, proof: proof, summary: presentation.withValue, input: sigilInput
        )
        BeidAdaptiveContent {
          VStack(alignment: .leading, spacing: 0) {
            if let reason = presentation.incompleteReason, coordinator.proofStore.hasPersistedProof(withId: proof.id) {
              VStack(alignment: .leading, spacing: DS.Space.s) {
                Text(verbatim: presentation.status)
                  .beidTextStyle(DS.Font.Library.title15)
                  .accessibilityAddTraits(.isHeader)
                  .accessibilityIdentifier("record.incomplete.title")
                Text(verbatim: reason)
                  .beidTextStyle(DS.Font.Library.body13)
                  .fixedSize(horizontal: false, vertical: true)
                  .accessibilityIdentifier("record.incomplete.reason")
              }
              .foregroundStyle(DS.Color.textPrimary)
              .padding(.vertical, DS.Space.m)
            }

            VStack(spacing: 0) {
              DisclosureGroup {
                Text(verbatim: proof.eventName)
                  .beidTextStyle(DS.Font.Library.body15)
                  .foregroundStyle(DS.Color.textPrimary)
                  .fixedSize(horizontal: false, vertical: true)
                  .frame(maxWidth: .infinity, alignment: .leading)
                  .padding(.top, DS.Space.s)
              } label: {
                Text("Event name")
                  .beidTextStyle(DS.Font.Library.title15)
                  .foregroundStyle(DS.Color.textPrimary)
              }
              .accessibilityIdentifier("record.event-name.disclosure")
              .tint(DS.Color.textPrimary)
              .padding(.vertical, DS.Space.m)
              keyValueRow(
                String(localized: "RECORD ID"),
                value: RecordIDDisplay.abbreviated(proof.id),
                valueStyle: DS.Font.Library.labelMono13Value,
                accessibilityValue: String(
                  localized: "proofDetail.recordID.accessibility",
                  defaultValue: "Record ID \(proof.id.uuidString)",
                  comment: "VoiceOver reads the complete Proof UUID even though the visible record ID is abbreviated."
                )
              )
              keyValueRow(String(localized: "DATE"), value: proof.date.formatted(date: .abbreviated, time: .omitted))
              keyValueRow(String(localized: "METHOD"), value: presentation.method)
              keyValueRow(String(localized: "SIGNATURE"), value: presentation.signature)
              keyValueRow(String(localized: "WITH"), value: presentation.withValue)
              WindowSaveNotice(proofID: proof.id, proofStore: coordinator.proofStore)
              NavigationLink { WhatWeSendView().onAppear(perform: onPersonUsesRecord) } label: {
                BeidTextControlLabel("What we send", glyph: .trailing("→", announcing: "What we send"))
              }
              .buttonStyle(.plain)
              .accessibilityIdentifier("record.detail.what-we-send")
              .padding(.vertical, DS.Space.m)
            }
            .padding(.top, DS.Space.l)

            LinkedReportsSection(
              heading: String(
                localized: "proofDetail.fromReports",
                defaultValue: "FROM REPORTS",
                comment: "Section listing the stored reports whose observation window was closed in this Proof's recording session. No count is shown."
              ),
              identifierPrefix: "proof-detail.report",
              proof: proof,
              submissionStore: coordinator.reportSubmissionStore,
              proofStore: coordinator.proofStore,
              linkStore: coordinator.reportProofLinkStore,
              sensing: coordinator.sensingCoordinator
            )

            #if DEBUG
            if coordinator.isStoppedReport899UITestFixture {
              Button("Stop report fixture") {
                coordinator.stopReport899FixtureForUITesting()
              }
              .accessibilityIdentifier("stopped-report.fixture.stop")
            }
            #endif

            RecordEvidenceLadder(
              proof: proof, hasSelfProof: presentation.isSealedOnDevice,
              sensing: coordinator.sensingCoordinator,
              submissionStore: coordinator.reportSubmissionStore,
              proofStore: coordinator.proofStore, linkStore: coordinator.reportProofLinkStore
            )
            .padding(.top, DS.Space.m)

            RecordSessionRoutes(
              proof: proof,
              proofStore: coordinator.proofStore,
              submissionStore: coordinator.reportSubmissionStore,
              linkStore: coordinator.reportProofLinkStore,
              sensing: coordinator.sensingCoordinator
            )
              .padding(.top, DS.Space.l)
              .padding(.bottom, DS.Space.l)
          }
          .padding(.horizontal, DS.Space.pageMargin)
        }
      }
    }
    .accessibilityIdentifier("proof.detail.content")
    .beidScreenBackground(DS.Color.surfaceCanvas)
    .navigationTitle(Text(verbatim: proof.eventName))
    .navigationBarTitleDisplayMode(.inline)
  }

  private func keyValueRow(
    _ label: String,
    value: String,
    valueStyle: DS.Font.Style = DS.Font.Library.title15,
    accessibilityValue: String? = nil
  ) -> some View {
    let usesStack = dynamicTypeSize.isAccessibilitySize
    let layout = usesStack
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.xs))
      : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: DS.Space.m))
    return layout {
      Text(verbatim: label)
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
      if !usesStack { Spacer(minLength: DS.Space.s) }
      Text(verbatim: value)
        .beidTextStyle(valueStyle)
        .foregroundStyle(DS.Color.textPrimary)
        .multilineTextAlignment(usesStack ? .leading : .trailing)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityLabel(accessibilityValue ?? value)
    }
    .frame(maxWidth: .infinity, minHeight: DS.Size.keyValueRowMinHeight, alignment: .leading)
    .padding(.vertical, usesStack ? DS.Space.xs : 0)
    .overlay(alignment: .top) {
      Rectangle()
        .fill(DS.Color.strokeHairline)
        .frame(height: DS.Size.hairline)
    }
  }

}

/// Each row stays scoped to one stored session. Observing the report stores
/// lets a stop completed elsewhere update only the session that owns its link.
private struct RecordSessionRoutes: View {
  @Environment(\.onPersonUsesRecord) private var onPersonUsesRecord
  let proof: Proof
  @ObservedObject var proofStore: ProofStore
  @ObservedObject var submissionStore: ReportSubmissionStore
  @ObservedObject var linkStore: ReportProofLinkStore
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      Text("SESSIONS").beidTextStyle(DS.Font.Library.labelMono10).foregroundStyle(DS.Color.textSecondary)
      ForEach(Array(EventGrouping.orderedSessions(for: proof, in: proofStore.proofs).enumerated()), id: \.element.id) { index, session in
        let marker = sessionMarker(for: session)
        let date = session.date.formatted(date: .abbreviated, time: .shortened)
        NavigationLink {
          ObservationDetailView(
            proof: session, sessionNumber: index + 1,
            aggregate: sensing.sessionAggregateSnapshot(forProofId: session.id),
            showsSessionRecordLink: session.id != proof.id
          )
          .onAppear(perform: onPersonUsesRecord)
        } label: {
          VStack(alignment: .leading, spacing: DS.Space.xs) {
            Text(verbatim: date).beidTextStyle(DS.Font.Library.title15)
            if let marker {
              Text(verbatim: marker)
                .beidTextStyle(DS.Font.Library.labelMono10Tight)
                .foregroundStyle(DS.Color.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            }
          }
          .frame(maxWidth: .infinity, minHeight: DS.Size.sessionRowMinHeight, alignment: .leading)
        }
        .accessibilityLabel(Text(verbatim: [SessionDisplay.title(index + 1), date, marker].compactMap { $0 }.joined(separator: ", ")))
        .accessibilityIdentifier("record.session.\(session.id.uuidString)")
      }
    }
  }

  private func sessionMarker(for session: Proof) -> String? {
    guard proofStore.hasPersistedProof(withId: session.id) else { return String(localized: "Not saved") }
    guard let reports = RecordReports(
      for: session, submissionStore: submissionStore, linkStore: linkStore, proofStore: proofStore
    ) else { return nil }
    return RecordReports.marker(for: [reports])
  }
}

/// A window can have a session link before it has a signed report. Keep
/// these windows separate so they never change report ordinals or totals.
struct RecordReports {
  let reports: [LinkedReport]
  private let unsentEnins: Set<Int>?
  var unsentWindowCount: Int? { unsentEnins?.count }
  let finalWindowCount: Int

  @MainActor
  init?(
    for proof: Proof, submissionStore: ReportSubmissionStore,
    linkStore: ReportProofLinkStore, proofStore: ProofStore
  ) {
    guard case .success(let linked) = ReportProofLinkPresentation.readReports(
      for: proof, submissionStore: submissionStore, linkStore: linkStore, proofStore: proofStore
    ), case .success(let windowIds) = linkStore.windowIds(forProofId: proof.id) else { return nil }
    reports = linked
    // Signed reports remain readable even when the number of pending intervals is unknown.
    guard submissionStore.hasReadablePendingCaptures else {
      unsentEnins = nil
      finalWindowCount = 0
      return
    }
    let pending = submissionStore.pendingCaptures.filter { capture in
      windowIds.contains(capture.id) &&
        EventGrouping.sameEvent(proof.eventCode, capture.eventCode) &&
        submissionStore.record(id: capture.id) == nil
    }
    // A background checkpoint can split one interval into several captures.
    let unsent = Set(pending.filter { $0.definitionUnavailableCode != nil }.map(\.enin))
    let retryable = pending.filter { $0.definitionIsFinal != true }.map(\.enin)
    unsentEnins = unsent
    finalWindowCount = unsent.subtracting(retryable).count
  }

  static func marker(for sessions: [Self]) -> String? {
    let stopped = RecordSendingLadderPresentation.stoppedReportMarker(
      records: sessions.flatMap(\.reports).map(\.record)
    )
    let intervals = sessions.compactMap(\.unsentEnins)
    guard intervals.count == sessions.count else { return stopped }
    let count = Set(intervals.joined()).count
    let markers = [stopped, unsentWindowMarker(count)].compactMap { $0 }
    return markers.isEmpty ? nil : markers.joined(separator: "\n")
  }

  static func unsentWindowMarker(_ count: Int) -> String? {
    guard count > 0 else { return nil }
    return String(
      localized: "record.unsentWindows.marker",
      defaultValue: "\(count) intervals not sent",
      comment: "Record list and receipt status for windows that closed outside the event's time."
    )
  }
}

/// Every network stage belongs to this selected session and exact report UUID.
/// A request starting is not delivery evidence. Until a durable receipt exists,
/// the send and acceptance rungs stay pending; partial sessions stay partial.
struct RecordSendingLadderPresentation {
  struct Rung: Identifiable {
    let number: Int
    let title: String
    let reached: Bool
    var id: Int { number }
  }

  let rungs: [Rung]
  /// Nil while the record is only in memory: it is not kept on this device yet.
  let localStatus: String?
  let deliveryStatus: String?
  let additionalDeliveryStatuses: [String]
  let showsDeliveryPlaceholder: Bool
  let receiptPlaceholder: String

  static var noReceiptStatus: String { String(localized: "No receipt yet") }

  /// Counts distinct terminal report IDs; nil means the report links or
  /// submission status could not be read, not that no report stopped.
  static func stoppedReportCount(records: [ReportSubmissionRecord]?) -> Int? {
    guard let records else { return nil }
    return Set(records.filter(\.isTerminal).map(\.id)).count
  }

  static func stoppedReportMarker(records: [ReportSubmissionRecord]?) -> String? {
    guard let count = stoppedReportCount(records: records), count > 0 else { return nil }
    let format = String(
      localized: "record.stoppedReports.marker",
      defaultValue: "Submission stopped for %#@reports@",
      comment: "Record tile or grouped row marker for the number of reports whose local submission has stopped terminally."
    )
    return String.localizedStringWithFormat(format, count)
  }

  private static func stoppedReportDetail(
    count: Int, total: Int
  ) -> String {
    let format = String(
      localized: "record.stoppedReports.detail",
      defaultValue: "Submission stopped for %#@total@. Your Record is kept on this device. This app can't resend stopped reports.",
      comment: "Record delivery status. The total report count controls singular or plural wording. This app cannot resend terminally stopped reports. This is local state, not an operator verdict."
    )
    return String.localizedStringWithFormat(format, count, total)
  }

  init(
    hasSelfProof: Bool, records: [ReportSubmissionRecord]?, isStored: Bool = true,
    unsentWindowCount: Int? = 0, finalWindowCount: Int = 0,
    signingDidNotComplete: Bool = false, hasSendingPermission: Bool = true
  ) {
    if !isStored {
      localStatus = nil
    } else if signingDidNotComplete {
      localStatus = String(localized: "Kept on this device. Signing didn't complete.")
    } else if hasSelfProof {
      localStatus = String(localized: "Signed and kept on this device")
    } else {
      localStatus = String(localized: "Kept on this device, not signed")
    }
    showsDeliveryPlaceholder = records?.isEmpty == true && unsentWindowCount == 0
    receiptPlaceholder = unsentWindowCount.flatMap(RecordReports.unsentWindowMarker) ?? Self.noReceiptStatus
    let records = records ?? []
    let received = records.filter { !$0.isTerminal && $0.submissionState == .accepted && $0.isReceiptStored }
    let allReceived = unsentWindowCount == 0 && !records.isEmpty && received.count == records.count
    let deliveryTitle: String
    if allReceived, let origin = received.first.flatMap({ submissionOperatorOrigin($0.endpoint) }),
       received.allSatisfy({ submissionOperatorOrigin($0.endpoint) == origin }) {
      deliveryTitle = String(
        localized: "record.deliveredToOperator",
        defaultValue: "DELIVERED TO \(origin)",
        comment: "Record delivery stage heading. The placeholder is the operator's URL origin."
      )
    } else {
      deliveryTitle = String(localized: "DELIVERY TO EVENT OPERATOR")
    }
    var statuses: [String] = []
    if !hasSendingPermission && records.contains(where: \.isPendingSubmission) {
      statuses.append(String(localized: "Waiting for permission to send"))
    }
    if let stoppedCount = Self.stoppedReportCount(records: records), stoppedCount > 0 {
      statuses.append(Self.stoppedReportDetail(count: stoppedCount, total: Set(records.map(\.id)).count))
    }
    if finalWindowCount > 0 {
      statuses.append(String(
        localized: "record.unsentWindows.detail",
        defaultValue: "\(finalWindowCount) intervals can't be sent, because they ended outside the event's time. They are kept on this device.",
        comment: "Delivery message for saved observation windows that closed outside the event's time."
      ))
    }
    if let unsentWindowCount, unsentWindowCount > finalWindowCount {
      let waitingCount = unsentWindowCount - finalWindowCount
      statuses.append(String(
        localized: "record.unsentWindows.waiting",
        defaultValue: "\(waitingCount) intervals are waiting for the event definition.",
        comment: "Delivery status for intervals that may still be sent once the event definition is available."
      ))
    }
    deliveryStatus = statuses.first
    additionalDeliveryStatuses = Array(statuses.dropFirst())
    rungs = [
      Rung(number: 1, title: isStored ? String(localized: "ON THIS DEVICE") : String(localized: "Not saved"), reached: isStored),
      Rung(number: 2, title: deliveryTitle, reached: allReceived),
      Rung(number: 3, title: String(localized: "OPERATOR RECEIPT"), reached: allReceived),
      Rung(number: 4, title: String(localized: "THIRD-PARTY RESULT"), reached: false)
    ]
  }
}

private struct RecordEvidenceLadder: View {
  let proof: Proof
  let hasSelfProof: Bool
  @ObservedObject var sensing: SensingCoordinator
  @ObservedObject var submissionStore: ReportSubmissionStore
  @ObservedObject var proofStore: ProofStore
  @ObservedObject var linkStore: ReportProofLinkStore

  var body: some View {
    let session = RecordReports(
      for: proof, submissionStore: submissionStore, linkStore: linkStore, proofStore: proofStore
    )
    let reports: [LinkedReport]? = session.flatMap { session in
      session.reports.isEmpty && session.unsentWindowCount == nil ? nil : session.reports
    }
    let presentation = RecordSendingLadderPresentation(
      hasSelfProof: hasSelfProof,
      records: reports?.map(\.record),
      isStored: proofStore.hasPersistedProof(withId: proof.id),
      unsentWindowCount: session?.unsentWindowCount,
      finalWindowCount: session?.finalWindowCount ?? 0,
      signingDidNotComplete: proofStore.proof(withId: proof.id)?.selfProofDiscardedForKeyChange
        ?? proof.selfProofDiscardedForKeyChange,
      hasSendingPermission: sensing.hasReportSendingPermission
    )
    VStack(alignment: .leading, spacing: DS.Space.m) {
      let ordinal = EventGrouping.sessionOrdinal(of: proof, in: proofStore.proofs) ?? 1
      Text(String(localized: "record.selectedSession", defaultValue: "SELECTED SESSION \(ordinal)"))
        .beidTextStyle(DS.Font.Library.labelMono10)
      ForEach(presentation.rungs) { rung in
        HStack(alignment: .top, spacing: DS.Space.m) {
          Text(verbatim: String(format: "%02d", rung.number))
            .beidTextStyle(DS.Font.Library.labelMono13Value)
            .foregroundStyle(rung.reached ? DS.Color.textPrimary : DS.Color.textSecondary)
            .accessibilityHidden(true)
          VStack(alignment: .leading, spacing: DS.Space.s) {
            Text(verbatim: rung.title)
              .beidTextStyle(DS.Font.Library.labelMono10)
              .accessibilityIdentifier("record.ladder.\(rung.number).title")
            if rung.number == 2, let status = presentation.deliveryStatus {
              Text(verbatim: status).beidTextStyle(DS.Font.Library.body13)
            }
            if rung.number == 2 {
              ForEach(Array(presentation.additionalDeliveryStatuses.enumerated()), id: \.offset) { _, status in
                Text(verbatim: status).beidTextStyle(DS.Font.Library.body13)
              }
            }
            rungDetails(rung.number, presentation: presentation, reports: reports)
          }
          .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.top, DS.Space.m)
        .overlay(alignment: .top) {
          Rectangle().fill(DS.Color.strokeHairline).frame(height: DS.Size.hairline)
        }
        .accessibilityIdentifier("record.ladder.\(rung.number)")
      }
      if let code = proof.eventCode {
        Text("EVENT DATA").beidTextStyle(DS.Font.Library.labelMono10)
        evidence("JOIN ACTION", value: String(localized: "Joined"))
        evidence(
          "EVENT INTERVALS ON THIS DEVICE",
          value: sensing.availableRecordedWindowCount(forEventCode: code).map { String($0) } ?? String(localized: "NOT YET AVAILABLE")
        )
        evidence(
          LocalizedStringKey(ReportDetailPresentation.excludedWindowLabel),
          value: sensing.excludedWindowCount(forEventCode: code).map { String($0) } ?? String(localized: "NOT YET AVAILABLE")
        )
      }
    }
    .foregroundStyle(DS.Color.textPrimary)
  }

  @ViewBuilder private func rungDetails(_ number: Int, presentation: RecordSendingLadderPresentation, reports: [LinkedReport]?) -> some View {
    if number == 1 {
      if let localStatus = presentation.localStatus {
        Text(verbatim: localStatus).beidTextStyle(DS.Font.Library.body13)
      }
    } else if number == 4 {
      BeidEmptyState("NOT YET AVAILABLE")
    } else if let reports, !reports.isEmpty {
      ForEach(reports, id: \.record.id) { report in
        let record = report.record
        let received = !record.isTerminal && record.submissionState == .accepted && record.isReceiptStored
        VStack(alignment: .leading, spacing: DS.Space.s) {
          Text(String(localized: "eventDetail.report.title", defaultValue: "Report #\(report.ordinal)"))
            .beidTextStyle(DS.Font.Library.title15)
          if number == 2 {
            evidence(
              received ? "SENT TO" : "DESTINATION",
              value: submissionOperatorOrigin(record.endpoint) ?? String(localized: "NOT YET AVAILABLE")
            )
            evidence("DELIVERY", value: ReportDetailPresentation(record: record).delivery)
            evidence("DELIVERY TIME", value: ReportDetailPresentation.deliveryTime(for: record))
            .accessibilityElement(children: .combine)
          } else if received, let receipt = record.acceptanceReceiptHex {
            evidence("ACCEPTANCE RECEIPT", value: receipt)
            evidence("RECEIPT TIME", value: String(localized: "NOT YET AVAILABLE"))
          } else {
            let status = record.isTerminal
              ? ReportDetailPresentation(record: record).receipt
              : RecordSendingLadderPresentation.noReceiptStatus
            Text(verbatim: status)
              .beidTextStyle(DS.Font.Library.body13)
          }
        }
        .accessibilityIdentifier("record.ladder.\(number).report.\(record.id.uuidString)")
      }
    } else if number == 3, reports != nil {
      BeidEmptyState(text: Text(verbatim: presentation.receiptPlaceholder))
    } else if reports == nil || presentation.showsDeliveryPlaceholder {
      BeidEmptyState(
        "NOT YET AVAILABLE",
        description: reports == nil ? "REPORT STATUS UNAVAILABLE" : nil
      )
    }
  }

  private func evidence(_ title: LocalizedStringKey, value: String) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.xs) {
      Text(title).beidTextStyle(DS.Font.Library.labelMono10).foregroundStyle(DS.Color.textSecondary)
      Text(verbatim: value).beidTextStyle(DS.Font.Library.body13)
        .fixedSize(horizontal: false, vertical: true)
    }
  }
}
