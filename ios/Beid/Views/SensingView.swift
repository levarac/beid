// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import SwiftUI

/// Display-only projection of one shared nearby candidate.
///
/// `eventIdHex` is deliberately optional and appears only when the shared
/// eligibility decision says the candidate is currently joinable. The action
/// still carries only `eventCodeHashHex`; neither this ID nor either display
/// validity value is authority for a join.
struct NearbyEventCard: Identifiable, Equatable {
  let beaconDisplayName: String?
  let eventIdHex: String?
  let displayValidFromEpochSeconds: Int64?
  let displayValidUntilEpochSeconds: Int64?
  let eventCodeHashHex: String
  let hasDisplayNameConflict: Bool

  init(
    beaconDisplayName: String?,
    eventIdHex: String?,
    displayValidFromEpochSeconds: Int64?,
    displayValidUntilEpochSeconds: Int64?,
    eventCodeHashHex: String,
    hasDisplayNameConflict: Bool = false
  ) {
    self.beaconDisplayName = beaconDisplayName
    self.eventIdHex = eventIdHex
    self.displayValidFromEpochSeconds = displayValidFromEpochSeconds
    self.displayValidUntilEpochSeconds = displayValidUntilEpochSeconds
    self.eventCodeHashHex = eventCodeHashHex
    self.hasDisplayNameConflict = hasDisplayNameConflict
  }

  var id: String { eventCodeHashHex }

  /// The testable SwiftUI action contract: an enabled card forwards the
  /// stable candidate hash, never the displayed Event ID or list position.
  var joinActionEventCodeHashHex: String? {
    eventIdHex == nil ? nil : eventCodeHashHex
  }
}

/// Small presentation model shared by the live SwiftUI surface and focused
/// tests. It projects every candidate, but delegates enablement to shared.
struct NearbyEventCardListPresentation {
  let cards: [NearbyEventCard]
  let selectedEventCodeHashHex: String?

  /// Barnard kept 32 hashes and dropped the rest, and said so
  /// (`additionalEventsOmitted`). Carried to the view because **a silent
  /// absence reads as a legitimate empty case** — a participant looking at
  /// this list concludes "that is what is nearby", and it is not (beid#450).
  ///
  /// Never a count: the SDK does not say how many it dropped, and inventing a
  /// denominator would be the same class of defect one step along.
  let hasOmittedEvents: Bool

  init(cards: [NearbyEventCard], hasOmittedEvents: Bool = false) {
    self.cards = cards
    self.hasOmittedEvents = hasOmittedEvents
    let joinableCards = cards.filter { $0.eventIdHex != nil }
    selectedEventCodeHashHex = joinableCards.count == 1
      ? joinableCards[0].eventCodeHashHex
      : nil
  }

  init(
    candidates: ExportedKotlinPackages.org.levarac.parallax.discovery.NearbyEventCandidates,
    nowEpochSeconds: Int64
  ) {
    var projectedCards: [NearbyEventCard] = []
    for index in 0..<candidates.candidateCount {
      guard let candidate = candidates.candidateAt(index: index) else { continue }
      let verifiedJoin = ExportedKotlinPackages.org.levarac.parallax.discovery
        .RegistryVerifiedJoinContext.Companion.shared.fromNearbyCandidate(
          candidates: candidates,
          eventCodeHashHex: candidate.eventCodeHashHex,
          nowEpochSeconds: nowEpochSeconds
        )
      projectedCards.append(
        NearbyEventCard(
          beaconDisplayName: candidate.displayNameAt(index: 0),
          eventIdHex: verifiedJoin?.eventIdHex,
          displayValidFromEpochSeconds: verifiedJoin != nil
            ? candidate.definitionValidFromEpochSeconds
            : nil,
          displayValidUntilEpochSeconds: verifiedJoin != nil
            ? candidate.definitionValidUntilEpochSeconds
            : nil,
          eventCodeHashHex: candidate.eventCodeHashHex,
          hasDisplayNameConflict: candidate.hasDisplayNameConflict
        )
      )
    }
    self.init(
      cards: projectedCards,
      hasOmittedEvents: candidates.additionalEventsOmitted
    )
  }

  var isSearching: Bool { cards.isEmpty }
  var showsManualEntryRescue: Bool { true }
}

/// Prejoin discovery, with manual event-code entry when needed.
struct SensingView: View {
  @StateObject private var sendingChoice = JoinObservationChoice()
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @ObservedObject private var sensing: SensingCoordinator
  /// beid#464. nil on preview paths, which have no preflight to show.
  private let clockPreflight: ClockPreflightController?
  @State private var pulse = false

  init(sensing: SensingCoordinator, clockPreflight: ClockPreflightController? = nil) {
    self.sensing = sensing
    self.clockPreflight = clockPreflight
  }

  @ViewBuilder var body: some View {
    if isListeningAfterJoin {
      SensingSessionSurface(
        sensing: sensing, event: nil, presentation: .waiting, scrollIdentifier: "scan.sensing"
      )
    } else {
      prejoinContent
    }
  }

  private var prejoinContent: some View {
    ZStack {
      DS.Color.surfaceCanvas
        .ignoresSafeArea()

      ScrollView {
        BeidAdaptiveContent {
          VStack(spacing: DS.Space.l) {
            if isListeningAfterJoin {
              Text("Listening for nearby devices…")
                .beidTextStyle(DS.Font.Library.labelMono11)
            } else {
              Text("Listening for nearby events")
                .beidTextStyle(DS.Font.Library.labelMono11)
            }

            radar

            if isListeningAfterJoin {
              Text("LOOKING FOR PEERS · STAY NEARBY")
                .beidTextStyle(DS.Font.Library.labelMono10)
                .foregroundStyle(DS.Color.textSecondary)
                .multilineTextAlignment(.center)
                .accessibilityIdentifier("scan.detecting.caption")
            }

            Group {
              if isListeningAfterJoin {
                Text("Keep the app open. Sensing starts when beid hears another device at this event.")
              } else {
                Text(
                  "Nearby events appear here. Tap your event’s card to join.",
                  comment: "Pre-join guidance. An available event's entire card is the join action."
                )
              }
            }
              .font(DS.Font.body)
              .foregroundStyle(DS.Color.textSecondary)
              .multilineTextAlignment(.center)
              .lineSpacing(2)
              .fixedSize(horizontal: false, vertical: true)

            if isPreJoin, let clockPreflight {
              ClockPreflightNoticeView(preflight: clockPreflight)
            }

            if let joinRefusalMessage {
              joinRefusalNotice(joinRefusalMessage)
            }

            if isPreJoin {
              nearbyEvents
            }
          }
          .frame(maxWidth: .infinity)
          .padding(.horizontal, DS.Space.pageMargin)
          .padding(.vertical, DS.Space.l)
        }
      }
      .accessibilityIdentifier("scan.sensing")
    }
    // Sensing screen: actionPrimary tint — Flat 2b has one ink and no
    // per-screen motif accents (DESIGN.md §5). The radar rings use this
    // tint through `.tint.opacity(...)`.
    .tint(DS.Color.actionPrimary)
    .observationChoice(sendingChoice, sensing: sensing)
    .onAppear { pulse = !reduceMotion }
    .safeAreaInset(edge: .bottom) {
      if isPreJoin {
        BeidAdaptiveContent {
          ScanFlowEventCodeEntryLink {
            Text(manualEntryTitle)
              .font(DS.Font.cardTitle)
              .frame(maxWidth: .infinity, minHeight: DS.Size.minHitTarget)
          }
          .buttonStyle(.bordered)
          .buttonBorderShape(.roundedRectangle(radius: DS.Radius.control))
          .padding(.horizontal, DS.Space.pageMargin)
          .padding(.vertical, DS.Space.s)
        }
        .beidBottomBar()
      }
    }
  }

  /// True once the participant chose an event (or an event code was accepted) and no other
  /// phone has been heard yet: the phase is `.sensing`, so telling the
  /// participant to join again would be wrong.
  var isListeningAfterJoin: Bool {
    if case .sensing = sensing.phase { return true }
    return false
  }

  private var isPreJoin: Bool {
    if case .idle = sensing.phase { return true }
    return false
  }

  private var nearbyPresentation: NearbyEventCardListPresentation {
    NearbyEventCardListPresentation(
      candidates: sensing.nearbyEventCandidates,
      nowEpochSeconds: Int64(Date().timeIntervalSince1970.rounded(.down))
    )
  }

  /// What to say about a refused join, or nil when nothing was refused.
  ///
  /// Registry reasons come from `shared/` (`eventJoinFailureReasonKey`).
  /// Native storage/loading reasons describe this host's recovery effects.
  ///
  /// Until beid#472 there was nothing here at all. `SensingCoordinator` held
  /// the refusal and no view read it, so a radio that never started looked
  /// exactly like one that had found nobody yet — including to the owner,
  /// during a field session on 2026-09-10.
  private var joinRefusalMessage: LocalizedStringKey? {
    guard let key = sensing.joinRefusalReasonKey else { return nil }
    switch key {
    case "device_key_unavailable":
      return LocalizedStringKey(EventSigningKeyFailure.unavailable.message)
    case "storage_recovery_required":
      return "beid couldn't access saved records. Try again before joining another event."
    case "storage_loading":
      return "beid is loading saved records before joining another event. Please wait."
    case "network_required":
      return "beid needs a connection to verify this event, and couldn't reach the network. Check your connection and try again."
    case "event_not_found":
      return "No event is registered for that code. Check it with the event organizer."
    case "code_mismatch":
      return "That code didn't match the event beid found. Check that you have the whole code."
    case "event_not_active":
      return "That event isn't open to join right now."
    case "verification_failed":
      return "beid couldn't verify that event. Check the code with the event organizer."
    default:
      // A reason added in `shared/` without this switch being updated says
      // less rather than saying something false.
      return "beid couldn't join that event. Check the code and try again."
    }
  }

  /// DESIGN.md §15's error formula — what happened and one action — rendered
  /// in `textPrimary`: Flat 2b has no error color, and the words carry the
  /// meaning (DESIGN.md §5).
  /// One surface for one refusal.
  ///
  /// There were briefly two: this one, and a `BeidPanel` inside
  /// `nearbyEvents` reading "This event cannot be joined yet. / Check the
  /// event details and try again." They landed from different changes and
  /// both rendered, so a single refusal said two things — and the generic
  /// one told an offline participant to check a code that was correct, the
  /// exact false advice beid#472 set out to remove. The panel's container and
  /// its accessibility identifier are kept here; its copy is not.
  private func joinRefusalNotice(_ message: LocalizedStringKey) -> some View {
    BeidPanel {
      VStack(alignment: .leading, spacing: DS.Space.s) {
        Text(message)
          .font(DS.Font.supporting)
          .foregroundStyle(DS.Color.textPrimary)
          .fixedSize(horizontal: false, vertical: true)
          .frame(maxWidth: .infinity, alignment: .leading)
        if sensing.joinRefusalReasonKey == "storage_recovery_required" {
          Button("Try again") { sensing.retrySessionAdmissionAfterStorageFailure() }
            .buttonStyle(.plain)
            .font(DS.Font.supporting)
            .frame(minHeight: DS.Size.minHitTarget)
            .accessibilityIdentifier("scan.storage-retry")
        }
      }
    }
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("scan.join-refusal")
  }

  @ViewBuilder
  private var nearbyEvents: some View {
    let presentation = nearbyPresentation
    VStack(alignment: .leading, spacing: DS.Space.s) {
      Text("Nearby events")
        .font(DS.Font.sectionTitle)
        .foregroundStyle(DS.Color.textPrimary)

      if presentation.isSearching {
        BeidEmptyState(text: Text(searchingTitle), description: Text(rescueGuidance))
      } else {
        ForEach(presentation.cards) { card in
          nearbyEventCard(
            card,
            selected: card.eventCodeHashHex == presentation.selectedEventCodeHashHex
          )
        }
      }

      if presentation.hasOmittedEvents {
        omittedEventsRow
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .accessibilityIdentifier("scan.nearby-events")
  }

  /// Barnard kept 32 hashes and dropped the rest. Saying nothing would leave
  /// the list above reading as "this is what is nearby", which it is not.
  ///
  /// **Static, and deliberately without a number.** The SDK reports *that* it
  /// dropped events, never how many, so a count here would be invented —
  /// `docs/specs/event-discovery.md` §5.3 says append one static row rather
  /// than trying to read the omitted event's own payload, which by then
  /// carries an empty marker rather than a real hint (beid#450).
  private var omittedEventsRow: some View {
    Text("Some nearby events are not shown.")
      .font(DS.Font.meta)
      .foregroundStyle(DS.Color.textSecondary)
      .fixedSize(horizontal: false, vertical: true)
      .frame(maxWidth: .infinity, alignment: .leading)
      .accessibilityIdentifier("scan.nearby-events.omitted")
  }

  /// What a nearby card's tap does. The logic lives in
  /// `SensingCoordinator.joinNearbyEvent(card:clockPreflight:)` so the Now tab
  /// can run it without constructing this view (beid#464); this stays a named
  /// method so `BeidTests` can still reach the tap path from a view.
  func joinNearbyEventTapped(_ card: NearbyEventCard) {
    sensing.joinNearbyEvent(card: card, clockPreflight: clockPreflight)
  }

  private func nearbyEventCard(_ card: NearbyEventCard, selected: Bool) -> some View {
    Button {
      sendingChoice.ask(sensing) { joinNearbyEventTapped(card) }
    } label: {
      BeidPanel {
        VStack(alignment: .leading, spacing: DS.Space.s) {
          Text(beaconNameLabel)
            .font(DS.Font.meta)
            .foregroundStyle(DS.Color.textSecondary)

          Text(verbatim: displayName(for: card))
            .font(DS.Font.cardTitle)
            .foregroundStyle(DS.Color.textPrimary)

          if card.eventIdHex != nil {
            Text(verbatim: verifiedLabel)
              .font(DS.Font.meta)
              .foregroundStyle(DS.Color.textSecondary)
          } else {
            Text(verbatim: waitingForVerificationLabel)
              .font(DS.Font.meta)
              .foregroundStyle(DS.Color.textSecondary)
          }

          if let validityPeriod = validityPeriod(for: card) {
            Text(validityPeriod)
              .font(DS.Font.meta)
              .foregroundStyle(DS.Color.textSecondary)
              .fixedSize(horizontal: false, vertical: true)
          }

          if selected {
            Text(verbatim: selectedLabel)
              .font(DS.Font.meta)
              .foregroundStyle(DS.Color.textSecondary)
          }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
      }
    }
    .buttonStyle(.plain)
    .disabled(card.joinActionEventCodeHashHex == nil || !isPreJoin)
    .accessibilityIdentifier("scan.nearby-event.\(card.eventCodeHashHex)")
  }

  private func displayName(for card: NearbyEventCard) -> String {
    if card.hasDisplayNameConflict {
      return conflictingNamesLabel
    }
    return card.beaconDisplayName ?? missingBeaconNameLabel
  }

  private var manualEntryTitle: String {
    String(
      localized: "nearbyEvent.manualEntry.button",
      defaultValue: "Enter event code",
      comment: "Secondary action on the nearby-event scan screen that opens manual event-code entry when discovery does not find the user's event."
    )
  }

  private var searchingTitle: String {
    String(
      localized: "nearbyEvent.searching.title",
      defaultValue: "Searching for nearby events…",
      comment: "Status shown while the pre-join Bluetooth scan has not found any nearby event candidates."
    )
  }

  private var rescueGuidance: String {
    String(
      localized: "nearbyEvent.searching.rescue",
      defaultValue: "If no event appears, enter the event code instead.",
      comment: "Guidance below the empty nearby-event list; the manual code-entry button is directly below this content."
    )
  }

  private var beaconNameLabel: String {
    String(
      localized: "nearbyEvent.beaconName.label",
      defaultValue: "Name announced by nearby beacon",
      comment: "Label above an event name received from a nearby Bluetooth beacon. The name is an untrusted announcement, not a verified event identity."
    )
  }

  private var missingBeaconNameLabel: String {
    String(
      localized: "nearbyEvent.beaconName.missing",
      defaultValue: "This event didn't send a name",
      comment: "Fallback shown when a nearby Bluetooth candidate has no display name. The candidate remains visible."
    )
  }

  private var conflictingNamesLabel: String {
    String(
      localized: "nearbyEvent.beaconName.conflict",
      defaultValue: "Multiple names reported nearby",
      comment: "Warning shown when nearby beacons announce different names for the same event-code hash. Do not choose one of the names as authoritative."
    )
  }

  private var waitingForVerificationLabel: String {
    String(
      localized: "nearbyEvent.verification.waiting",
      defaultValue: "Checking event registration…",
      comment: "Non-interactive nearby-event card status: registry evidence is not currently sufficient to join this candidate."
    )
  }

  private var verifiedLabel: String {
    String(
      localized: "nearbyEvent.verification.verified",
      defaultValue: "Event registration matched",
      comment: "Status on an interactive nearby-event card whose registry evidence currently permits a join. This is separate from the display-only Selected state."
    )
  }

  private func validityPeriod(for card: NearbyEventCard) -> String? {
    guard
      let validFromEpochSeconds = card.displayValidFromEpochSeconds,
      let validUntilEpochSeconds = card.displayValidUntilEpochSeconds
    else { return nil }
    let start = Date(timeIntervalSince1970: TimeInterval(validFromEpochSeconds))
      .formatted(date: .abbreviated, time: .shortened)
    let end = Date(timeIntervalSince1970: TimeInterval(validUntilEpochSeconds))
      .formatted(date: .abbreviated, time: .shortened)
    let format = String(
      localized: "nearbyEvent.validityPeriod",
      defaultValue: "Valid %1$@ – %2$@",
      comment: "Display-only validity period on a verified nearby-event card. The first value is the start date and time; the second is the end date and time. It never authorizes a join."
    )
    return String(format: format, locale: Locale.current, arguments: [start, end])
  }

  private var selectedLabel: String {
    String(
      localized: "nearbyEvent.selected",
      defaultValue: "Selected",
      comment: "Display-only status on the sole currently joinable nearby-event card. The user must still tap the card to join."
    )
  }

  private var radar: some View {
    ZStack {
      ForEach(0..<3, id: \.self) { index in
        Circle()
          .stroke(.tint.opacity(0.34), lineWidth: 2)
          .scaleEffect(pulse ? 1.6 : 0.48)
          .opacity(pulse ? 0 : 0.75)
          .animation(reduceMotion ? nil : pulseAnimation(delay: Double(index) * 0.5), value: pulse)
      }

      // Interim bordered roundel; #634 owns the final radar center.
      Circle()
        .fill(DS.Color.surfaceCanvas)
        .overlay {
          Circle().strokeBorder(DS.Color.strokeHairline, lineWidth: 1)
        }
        .frame(width: DS.Size.radarCore, height: DS.Size.radarCore)
        .accessibilityHidden(true)
    }
    .frame(width: DS.Size.radarField, height: DS.Size.radarField)
  }

  private func pulseAnimation(delay: Double) -> Animation {
    DS.Motion.sensingPulse
      .delay(delay)
  }
}

#Preview {
  let coordinator = AppCoordinator()
  return SensingView(sensing: coordinator.sensingCoordinator)
    .environmentObject(coordinator)
}

/// The live, joined-event portion of Flat 2b's 05 family. Values are read
/// from the same coordinator that records the session. Figma's counts and
/// event details are examples, never defaults for a production session.
private struct FirstSensingHintKey: EnvironmentKey {
  static let defaultValue = false
}

enum SensingPause: Equatable {
  case poweredOff, denied

  var title: LocalizedStringResource {
    switch self {
    case .poweredOff: "BLUETOOTH OFF · SENSING PAUSED"
    case .denied: "SENSING PAUSED"
    }
  }
}

extension EnvironmentValues {
  @Entry var sensingPause: SensingPause? = nil

  var showsFirstSensingHint: Bool {
    get { self[FirstSensingHintKey.self] }
    set { self[FirstSensingHintKey.self] = newValue }
  }
}

struct SensingSessionSurface: View {
  @Environment(\.sensingPause) private var pause
  @Environment(\.showsFirstSensingHint) private var showsFirstSensingHint
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @ScaledMetric(relativeTo: .largeTitle) private var factsMinimumWidth: CGFloat = 224
  @ScaledMetric(relativeTo: .caption2) private var radarCaptionLineHeight: CGFloat = 16
  /// One line of `Body/13` guidance: 13 pt at 1.4 line height, rounded up.
  @ScaledMetric(relativeTo: .footnote) private var supportingTextLineHeight: CGFloat = 19
  /// Measured status, event heading and venue subtitle above the panes.
  @State private var panelHeaderHeight: CGFloat?
  @AppStorage("beid.sensing.firstTimeHintShown") private var hasShownFirstTimeHint = false
  enum Presentation: Equatable {
    case waiting
    case signalLost
    case detecting
    case detectingLong
    case detectingFirstTime
    case steady

    var showsEdges: Bool {
      switch self {
      case .waiting, .signalLost, .detecting, .detectingLong, .detectingFirstTime: false
      case .steady: true
      }
    }
  }

  @ObservedObject var sensing: SensingCoordinator
  let event: EventSession?
  let presentation: Presentation
  /// Names the scroll view. Around the whole surface it would replace the
  /// panel's own name when the panel does not scroll.
  var scrollIdentifier: String = "scan.sensing-session"
  /// The session's Record is stored on this device (`currentRecordIsStored`).
  /// Only the steady presentation says so, once.
  var recordCreated: Bool = false
  var diagnosticCaption: String? = nil
  var onRetryVerification: () -> Void = {}
  var onResume: () -> Void = {}

  var body: some View {
    TimelineView(.periodic(from: .now, by: 1)) { timeline in
      let now = sensing.sensingPresentationNow(timeline.date)
      GeometryReader { geometry in
        let isRegularWidth = horizontalSizeClass == .regular
        let panelSize = SensingPanelSize.resolve(isRegularWidth: isRegularWidth, available: geometry.size)
        let layoutWidth = isRegularWidth
          ? min(geometry.size.width, panelSize.columnWidth) : geometry.size.width
        let contentWidth = max(0, layoutWidth - 2 * (DS.Space.pageMargin + DS.Space.m))
        // The native split needs a bounded height to keep its horizontal axis.
        // Allow room for the radar and a caption wrapped to two lines.
        let paneHeight = panelSize.radarField + DS.Space.m + 2 * radarCaptionLineHeight
        let arrangement = SensingPaneArrangement.resolve(
          isRegularWidth: isRegularWidth,
          isAccessibilityTextSize: dynamicTypeSize.isAccessibilitySize,
          contentWidth: contentWidth,
          columnMinimumWidth: max(panelSize.radarField, factsMinimumWidth * panelSize.numberScale),
          supportsIndependentScroll: Self.supportsIndependentScroll,
          availableHeight: geometry.size.height,
          headerHeight: panelHeaderHeight,
          paneHeight: paneHeight,
          minimumSupportingViewport: SensingPaneArrangement.minimumSupportingViewport(
            textLineHeight: supportingTextLineHeight
          )
        )
        if #available(iOS 27.1, *), arrangement == .independentScroll {
          BeidAdaptiveContent(regularMaxWidth: panelSize.columnWidth) {
            VStack(alignment: .leading, spacing: DS.Space.m) {
              livePanel {
                arrangedPanes(at: now, columnWidth: contentWidth / 2, panelSize: panelSize)
                  .frame(height: paneHeight)
              }
              ScrollView {
                supportingColumn(at: now)
              }
              .accessibilityIdentifier(scrollIdentifier)
            }
            .padding(.horizontal, DS.Space.pageMargin)
            .padding(.vertical, DS.Space.m)
          }
        } else {
          ScrollView {
            BeidAdaptiveContent(regularMaxWidth: panelSize.columnWidth) {
              VStack(alignment: .leading, spacing: DS.Space.m) {
                livePanel {
                  laidOutPanes(
                    at: now, contentWidth: contentWidth, viewportHeight: geometry.size.height,
                    sideBySide: arrangement != .stacked, panelSize: panelSize
                  )
                }
                supportingColumn(at: now)
              }
              .padding(.horizontal, DS.Space.pageMargin)
              .padding(.vertical, DS.Space.m)
            }
          }
          .accessibilityIdentifier(scrollIdentifier)
        }
      }
    }
    .beidScreenBackground(DS.Color.surfaceCanvas)
  }

  private static var supportsIndependentScroll: Bool {
    if #available(iOS 27.1, *) { return true }
    return false
  }

  private var statusDot: Color {
    if pause != nil { return NowStateCard.sensing.style.secondary }
    return presentation == .signalLost ? DS.Color.statusPending : DS.Color.statusOn
  }

  private var statusTitle: LocalizedStringResource {
    if let pause { return pause.title }
    return presentation == .signalLost ? "Signal lost" : "Sensing"
  }

  private var panelSpacing: CGFloat { sensing.firstRingsPicture == nil ? DS.Space.m : DS.Space.s }

  private func livePanel<Content: View>(@ViewBuilder panes: () -> Content) -> some View {
    BeidLiveSessionPanel {
      VStack(alignment: .leading, spacing: panelSpacing) {
        // Both arrangements give the header the same width, so this height
        // is valid for choosing between them without feeding back.
        VStack(alignment: .leading, spacing: panelSpacing) {
          HStack(spacing: DS.Space.s) {
            Circle()
              .fill(statusDot)
              .frame(width: DS.Size.statusDot, height: DS.Size.statusDot)
              .accessibilityHidden(true)
            Text(statusTitle)
              .beidTextStyle(DS.Font.Library.labelMono11)
              .foregroundStyle(DS.Color.textSecondaryOnInk)
              .fixedSize(horizontal: false, vertical: true)
          }
          if pause == .poweredOff {
            Text("Turn it on in Settings > Bluetooth.")
              .beidTextStyle(DS.Font.Library.body13)
              .foregroundStyle(DS.Color.textSecondaryOnInk)
              .fixedSize(horizontal: false, vertical: true)
          }
          if presentation == .steady || presentation == .waiting || presentation == .signalLost {
            eventHeading
          } else {
            eventHeading.accessibilityIdentifier("scan.event-found")
          }
          if let eventSubtitle {
            Text(verbatim: eventSubtitle)
              .beidTextStyle(DS.Font.Library.body15)
              .foregroundStyle(DS.Color.textSecondaryOnInk)
              .fixedSize(horizontal: false, vertical: true)
          }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { panelHeaderHeight = $0 }
        panes()
      }
    }
    .accessibilityIdentifier("scan.live-panel")
  }

  @ViewBuilder private func laidOutPanes(
    at now: Date, contentWidth: CGFloat, viewportHeight: CGFloat, sideBySide: Bool, panelSize: SensingPanelSize
  ) -> some View {
    if !sideBySide, let picture = sensing.firstRingsPicture {
      // The viewport already excludes Stop. Reserve the top page margin,
      // panel insets, measured event header and its gap before fitting the cover.
      let chrome = 3 * DS.Space.m + (panelHeaderHeight ?? 0) + panelSpacing
      FirstMomentsStack(height: viewportHeight - chrome, maximumSide: panelSize.radarField) {
        firstMomentsPicture(picture)
        firstMomentsCaption
        factsPane(at: now, panelSize: panelSize)
          .frame(width: contentWidth, alignment: .leading)
      }
      .frame(width: contentWidth)
    } else {
      let layout = sideBySide
        ? AnyLayout(HStackLayout(alignment: .top, spacing: DS.Space.l))
        : AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.m))
      let paneWidth = sideBySide ? (contentWidth - DS.Space.l) / 2 : contentWidth
      layout {
        radarPane(at: now, width: paneWidth, field: panelSize.radarField)
          .frame(width: paneWidth)
        factsPane(at: now, panelSize: panelSize)
          .frame(width: paneWidth, alignment: .leading)
      }
    }
  }

  @available(iOS 27.1, *)
  private func arrangedPanes(at now: Date, columnWidth: CGFloat, panelSize: SensingPanelSize) -> some View {
    // The outer Duo display is compact, so it uses the stack even when
    // closed landscape would hide the secondary pane of a native split.
    ArrangementView {
      GeometryReader { geometry in
        ScrollView {
          radarPane(
            at: now, width: max(0, geometry.size.width - DS.Space.l / 2), field: panelSize.radarField
          )
            .padding(.trailing, DS.Space.l / 2)
        }
      }
      .splitArrangementLayoutSize(idealWidth: columnWidth)
    } secondary: {
      ScrollView {
        factsPane(at: now, panelSize: panelSize)
          .padding(.leading, DS.Space.l / 2)
      }
      .splitArrangementLayoutSize(idealWidth: columnWidth)
    }
    .arrangementViewStyle(.split.axes(.horizontal))
  }

  @ViewBuilder private func radarPane(at now: Date, width: CGFloat, field: CGFloat) -> some View {
    if let picture = sensing.firstRingsPicture {
      let side = min(field, width)
      VStack(spacing: DS.Space.s) {
        firstMomentsPicture(picture)
          .frame(width: side, height: side)
        firstMomentsCaption
      }
      .frame(maxWidth: .infinity)
    } else {
      liveRadar(at: now, width: width, field: field)
    }
  }

  private var firstMomentsCaption: some View {
    Text("record.opening.title", comment: "The drawing of the first moments of sensing.")
      .beidTextStyle(DS.Font.Library.labelMono11)
      .foregroundStyle(DS.Color.textSecondaryOnInk)
      .multilineTextAlignment(.center)
      .fixedSize(horizontal: false, vertical: true)
  }

  private func firstMomentsPicture(_ picture: FirstRingsPicture) -> some View {
    // Fit the outermost mark, including a dot still outside the last ring.
    // Scale the center and the dots with the field even on a short display.
    let outer = SensingGravityField.radius(ofRing: picture.rings.count - 1)
    let extent = picture.dots.reduce(outer) { max($0, hypot($1.position.x, $1.position.y)) }
    let field = DS.Size.sensingGravityFieldMax
    let diameter = field * CGFloat(extent) + DS.Space.l
    return GeometryReader { geometry in
      let side = min(geometry.size.width, geometry.size.height)
      FirstRingsView(picture: picture, palette: .sensing)
        .frame(width: field, height: field)
        .scaleEffect(side / diameter)
        .frame(width: side, height: side)
        .clipped()
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(Text("record.opening.title"))
    .accessibilityAddTraits(.isImage)
    .accessibilityIdentifier("firstRings.picture")
  }

  private func liveRadar(at now: Date, width: CGFloat, field: CGFloat) -> some View {
    VStack(spacing: DS.Space.m) {
      let peers = sensing.radarPeers(at: now)
      let visible = Set(peers.map(\.id))
      SensingRadarView(
        peers: peers,
        mutualDeviceCount: 0,
        observedWindowCount: observedWindowCount ?? 0,
        showsEdges: false,
        size: min(field, width)
      )
      .onAppear { sensing.diagnostics?.recordRadarProjection(visible) }
      .onDisappear { sensing.diagnostics?.recordRadarProjection([]) }
      .onChange(of: sensing.diagnostics?.radarProjection(for: visible)) {
        sensing.diagnostics?.recordRadarProjection(visible)
      }
      .frame(maxWidth: .infinity)
      Text("HEARD IN THE LAST 5 MINUTES")
        .beidTextStyle(DS.Font.Library.labelMono11)
        .foregroundStyle(DS.Color.textSecondaryOnInk)
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
    }
  }

  private func factsPane(at now: Date, panelSize: SensingPanelSize) -> some View {
    let labels = SensingPanelLabels.resolve(isRegularWidth: horizontalSizeClass == .regular)
    return VStack(alignment: .leading, spacing: panelSpacing) {
      if presentation == .waiting && pause == nil {
        Text("LOOKING FOR PEERS · STAY NEARBY")
          .beidTextStyle(labels.caption)
          .foregroundStyle(DS.Color.textSecondaryOnInk)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityIdentifier("scan.detecting.caption")
      }
      Group {
        if showsRecordCreated {
          Text("RECORD CREATED · ANYTHING MORE ADDS TO IT")
            .beidTextStyle(labels.caption)
            .foregroundStyle(DS.Color.textSecondaryOnInk)
            .fixedSize(horizontal: false, vertical: true)
            .transition(.opacity)
            .accessibilityIdentifier("scan.record-created")
        }
      }
      .animation(reduceMotion ? nil : DS.Motion.standard, value: showsRecordCreated)
      metrics(at: now, panelSize: panelSize, labels: labels)
      SensingWindowBars(
        aggregate: sensing.sessionAggregate, now: now,
        demoCurrentWindowIndex: sensing.demoWindowBarsIndex, firstSightingAt: sensing.demoBarsFirstSightingAt,
        labelStyle: labels.time
      )
    }
  }

  /// Guidance and controls below the panel. They keep the readable width of
  /// the Stop footer when the panel above them grows.
  private func supportingColumn(at now: Date) -> some View {
    BeidAdaptiveContent(regularMaxWidth: DS.Layout.stateContentMaxWidth - 2 * DS.Space.pageMargin) {
      VStack(alignment: .leading, spacing: DS.Space.m) {
        supportingContent(at: now)
      }
    }
  }

  @ViewBuilder private func supportingContent(at now: Date) -> some View {
    if let event, EventIdentityVerificationPresentation.forStatus(event.identityVerification) != nil {
      BeidPanel {
        EventIdentityVerificationRow(status: event.identityVerification, onRetry: onRetryVerification)
      }
    }
    if let diagnosticCaption {
      Text(verbatim: diagnosticCaption)
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
    }
    footer(at: now)
      .frame(maxWidth: .infinity)
  }

  private var eventHeading: some View {
    Text(verbatim: event?.name ?? String(localized: "Listening for nearby devices…"))
      .beidTextStyle(DS.Font.Library.title19)
      .foregroundStyle(DS.Color.labelOnActionPrimary)
      .fixedSize(horizontal: false, vertical: true)
      .frame(maxWidth: .infinity, alignment: .leading)
      .accessibilityAddTraits(.isHeader)
  }

  private var showsRecordCreated: Bool { presentation == .steady && recordCreated }

  private var observedWindowCount: Int? {
    guard let aggregate = sensing.sessionAggregate else { return nil }
    // This is a sparse count of windows with an observation, including the
    // currently open first window; it is not elapsed ENIN positions.
    return Int(aggregate.windowCount)
  }

  private var eventSubtitle: String? {
    let since = sensing.firstSightingAt?.formatted(date: .omitted, time: .shortened)
    switch (event?.venue, since) {
    case (let venue?, let time?):
      return String(localized: "sensing.event.venueSince", defaultValue: "\(venue) · since \(time)")
    case (let venue?, nil): return venue
    case (nil, let time?): return String(localized: "sensing.event.since", defaultValue: "Since \(time)")
    case (nil, nil): return nil
    }
  }

  private func metrics(at now: Date, panelSize: SensingPanelSize, labels: SensingPanelLabels) -> some View {
    let elapsed = sensing.firstSightingAt.map { now.timeIntervalSince($0) } ?? 0
    let items = [
      SensingMetric(value: String(sensing.devicesVerified), label: "DEVICES HEARD"),
      SensingMetric(value: ElapsedTimeFormat.minutesSeconds(elapsed), label: "ELAPSED")
    ]
    return SensingMetricsView(
      items: items, numberStyle: panelSize.numberStyle, labelStyle: labels.caption,
      keepsNumbersOnOneLine: panelSize == .large
    )
  }

  private func footer(at _: Date) -> some View {
    VStack(alignment: .leading, spacing: DS.Space.m) {
      if presentation == .signalLost, let event {
        Text("beid lost the connection to \(event.name). Move closer, then try again.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
        BeidSecondaryButton(title: "Try again", action: onResume)
      }
      VStack(alignment: .leading, spacing: DS.Space.s) {
        if showsRecordCreated {
          Text("You can stop or keep sensing.")
            .beidTextStyle(DS.Font.Library.title16)
            .foregroundStyle(DS.Color.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
            .transition(.opacity)
        }
        Group {
          if presentation == .waiting {
            Text("Keep the app open. Sensing starts when beid hears another device at this event.")
          } else {
            Text("Keep the app open nearby to help devices observe each other and keep signed records.")
          }
        }
        .beidTextStyle(DS.Font.Library.body13)
        .foregroundStyle(DS.Color.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
      }
      .animation(reduceMotion ? nil : DS.Motion.standard, value: showsRecordCreated)
      if showsFirstSensingHint || presentation != .steady {
        NavigationLink {
          AboutSensingView()
        } label: {
          BeidTextControlLabel(
            showsFirstSensingHint || presentation == .detectingFirstTime ? "FIRST TIME? HOW THIS WORKS" : "HOW SENSING WORKS",
            glyph: .trailing("→", announcing: "How sensing works"),
            labelColor: DS.Color.textPrimary
          )
        }
        .buttonStyle(.plain)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier(showsFirstSensingHint || presentation == .detectingFirstTime ? "scan.first-time.about" : "scan.about")
        .onAppear {
          if showsFirstSensingHint { hasShownFirstTimeHint = true }
        }
      }
    }
  }

}

/// Leave the live readings at their natural size. When even a compact
/// picture cannot fit above them, put the picture below in the same scroll.
private struct FirstMomentsStack: Layout {
  let height: CGFloat
  let maximumSide: CGFloat

  private func measure(_ width: CGFloat, _ views: Subviews) -> (side: CGFloat, caption: CGFloat, facts: CGFloat, fits: Bool) {
    let column = ProposedViewSize(width: width, height: nil)
    let caption = views[1].sizeThatFits(column).height
    let facts = views[2].sizeThatFits(column).height
    let room = height - caption - facts - 2 * DS.Space.s
    let full = min(maximumSide, width)
    let fits = room >= min(full, DS.Size.recordsGridSigil)
    return (fits ? min(room, full) : full, caption, facts, fits)
  }

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let width = proposal.width ?? maximumSide
    let space = measure(width, subviews)
    return CGSize(width: width, height: space.side + space.caption + space.facts + 2 * DS.Space.s)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let space = measure(bounds.width, subviews)
    let top = bounds.minY + (space.fits ? 0 : space.facts + DS.Space.s)
    let caption = top + space.side + DS.Space.s
    let facts = space.fits ? caption + space.caption + DS.Space.s : bounds.minY
    let column = ProposedViewSize(width: bounds.width, height: nil)
    subviews[0].place(
      at: CGPoint(x: bounds.midX, y: top), anchor: .top,
      proposal: ProposedViewSize(width: space.side, height: space.side)
    )
    subviews[1].place(at: CGPoint(x: bounds.midX, y: caption), anchor: .top, proposal: column)
    subviews[2].place(at: CGPoint(x: bounds.minX, y: facts), proposal: column)
  }
}

/// How large the live Sensing panel, its radar and its two numbers are. They
/// change together, in one step, so the panel keeps its proportions.
enum SensingPanelSize: Equatable {
  case standard
  /// For reading from a distance, such as an iPad on a table (beid#1160).
  case large

  /// Chooses the size from the space above the Stop control. Both thresholds
  /// are fixed, so the size cannot depend on content that the size changes.
  /// At the default text size 700 points hold the large panel with a heading
  /// on two lines, a venue, and guidance with one whole control below it.
  static func resolve(isRegularWidth: Bool, available: CGSize) -> SensingPanelSize {
    guard isRegularWidth, available.width >= DS.Layout.largeSensingColumnWidth,
          available.height >= DS.Layout.largeSensingMinimumHeight else { return .standard }
    return .large
  }

  /// Column around the panel in regular width, page margins included.
  var columnWidth: CGFloat {
    self == .large ? DS.Layout.largeSensingColumnWidth : DS.Layout.stateContentMaxWidth
  }

  var radarField: CGFloat {
    self == .large ? DS.Size.liveSessionRadarFieldLarge : DS.Size.liveSessionRadarField
  }

  var numberStyle: DS.Font.Style {
    self == .large ? DS.Font.largeSensingNumber : DS.Font.Library.displayNumber40
  }

  /// Growth of the numbers, and so of the narrowest facts column.
  var numberScale: CGFloat {
    numberStyle.size / DS.Font.Library.displayNumber40.size
  }
}

/// Styles of the small text in the live Sensing panel. In regular width none
/// is below 11 points, Apple's minimum for iPad, whatever the panel's size.
struct SensingPanelLabels {
  let caption: DS.Font.Style
  let time: DS.Font.Style

  static func resolve(isRegularWidth: Bool) -> SensingPanelLabels {
    isRegularWidth
      ? SensingPanelLabels(caption: DS.Font.Library.labelMono11, time: DS.Font.Library.labelMono11Time)
      : SensingPanelLabels(caption: DS.Font.Library.labelMono10, time: DS.Font.Library.labelMono10Tight)
  }
}

/// How the live Sensing panes use the available window.
enum SensingPaneArrangement: Equatable {
  /// Radar above facts, all in one shared scroll view.
  case stacked
  /// Radar beside facts, all in one shared scroll view.
  case sideBySide
  /// Radar beside facts in a native split (iOS 27.1+). The panel header stays
  /// fixed; only the panes and the supporting content below the panel scroll.
  case independentScroll

  /// Vertical space the independent arrangement uses besides the header, the
  /// panes and the supporting viewport: the outer vertical padding, the ink
  /// panel's padding, the gap between header and panes, and the gap between
  /// the panel and the supporting scroll view.
  static let independentScrollChrome: CGFloat = 2 * DS.Space.m + 2 * DS.Space.m + DS.Space.m + DS.Space.m

  /// The smallest supporting viewport that still shows guidance and a whole
  /// control, such as Try again after a lost signal: two lines of guidance,
  /// the stack spacing and one minimum hit target.
  static func minimumSupportingViewport(textLineHeight: CGFloat) -> CGFloat {
    2 * textLineHeight + DS.Space.m + DS.Size.minHitTarget
  }

  /// Chooses the arrangement. The independent arrangement is used only when
  /// the measured header, the panes and a usable supporting viewport all fit;
  /// an unmeasured header keeps the shared scroll view.
  static func resolve(
    isRegularWidth: Bool,
    isAccessibilityTextSize: Bool,
    contentWidth: CGFloat,
    columnMinimumWidth: CGFloat,
    supportsIndependentScroll: Bool,
    availableHeight: CGFloat,
    headerHeight: CGFloat?,
    paneHeight: CGFloat,
    minimumSupportingViewport: CGFloat
  ) -> SensingPaneArrangement {
    guard isRegularWidth, !isAccessibilityTextSize,
          contentWidth >= 2 * columnMinimumWidth + DS.Space.l else { return .stacked }
    guard supportsIndependentScroll, let headerHeight else { return .sideBySide }
    let requiredHeight = independentScrollChrome + headerHeight + paneHeight + minimumSupportingViewport
    return availableHeight >= requiredHeight ? .independentScroll : .sideBySide
  }
}

struct SensingMetric: Identifiable {
  let value: String
  let label: LocalizedStringResource
  var id: String { label.key }
}

struct SensingMetricsView: View {
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  let items: [SensingMetric]
  var numberStyle = DS.Font.Library.displayNumber40
  var labelStyle = DS.Font.Library.labelMono10
  /// Keeps every number whole at its full size. Columns are equal while the
  /// numbers fit; a wider one, such as an elapsed time of 100 minutes in the
  /// large panel, takes the space it needs from the other.
  var keepsNumbersOnOneLine = false

  var body: some View {
    let layout = dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: DS.Space.l))
      : AnyLayout(HStackLayout(alignment: .top, spacing: 0))
    layout {
      ForEach(items) { item in
        VStack(alignment: .leading, spacing: DS.Space.xs) {
          Text(verbatim: item.value)
            .beidTextStyle(numberStyle)
            .foregroundStyle(DS.Color.labelOnActionPrimary)
            .fixedSize(horizontal: keepsNumbersOnOneLine, vertical: false)
          Text(item.label)
            .beidTextStyle(labelStyle)
            .foregroundStyle(DS.Color.textSecondaryOnInk)
            .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
      }
    }
  }
}

/// The last six wall-clock windows, oldest on the left. A window without a
/// detection stays a thin slot, so a gap is visible rather than skipped. The
/// rightmost slot is the current wall-clock window (live) or the last
/// observed window (sealed Record, which has no clock) and is the white one.
struct SensingWindowBars: View {
  static let slotCount = 6

  let aggregate: BeidSharedKit.aggregation.SessionAggregate?
  /// The presentation clock. Nil only for the sealed view, where the last
  /// observed window ends the bars.
  var now: Date? = nil
  var endsSession = false
  var demoCurrentWindowIndex: Int64? = nil
  var firstSightingAt: Date? = nil
  var sealedDemo = false
  var lastDetection: Date?
  var labelStyle = DS.Font.Library.labelMono10Tight

  /// ENIN window index of the rightmost slot, or nil when there is nothing
  /// to anchor on.
  static func endWindowIndex(now: Date?, lastObservedWindowIndex: Int64?) -> Int64? {
    SensingWindowTimeline.endIndex(
      now: now, lastObserved: lastObservedWindowIndex, demoCurrent: nil,
      windowSeconds: TimeInterval(ClockPreflightController.barnardEngineEninSeconds)
    )
  }

  /// Device count per slot, oldest first. Nil marks a window with no
  /// detection. Exactly `slotCount` entries.
  static func slotCounts(peerCountsByWindow: [Int64: Int], endWindowIndex: Int64) -> [Int?] {
    (0..<slotCount).map { slot in
      peerCountsByWindow[endWindowIndex - Int64(slotCount - 1 - slot)]
    }
  }

  static func barHeight(peerCount: Int?) -> CGFloat {
    guard let peerCount, peerCount > 0 else { return DS.Space.xs }
    return min(40, DS.Space.m + CGFloat(peerCount - 1) * 2)
  }

  static func barColor(peerCount: Int?, isCurrent: Bool) -> Color {
    if isCurrent { return DS.Color.labelOnActionPrimary }
    return (peerCount ?? 0) > 0 ? DS.Color.textSecondaryOnInk : DS.Color.strokeHairlineOnInk
  }

  private var peerCountsByWindow: [Int64: Int] {
    guard let aggregate else { return [:] }
    var counts: [Int64: Int] = [:]
    for index in 0..<Int(aggregate.windowCount) {
      if let window = aggregate.windowAt(index: Int32(index)) {
        counts[Int64(window.windowIndex)] = Int(window.peerCount)
      }
    }
    return counts
  }

  private var firstWindowIndex: Int64? {
    aggregate?.windowAt(index: 0).map { Int64($0.windowIndex) }
  }

  private var endWindowIndex: Int64? {
    var last: Int64?
    if let aggregate, aggregate.windowCount > 0 {
      last = aggregate.windowAt(index: aggregate.windowCount - 1).map { Int64($0.windowIndex) }
    }
    return SensingWindowTimeline.endIndex(
      now: now, lastObserved: last, demoCurrent: demoCurrentWindowIndex,
      windowSeconds: TimeInterval(ClockPreflightController.barnardEngineEninSeconds)
    )
  }

  var slotPeerCounts: [Int?] {
    endWindowIndex.map { Self.slotCounts(peerCountsByWindow: peerCountsByWindow, endWindowIndex: $0) }
      ?? Array(repeating: nil, count: Self.slotCount)
  }

  /// VoiceOver summary of the row, oldest window first. A window of the
  /// session without a detection is read as zero, a slot from before the
  /// session is left out. Nil while the session has no window.
  static func accessibilitySummary(
    slots: [Int?], firstWindowIndex: Int64?, endWindowIndex: Int64?, endsSession: Bool,
    startTime: String?, endTime: String?
  ) -> String? {
    guard let firstWindowIndex, let endWindowIndex, firstWindowIndex <= endWindowIndex else { return nil }
    let sessionSlots = Int(min(Int64(slots.count), endWindowIndex - firstWindowIndex + 1))
    let counts = slots.suffix(sessionSlots).map { ($0 ?? 0).formatted() }.joined(separator: ", ")
    var sentences = [
      endsSession
        ? String(
          localized: "sensing.windowBars.accessibility.saved",
          defaultValue:
            "Devices heard in each five-minute interval, oldest first: \(counts). The last number is the last interval of the session."
        )
        : String(
          localized: "sensing.windowBars.accessibility.live",
          defaultValue:
            "Devices heard in each five-minute interval, oldest first: \(counts). The last number is the current interval."
        )
    ]
    if let startTime {
      sentences.append(
        String(localized: "sensing.windowBars.accessibility.start", defaultValue: "The chart starts at \(startTime).")
      )
    }
    if let endTime {
      sentences.append(
        String(localized: "sensing.windowBars.accessibility.end", defaultValue: "The chart ends at \(endTime).")
      )
    }
    return sentences.joined(separator: " ")
  }

  /// Clock time under the oldest slot, when it is known.
  private var startTime: String? {
    guard let end = endWindowIndex else { return nil }
    return SensingWindowTimeline.oldestStart(
      end: end,
      firstObserved: firstWindowIndex,
      firstSighting: firstSightingAt,
      isDemo: demoCurrentWindowIndex != nil || sealedDemo,
      windowSeconds: TimeInterval(ClockPreflightController.barnardEngineEninSeconds),
      slotCount: Self.slotCount
    )?.formatted(date: .omitted, time: .shortened)
  }

  /// Clock time under the newest slot. The live row says NOW instead.
  private var endTime: String? {
    endsSession ? lastDetection?.formatted(date: .omitted, time: .shortened) : nil
  }

  var body: some View {
    let end = endWindowIndex
    let slots = slotPeerCounts
    let summary = Self.accessibilitySummary(
      slots: slots, firstWindowIndex: firstWindowIndex, endWindowIndex: end, endsSession: endsSession,
      startTime: startTime, endTime: endTime
    )
    VStack(spacing: DS.Space.s) {
      GeometryReader { geometry in
        let barGap = DS.Size.observationChartBarGap
        HStack(alignment: .bottom, spacing: barGap) {
          ForEach(0..<Self.slotCount, id: \.self) { slot in
            Rectangle()
              .fill(Self.barColor(peerCount: slots[slot], isCurrent: slot == Self.slotCount - 1 && end != nil))
              .frame(
                width: max(0, (geometry.size.width - barGap * CGFloat(Self.slotCount - 1))
                  / CGFloat(Self.slotCount)),
                height: Self.barHeight(peerCount: slots[slot])
              )
          }
        }
        .frame(maxHeight: .infinity, alignment: .bottom)
      }
      .frame(height: 40)

      HStack {
        if let startTime {
          Text(startTime)
            .foregroundStyle(DS.Color.textSecondaryOnInk)
        }
        Spacer()
        Group {
          if let endTime {
            Text(endTime)
          } else {
            Text(endsSession ? LocalizedStringKey("END") : LocalizedStringKey("NOW"))
          }
        }
        .foregroundStyle(DS.Color.labelOnActionPrimary)
      }
      .beidTextStyle(labelStyle)
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(Text(verbatim: summary ?? ""))
    .accessibilityIdentifier("sensing.window-bars")
    .accessibilityHidden(summary == nil)
  }

  static func oldestWindowStart(endWindowIndex: Int64) -> Date {
    let seconds = TimeInterval(ClockPreflightController.barnardEngineEninSeconds)
    return Date(timeIntervalSince1970: TimeInterval(endWindowIndex - Int64(slotCount - 1)) * seconds)
  }
}

/// Keeps the existing B005 discovery list available before an event is
/// joined, and promotes an actual join refusal to frame 05d's layout.
/// A clock that is off or could not be checked is not a refusal: it stays on
/// this screen as `ClockPreflightNoticeView` above an enabled nearby list, as
/// it did before the Flat 2b redesign and as it does on Android.
struct SensingPrejoinRouter: View {
  @ObservedObject var sensing: SensingCoordinator
  let clockPreflight: ClockPreflightController

  var body: some View {
    if let reason = SensingCantJoinReason(joinRefusalKey: sensing.joinRefusalReasonKey) {
      SensingCantJoinView(
        reason: reason,
        code: sensing.joinedEventCode,
        event: nil,
        candidate: nil,
        onRetry: { sensing.retrySessionAdmissionAfterStorageFailure() }
      )
    } else {
      SensingView(sensing: sensing, clockPreflight: clockPreflight)
    }
  }
}

enum SensingCantJoinReason {
  case refused(String)

  init?(joinRefusalKey: String?) {
    guard let joinRefusalKey else { return nil }
    self = .refused(joinRefusalKey)
  }

  var status: String {
    switch self {
    case .refused: "Can't join"
    }
  }

  var isStorageRefusal: Bool {
    if case .refused("storage_recovery_required") = self { return true }
    return false
  }

  var isStorageLoading: Bool {
    if case .refused("storage_loading") = self { return true }
    return false
  }

  var title: LocalizedStringKey {
    switch self {
    case .refused(let key):
      switch key {
      case "device_key_unavailable": LocalizedStringKey(EventSigningKeyFailure.unavailable.title)
      case "storage_recovery_required": "Saved records unavailable"
      case "storage_loading": "Loading saved records"
      case "network_required": "No network connection"
      case "event_not_found": "Code not registered"
      case "code_mismatch": "Code mismatch"
      case "event_not_active": "Event not open"
      default: "Couldn't verify this event"
      }
    }
  }

  var message: LocalizedStringKey {
    switch self {
    case .refused(let key):
      switch key {
      case "device_key_unavailable":
        LocalizedStringKey(EventSigningKeyFailure.unavailable.message)
      case "storage_recovery_required":
        "beid couldn't access saved records. Try again before joining another event."
      case "storage_loading":
        "beid is loading saved records before joining another event. Please wait."
      case "network_required":
        "beid needs a connection to verify this event, and couldn't reach the network. Check your connection and try again."
      case "event_not_found":
        "No event is registered for that code. Check it with the event organizer."
      case "code_mismatch":
        "That code didn't match the event beid found. Check that you have the whole code."
      case "event_not_active":
        "That event isn't open to join right now."
      case "verification_failed":
        "beid couldn't verify that event. Check the code with the event organizer."
      default:
        "beid couldn't join that event. Check the code and try again."
      }
    }
  }
}

/// Frame 05d. The illustrated registry rows are shown only when a caller
/// supplies correlated event/candidate evidence; a real prejoin clock or
/// refusal path commonly has neither, so it never claims sample values.
struct SensingCantJoinView: View {
  let reason: SensingCantJoinReason
  let code: String?
  let event: EventSession?
  let candidate: NearbyEventCard?
  var onRetry: (() -> Void)?

  var body: some View {
    GeometryReader { geometry in
      ScrollView {
        VStack(alignment: .leading, spacing: 0) {
          Text(verbatim: event?.name ?? code ?? "Can't join")
            .beidTextStyle(DS.Font.Library.display46)
            .foregroundStyle(DS.Color.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: 220, alignment: .leading)
            .accessibilityAddTraits(.isHeader)

          if let venue = event?.venue {
            Text(verbatim: "\(venue) · found nearby")
              .beidTextStyle(DS.Font.Library.body15)
              .foregroundStyle(DS.Color.textSecondary)
              .padding(.top, DS.Space.s)
          }

          Text("Why")
            .beidTextStyle(DS.Font.Library.labelMono10)
            .foregroundStyle(DS.Color.textSecondary)
            .padding(.top, DS.Space.l)

          Text(reason.title)
            .beidTextStyle(DS.Font.Library.title19)
            .foregroundStyle(DS.Color.textPrimary)
            .padding(.top, DS.Space.s)
            .accessibilityIdentifier("scan.join-refusal")

          Text(reason.message)
            .beidTextStyle(DS.Font.Library.body15)
            .foregroundStyle(DS.Color.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.top, DS.Space.s)

          if event != nil || candidate != nil {
            eventIdentity
              .padding(.top, DS.Space.xl)
          }

          Spacer(minLength: DS.Space.xl)
          if reason.isStorageRefusal, let onRetry {
            Button(action: onRetry) {
              BeidTextControlLabel("Try again", labelColor: DS.Color.textPrimary)
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("scan.storage-retry")
          } else if !reason.isStorageLoading {
            ScanFlowEventCodeEntryLink {
              BeidTextControlLabel("Enter event code instead", labelColor: DS.Color.textPrimary)
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(.plain)
          }
        }
        .frame(minHeight: geometry.size.height, alignment: .top)
        .padding(.horizontal, DS.Space.pageMargin)
      }
      .accessibilityIdentifier("scan.cant-join")
    }
    .background(DS.Color.surfaceCanvas.ignoresSafeArea())
  }

  private var eventIdentity: some View {
    VStack(alignment: .leading, spacing: 0) {
      Text("Event identity")
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)
        .padding(.bottom, DS.Space.s)

      if let event {
        if event.identityVerification == .verified {
          identityRow("Registration", value: "Matched")
        }
        identityRow("Code", value: event.id)
      }
      if let candidate, candidate.joinActionEventCodeHashHex != nil {
        identityRow("Open to join", value: "Yes")
      }
    }
  }

  private func identityRow(_ title: String, value: String) -> some View {
    VStack(spacing: 0) {
      Rectangle()
        .fill(DS.Color.strokeHairline)
        .frame(height: DS.Size.hairline)
      HStack {
        Text(verbatim: title)
          .foregroundStyle(DS.Color.textSecondary)
        Spacer()
        Text(verbatim: value)
          .foregroundStyle(DS.Color.textPrimary)
      }
      .beidTextStyle(DS.Font.Library.labelMono10)
      .frame(minHeight: DS.Size.minHitTarget)
    }
  }
}
