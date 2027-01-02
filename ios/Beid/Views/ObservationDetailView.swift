// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import SwiftUI

/// One observed ENIN row. A gap means that no observation was recorded in
/// intervening windows; it is never a measured zero.
struct ObservationDetailWindow: Identifiable, Equatable {
  let windowIndex: Int64
  let peerCount: Int
  let ordinal: Int
  let gapBefore: Int64

  var id: Int64 { windowIndex }
}

/// Screen 11 reads one finished Proof's immutable shared aggregate snapshot.
/// Device count is the number of distinct display IDs observed across that
/// session; per-window peer counts use the rotating window-scoped peer key.
struct ObservationDetailPresentation {
  let deviceCount: Int
  var deviceCountLabel: LocalizedStringResource { SensingMetric.devicesHeard(deviceCount).label }
  let windowCount: Int
  let windows: [ObservationDetailWindow]

  init?(aggregate: BeidSharedKit.aggregation.SessionAggregate?) {
    guard let aggregate else { return nil }
    deviceCount = Int(aggregate.deviceCount)
    windowCount = Int(aggregate.windowCount)

    var rows: [ObservationDetailWindow] = []
    var previousIndex: Int64?
    for position in 0..<windowCount {
      guard let row = aggregate.windowAt(index: Int32(position)) else { continue }
      let gap = previousIndex.map { max(0, row.windowIndex - $0 - 1) } ?? 0
      rows.append(ObservationDetailWindow(
        windowIndex: row.windowIndex,
        peerCount: Int(row.peerCount),
        ordinal: position + 1,
        gapBefore: gap
      ))
      previousIndex = row.windowIndex
    }
    windows = rows
  }

  /// Both immutable inputs belong to the same saved session. Their writers
  /// rank the same sorted distinct observed windows; count equality is only
  /// a consistency check, since stored Sigil text contains no ENIN list.
  func selectedSigilInput(
    storedInput: BeidSharedKit.sigil.SigilInput?,
    storedProofID: UUID,
    selectedProofID: UUID,
    throughWindowIndex: Int64
  ) -> BeidSharedKit.sigil.SigilInput? {
    guard storedProofID == selectedProofID, let storedInput,
          windowCount > 0, windows.count == windowCount,
          Int(storedInput.windowCount) == windowCount,
          zip(windows, windows.dropFirst()).allSatisfy({ $0.0.windowIndex < $0.1.windowIndex }),
          let rank = windows.firstIndex(where: { $0.windowIndex == throughWindowIndex })
    else { return nil }
    return BeidSharedKit.sigil.sigilInputPrefixOrNull(
      input: storedInput, observedWindowCount: Int32(rank + 1)
    )
  }
}

/// Flat 2b 11. A selected session, not the event-wide representative Proof.
/// The native NavigationStack supplies its back control and pop gesture.
struct ObservationDetailView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  let proof: Proof
  let sessionNumber: Int
  let aggregate: BeidSharedKit.aggregation.SessionAggregate?
  var initialWindowIndex: Int64? = nil
  var initialReportID: UUID? = nil
  var showsSessionRecordLink = false
  @State private var selectedWindowIndex: Int64? = nil

  private var selectedWindow: ObservationDetailWindow? {
    guard let presentation else { return nil }
    let index = selectedWindowIndex ?? initialWindowIndex ?? presentation.windows.last?.windowIndex
    return presentation.windows.first { $0.windowIndex == index }
  }

  private var presentation: ObservationDetailPresentation? {
    ObservationDetailPresentation(aggregate: aggregate)
  }

  var body: some View {
    let storedInput = coordinator.sensingCoordinator.sigilInput(forProofId: proof.id)
    let hasArtwork = storedInput != nil || coordinator.proofStore.firstRings(for: proof.id) != nil
    ScrollView {
      BeidAdaptiveContent {
        VStack(alignment: .leading, spacing: 0) {
          Text(proof.date.formatted(date: .omitted, time: .shortened))
            .beidTextStyle(DS.Font.Library.display46)
            .foregroundStyle(DS.Color.textPrimary)
            .accessibilityAddTraits(.isHeader)
            .modifier(OptionalAccessibilityValue(
              value: selectedWindow == nil && !hasArtwork ? Text(verbatim: RecordSigilSlot.noArtwork) : nil
            ))
            .accessibilityIdentifier("observation-detail.title")

          Text(verbatim: "\(sessionTitle) · \(proof.date.formatted(.dateTime.month(.abbreviated).day().year()))")
            .beidTextStyle(DS.Font.Library.labelMono10)
            .foregroundStyle(DS.Color.textSecondary)
            .padding(.top, DS.Space.s + DS.Space.xs)

          WindowSaveNotice(proofID: proof.id, proofStore: coordinator.proofStore)
          if let presentation {
            observedWindowsChart(presentation)
              .padding(.top, DS.Space.xl)
            if let selectedWindow {
              selectedWindowContent(selectedWindow, presentation: presentation, storedInput: storedInput, hasArtwork: hasArtwork)
                .padding(.top, DS.Space.l)
            }
            sensingData(presentation)
              .padding(.top, DS.Space.xxl)
            timeBands
              .padding(.top, DS.Space.l)
          } else {
            BeidEmptyState(
              "Measurements unavailable", titleIdentifier: "observation-detail.unavailable"
            )
            .padding(.top, DS.Space.xl)
          }

          SessionWindowReports(
            proof: proof, windowIndex: selectedWindow?.windowIndex,
            observedIndices: Set(presentation?.windows.map(\.windowIndex) ?? []),
            selectedReportID: initialReportID,
            submissionStore: coordinator.reportSubmissionStore, proofStore: coordinator.proofStore,
            linkStore: coordinator.reportProofLinkStore, sensing: coordinator.sensingCoordinator
          )
          .padding(.top, DS.Space.l)
          UnassignedEventReports(
            proof: proof, submissionStore: coordinator.reportSubmissionStore,
            proofStore: coordinator.proofStore, linkStore: coordinator.reportProofLinkStore,
            sensing: coordinator.sensingCoordinator
          )
          .padding(.top, DS.Space.l)
          if showsSessionRecordLink {
            NavigationLink { ItemDetailView(proof: proof) } label: {
              BeidTextControlLabel("View this session's record", glyph: .trailing("→", announcing: "View this session's record"))
            }
            .buttonStyle(.plain)
            .padding(.top, DS.Space.l)
          }
        }
        .padding(.horizontal, DS.Space.pageMargin)
        .padding(.top, DS.Space.s)
        .padding(.bottom, DS.Space.xl)
      }
    }
    .background(DS.Color.surfaceCanvas)
    .navigationTitle(proof.eventName)
    .navigationBarTitleDisplayMode(.inline)
    .accessibilityIdentifier("observation-detail")
  }

  private var sessionTitle: String {
    SessionDisplay.title(sessionNumber)
  }

  private func observedWindowsChart(_ presentation: ObservationDetailPresentation) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      Text("PEERS PER OBSERVED INTERVAL")
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)

      ScrollView(.horizontal, showsIndicators: false) {
        HStack(alignment: .bottom, spacing: DS.Size.observationChartBarGap) {
          ForEach(presentation.windows) { window in
            Button {
              selectedWindowIndex = window.windowIndex
            } label: {
              Rectangle()
                .fill(selectedWindow?.windowIndex == window.windowIndex ? DS.Color.textPrimary : DS.Color.textSecondary.opacity(0.75))
                .frame(width: DS.Size.observationChartBarWidth, height: barHeight(window.peerCount, in: presentation))
                .frame(height: DS.Size.observationChartHeight, alignment: .bottom)
                .frame(minWidth: DS.Size.minHitTarget)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(accessibilityLabel(for: window))
            .accessibilityAddTraits(selectedWindow?.windowIndex == window.windowIndex ? .isSelected : [])
          }
        }
        .frame(minHeight: DS.Size.observationChartHeight, alignment: .bottom)
      }
      .frame(maxWidth: DS.Size.observationChartWidth)
      .padding(.top, DS.Space.s)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("observation-detail.chart")
    }
  }

  private func selectedWindowContent(
    _ window: ObservationDetailWindow,
    presentation: ObservationDetailPresentation,
    storedInput: BeidSharedKit.sigil.SigilInput?,
    hasArtwork: Bool
  ) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.m) {
      Text(String(localized: "record.selectedWindow", defaultValue: "INTERVAL \(window.ordinal)"))
        .beidTextStyle(DS.Font.Library.labelMono10)
      if let input = presentation.selectedSigilInput(
        storedInput: storedInput,
        storedProofID: proof.id, selectedProofID: proof.id, throughWindowIndex: window.windowIndex
      ) {
        RecordSigilSlot(input: input, placement: .proofDetail, isDeviceRecord: true)
          .frame(maxWidth: .infinity)
      } else {
        let message = Text("Artwork is not available for this interval.")
        BeidEmptyState(text: hasArtwork
          ? message
          : message.accessibilityLabel(Text(verbatim: RecordSigilSlot.noArtwork)))
      }
      metricRow("DEVICES IN THIS INTERVAL", value: window.peerCount)
      unavailableRow("INTERVAL DURATION")
      unavailableRow("AVG SIGNAL")
    }
  }

  private var timeBands: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      Text("Time-band buildup").beidTextStyle(DS.Font.Library.labelMono10)
      if let aggregate {
        if aggregate.bandCount == 0 {
          BeidEmptyState("No time bands recorded for this session")
        }
        ForEach(0..<Int(aggregate.bandCount), id: \.self) { index in
          if let band = aggregate.bandAt(index: Int32(index)) {
            Text(String(
              localized: "participationSummary.bandBuildup.row",
              defaultValue: "Band \(Int(band.bandIndex)): \(Int(band.deviceCount)) devices sensed"
            ))
            .beidTextStyle(DS.Font.Library.body13)
          }
        }
      }
    }
  }

  private func unavailableRow(_ label: LocalizedStringKey) -> some View {
    let usesStack = dynamicTypeSize.isAccessibilitySize
    let layout = usesStack
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.xs))
      : AnyLayout(HStackLayout())
    return layout {
      Text(label).beidTextStyle(DS.Font.Library.labelMono10)
      if !usesStack { Spacer(minLength: DS.Space.s) }
      Text("NOT YET AVAILABLE").beidTextStyle(DS.Font.Library.labelMono10)
    }
    .foregroundStyle(DS.Color.textSecondary)
    .frame(minHeight: DS.Size.keyValueRowMinHeight)
  }

  private func barHeight(
    _ peerCount: Int,
    in presentation: ObservationDetailPresentation
  ) -> CGFloat {
    let maximum = max(1, presentation.windows.map(\.peerCount).max() ?? 0)
    return CGFloat(peerCount) / CGFloat(maximum) * DS.Size.observationChartMaxBarHeight
  }

  private func accessibilityLabel(for window: ObservationDetailWindow) -> String {
    if window.gapBefore > 0 {
      return String(
        localized: "observationDetail.chart.windowAfterGap",
        defaultValue: "Observed interval \(window.ordinal); peer count \(window.peerCount); preceding unobserved interval count \(window.gapBefore)",
        comment: "VoiceOver description for a chart bar after a gap in the saved ENIN window indices. The gap means no observation was recorded, not zero peers measured."
      )
    }
    return String(
      localized: "observationDetail.chart.window",
      defaultValue: "Observed interval \(window.ordinal); peer count \(window.peerCount)",
      comment: "VoiceOver description for one saved observation window. Peer count is distinct within this window, not an event-wide total or mutual confirmation."
    )
  }

  private func sensingData(_ presentation: ObservationDetailPresentation) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      Text("SENSING DATA")
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)
        .padding(.bottom, DS.Space.s + DS.Space.xs)
      metricRow(presentation.deviceCountLabel, value: presentation.deviceCount)
        .accessibilityIdentifier("observation-detail.peers")
      let hasLoss = coordinator.proofStore.proof(withId: proof.id)?.windowSaves?.hasIntervalLoss == true
      metricRow(hasLoss ? "OBSERVED INTERVALS" : "INTERVALS", value: presentation.windowCount)
        .accessibilityIdentifier("observation-detail.windows")
    }
  }

  private func metricRow(_ label: LocalizedStringResource, value: Int) -> some View {
    HStack {
      Text(label)
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)
      Spacer(minLength: DS.Space.s)
      Text(verbatim: String(value))
        .beidTextStyle(DS.Font.Library.title15)
        .foregroundStyle(DS.Color.textPrimary)
    }
    .frame(minHeight: DS.Size.keyValueRowMinHeight)
    .overlay(alignment: .top) {
      Rectangle()
        .fill(DS.Color.strokeHairline)
        .frame(height: DS.Size.hairline)
    }
  }
}

/// Event reports without an authoritative session link remain reachable from
/// screen 11. Never assign them to the session the user happens to open.
private struct UnassignedEventReports: View {
  let proof: Proof
  @ObservedObject var submissionStore: ReportSubmissionStore
  @ObservedObject var proofStore: ProofStore
  @ObservedObject var linkStore: ReportProofLinkStore
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    if let code = proof.eventCode,
       case .success(let records) = submissionStore.eventRecords(forEventCode: code) {
      let unassigned = records.enumerated().filter { _, record in
        ReportProofLinkPresentation.session(
          for: record, linkStore: linkStore, proofStore: proofStore,
          hasSelfProof: { sensing.selfProofRecord(forProofId: $0) != nil }
        ) == nil
      }
      if !unassigned.isEmpty {
        VStack(alignment: .leading, spacing: DS.Space.s) {
          Text("The session is unavailable for these event reports.")
            .beidTextStyle(DS.Font.Library.body13)
            .foregroundStyle(DS.Color.textSecondary)
          ForEach(unassigned, id: \.element.id) { index, record in
            EventReportRow(
              ordinal: index + 1, record: record,
              identifier: "observation-detail.unassigned-report.\(record.id.uuidString)",
              submissionStore: submissionStore, proofStore: proofStore, linkStore: linkStore, sensing: sensing
            )
          }
        }
      }
    }
  }
}

/// Unknown ENIN metadata stays in a report-only route, never a guessed bar.
private struct SessionWindowReports: View {
  let proof: Proof
  let windowIndex: Int64?
  let observedIndices: Set<Int64>
  let selectedReportID: UUID?
  @ObservedObject var submissionStore: ReportSubmissionStore
  @ObservedObject var proofStore: ProofStore
  @ObservedObject var linkStore: ReportProofLinkStore
  @ObservedObject var sensing: SensingCoordinator

  var body: some View {
    VStack(alignment: .leading, spacing: DS.Space.s) {
      switch ReportProofLinkPresentation.readReports(
        for: proof, submissionStore: submissionStore, linkStore: linkStore, proofStore: proofStore
      ) {
      case .failure:
        BeidEmptyState("Reports unavailable on this device")
      case .success(let reports):
        if let windowIndex {
          Text("REPORTS FOR SELECTED INTERVAL").beidTextStyle(DS.Font.Library.labelMono10)
          let selected = WindowReportSelection.reports(reports, at: windowIndex) {
            sensing.observedWindowIndex(forWindowID: $0)
          }
          if selected.isEmpty {
            BeidEmptyState("Report information is not available for this interval.")
          }
          ForEach(selected, id: \.record.id) { report in
            ReportEvidenceSection(record: report.record, ordinal: report.ordinal, selected: selectedReportID == report.record.id)
          }
        }
        let unknown = reports.filter {
          guard let index = sensing.observedWindowIndex(forWindowID: $0.record.id) else { return true }
          return !observedIndices.contains(index)
        }
        if !unknown.isEmpty {
          Text("OTHER STORED REPORTS").beidTextStyle(DS.Font.Library.labelMono10)
          Text("The observation interval is unavailable for these reports.").beidTextStyle(DS.Font.Library.body13)
          ForEach(unknown, id: \.record.id) { report in
            EventReportRow(
              ordinal: report.ordinal, record: report.record,
              identifier: "observation-detail.report.\(report.record.id.uuidString)",
              submissionStore: submissionStore, proofStore: proofStore, linkStore: linkStore, sensing: sensing
            )
          }
        }
      }
    }
  }
}
