// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Combine
#if DEBUG && targetEnvironment(simulator)
import notify
#endif
import SwiftUI
import UIKit

extension UIApplication: VenueIdleTimer {}

/// Screen 14's store and 14b's view model, created together so both read the
/// same `VenuePublicArtifactStore` instance.
///
/// Held by one `@StateObject`, whose autoclosure SwiftUI evaluates once per view
/// identity. The store's `init` reads — and on a decode failure quarantines —
/// its file, so it must not run on every re-init of the view struct, which a
/// `let` in the view's own `init` would do.
@MainActor
final class OrganizerToolsObjects: ObservableObject {
  let store: VenuePublicArtifactStore
  let serving: VenueSignedServingViewModel
  private var forwarding: [AnyCancellable] = []

  /// `makeServing` receives the store rather than capturing one, so the view
  /// model cannot be given a different instance from the one 14 reads.
  init(
    store: VenuePublicArtifactStore,
    makeServing: (VenuePublicArtifactStore) -> VenueSignedServingViewModel
  ) {
    self.store = store
    serving = makeServing(store)
    // 14 draws from both objects, and a nested ObservableObject does not
    // republish on its own.
    forwarding = [
      store.objectWillChange.sink { [weak self] _ in self?.objectWillChange.send() },
      serving.objectWillChange.sink { [weak self] _ in self?.objectWillChange.send() },
    ]
  }

  /// The store file `production()` uses, fixed once per process: re-entering
  /// 14 within one launch reads the same file, not a new empty one. `nil` is
  /// the store's default location.
  private static let productionStoreURL: URL? = {
    #if DEBUG
    return storeURL(arguments: ProcessInfo.processInfo.arguments)
    #else
    return nil
    #endif
  }()

  /// Every UI-test launch starts from its own empty pack file, so no UI test
  /// reads a previous launch's pack or ever writes the real file. Each call
  /// names a new file; `productionStoreURL` is what pins one per launch.
  /// Release never reads the arguments and always uses the default location.
  nonisolated static func storeURL(arguments: [String]) -> URL? {
    #if DEBUG
    guard arguments.contains("-beid-ui-test") else { return nil }
    return FileManager.default.temporaryDirectory.appendingPathComponent(
      "beid-venue-public-artifact-\(UUID().uuidString).json"
    )
    #else
    return nil
    #endif
  }

  static func production() -> OrganizerToolsObjects {
    let store = VenuePublicArtifactStore(fileURL: productionStoreURL)
    #if DEBUG && targetEnvironment(simulator)
    if ProcessInfo.processInfo.arguments.contains("-beid-ui-test"),
       ProcessInfo.processInfo.arguments.contains("-beid-venue-saved-flow") {
      return SavedVenueFlowFixture.makeTools(store: store)
    }
    #endif
    return OrganizerToolsObjects(store: store) { store in
      VenueSignedServingViewModel(
        verifier: ProductionVenueBundleVerifier(registryClient: RegistryDependencies.createClient()),
        broadcasting: BarnardVenueSignedContainerBroadcasting(),
        acquisition: VenueArtifactAcquisition(),
        store: store,
        clock: { VenueDeviceClock.read() },
        idleTimer: UIApplication.shared
      )
    }
  }

  /// Reads the store only. Nothing here fetches, verifies, writes or touches
  /// the radio.
  var savedPack: SavedPackRowState { store.savedPack }
}

/// Flat 2b screen 14. #597 withdrew the unsigned Venue device entrance;
/// venue-key configuration has no app implementation — the venue device holds
/// no key (beid#432, beid#702). The single route here is the existing verified
/// pack import and signed broadcast workflow.
struct OrganizerToolsView: View {
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @StateObject private var tools: OrganizerToolsObjects
  @State private var showVenueBroadcast = false
  @Binding private var blocksSheetDismissal: Bool

  /// The only production entry point (`AccountSheetView.swift`'s single call
  /// site is `OrganizerToolsView()`). `.production()` is an autoclosure
  /// (`StateObject`'s `wrappedValue:` init parameter), so it still runs once
  /// per view identity, not once per struct init — the same laziness
  /// `OrganizerToolsObjects.productionStoreURL`'s doc comment relies on.
  init(blocksSheetDismissal: Binding<Bool> = .constant(false)) {
    _tools = StateObject(wrappedValue: OrganizerToolsObjects.production())
    _blocksSheetDismissal = blocksSheetDismissal
  }

  /// Test-only entry: builds 14 over a caller-supplied store/view-model pair
  /// instead of `.production()`, so a unit test never touches the real
  /// device's default `Documents` store (beid#705, see also the
  /// `VenuePublicArtifactStore()` contamination this same follow-up fixed in
  /// `ProductionVenueBundleVerifierTests`).
  #if DEBUG
  init(toolsForTesting tools: OrganizerToolsObjects) {
    _tools = StateObject(wrappedValue: tools)
    _blocksSheetDismissal = .constant(false)
  }
  #endif

  private var serving: VenueSignedServingViewModel { tools.serving }

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 0) {
        Text("Tools for the venue side. Participants never need these.")
          .beidTextStyle(DS.Font.Library.body15)
          .foregroundStyle(DS.Color.textSecondary)
          .padding(.bottom, DS.Space.m)

        Rectangle()
          .fill(DS.Color.strokeHairline)
          .frame(height: DS.Size.hairline)
        Button {
          showVenueBroadcast = true
        } label: {
          venueBroadcastLabel
          .foregroundStyle(DS.Color.textPrimary)
          .frame(minHeight: DS.Size.listRowMinHeight)
          .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(.SharedTexts.venueTitle)
        .accessibilityValue(Text(statusLabel))
        .accessibilityIdentifier("organizer.venueBroadcast")
        Rectangle()
          .fill(DS.Color.strokeHairline)
          .frame(height: DS.Size.hairline)
        savedPackSection
      }
      .padding(.top, DS.Layout.utilityContentTopInset)
      .frame(maxWidth: DS.Layout.stateContentMaxWidth, alignment: .leading)
      .padding(.horizontal, DS.Space.pageMargin)
      .frame(maxWidth: .infinity)
    }
    .background(DS.Color.surfaceCanvas)
    .navigationBarTitleDisplayMode(.inline)
    .navigationDestination(isPresented: $showVenueBroadcast) {
      VenueSignedServingView(viewModel: serving)
    }
    .onReceive(serving.$status) { status in
      if case .serving = status {
        blocksSheetDismissal = true
      } else {
        blocksSheetDismissal = false
      }
    }
    .toolbarBackground(DS.Color.surfaceCanvas, for: .navigationBar)
    .toolbarColorScheme(.light, for: .navigationBar)
  }

  /// The status stands beside the title. With larger text it moves below as
  /// soon as the title and the status no longer fit on one line each, because
  /// two narrow columns would break their words.
  @ViewBuilder
  private var venueBroadcastLabel: some View {
    if dynamicTypeSize <= .large {
      venueBroadcastRow
    } else {
      ViewThatFits(in: .horizontal) {
        venueBroadcastRow
        VStack(alignment: .leading, spacing: DS.Space.xs) {
          venueBroadcastTitle
          HStack(alignment: .center, spacing: DS.Space.s) {
            venueBroadcastDetail
            Spacer(minLength: DS.Space.s)
            venueBroadcastArrow
          }
          // On two lines at most, a long word shrinks instead of breaking.
          venueBroadcastStatus
            .lineLimit(2)
            .minimumScaleFactor(0.5)
        }
        .padding(.vertical, DS.Space.s)
      }
    }
  }

  private var venueBroadcastRow: some View {
    HStack(alignment: .center, spacing: DS.Space.s) {
      VStack(alignment: .leading, spacing: DS.Space.xs) {
        venueBroadcastTitle
        // The detail wraps, so its length must not decide which layout fits.
        venueBroadcastDetail.frame(idealWidth: 0, alignment: .leading)
      }
      Spacer(minLength: DS.Space.s)
      venueBroadcastStatus
      venueBroadcastArrow
    }
  }

  private var venueBroadcastTitle: some View {
    Text(.SharedTexts.venueTitle).beidTextStyle(DS.Font.Library.title17)
  }

  private var venueBroadcastDetail: some View {
    Text("Check a saved pack or add a new one to broadcast.")
      .beidTextStyle(DS.Font.Library.body13)
      .foregroundStyle(DS.Color.textSecondary)
  }

  private var venueBroadcastStatus: some View {
    Text(statusLabel)
      .beidTextStyle(DS.Font.Library.labelMono10)
      .foregroundStyle(DS.Color.textSecondary)
  }

  private var venueBroadcastArrow: some View {
    Text(verbatim: "→")
      .beidTextStyle(DS.Font.Library.labelMono11)
      .accessibilityHidden(true)
  }

  private var statusLabel: LocalizedStringResource {
    if case .serving = serving.status { return .SharedTexts.venueRequested }
    return "Not broadcasting"
  }

  // MARK: - Saved pack (beid#702)

  /// Figma 14's `VENUE KEY` block, renamed for what it holds: a heading, a
  /// STATUS row and value rows. A row with no value is left out rather than
  /// shown empty.
  private var savedPackSection: some View {
    VStack(alignment: .leading, spacing: 0) {
      Text(
        "Saved pack",
        comment: "Section heading on Organizer tools for the venue pack stored on this device. Not a key: the venue device holds no key."
      )
        .beidTextStyle(DS.Font.Library.labelMono10)
        .foregroundStyle(DS.Color.textSecondary)
        .accessibilityAddTraits(.isHeader)
        .accessibilityIdentifier("organizer.savedPack.heading")
        .padding(.top, DS.Space.xl)
        .padding(.bottom, DS.Space.s)
      savedPackHairline
      if savedPackIsEmpty {
        BeidEmptyState(
          text: savedPackStatusLabel, description: savedPackNote.map { Text($0) },
          titleIdentifier: "organizer.savedPack.status", descriptionIdentifier: "organizer.savedPack.note"
        )
      } else {
        savedPackRow(Text("Status")) {
          savedPackStatusLabel
            .beidTextStyle(DS.Font.Library.labelMono11)
            .accessibilityIdentifier("organizer.savedPack.status")
        }
      }
      switch savedPack {
      case .saved(let source, let storedAt):
        sourceRow(source)
        savedPackRow(
          Text("Saved", comment: "Row label: the date and time the venue pack was stored on this device.")
        ) {
          Text(verbatim: storedAt.formatted(date: .abbreviated, time: .shortened))
            .beidTextStyle(DS.Font.Library.labelMono11Time)
            .accessibilityIdentifier("organizer.savedPack.storedAt")
        }
      case .notSaved(let source):
        sourceRow(source)
      case .unreadable, .none:
        EmptyView()
      }
      if !savedPackIsEmpty, let note = savedPackNote {
        Text(note)
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .fixedSize(horizontal: false, vertical: true)
          .accessibilityIdentifier("organizer.savedPack.note")
          .padding(.top, DS.Space.m)
      }
      if tools.savedPack.hasPack {
        Button {
          serving.requestSavedPackCheckOnOpen()
          showVenueBroadcast = true
        } label: {
          BeidTextControlLabel("Check saved pack")
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("organizer.checkSavedPack")
        .padding(.top, DS.Space.s)
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("organizer.savedPack")
  }

  private func sourceRow(_ source: String) -> some View {
    savedPackRow(Text("Source")) {
      Text(verbatim: source)
        .beidTextStyle(DS.Font.Library.labelMono11Time)
        .accessibilityIdentifier("organizer.savedPack.source")
    }
  }

  /// The same key/value row 14b draws, without any control in it.
  ///
  /// `key` takes a `Text` rather than a `LocalizedStringKey` so each call
  /// site can attach its own translator `comment:` directly on the `Text(_:
  /// comment:)` literal it passes in — a `comment:` threaded through this
  /// shared helper's own `Text(key)` would not be the extraction site Xcode
  /// looks for (docs/localization-process.md).
  private func savedPackRow<Value: View>(_ key: Text, @ViewBuilder value: () -> Value) -> some View {
    VStack(spacing: 0) {
      HStack(alignment: .center, spacing: DS.Space.s) {
        key
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondary)
        Spacer(minLength: DS.Space.s)
        value()
          .foregroundStyle(DS.Color.textPrimary)
          .multilineTextAlignment(.trailing)
      }
      .frame(minHeight: DS.Size.keyValueRowMinHeight)
      savedPackHairline
    }
  }

  private var savedPackHairline: some View {
    Rectangle().fill(DS.Color.strokeHairline).frame(height: DS.Size.hairline)
  }

  private var savedPackStatusLabel: Text {
    switch savedPack {
    case .notSaved: return Text("Not saved")
    case .saved:
      return Text(
        "Saved on this device",
        comment: "Status of the stored venue pack: it was written to this device's storage. Not a claim that it was checked or is broadcasting."
      )
    case .unreadable:
      return Text(
        "Could not read",
        comment: "Status of the stored venue pack: the stored file could not be read and was set aside."
      )
    case .none:
      return Text(
        "No saved pack",
        comment: "Status of the stored venue pack: nothing is stored on this device."
      )
    }
  }

  private var savedPackIsEmpty: Bool {
    switch savedPack {
    case .none, .unreadable: return true
    case .saved, .notSaved: return false
    }
  }

  private var savedPackNote: LocalizedStringKey? {
    switch savedPack {
    case .notSaved: return "This pack could not be saved. It stays on this device only until the app closes."
    case .saved: return "A saved pack is checked again every time it is loaded."
    case .unreadable: return "This pack could not be read."
    case .none: return nil
    }
  }

  private var savedPack: SavedPackRowState {
    savedPackFixture ?? tools.savedPack
  }

  /// Test-only seam onto `savedPack`: the value this view actually renders,
  /// fixture included. Exists so a unit test can pin that the no-fixture
  /// production path renders `tools.savedPack` — nothing built on
  /// `OrganizerToolsObjects` directly exercises this view's own
  /// `savedPackFixture ?? tools.savedPack` expression (beid#705).
  #if DEBUG
  var savedPackForTesting: SavedPackRowState { savedPack }
  #endif

  // A display-only, two-argument Debug gate, the same shape as 14b's
  // `-beid-venue-frame`. It replaces what this area DRAWS and nothing else: it
  // writes no store file, and no fixture value reaches the view model, the
  // verifier, acquisition or the radio. No fixture is recognized in Release.
  private var savedPackFixture: SavedPackRowState? {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test"),
      let index = arguments.firstIndex(of: "-beid-organizer-frame"),
      arguments.indices.contains(index + 1) else { return nil }
    let source = "link, bundle from organizer.eth"
    switch arguments[index + 1] {
    case "14-saved": return .saved(source: source, storedAt: Date(timeIntervalSince1970: 1_790_000_000))
    case "14-not-saved": return .notSaved(source: source)
    default: return nil
    }
    #else
    return nil
    #endif
  }
}

#if DEBUG && targetEnvironment(simulator)
/// Exercises the real organizer route and view model without a registry or BLE.
@MainActor
private final class SavedVenueFlowFixture: VenueBundleVerifying, VenueSignedContainerBroadcasting,
  VenueArtifactAcquiring {
  private let artifact = VenuePublicArtifact(bundleBytes: Data([1]), handoffBytes: Data([2]))
  private let identity = VenueArtifactIdentity(
    eventIdHex: String(repeating: "a", count: 64), definitionSequence: 1,
    bundleDigestHex: String(repeating: "b", count: 64)
  )
  var onState: ((VenueRadioUpdate) -> Void)?
  private var registryIsReachable = true
  /// The refresh that follows Start finds a pack that cannot be saved.
  private let refreshIsNotSaved = ProcessInfo.processInfo.arguments.contains("-beid-venue-refresh-not-saved")

  /// Problems that a UI test sends while the broadcast runs.
  private func listenForProblems() {
    for name in ["radio-off", "registry-off", "registry-on"] {
      var token: Int32 = 0
      _ = notify_register_dispatch("org.levarac.beid.ui-test.venue.\(name)", &token, .main) { [weak self] _ in
        MainActor.assumeIsolated {
          switch name {
          case "radio-off": self?.onState?(VenueRadioUpdate(state: .failed, failure: .bluetoothUnavailable)!)
          case "registry-off": self?.registryIsReachable = false
          default: self?.registryIsReachable = true
          }
        }
      }
    }
  }

  static func makeTools(store: VenuePublicArtifactStore) -> OrganizerToolsObjects {
    let fixture = SavedVenueFlowFixture()
    fixture.listenForProblems()
    let now = Date()
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    var refreshSource: VenueRefreshSource?
    var store = store
    if fixture.refreshIsNotSaved {
      let source = URL(string: "https://venue.example/pack")!
      refreshSource = .paired(bundle: source, handoff: source)
      try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      store = VenuePublicArtifactStore(fileURL: folder.appendingPathComponent("artifact.json"))
    }
    store.store(VenuePublicArtifactRecord(
      bundleBytes: fixture.artifact.bundleBytes, handoffBytes: fixture.artifact.handoffBytes,
      sourceDescription: "Simulator fixture", storedAt: now, refreshSource: refreshSource
    ))
    // Every later save fails without its folder.
    if fixture.refreshIsNotSaved { try? FileManager.default.removeItem(at: folder) }
    return OrganizerToolsObjects(store: store) { store in
      VenueSignedServingViewModel(
        verifier: fixture, broadcasting: fixture, acquisition: fixture, store: store,
        clock: { .available(unixSeconds: Int64(Date().timeIntervalSince1970)) }
      )
    }
  }

  func importBundle(bundleBytes: Data, handoffBytes: Data) async -> VenueImportResult {
    guard bundleBytes == artifact.bundleBytes, handoffBytes == artifact.handoffBytes else {
      return .rejected(.malformedOrOutOfBounds)
    }
    // A pack that ends within a minute is refreshed as soon as it is on the radio.
    return .imported(VenueImportedBundle(
      identity: identity, publicArtifact: artifact,
      broadcastUntilUnixSeconds: refreshIsNotSaved ? Int64(Date().timeIntervalSince1970) + 60 : nil
    ))
  }

  func evaluate(_ imported: VenueImportedBundle, clock: VenueClockReading) async -> VenueServingDecision {
    guard case .available(let now) = clock else {
      return .blocked(VenueServingRejection(reason: .clockUnavailable)!)
    }
    guard registryIsReachable else { return .blocked(VenueServingRejection(reason: .registryUnavailable)!) }
    let hasLongName = ProcessInfo.processInfo.arguments.contains("-beid-venue-long-name")
    return .permitted(VenueServingContractTestFactory.permit(
      identity: imported.identity, container: Data([3]),
      displayName: hasLongName
        ? "International Community Gathering and Open Technology Festival of Greater Tokyo 2026" : "Simulator Venue Event",
      payloadDigestHex: "fixture", currentEnin: 1, startAtUnixSeconds: now, stopAtUnixSeconds: now + 300
    ))
  }

  func installAndStart(_ permit: VenueServePermit) throws {
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-venue-radio-waiting") {
      onState?(VenueRadioUpdate(state: .waitingForBluetooth)!)
      return
    }
    if arguments.contains("-beid-venue-radio-failed") {
      onState?(VenueRadioUpdate(state: .failed, failure: .advertiseFailed)!)
      return
    }
    onState?(VenueRadioUpdate(state: .advertisingRequested)!)
  }

  func clearAndStop() {
    onState?(VenueRadioUpdate(state: .stopped)!)
  }

  func acquire(bundleSource: URL, handoffSource: URL) async throws -> VenuePublicArtifact {
    if refreshIsNotSaved { return artifact }
    throw VenueAcquisitionFailure.transportFailure
  }

  func acquireBundle(bundleSource: URL) async throws -> Data {
    throw VenueAcquisitionFailure.transportFailure
  }
}
#endif
