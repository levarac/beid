// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import os

enum VenueBundleURLTemplate {
  static let placeholder = "{eventId}"

  /// Builds only an HTTPS URL for the canonical 32-byte event id. The id is
  /// already URL-safe hex; validating it here prevents a routing hint or an
  /// arbitrary template value from becoming an acquisition source.
  static func normalizedEventId(_ eventIdHex: String) -> String {
    eventIdHex.hasPrefix("0x") || eventIdHex.hasPrefix("0X")
      ? String(eventIdHex.dropFirst(2)).lowercased()
      : eventIdHex.lowercased()
  }

  static func url(template: String, eventIdHex: String) -> URL? {
    let normalized = normalizedEventId(eventIdHex)
    guard normalized.count == 64,
      normalized.allSatisfy({ $0.isHexDigit }),
      template.contains(placeholder),
      let result = URL(string: template.replacingOccurrences(of: placeholder, with: normalized)),
      result.scheme?.lowercased() == "https",
      result.host != nil else { return nil }
    return result
  }
}

/// Fires once at an absolute instant. Injected so tests reach expiry without
/// sleeping, and so the production timer is the only thing here that knows
/// about wall-clock scheduling.
@MainActor
protocol VenueExpiryScheduling: AnyObject {
  /// `stopAtUnixSeconds` is EXCLUSIVE and comes from the permit. Nothing here
  /// recomputes an ENIN boundary or rounds the instant; it only waits for it.
  func schedule(stopAtUnixSeconds: Int64, now: Int64, fire: @escaping @MainActor () async -> Void)
  func cancel()
}

@MainActor
final class VenueExpiryTimer: VenueExpiryScheduling {
  private var task: Task<Void, Never>?

  func schedule(stopAtUnixSeconds: Int64, now: Int64, fire: @escaping @MainActor () async -> Void) {
    cancel()
    let (difference, overflow) = stopAtUnixSeconds.subtractingReportingOverflow(now)
    let seconds = stopAtUnixSeconds <= now ? 0 : (overflow ? Int64.max : difference)
    // The instant is exclusive, so an already-reached deadline fires at once
    // rather than being nudged forward to make it schedulable.
    guard seconds > 0 else {
      task = Task {
        guard !Task.isCancelled else { return }
        await fire()
      }
      return
    }
    task = Task { [weak self] in
      let nanos = UInt64(seconds).multipliedReportingOverflow(by: 1_000_000_000)
      try? await Task.sleep(nanoseconds: nanos.overflow ? UInt64.max : nanos.partialValue)
      guard !Task.isCancelled else { return }
      self?.task = nil
      await fire()
    }
  }

  func cancel() {
    task?.cancel()
    task = nil
  }
}

/// What the organizer screen is currently showing.
///
/// `imported` deliberately carries an identity and NO display name. A receipt
/// verifies identity, not a schedule, and `EventDefinitionV1` contains no name
/// at all — the name exists only on an SDK-verified permit. A case here that
/// could hold a name would be a case that invites presenting a receipt as
/// ready, so the type refuses to hold one.
/// Why a pasted or scanned venue link never became a request.
///
/// Deliberately its own type, beside `VenueAcquisitionFailure` and
/// `VenueImportFailure` rather than folded into either. Nothing was fetched and
/// nothing was verified, so an operator holding a mistyped link must not be told
/// that a bundle was rejected — the link never named one.
enum VenueLinkFailure: String, CaseIterable, Hashable {
  /// No absolute URI before the `#`, no fragment, or a fragment that is not the
  /// base64url of a `VenueHandoffV1`. The shared decoder decides all three.
  case malformedLink
  /// A six-field handoff. It is valid, and it names no bundle, so this screen has
  /// nothing to fetch. `venue-bundle.md` makes label 7 optional on purpose.
  case missingBundleUrl
  /// The handoff's `bundleUrl` is syntactically a URI but not one this app fetches.
  case unsupportedBundleUrl
}

private extension VenueImportFailure {
  var packSaveCode: String {
    switch self {
    case .malformedOrOutOfBounds: "malformed_or_out_of_bounds"
    case .handoffMismatch: "handoff_mismatch"
    case .unsupportedDeployment: "deployment_mismatch"
    case .registryUnavailable: "registry_unavailable"
    case .registrySourceMismatch: "registry_source_mismatch"
    case .anchoredRecordMissing: "definition_not_registered"
    case .definitionRejected: "invalid_definition"
    case .gatedEventUnsupported: "gated_event_unsupported"
    }
  }
}

enum VenueServingStatus: Equatable {
  case idle
  case acquiring
  case importing
  /// Identity verified. NOT a claim that serving is possible, permitted or
  /// scheduled — nothing may be installed from this state.
  case imported(VenueArtifactIdentity)
  case evaluating(VenueArtifactIdentity)
  case ready(displayName: String, stopAtUnixSeconds: Int64)
  /// The only state that means bytes were handed to the radio. Its facts are
  /// copied from the permit and never recomputed.
  case serving(displayName: String, stopAtUnixSeconds: Int64)
  case blocked(VenueServingRejection)
  case importRejected(VenueImportFailure)
  case acquisitionFailed(VenueAcquisitionFailure)
  /// The radio refused the bytes. Kept separate from `blocked` so an effect
  /// failure is never displayed as a verification verdict the verifier never
  /// issued.
  case radioRefused(VenueRadioFailure)
}

enum VenueRefreshFailure: Equatable {
  case noUpdateSource
  case acquisition(VenueAcquisitionFailure)
  case rejected(VenueImportFailure)
  case anotherEvent
  case blocked(VenueServingBlock)
}

// MARK: - Refresh diagnostics (beid#589)

/// Which step of a pack refresh failed.
enum VenueRefreshStage: String, CaseIterable, Hashable {
  /// The selected pack has no recorded source to fetch again.
  case source
  /// Fetching the public artifacts from the recorded source.
  case acquisition
  /// Identity verification of the fetched artifacts.
  case importing = "import"
  /// The fetched pack verified, but for a different event.
  case eventMatch = "event_match"
  /// The fetched pack has no permit for the current time.
  case evaluation
}

/// What started a refresh.
enum VenueRefreshTrigger: String, CaseIterable, Hashable {
  /// The renewal timer, 60 seconds before the loaded chain ends.
  case scheduled
  /// The loaded chain reached its end.
  case expiry
  /// A re-evaluation (for example on return to the foreground or after a
  /// clock change) found a stale definition, an expired permit or no current
  /// envelope while broadcasting was still wanted, so the recorded source is
  /// fetched once more.
  case recovery
  /// The operator pressed Check for pack update.
  case manual
}

/// One diagnostic record. Every value is a fixed category: no URL, key,
/// event id, digest, display name or payload byte is ever part of it.
enum VenueRefreshDiagnostic: Equatable {
  case refreshFailed(trigger: VenueRefreshTrigger, stage: VenueRefreshStage, category: String)
  /// A permit that was on the radio (serving) reached its exclusive stop and
  /// was cleared. A prepared permit that never passed Start is not recorded:
  /// nothing was broadcasting. `chainEnded` says whether the loaded signed
  /// chain ended too; if it did and a source is recorded, that source is
  /// re-fetched, and without a source nothing is fetched and the stop stands.
  /// If the chain has not ended, the next lease is re-evaluated from the
  /// loaded chain without a fetch.
  case stoppedAtExpiry(chainEnded: Bool, hasRefreshSource: Bool)
}

extension VenueRefreshFailure {
  var diagnosticStage: VenueRefreshStage {
    switch self {
    case .noUpdateSource: .source
    case .acquisition: .acquisition
    case .rejected: .importing
    case .anotherEvent: .eventMatch
    case .blocked: .evaluation
    }
  }

  var diagnosticCategory: String {
    switch self {
    case .noUpdateSource: "noUpdateSource"
    case .acquisition(let failure): failure.rawValue
    case .rejected(let failure): failure.rawValue
    case .anotherEvent: "anotherEvent"
    case .blocked(let block): block.rawValue
    }
  }
}

@MainActor
protocol VenueRefreshDiagnosticsRecording: AnyObject {
  func record(_ diagnostic: VenueRefreshDiagnostic)
}

/// Production sink: the unified log, subsystem `org.levarac.beid`, category
/// `venue-refresh`. Read it with
/// `log show --predicate 'subsystem == "org.levarac.beid" AND category == "venue-refresh"'`.
@MainActor
final class VenueRefreshLog: VenueRefreshDiagnosticsRecording {
  private static let log = Logger(subsystem: "org.levarac.beid", category: "venue-refresh")

  func record(_ diagnostic: VenueRefreshDiagnostic) {
    switch diagnostic {
    case let .refreshFailed(trigger, stage, category):
      Self.log.error(
        "venue_refresh failed trigger=\(trigger.rawValue, privacy: .public) stage=\(stage.rawValue, privacy: .public) category=\(category, privacy: .public)"
      )
    case let .stoppedAtExpiry(chainEnded, hasRefreshSource):
      Self.log.notice(
        "venue_serving stopped_at_expiry chain_ended=\(chainEnded, privacy: .public) refresh_source=\(hasRefreshSource, privacy: .public)"
      )
    }
  }
}

@MainActor
protocol VenueIdleTimer: AnyObject {
  var isIdleTimerDisabled: Bool { get set }
}

/// Drives the signed venue-serving screen (beid#432).
///
/// The rules this type exists to keep, none of which are defensive:
///
/// - It never derives an event id, digest, window or deadline. Every such
///   fact is copied off a permit, which is the only thing that fixes them.
/// - Import success is identity, never permission. Only `evaluate` returning
///   a permit reaches `installAndStart`.
/// - A stored artifact is re-imported and re-evaluated from its public bytes.
///   No receipt and no permit is ever restored.
/// - Every invalidating transition clears the radio FIRST and bumps the
///   request generation, so a late async completion cannot install bytes for
///   a request that has already been superseded.
@MainActor
final class VenueSignedServingViewModel: ObservableObject {
  @Published private(set) var status: VenueServingStatus = .idle
  @Published private(set) var radio: VenueRadioUpdate
  @Published private(set) var storedSourceDescription: String?
  @Published private(set) var refreshFailure: VenueRefreshFailure?
  @Published private(set) var isRefreshing = false
  @Published private(set) var noNewerPack = false

  /// A started broadcast that nobody stopped is off, and the app brings it
  /// back by itself: a check runs, or the next one is planned. Computed from
  /// those two, so it cannot last longer than they do.
  var isInterrupted: Bool {
    didRequestBroadcast && servingPermitIdentity == nil && (recheck != nil || recheckIsPlanned)
  }

  var isRechecking: Bool { recheck != nil }

  /// The one running check of the loaded pack, from before the radio is
  /// cleared to its result, with the fetch of a newer pack in between. A newer
  /// check takes its place, and the older one then ends without effect.
  @Published private var recheck: UUID? {
    didSet { updateIdleTimer() }
  }

  /// True only while `expiry` holds the time of the next check.
  @Published private var recheckIsPlanned = false {
    didSet { updateIdleTimer() }
  }

  /// Short enough that a venue phone is back soon after the network is, long
  /// enough to stay at two registry checks a minute during an outage.
  static let registryRecheckSeconds: Int64 = 30

  /// The event id the pasted link's own fragment named, published the moment the
  /// fragment decodes and before anything is fetched.
  ///
  /// Distinct from `servingEventIdHex`, which is copied off an installed permit.
  /// This one is only what the operator was handed: it says which event the link
  /// claims, not that the claim was verified. Issue #597 asks for it because
  /// Supply was previously silent, so a venue operator could not tell a link that
  /// decoded from one that did nothing.
  @Published private(set) var linkEventIdHex: String?

  /// Why the last link was refused, or nil.
  ///
  /// Deliberately NOT a `VenueServingStatus` case. A refused link is a fact about
  /// the text field, not about what the radio is doing: an operator already
  /// serving who fumbles a paste must keep serving. Routing this through `status`
  /// would have put a bad paste on the same path as a verdict, and every
  /// invalidating status transition clears the radio first — so a typo would have
  /// taken an event off the air, which is the accident class beid#597 exists to
  /// remove rather than relocate.
  @Published private(set) var linkFailure: VenueLinkFailure?

  private let verifier: any VenueBundleVerifying
  private var broadcasting: any VenueSignedContainerBroadcasting
  private let acquisition: any VenueArtifactAcquiring
  private let store: VenuePublicArtifactStore
  private let clock: () -> VenueClockReading
  private let expiry: any VenueExpiryScheduling
  private let renewal: any VenueExpiryScheduling
  private let diagnostics: any VenueRefreshDiagnosticsRecording
  private var renewalTask: Task<Void, Never>?
  private var renewalID = UUID()
  private var scheduledRenewalEnd: Int64?
  private let canonicalEventIdHex: String?
  private let bundleURLTemplate: String?
  private let requiresStartConfirmation: Bool
  private let idleTimer: (any VenueIdleTimer)?
  private var previousIdleTimerDisabled: Bool?
  private var screenIsActive = false
  private var wantsBroadcasting: Bool
  private var preparedPermit: VenueServePermit?

  /// The effect lease and selected workflow have different lifetimes.
  /// Background revokes a lease but retains the selected public artifact.
  private var generation = UUID()

  private enum Stage { case acquiring, importing, evaluating, parked, settled }
  private struct Workflow {
    let id = UUID()
    var artifact: VenuePublicArtifact?
    var receipt: VenueImportedBundle?
    var expectedCanonicalEventIdHex: String?
    var stage: Stage
    var refreshSource: VenueRefreshSource?
    // An unfinished check can still permit this selection on a later attempt.
    var pendingSave: (source: String, broadcastWasStarted: Bool)?
    /// This pack got an answer and was refused, so its broadcast has ended.
    /// Later checks of it are not repeated on their own.
    var refused = false
  }
  private var workflow: Workflow?
  private var activeOperation: UUID?
  private var operationTask: Task<Void, Never>?
  private var isBackgrounded = false
  private var sessionActive = true
  private var screenIsOpen = false
  private var checkSavedPackOnOpenRequested = false

  @Published private(set) var hasUnsavedArtifact = false
  /// The event of the started broadcast. It stays while a problem takes the
  /// permit away, until the broadcast is stopped or another pack is loaded.
  @Published private(set) var startedEventName: String? {
    didSet { if showsFullScreen { fullScreenWasUsed = true } }
  }

  var didRequestBroadcast: Bool { startedEventName != nil }

  /// The sheet sets this: its window is wide, and no scanner is in the way.
  @Published var windowFitsFullScreen = false {
    didSet { if showsFullScreen { fullScreenWasUsed = true } }
  }
  private var fullScreenWasUsed = false
  private var shownScreens: Set<BroadcastScreen> = []
  private var appearanceCount = 0

  /// A started broadcast fills a wide window until it is stopped, also while
  /// a problem interrupts it.
  var showsFullScreen: Bool { windowFitsFullScreen && didRequestBroadcast }

  var savedPack: SavedPackRowState { store.savedPack }

  private var canCheckOnOpen: Bool {
    guard activeOperation == nil, store.record != nil else { return false }
    if case .serving = status { return false }
    return true
  }

  /// The event of the permit that reached `installAndStart`, shown beside the
  /// display name while serving (beid#531). Read off the installed permit, not
  /// the import receipt: the permit is what is actually on the air, and the
  /// operator needs this value precisely to tell one event's pack from
  /// another's at the same venue.
  var servingEventIdHex: String? {
    guard case .serving = status else { return nil }
    return servingPermitIdentity?.eventIdHex
  }

  /// Tracks the installed permit until the radio is cleared. A renewal may
  /// spend time checking its replacement after this lease has ended.
  private var servingPermitIdentity: VenueArtifactIdentity? {
    didSet { updateIdleTimer() }
  }
  private var currentPermitEnd: Int64?
  private var installedRelayHopCount: Int?

  var broadcastUntilUnixSeconds: Int64? {
    workflow?.receipt?.broadcastUntilUnixSeconds ?? currentPermitEnd
  }

  var registrarHex: String? { workflow?.receipt?.registrarHex }
  var loadedIdentity: VenueArtifactIdentity? { workflow?.receipt?.identity }
  var relayHopCount: Int? { preparedPermit?.relayHopCount ?? installedRelayHopCount }

  var canonicalEventIdHexForAcquisition: String? { canonicalEventIdHex }

  private var eligible: Bool { sessionActive && !isBackgrounded }

  init(
    verifier: any VenueBundleVerifying,
    broadcasting: any VenueSignedContainerBroadcasting,
    acquisition: any VenueArtifactAcquiring,
    store: VenuePublicArtifactStore,
    clock: @escaping () -> VenueClockReading,
    expiry: (any VenueExpiryScheduling)? = nil,
    renewal: (any VenueExpiryScheduling)? = nil,
    diagnostics: (any VenueRefreshDiagnosticsRecording)? = nil,
    requiresStartConfirmation: Bool = true,
    canonicalEventIdHex: String? = nil,
    bundleURLTemplate: String? = nil,
    idleTimer: (any VenueIdleTimer)? = nil
  ) {
    self.verifier = verifier
    self.broadcasting = broadcasting
    self.acquisition = acquisition
    self.store = store
    self.clock = clock
    self.canonicalEventIdHex = canonicalEventIdHex
    self.bundleURLTemplate = bundleURLTemplate
    self.requiresStartConfirmation = requiresStartConfirmation
    self.idleTimer = idleTimer
    // The contract harness can enter with an already-confirmed operator intent.
    // Production always uses the default and requires the visible Start action.
    wantsBroadcasting = !requiresStartConfirmation
    // `VenueExpiryTimer` is `@MainActor`; a default-argument expression is not
    // evaluated in the initializer's own isolation, so the default is
    // constructed here in the (main-actor) init body instead of as a parameter
    // default. Same trap `VenueDeviceOrganizerViewModel` documents for
    // `VenueDeviceAssignmentStore`.
    self.expiry = expiry ?? VenueExpiryTimer()
    self.renewal = renewal ?? VenueExpiryTimer()
    self.diagnostics = diagnostics ?? VenueRefreshLog()
    // A view model starts stopped; nothing is on the air until a permit is.
    radio = VenueRadioUpdate(state: .stopped)!
    storedSourceDescription = store.record?.sourceDescription
    self.broadcasting.onState = { [weak self] update in
      self?.handleRadioUpdate(update)
    }
  }

  /// Guards against a `clearAndStop()` whose own `onState` reports `.failed`.
  /// The scripted fake emits `.stopped` there, but the port does not promise
  /// that, and without this a production adapter that reported a failure while
  /// being cleared would drive this handler into unbounded recursion.
  private var isHandlingRadioFailure = false

  /// Suppresses callbacks caused by our own clear. A `.stopped` update from
  /// the SDK while serving is otherwise an external loss of the radio.
  private var isClearingRadio = false

  /// True only for the duration of `installAndStart`.
  ///
  /// The radio can fail SYNCHRONOUSLY inside that call — barnard reports
  /// `bluetooth_not_ready` inline, with no dispatch, and `startAdvertise()`
  /// cannot throw — so the handler runs while `install` is still between its
  /// call and its `status = .serving`. Nothing is `.serving` yet at that
  /// instant, which is precisely why the failure cannot be handled by the
  /// same state test the asynchronous case uses.
  private var isInstalling = false

  /// A failure that arrived during `installAndStart`, for `install` to act on
  /// once the call returns.
  ///
  /// Recorded rather than acted on immediately so the teardown does not run
  /// underneath a call that has not returned yet, and so `install` never sets
  /// `.serving` over it. The alternative — setting `.serving` BEFORE the call
  /// so the ordinary guard catches it — was rejected: it would display
  /// serving before any byte reached the radio, trading a false negative for
  /// a false positive in the one display beid#531 relies on.
  private var pendingInstallFailure: VenueRadioFailure?

  /// The radio's state is always recorded. A FAILURE additionally tears down
  /// the serving state, because the screen is the only thing telling the
  /// operator whether this device is actually serving.
  ///
  /// The operator checks the event identity before pressing Start (14b).
  /// The status display remains a safety control after that action. Leaving
  /// `status` on `.serving` after the radio died would make the control lie in
  /// the direction hardest to notice: the operator believes they are serving,
  /// attendees cannot join, and nothing on screen disagrees.
  private func handleRadioUpdate(_ update: VenueRadioUpdate) {
    radio = update
    guard !isClearingRadio else { return }
    if update.state == .stopped {
      guard case .serving = status else { return }
      invalidate()
      status = .idle
      return
    }
    guard update.state == .failed, let failure = update.failure else { return }
    if isInstalling {
      // Arrived from inside `installAndStart`, which has not returned. Hand it
      // to `install` rather than tearing down under a call still in progress;
      // `install` takes its failure path instead of claiming `.serving`.
      pendingInstallFailure = failure
      return
    }
    // Only a device that believes it is serving has anything to tear down.
    // This handler is long-lived and fires outside any request, so a late
    // failure can also arrive after an explicit stop or onto a blocked
    // screen; there it must not overwrite a verdict the verifier issued or an
    // idle state the operator chose.
    //
    // The cost of this rule, stated because it is a real one: the port
    // carries no request id, so a failure belonging to a PREVIOUS permit that
    // arrives after a newer one installed will tear the newer one down. That
    // is the over-eager direction, and it is the safe one — it ends in a
    // visible `.radioRefused` the operator can retry from, never in bytes
    // left on the air or a screen claiming to serve.
    guard case .serving = status else { return }
    guard !isHandlingRadioFailure else { return }
    isHandlingRadioFailure = true
    defer { isHandlingRadioFailure = false }

    // `invalidate()` rather than a hand-rolled sequence: it already clears the
    // radio BEFORE bumping the generation, in that order and for the reason
    // documented on it, and cancels the permit's deadline. Clearing it here
    // also re-enters this handler with `.stopped`, which is why `radio` is
    // reassigned afterwards rather than before -- otherwise that re-entrant
    // `.stopped` would be the last write and the radio would read as stopped
    // while the status reported a failure.
    invalidate()
    radio = VenueRadioUpdate(state: .failed, failure: failure)!
    // Report the effect failure as itself, never as a verification verdict --
    // the same separation the synchronous install-failure path keeps.
    status = .radioRefused(failure)
    // The current selected workflow is deliberately NOT cleared. A radio failure is not an
    // operator stop, so a later foreground return or clock change may retry.
    //
    // What makes that retry safe is the `pendingInstallFailure` check in
    // `install`, NOT this handler. On a retry against a still-dead radio,
    // barnard reports the constraint synchronously from inside
    // `installAndStart` and this handler is not the code that acts on it —
    // nothing is `.serving` at that instant. An earlier version of this
    // comment claimed the retry "reports itself again" through here, which
    // was false in exactly the path it was defending: the failure was
    // recorded and then stepped over, and `.serving` was displayed against a
    // dead radio on every retry after the first.
  }

  // MARK: - Workflow ownership

  /// Superseding an operation revokes its local authority without waiting for
  /// its network callback. Cancellation of cooperative ports releases resources.
  private func select(_ artifact: VenuePublicArtifact?, stage: Stage, expectedCanonicalEventIdHex: String? = nil) -> UUID {
    cancelRenewal()
    refreshFailure = nil
    currentPermitEnd = nil
    wantsBroadcasting = !requiresStartConfirmation
    startedEventName = nil
    invalidate()
    abandonOperation()
    workflow = Workflow(artifact: artifact, receipt: nil, expectedCanonicalEventIdHex: expectedCanonicalEventIdHex, stage: stage)
    return workflow!.id
  }

  private func abandonOperation() {
    recheck = nil
    operationTask?.cancel()
    operationTask = nil
    activeOperation = nil
  }

  private func owns(_ owner: UUID, operation: UUID) -> Bool {
    sessionActive && workflow?.id == owner && activeOperation == operation
  }

  private func mayCommit(_ owner: UUID, operation: UUID) -> Bool {
    guard owns(owner, operation: operation) else { return false }
    guard !Task.isCancelled else {
      retire(owner: owner, operation: operation)
      return false
    }
    return true
  }

  private func retire(owner: UUID, operation: UUID) {
    guard owns(owner, operation: operation) else { return }
    stop()
  }

  private func runOperation(
    owner: UUID,
    body: @escaping @MainActor (UUID) async -> Void
  ) async {
    let operation = UUID()
    activeOperation = operation
    let task = Task { await body(operation) }
    operationTask = task
    await withTaskCancellationHandler {
      if Task.isCancelled { task.cancel() }
      await task.value
    } onCancel: { [weak self] in
      task.cancel()
      Task { @MainActor in self?.retire(owner: owner, operation: operation) }
    }
    // An obsolete completion cannot release a newer operation's barrier.
    if activeOperation == operation {
      activeOperation = nil
      operationTask = nil
    }
  }

  // MARK: - Requests

  func supply(bundleSource: URL, handoffSource: URL, sourceDescription: String, expectedCanonicalEventIdHex: String? = nil) async {
    guard sessionActive else { return }
    let broadcastWasStarted = didRequestBroadcast
    let owner = select(nil, stage: .acquiring, expectedCanonicalEventIdHex: expectedCanonicalEventIdHex)
    workflow?.refreshSource = .paired(bundle: bundleSource, handoff: handoffSource)
    status = eligible ? .acquiring : .idle
    await runOperation(owner: owner) { [self] operation in
      let artifact: VenuePublicArtifact
      do {
        artifact = try await acquisition.acquire(bundleSource: bundleSource, handoffSource: handoffSource)
      } catch {
        guard mayCommit(owner, operation: operation) else { return }
        // Failed selection retires intent. Stored older bytes remain available
        // only to the explicit reload action.
        workflow = nil
        status = eligible ? .acquisitionFailed((error as? VenueAcquisitionFailure) ?? .transportFailure) : .idle
        return
      }
      guard mayCommit(owner, operation: operation) else { return }
      workflow?.artifact = artifact
      workflow?.pendingSave = (sourceDescription, broadcastWasStarted)
      await resumeSelected(owner: owner, operation: operation)
    }
  }

  /// Supplies from the single carrier a venue operator actually hands over: a
  /// link whose fragment holds the base64url `VenueHandoffV1`, pasted or scanned
  /// (beid#597).
  ///
  /// The fragment never reaches a server, so the handoff is treated as coming
  /// from whoever handed the link over — which is exactly what
  /// `protocol/spec/v0.1/venue-bundle.md` requires and what the previous
  /// two-URL form could not express, because it fetched the handoff from a host.
  ///
  /// Both the bytes and the fields come from `shared/`. Nothing here decodes
  /// base64url or CBOR: the bytes handed to the verifier are the bytes the shared
  /// decoder accepted, so there is no second, native opinion about what a link
  /// carries. Verification itself is unchanged — the same import compares every
  /// field this handoff shares with the bundle, and the same digest check runs.
  func supply(link rawLink: String) async {
    guard sessionActive else { return }
    let link = rawLink.trimmingCharacters(in: .whitespacesAndNewlines)
    linkEventIdHex = nil
    linkFailure = nil
    guard
      let handoffBytes = ExportedKotlinPackages.org.levarac.parallax.venue
        .decodeVenueHandoffLinkBytes(link: link),
      let handoff = ExportedKotlinPackages.org.levarac.parallax.venue
        .decodeVenueHandoffLink(link: link)
    else {
      linkFailure = .malformedLink
      return
    }
    linkEventIdHex = VenueKotlinBytes.hexString(VenueKotlinBytes.swiftBytes(handoff.eventId.toByteArray()))
    guard let bundleUrlText = handoff.bundleUrl else {
      linkFailure = .missingBundleUrl
      return
    }
    // `bundleUrl` passed the shared decoder's URI-syntax check, which deliberately
    // admits schemes this app does not fetch. Which transports are permitted is a
    // native policy, and it is enforced here rather than by widening that check.
    //
    // https only. The acquisition layer can read a `file:` URL, and the old
    // two-URL form used that to load a bundle an operator had put on the device
    // themselves. A link is different: its `bundleUrl` is chosen by whoever wrote
    // the link, so honouring `file:` here would let a handed-over link name a path
    // on this device. That reach is not something the old form gave away, and the
    // link carrier has no use for it.
    guard let bundleSource = URL(string: bundleUrlText),
      bundleSource.scheme?.lowercased() == "https"
    else {
      linkFailure = .unsupportedBundleUrl
      return
    }

    let broadcastWasStarted = didRequestBroadcast
    let owner = select(nil, stage: .acquiring)
    workflow?.refreshSource = .link(bundle: bundleSource, handoff: Data(VenueKotlinBytes.swiftBytes(handoffBytes)))
    status = eligible ? .acquiring : .idle
    await runOperation(owner: owner) { [self] operation in
      let bundleBytes: Data
      do {
        bundleBytes = try await acquisition.acquireBundle(bundleSource: bundleSource)
      } catch {
        guard mayCommit(owner, operation: operation) else { return }
        workflow = nil
        status = eligible ? .acquisitionFailed((error as? VenueAcquisitionFailure) ?? .transportFailure) : .idle
        return
      }
      guard mayCommit(owner, operation: operation) else { return }
      let artifact = VenuePublicArtifact(
        bundleBytes: bundleBytes,
        handoffBytes: Data(VenueKotlinBytes.swiftBytes(handoffBytes))
      )
      workflow?.artifact = artifact
      // Names where the BUNDLE came from. The handoff came from the link, and the
      // spec is explicit that a consumer credits it to whoever handed that over,
      // never to a host — so this string must not read as the handoff's origin.
      let description = "link, bundle from \(bundleSource.host ?? bundleUrlText)"
      workflow?.pendingSave = (description, broadcastWasStarted)
      await resumeSelected(owner: owner, operation: operation)
    }
  }

  private func saveSelection(canBroadcastNow: Bool, code: String?) {
    guard let pending = workflow?.pendingSave, let artifact = workflow?.artifact else { return }
    let rule = ExportedKotlinPackages.org.levarac.parallax.venue.venuePackSaveRule(
      canBroadcastNow: canBroadcastNow, code: code, broadcastWasStarted: pending.broadcastWasStarted)
    if rule == .NEVER {
      // A started broadcast also protects its saved pack while a replacement
      // waits. Only a refusal that holds without that protection is final.
      if !pending.broadcastWasStarted || ExportedKotlinPackages.org.levarac.parallax.venue.venuePackSaveRule(
        canBroadcastNow: false, code: code, broadcastWasStarted: false) == .NEVER {
        workflow?.pendingSave = nil
      }
      return
    }
    // A configured source must first prove it names the selected event.
    guard workflow?.expectedCanonicalEventIdHex == nil || workflow?.receipt != nil else { return }
    guard rule == .ALWAYS || (rule == .IF_NONE_IS_SAVED && store.record == nil) else { return }
    store.store(VenuePublicArtifactRecord(
      bundleBytes: artifact.bundleBytes, handoffBytes: artifact.handoffBytes,
      sourceDescription: pending.source, storedAt: Date(), refreshSource: workflow?.refreshSource))
    hasUnsavedArtifact = store.persistenceWriteFailure != nil || store.isPersistenceSuspended
    if !hasUnsavedArtifact { workflow?.pendingSave = nil }
    storedSourceDescription = pending.source
  }

  /// Acquires the selected event's bundle when the app is configured for the
  /// operator endpoint. With no template or no canonical id, the existing
  /// manual URL flow remains the only path.
  func supplyConfigured(
    canonicalEventIdHex: String,
    bundleURLTemplate: String,
    handoffSource: URL,
    sourceDescription: String
  ) async {
    guard let bundleSource = VenueBundleURLTemplate.url(
      template: bundleURLTemplate, eventIdHex: canonicalEventIdHex
    ) else {
      // Invalid configured input is rejected before a replacement workflow is
      // selected. If an older permit is already serving, keep the published
      // status aligned with the bytes still installed on the radio; reporting
      // an acquisition failure here would make the screen contradict the
      // active lease without clearing it.
      guard case .serving = status else {
        status = .acquisitionFailed(.unsupportedScheme)
        return
      }
      return
    }
    await supply(bundleSource: bundleSource, handoffSource: handoffSource, sourceDescription: sourceDescription, expectedCanonicalEventIdHex: canonicalEventIdHex)
  }

  func performPackAction() async {
    guard case .serving = status else {
      // Reloading the stored pack would forget that the broadcast was started.
      if isInterrupted { await refresh() } else { await restoreFromStorage() }
      return
    }
    guard eligible, !Task.isCancelled, !isRefreshing, let owner = workflow?.id else { return }
    noNewerPack = false
    guard workflow?.refreshSource != nil else {
      reportRefreshFailure(.noUpdateSource, trigger: .manual)
      return
    }
    _ = await refetch(owner: owner, trigger: .manual, reportUnchanged: true)
  }

  /// Reload is a new explicit selection and supersedes every older operation.
  func restoreFromStorage() async {
    guard sessionActive else { return }
    // Both belong to the last link, and this loads a different pack. Left
    // standing, a refused paste keeps complaining beside a running broadcast,
    // and the event id a rejected link claimed sits above a pack that is not
    // it.
    linkEventIdHex = nil
    linkFailure = nil
    let owner = select(store.record?.artifact, stage: .parked)
    guard let record = store.record else {
      workflow = nil
      status = .idle
      return
    }
    storedSourceDescription = record.sourceDescription
    workflow?.refreshSource = record.refreshSource
    await runOperation(owner: owner) { [self] operation in
      await resumeSelected(owner: owner, operation: operation)
    }
  }

  func refresh() async {
    let run = UUID()
    await refresh(run: run)
    if recheck == run { recheck = nil }
  }

  private func refresh(run: UUID) async {
    guard eligible, let owner = workflow?.id, activeOperation == nil else { return }
    // Before the radio is cleared, so that the screen stays awake.
    recheck = run
    // Nothing runs beside a check of a started broadcast. The next permit
    // plans the fetch of a newer pack again.
    if didRequestBroadcast { cancelRenewal() }
    invalidate()
    await runOperation(owner: owner) { [self] operation in
      await resumeSelected(owner: owner, operation: operation)
    }
    // Re-evaluation, including on return to the foreground or after a clock
    // change, can find a stale definition (an operator republished before
    // the old chain ended), an expired permit or no current envelope. While
    // broadcasting is still wanted, re-acquire once from the recorded source
    // rather than waiting out the old deadline. Acquisition failures never
    // turn into an immediate retry loop.
    guard recheck == run, workflow?.id == owner, eligible, wantsBroadcasting, activeOperation == nil,
      workflow?.receipt?.broadcastUntilUnixSeconds != nil,
      case .blocked(let rejection) = status else { return }
    switch rejection.reason {
    case .staleDefinition, .expired, .noCurrentEnvelope:
      guard await refetch(owner: owner, trigger: .recovery), recheck == run, workflow?.id == owner, eligible, activeOperation == nil else { return }
      invalidate()
      await runOperation(owner: owner) { [self] operation in
        await resumeSelected(owner: owner, operation: operation)
      }
    case .clockUnavailable, .notStarted, .envelopeRejected, .registryUnavailable: break
    }
  }

  /// A freshly checked permit can start offline. If time moved outside that
  /// permit, request a fresh decision; never extend cached install authority.
  func startBroadcasting() async {
    guard eligible, activeOperation == nil, let permit = preparedPermit else { return }
    guard case .ready = status else { return }
    // Start is pressed in the sheet, so an earlier broadcast's full screen is gone.
    fullScreenWasUsed = showsFullScreen
    wantsBroadcasting = true
    guard case .available(let now) = clock(), now >= permit.startAtUnixSeconds, now < permit.stopAtUnixSeconds else {
      await refresh()
      return
    }
    preparedPermit = nil
    install(permit, generation: generation, now: now)
  }

  func stop() {
    cancelRenewal()
    refreshFailure = nil
    currentPermitEnd = nil
    wantsBroadcasting = false
    startedEventName = nil
    invalidate()
    abandonOperation()
    workflow = nil
    status = .idle
    // Both belong to the link that is no longer being acted on. Leaving them
    // would show an event id beside "Not serving."
    linkEventIdHex = nil
    linkFailure = nil
  }

  // MARK: - Lifecycle

  /// The shortcut may be tapped after the previous destination ended.
  func requestSavedPackCheckOnOpen() {
    if hiddenSince != nil { endSession() }
    guard canCheckOnOpen else { return }
    checkSavedPackOnOpenRequested = true
  }

  /// Consume the shortcut after appearance, even if the screen is no longer idle.
  func checkSavedPackOnOpen() async {
    guard screenIsOpen, checkSavedPackOnOpenRequested else { return }
    checkSavedPackOnOpenRequested = false
    guard eligible, canCheckOnOpen, !Task.isCancelled else { return }
    await restoreFromStorage()
  }

  /// The two views of one broadcast.
  enum BroadcastScreen { case sheet, fullScreen }

  /// Returns whether this began the session. The sheet can also come back
  /// from below the full screen, which begins nothing. A sheet that was opened
  /// anew ends the session of the one that was left just before.
  func sheetDidAppear(isNew: Bool, isForeground: Bool) -> Bool {
    if isNew, screenIsOpen {
      let checksSavedPack = checkSavedPackOnOpenRequested
      endSession()
      checkSavedPackOnOpenRequested = checksSavedPack
    }
    screenDidAppear(.sheet)
    guard !screenIsOpen else { return false }
    beginSession(isForeground: isForeground)
    return true
  }

  func screenDidAppear(_ screen: BroadcastScreen) {
    shownScreens.insert(screen)
    appearanceCount += 1
  }

  /// Ends the session when the route was left, and returns whether it did.
  ///
  /// The session lasts as long as one of its screens is shown. Once a full
  /// screen was asked for, one screen can leave before the other appears, in
  /// any order, so then only `endIfHidden(since:)` ends it.
  func screenDidDisappear(_ screen: BroadcastScreen) -> Bool {
    shownScreens.remove(screen)
    guard hiddenSince != nil, !fullScreenWasUsed else { return false }
    endSession()
    return true
  }

  /// How long the broadcast may go on without a screen. The change from one
  /// screen to the other is over by then.
  static let timeWithoutScreen: Duration = .seconds(2)

  /// Ends the session at once or after `timeWithoutScreen`, whichever applies,
  /// and calls `onEnd` when it did. When the other screen does not follow, the
  /// route was left, and then no one could stop the broadcast.
  @discardableResult
  func screenDidDisappear(_ screen: BroadcastScreen, onEnd: @escaping @MainActor () -> Void) -> Task<Void, Never>? {
    if screenDidDisappear(screen) {
      onEnd()
      return nil
    }
    guard let period = hiddenSince else { return nil }
    return Task {
      try? await Task.sleep(for: Self.timeWithoutScreen)
      if endIfHidden(since: period) { onEnd() }
    }
  }

  /// Names the time without any screen that runs now. Nil while one is shown,
  /// and before the first one is.
  var hiddenSince: Int? {
    screenIsOpen && appearanceCount > 0 && shownScreens.isEmpty ? appearanceCount : nil
  }

  /// Ends a session that no screen has shown since `period` was read, and
  /// returns whether it did.
  func endIfHidden(since period: Int) -> Bool {
    guard hiddenSince == period else { return false }
    endSession()
    return true
  }

  func beginSession(isForeground: Bool) {
    screenIsOpen = true
    sessionActive = true
    isBackgrounded = !isForeground
    updateIdleTimer()
  }

  /// A scene can become inactive before backgrounding. Gate the idle timer
  /// on that transition while leaving the radio's background lifecycle intact.
  func setScreenActive(_ isActive: Bool) {
    screenIsActive = isActive
    updateIdleTimer()
  }

  private func updateIdleTimer() {
    guard let idleTimer else { return }
    // A locked phone would also stop the checks that bring the broadcast back.
    if screenIsOpen && screenIsActive && !isBackgrounded && (servingPermitIdentity != nil || isInterrupted) {
      guard previousIdleTimerDisabled == nil else { return }
      previousIdleTimerDisabled = idleTimer.isIdleTimerDisabled
      if !idleTimer.isIdleTimerDisabled { idleTimer.isIdleTimerDisabled = true }
    } else if let previousIdleTimerDisabled {
      self.previousIdleTimerDisabled = nil
      if idleTimer.isIdleTimerDisabled != previousIdleTimerDisabled {
        idleTimer.isIdleTimerDisabled = previousIdleTimerDisabled
      }
    }
  }

  func endSession() {
    stop()
    sessionActive = false
    screenIsOpen = false
    screenIsActive = false
    fullScreenWasUsed = false
    checkSavedPackOnOpenRequested = false
  }

  func sceneDidEnterBackground() {
    isBackgrounded = true
    screenIsActive = false
    // The return starts a new check at once instead of waiting for this one.
    if didRequestBroadcast { abandonOperation() }
    cancelRenewal()
    invalidate()
    status = .idle
  }

  func sceneWillEnterForeground() async {
    isBackgrounded = false
    guard sessionActive else { return }
    await refresh()
  }

  func systemClockDidChange() async {
    guard eligible else { return }
    // No effect is installed while this operation is pending. Retain the
    // selection, but require a pending decision to use the new clock epoch.
    if activeOperation != nil {
      if workflow?.stage == .evaluating { generation = UUID() }
      return
    }
    await refresh()
  }

  // MARK: - Pipeline

  private func resumeSelected(owner: UUID, operation: UUID) async {
    guard mayCommit(owner, operation: operation) else { return }
    guard eligible else { workflow?.stage = .parked; status = .idle; return }
    if workflow?.receipt == nil {
      guard let artifact = workflow?.artifact else { return }
      workflow?.stage = .importing
      status = .importing
      let result = await verifier.importBundle(bundleBytes: artifact.bundleBytes, handoffBytes: artifact.handoffBytes)
      guard mayCommit(owner, operation: operation) else { return }
      switch result {
      case .rejected(let failure):
        workflow?.stage = .settled
        saveSelection(canBroadcastNow: false, code: failure.packSaveCode)
        status = eligible ? .importRejected(failure) : .idle
        return
      case .imported(let imported):
        if let expected = workflow?.expectedCanonicalEventIdHex,
          VenueBundleURLTemplate.normalizedEventId(imported.identity.eventIdHex)
            != VenueBundleURLTemplate.normalizedEventId(expected) {
          workflow?.stage = .settled
          workflow?.pendingSave = nil
          status = .acquisitionFailed(.eventIdentityMismatch)
          return
        }
        workflow?.receipt = imported
      }
    }
    guard eligible else { workflow?.stage = .parked; status = .idle; return }
    guard let imported = workflow?.receipt else { return }
    await evaluate(imported, owner: owner, operation: operation)
  }

  /// At most an initial decision plus one fresh decision. A stale result after
  /// background or a changed permit interval never becomes install authority.
  private func evaluate(_ imported: VenueImportedBundle, owner: UUID, operation: UUID) async {
    for attempt in 0...1 {
      guard mayCommit(owner, operation: operation) else { return }
      guard eligible else { workflow?.stage = .parked; status = .idle; return }
      workflow?.stage = .evaluating
      status = .evaluating(imported.identity)
      let lease = generation
      let decision = await verifier.evaluate(imported, clock: clock())
      guard mayCommit(owner, operation: operation) else { return }
      guard eligible else { workflow?.stage = .parked; status = .idle; return }
      // Even if foreground returned first, an old background-era decision is
      // revalidated. No recursive evaluation or immediate timer loop.
      if lease != generation {
        if attempt == 0 { continue }
        break
      }
      switch decision {
      case .blocked(let rejection):
        workflow?.stage = .settled
        saveSelection(canBroadcastNow: false, code: rejection.reason.rawValue)
        switch rejection.reason {
        case .expired, .noCurrentEnvelope, .envelopeRejected, .staleDefinition: workflow?.refused = true
        case .clockUnavailable, .notStarted, .registryUnavailable: break
        }
        let unreachable = rejection.reason == .registryUnavailable && wantsBroadcasting && didRequestBroadcast
          && workflow?.refused == false
        if unreachable && packHasEnded {
          // Another check of this pack cannot pass. `refresh` looks for a newer one.
          status = .blocked(VenueServingRejection(reason: .expired)!)
          return
        }
        status = .blocked(rejection)
        scheduleRecheckIfNeeded(for: rejection, unreachable: unreachable, generation: lease)
        return
      case .permitted(let permit):
        workflow?.refused = false
        guard case .available(let now) = clock() else {
          workflow?.stage = .settled
          saveSelection(canBroadcastNow: false, code: VenueServingBlock.clockUnavailable.rawValue)
          status = .blocked(VenueServingRejection(reason: .clockUnavailable)!)
          return
        }
        guard now >= permit.startAtUnixSeconds, now < permit.stopAtUnixSeconds else {
          if attempt == 0 { continue }
          break
        }
        if wantsBroadcasting {
          install(permit, generation: lease, now: now)
        } else {
          preparedPermit = permit
          currentPermitEnd = permit.stopAtUnixSeconds
          status = .ready(displayName: permit.displayName, stopAtUnixSeconds: permit.stopAtUnixSeconds)
          expiry.schedule(stopAtUnixSeconds: permit.stopAtUnixSeconds, now: now) { [weak self] in
            await self?.handleExpiry(generation: lease)
          }
        }
        saveSelection(canBroadcastNow: true, code: nil)
        workflow?.stage = .settled
        return
      }
    }
    if wantsBroadcasting, didRequestBroadcast, workflow?.refused == false, !packHasEnded {
      // Neither answer could be used, because the clock changed during both.
      // That says nothing about the pack, so it counts as no answer.
      let rejection = VenueServingRejection(reason: .registryUnavailable)!
      workflow?.stage = .settled
      status = .blocked(rejection)
      scheduleRecheckIfNeeded(for: rejection, unreachable: true, generation: generation)
      return
    }
    workflow?.stage = .parked
    status = .blocked(VenueServingRejection(reason: .expired)!)
  }

  private var packHasEnded: Bool {
    guard let end = workflow?.receipt?.broadcastUntilUnixSeconds, case .available(let now) = clock() else { return false }
    return now >= end
  }

  /// `.notStarted` is the one rejection that names its own wake-up instant
  /// (`recheckAtUnixSeconds`). Without arming a timer for it, a device
  /// holding a not-yet-started pack never re-evaluates on its own and stays
  /// blocked until some unrelated event (foreground, clock change) happens
  /// to trigger a refresh (beid#530). An unreachable registry names none, so
  /// a started broadcast gets a fixed one, or the pack's end when that is
  /// earlier: `handleExpiry` ends the waiting there.
  private func scheduleRecheckIfNeeded(for rejection: VenueServingRejection, unreachable: Bool, generation: UUID) {
    let now: Int64
    if case .available(let reading) = clock() {
      now = reading
    } else {
      // The timer only measures the time between the two, so 30 seconds need no clock.
      guard unreachable else { return }
      now = 0
    }
    let recheckAt: Int64
    if unreachable {
      let end = workflow?.receipt?.broadcastUntilUnixSeconds ?? .max
      // Never at once: the check that failed has not returned yet.
      recheckAt = max(now + 1, min(now + Self.registryRecheckSeconds, end))
    } else {
      guard rejection.reason == .notStarted, let named = rejection.recheckAtUnixSeconds else { return }
      // The time can pass while the check runs. The next check then reads a later clock.
      guard named > now || didRequestBroadcast else { return }
      recheckAt = max(named, now + 1)
    }
    recheckIsPlanned = true
    expiry.schedule(stopAtUnixSeconds: recheckAt, now: now) { [weak self] in
      await self?.handleExpiry(generation: generation)
    }
  }

  private func install(_ permit: VenueServePermit, generation: UUID, now: Int64) {
    pendingInstallFailure = nil
    isInstalling = true
    defer { isInstalling = false }
    do {
      try broadcasting.installAndStart(permit)
    } catch {
      // Clear AGAIN. A rejected install retains the PREVIOUS container, so
      // without this the last event's signed bytes would stay live under a
      // failure. The port puts this on the consumer, not on the
      // implementation: the scripted fake deliberately keeps the earlier
      // bytes until the consumer clears them, and the production adapter's
      // own clear does not discharge this obligation.
      clearRadio()
      let failure: VenueRadioFailure = error is DeviceSecretError
        ? .deviceKeyUnavailable : ((error as? VenueRadioFailure) ?? .containerInstallRejected)
      // Report the effect failure as itself, never as a verification verdict.
      radio = VenueRadioUpdate(state: .failed, failure: failure)!
      status = .radioRefused(failure)
      return
    }

    // `installAndStart` returned without throwing, which is NOT the same as
    // the radio being up: barnard returns normally with the radio dead and
    // reports the constraint through `onState` on the way. Check before
    // claiming to serve, or this method writes `.serving` straight over a
    // failure that already arrived.
    if let failure = pendingInstallFailure {
      pendingInstallFailure = nil
      // Same three steps, in the same order, as the thrown-install path
      // above: clear the container first, then report the radio, then the
      // status. No deadline has been armed yet, so there is none to cancel.
      clearRadio()
      radio = VenueRadioUpdate(state: .failed, failure: failure)!
      status = .radioRefused(failure)
      return
    }

    // The synchronous install effect can cross the exclusive deadline. The
    // permit was checked before entering the effect, so check again before
    // publishing `.serving` or arming a timer against an expired permit.
    guard case .available(let installedAt) = clock() else {
      clearRadio()
      status = .blocked(VenueServingRejection(reason: .clockUnavailable)!)
      return
    }
    guard installedAt >= permit.startAtUnixSeconds,
      installedAt < permit.stopAtUnixSeconds else {
      clearRadio()
      status = .blocked(VenueServingRejection(reason: .expired)!)
      return
    }

    servingPermitIdentity = permit.identity
    installedRelayHopCount = permit.relayHopCount
    currentPermitEnd = permit.stopAtUnixSeconds
    startedEventName = permit.displayName
    status = .serving(displayName: permit.displayName, stopAtUnixSeconds: permit.stopAtUnixSeconds)
    scheduleRenewal(now: installedAt)

    // Run a timer against the exclusive instant the permit fixed.
    expiry.schedule(stopAtUnixSeconds: permit.stopAtUnixSeconds, now: installedAt) { [weak self] in
      await self?.handleExpiry(generation: generation)
    }
  }

  private func handleExpiry(generation: UUID) async {
    guard generation == self.generation else { return }
    let run = UUID()
    recheck = run
    defer { if recheck == run { recheck = nil } }
    let owner = workflow?.id
    let wasServing: Bool
    if case .serving = status { wasServing = true } else { wasServing = false }
    // Expiry clears first, irrespective of outstanding obsolete work.
    invalidate()
    status = .blocked(VenueServingRejection(reason: .expired)!)
    let chainEnded = packHasEnded
    // Only a permit that was on the radio is recorded. A prepared permit that
    // never passed Start and a not-started recheck also arrive here, and
    // neither had anything broadcasting.
    if wasServing {
      diagnostics.record(.stoppedAtExpiry(chainEnded: chainEnded, hasRefreshSource: workflow?.refreshSource != nil))
    }
    if chainEnded, let owner {
      // The old bytes are already stopped, including while a network read waits.
      cancelRenewal()
      let refreshed = await refetch(owner: owner, trigger: .expiry)
      guard refreshed, recheck == run, workflow?.id == owner, eligible else { return }
    }
    await refresh(run: run)
  }

  private func cancelRenewal() {
    renewal.cancel()
    renewalTask?.cancel()
    renewalTask = nil
    renewalID = UUID()
    scheduledRenewalEnd = nil
    isRefreshing = false
    noNewerPack = false
  }

  private func scheduleRenewal(now: Int64) {
    guard let owner = workflow?.id, workflow?.refreshSource != nil,
      let end = workflow?.receipt?.broadcastUntilUnixSeconds,
      end > now, scheduledRenewalEnd != end else { return }
    scheduledRenewalEnd = end
    // Give the bounded network fetch a minute before the last loaded lease ends.
    renewal.schedule(stopAtUnixSeconds: max(now, end - 60), now: now) { [weak self] in
      // A check that began meanwhile has cancelled this fetch.
      guard self?.scheduledRenewalEnd == end else { return }
      _ = await self?.refetch(owner: owner, trigger: .scheduled)
    }
  }

  private func reportRefreshFailure(_ failure: VenueRefreshFailure, trigger: VenueRefreshTrigger) {
    refreshFailure = failure
    diagnostics.record(.refreshFailed(trigger: trigger, stage: failure.diagnosticStage, category: failure.diagnosticCategory))
  }

  private func refetch(owner: UUID, trigger: VenueRefreshTrigger, reportUnchanged: Bool = false) async -> Bool {
    guard eligible, workflow?.id == owner, let source = workflow?.refreshSource,
      let expected = workflow?.receipt?.identity.eventIdHex else { return false }
    renewalTask?.cancel()
    let request = UUID()
    renewalID = request
    noNewerPack = false
    isRefreshing = true
    let task = Task { [self] in
      let artifact: VenuePublicArtifact
      do {
        switch source {
        case .paired(let bundle, let handoff):
          artifact = try await acquisition.acquire(bundleSource: bundle, handoffSource: handoff)
        case .link(let bundle, let handoff):
          artifact = VenuePublicArtifact(bundleBytes: try await acquisition.acquireBundle(bundleSource: bundle), handoffBytes: handoff)
        }
      } catch {
        guard acceptsRenewal(owner: owner, request: request) else { return }
        reportRefreshFailure(.acquisition((error as? VenueAcquisitionFailure) ?? .transportFailure), trigger: trigger)
        return
      }
      guard acceptsRenewal(owner: owner, request: request) else { return }
      let result = await verifier.importBundle(bundleBytes: artifact.bundleBytes, handoffBytes: artifact.handoffBytes)
      guard acceptsRenewal(owner: owner, request: request) else { return }
      switch result {
      case .rejected(let reason): reportRefreshFailure(.rejected(reason), trigger: trigger)
      case .imported(let receipt):
        guard VenueBundleURLTemplate.normalizedEventId(receipt.identity.eventIdHex)
          == VenueBundleURLTemplate.normalizedEventId(expected) else {
          reportRefreshFailure(.anotherEvent, trigger: trigger)
          return
        }
        // A later end alone does not establish continuity. The new pack must
        // have a freshly verified envelope covering now before replacing the
        // loaded chain; otherwise retain the still-valid current pack.
        let decision = await verifier.evaluate(receipt, clock: clock())
        guard acceptsRenewal(owner: owner, request: request) else { return }
        switch decision {
        case .blocked(let rejection):
          reportRefreshFailure(.blocked(rejection.reason), trigger: trigger)
          return
        case .permitted(let permit):
          guard case .available(let now) = clock(),
            now >= permit.startAtUnixSeconds, now < permit.stopAtUnixSeconds else {
            reportRefreshFailure(.blocked(.expired), trigger: trigger)
            return
          }
        }
        refreshFailure = nil
        if reportUnchanged, receipt.identity.bundleDigestHex == workflow?.receipt?.identity.bundleDigestHex {
          noNewerPack = true
          return
        }
        workflow?.artifact = artifact
        workflow?.receipt = receipt
        workflow?.refused = false
        let description = workflow?.pendingSave?.source ?? storedSourceDescription ?? "Venue pack"
        store.store(VenuePublicArtifactRecord(
          bundleBytes: artifact.bundleBytes, handoffBytes: artifact.handoffBytes,
          sourceDescription: description, storedAt: Date(), refreshSource: source))
        hasUnsavedArtifact = store.persistenceWriteFailure != nil || store.isPersistenceSuspended
        if !hasUnsavedArtifact { workflow?.pendingSave = nil }
        storedSourceDescription = description
      }
    }
    renewalTask = task
    await task.value
    guard renewalID == request else { return false }
    renewalTask = nil
    isRefreshing = false
    return refreshFailure == nil
  }

  private func acceptsRenewal(owner: UUID, request: UUID) -> Bool {
    eligible && workflow?.id == owner && renewalID == request && !Task.isCancelled
  }

  /// Clears the radio FIRST, then invalidates every in-flight request.
  ///
  /// Order matters: a caller that bumped the generation before clearing would
  /// have a window in which the previous permit's bytes were still live while
  /// nothing owned them any more.
  @discardableResult
  private func invalidate() -> UUID {
    clearRadio()
    preparedPermit = nil
    installedRelayHopCount = nil
    expiry.cancel()
    recheckIsPlanned = false
    generation = UUID()
    return generation
  }

  private func clearRadio() {
    isClearingRadio = true
    broadcasting.clearAndStop()
    isClearingRadio = false
    servingPermitIdentity = nil
  }
}
