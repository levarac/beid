// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import os

enum LabSocketLifecycle {
  static func status(
    afterSnapshotDelivered: Bool,
    closeCode: URLSessionWebSocketTask.CloseCode = .invalid
  ) -> String {
    afterSnapshotDelivered && closeCode == .normalClosure
      ? "session_ended"
      : "socket_receive_failed"
  }
}

/// Bounded, read-only projection for the authenticated Lab host.
/// Signed payloads, receipts, keys, and raw errors stay on-device.
struct LabRecordMetadata: Equatable {
  let windowId: String
  let eventId: String
  let observationDigest: String?
  let status: String
  let receiptStored: Bool
  let terminalError: String?
}

func boundedLabTerminalError(_ code: String?) -> String? {
  guard let code else { return nil }
  return [
    "invalid_configuration", "timeout", "rate_limited", "server_error", "http_error",
    "protocol_error", "conflict", "receipt_not_found", "rejected", "cancelled"
  ].contains(code) ? code : nil
}

/// The only submission trust material accepted by the runtime. Production
/// instances are produced from a verified registry EventDefinitionContext;
/// tests may inject a hermetic equivalent without changing the runtime path.
struct VerifiedSubmissionDefinition {
  let configuration: ExportedKotlinPackages.org.levarac.parallax.submission
    .SubmissionOperatorConfiguration
}

@MainActor
protocol EventDefinitionContextProvider: AnyObject {
  func resolve(
    eventIdHex: String,
    completion: @escaping (VerifiedSubmissionDefinition?) -> Void
  )

  /// Same lookup, but a failed lookup also reports the registry's terminal
  /// error code when retrying later cannot succeed (for example no definition
  /// is valid at the current time). `nil` means success or a retryable failure.
  func resolveReportingTerminalCode(
    eventIdHex: String,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  )
}

extension EventDefinitionContextProvider {
  func resolveReportingTerminalCode(
    eventIdHex: String,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    resolve(eventIdHex: eventIdHex) { completion($0, nil) }
  }
}

/// Native adapter from the registry module's verified EventDefinitionContext
/// to the shared submission configuration. The endpoint, receipt key, event
/// identity, digest, and validity all come from one context object.
@MainActor
final class RegistryEventDefinitionContextProvider: EventDefinitionContextProvider {
  private let resolveByCanonicalEventId: (
    String,
    @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) -> Void

  /// Registry error codes after which a later lookup cannot succeed.
  static let terminalDefinitionErrorCodes: Set<String> = ["definition_validity_mismatch"]

  init(
    client: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient,
    allowInsecureLoopbackForTests: Bool = false
  ) {
    self.resolveByCanonicalEventId = { eventIdHex, completion in
      client.resolveEventDefinition(
        eventIdHex: eventIdHex,
        pin: ExportedKotlinPackages.org.levarac.parallax.registry.safeRegistryReadPin(),
        useTimeEpochSeconds: Int64(Date().timeIntervalSince1970)
      ) { resolution in
        Task { @MainActor in
          guard resolution.isSuccess, let context = resolution.context,
                let configuration =
                  ExportedKotlinPackages.org.levarac.parallax.submission
                    .createSubmissionOperatorConfigurationFromEventDefinition(
                      context: context,
                      allowInsecureLoopbackForTests: allowInsecureLoopbackForTests
                    )
          else {
            let code = resolution.errorCode.flatMap {
              Self.terminalDefinitionErrorCodes.contains($0) ? $0 : nil
            }
            completion(nil, code)
            return
          }
          completion(VerifiedSubmissionDefinition(configuration: configuration), nil)
        }
      }
    }
  }

  /// Hermetic registry lookup seam used by the integration test. It still
  /// exercises this concrete production adapter and requires the caller to
  /// supply the canonical Event ID; it does not restore event-code hashing.
  init(
    lookup: @escaping (
      String,
      @escaping (VerifiedSubmissionDefinition?) -> Void
    ) -> Void
  ) {
    self.resolveByCanonicalEventId = { eventIdHex, completion in
      lookup(eventIdHex) { completion($0, nil) }
    }
  }

  func resolve(
    eventIdHex: String,
    completion: @escaping (VerifiedSubmissionDefinition?) -> Void
  ) {
    resolveReportingTerminalCode(eventIdHex: eventIdHex) { verified, _ in completion(verified) }
  }

  func resolveReportingTerminalCode(
    eventIdHex: String,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    guard let normalized = eventIdHex.normalizedCanonicalEventIdHex else {
      completion(nil, nil)
      return
    }
    resolveByCanonicalEventId(normalized, completion)
  }
}

protocol ReportSubmissionRetryCancellation: AnyObject {
  func cancel()
}

@MainActor
protocol ReportSubmissionRetryScheduler: AnyObject {
  func schedule(
    after delay: TimeInterval,
    action: @escaping @MainActor () -> Void
  ) -> any ReportSubmissionRetryCancellation
}

private final class ReportSubmissionRetryTask: ReportSubmissionRetryCancellation {
  private let task: Task<Void, Never>

  init(_ task: Task<Void, Never>) { self.task = task }
  func cancel() { task.cancel() }
}

@MainActor
private final class DefaultReportSubmissionRetryScheduler: ReportSubmissionRetryScheduler {
  func schedule(
    after delay: TimeInterval,
    action: @escaping @MainActor () -> Void
  ) -> any ReportSubmissionRetryCancellation {
    ReportSubmissionRetryTask(Task { @MainActor in
      do {
        try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
      } catch {
        return
      }
      guard !Task.isCancelled else { return }
      action()
    })
  }
}

func submissionOperatorOrigin(_ endpoint: String) -> String? {
  guard let url = URLComponents(string: endpoint),
        let scheme = url.scheme?.lowercased(), let host = url.host?.lowercased(),
        scheme == "https" || scheme == "http" else { return nil }
  let port = url.port ?? (scheme == "https" ? 443 : 80)
  return "\(scheme)://\(host):\(port)"
}

/// The timer half of the report retry policy. What may start, when a failed
/// origin may try again and which deadline is next are decided by shared
/// `SubmissionRetryBudget` (beid#999); this class owns only the native effects:
/// arming one wakeup for the earliest deadline, its cancellation token, and
/// the callback. `ReportSubmissionRetryParityTests` holds it to the pre-move
/// controller's exact transition traces.
@MainActor
final class ReportSubmissionRetryController {
  private typealias Budget = ExportedKotlinPackages.org.levarac.beid.shared.report.SubmissionRetryBudget

  private struct ScheduledRetry {
    let token: UUID
    let deadline: TimeInterval
    let cancellation: any ReportSubmissionRetryCancellation
  }

  private let scheduler: any ReportSubmissionRetryScheduler
  private let now: () -> TimeInterval
  private let jitter: () -> Double
  private let budget = Budget()
  private var retryAction: (@MainActor () -> Void)?
  private var scheduled: ScheduledRetry?
  var isStopped: Bool { budget.isStopped }

  init(
    scheduler: any ReportSubmissionRetryScheduler,
    now: @escaping () -> TimeInterval,
    jitter: @escaping () -> Double = { Double.random(in: 0...1) }
  ) {
    self.scheduler = scheduler
    self.now = now
    self.jitter = jitter
  }

  func beginAttempt(operatorOrigin: String = "default", allowEarlyProbe: Bool = false) -> Bool {
    let nowSeconds = now()
    guard budget.canBeginAttempt(
      operatorOrigin: operatorOrigin, nowSeconds: nowSeconds, allowEarlyProbe: allowEarlyProbe
    ) else { return false }
    // The runtime owns the single device-wide slot. Suspend the wakeup while
    // that slot is occupied, without erasing another operator's deadline.
    cancelScheduledRetry()
    return budget.beginAttempt(operatorOrigin: operatorOrigin, nowSeconds: nowSeconds, allowEarlyProbe: allowEarlyProbe)
  }

  func canBeginAttempt(operatorOrigin: String, allowEarlyProbe: Bool = false) -> Bool {
    budget.canBeginAttempt(operatorOrigin: operatorOrigin, nowSeconds: now(), allowEarlyProbe: allowEarlyProbe)
  }

  func retry(operatorOrigin: String = "default", action: @escaping @MainActor () -> Void) {
    // Sample jitter only for an origin the budget will charge, so a stray
    // retry consumes no sample (the pre-move guard order).
    guard budget.attemptCount(operatorOrigin: operatorOrigin) > 0 else { return }
    let jitterSample = jitter()
    guard budget.recordRetryableFailure(
      operatorOrigin: operatorOrigin, nowSeconds: now(), jitter: jitterSample
    ) != nil else { return }
    retryAction = action
    schedulePendingRetry()
  }

  func finish(operatorOrigin: String = "default") {
    budget.finish(operatorOrigin: operatorOrigin)
    schedulePendingRetry()
  }

  func schedulePendingRetry() {
    guard !isStopped else { return }
    guard let deadline = budget.earliestDeadlineSeconds(), let action = retryAction else {
      cancelScheduledRetry()
      return
    }
    if scheduled?.deadline != deadline { armRetry(deadline: deadline, action: action) }
  }

  func stop() {
    budget.stop()
    cancelScheduledRetry()
    retryAction = nil
  }

  private func cancelScheduledRetry() {
    let retry = scheduled
    // Invalidate the token before cancellation can deliver a queued callback.
    scheduled = nil
    retry?.cancellation.cancel()
  }

  private func armRetry(
    deadline: TimeInterval,
    action: @escaping @MainActor () -> Void
  ) {
    cancelScheduledRetry()
    let token = UUID()
    let cancellation = scheduler.schedule(after: max(0, deadline - now())) { [weak self] in
      guard let self, !self.isStopped, self.scheduled?.token == token else { return }
      if self.now() < deadline {
        self.armRetry(deadline: deadline, action: action)
        return
      }
      self.scheduled = nil
      action()
    }
    scheduled = ScheduledRetry(token: token, deadline: deadline, cancellation: cancellation)
  }

  isolated deinit {
    stop()
  }
}

/// The runtime's four outcomes for one operator result. The decision is
/// shared `decideSubmissionResult` (beid#999); this enum only lets the runtime
/// switch exhaustively. Swift Export renders the Kotlin enum as a class, so the
/// mapping needs a fallback: it keeps the record (`retryLater`) rather than
/// dropping it, and `ReportSubmissionRetryParityTests` fails if Kotlin adds a
/// case this table does not name.
enum ReportSubmissionResultDecision: CaseIterable, Hashable {
  case persistReceipt, postAfterMissingReceipt, retryLater, stopTerminal

  init(_ shared: ExportedKotlinPackages.org.levarac.beid.shared.report.SubmissionResultDecision) {
    switch shared {
    case .PERSIST_RECEIPT: self = .persistReceipt
    case .POST_AFTER_MISSING_RECEIPT: self = .postAfterMissingReceipt
    case .RETRY_LATER: self = .retryLater
    case .STOP_TERMINAL: self = .stopTerminal
    default: self = .retryLater
    }
  }

  init(
    _ result: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult,
    phase: ExportedKotlinPackages.org.levarac.beid.shared.report.SubmissionAttemptPhase
  ) {
    self.init(ExportedKotlinPackages.org.levarac.beid.shared.report.decideSubmissionResult(
      phase: phase,
      isSuccess: result.isSuccess,
      hasReceipt: result.receipt != nil,
      statusCode: result.statusCode,
      isRetryable: result.isRetryable,
      errorCode: result.errorCode
    ))
  }
}

@MainActor
protocol WindowReportSubmissionRuntimeProtocol: AnyObject {
  var onFirstUploadNoticeRequired: (() -> Void)? { get set }
  func continueAfterFirstUploadNotice()
  var onEventSigningKeyFailure: ((EventSigningKeyFailure) -> Void)? { get set }
  var onRecoveryDeviceKeyRead: (() -> Void)? { get set }
  var onSigningKeyChange: ((String, EventSigningDiscardReason) -> Void)? { get set }
  var isSigningKeyChangeAcknowledged: ((String) -> Bool)? { get set }
  var acknowledgedSigningKeyChangeEventCodes: Set<String> { get }
  func acknowledgeSigningKeyChanges() throws
  func acknowledgeSigningKeyChanges(forEventCode eventCode: String) throws
  func captureAndQueueWindow(
    id: UUID,
    eventCode: String,
    eventIdHex: String?,
    enin: Int,
    peerRpids: Set<String>,
    reporterRpid: String?,
    participantCommitment: Data?,
    eventSigningPublicKey: Data?
  )

  func submitPending()
  func submitPendingOnNaturalTrigger()
  func endSigningSession()
  func stop()

  func labRecordProjection() -> Result<[LabRecordMetadata], ReportSubmissionStore.LabRecordProjectionError>

  /// beid#292's Transparency screen ("Sent"/"Acceptance receipt" rows): the
  /// most-advanced durable submission state (`.accepted` > `.submitting` >
  /// `.prepared`) among this runtime's records for `eventCode`, or `nil` if
  /// no submission has ever been queued for it. A pure read of already-
  /// persisted state — never triggers a network call or a write.
  func submissionState(forEventCode eventCode: String) -> ReportSubmissionState?
  func excludedWindowCount(forEventCode eventCode: String) -> Int
}

extension WindowReportSubmissionRuntimeProtocol {
  var onFirstUploadNoticeRequired: (() -> Void)? {
    get { nil }
    set {}
  }
  func continueAfterFirstUploadNotice() {}
  var onRecoveryDeviceKeyRead: (() -> Void)? {
    get { nil }
    set {}
  }

  var onSigningKeyChange: ((String, EventSigningDiscardReason) -> Void)? {
    get { nil }
    set {}
  }
  func acknowledgeSigningKeyChanges(forEventCode eventCode: String) throws {
    try acknowledgeSigningKeyChanges()
  }

  var isSigningKeyChangeAcknowledged: ((String) -> Bool)? {
    get { nil }
    set {}
  }
  var acknowledgedSigningKeyChangeEventCodes: Set<String> { [] }
  func acknowledgeSigningKeyChanges() throws {}

  var onEventSigningKeyFailure: ((EventSigningKeyFailure) -> Void)? {
    get { nil }
    set {}
  }

  func submitPendingOnNaturalTrigger() { submitPending() }
  func endSigningSession() {}

  func stop() {}

  func labRecordProjection() -> Result<[LabRecordMetadata], ReportSubmissionStore.LabRecordProjectionError> {
    .failure(.unreadable)
  }
}

/// Native composition boundary for the configuration-gated report pipeline.
///
/// Barnard remains the only owner of the event signing key. This type maps
/// the lossless close-window snapshot into the shared ObservationV1 decision,
/// stores the resulting exact COSE bytes, and hands those same bytes to the
/// shared HTTPS client. It does not alter the legacy WindowReport or ledger.
@MainActor
final class ReportSubmissionRuntime: WindowReportSubmissionRuntimeProtocol {
  private static let firstUploadNoticeKey = "firstUploadNotice.continued.v1_1"
  private let hasViewedFirstUploadNotice: () -> Bool
  private let markFirstUploadNoticeViewed: () -> Void
  private var firstUploadNoticeRequested = false
  var onFirstUploadNoticeRequired: (() -> Void)? {
    didSet {
      if firstUploadNoticeRequested { onFirstUploadNoticeRequired?() }
    }
  }

  func continueAfterFirstUploadNotice() {
    guard firstUploadNoticeRequested else { return }
    markFirstUploadNoticeViewed()
    firstUploadNoticeRequested = false
    submitPendingOnNaturalTrigger()
  }
  /// A fresh key read ends the acknowledged outage even if later recovery
  /// work cannot finish. Cached active-session snapshots do not end it.
  var onRecoveryDeviceKeyRead: (() -> Void)?
  var onEventSigningKeyFailure: ((EventSigningKeyFailure) -> Void)? {
    didSet {
      if let eventSigningKeyFailure { onEventSigningKeyFailure?(eventSigningKeyFailure) }
    }
  }
  var onSigningKeyChange: ((String, EventSigningDiscardReason) -> Void)? {
    didSet {
      for eventCode in store.signingKeyChangeEventCodes.subtracting(store.acknowledgedSigningKeyChangeEventCodes).sorted()
      where isSigningKeyChangeAcknowledged?(eventCode) != true {
        onSigningKeyChange?(eventCode, store.signingDiscardReason(forEventCode: eventCode))
      }
    }
  }
  var isSigningKeyChangeAcknowledged: ((String) -> Bool)?
  private(set) var eventSigningKeyFailure: EventSigningKeyFailure?
  private var notifiedSigningKeyChangeEvents: Set<String>

  var acknowledgedSigningKeyChangeEventCodes: Set<String> { store.acknowledgedSigningKeyChangeEventCodes }

  func acknowledgeSigningKeyChanges() throws {
    try store.acknowledgeSigningKeyChanges()
    if eventSigningKeyFailure?.isDiscardNotice == true { eventSigningKeyFailure = nil }
  }

  func acknowledgeSigningKeyChanges(forEventCode eventCode: String) throws {
    try store.acknowledgeSigningKeyChanges(forEventCodes: [eventCode])
    if eventSigningKeyFailure?.isDiscardNotice == true,
       store.signingKeyChangeEventCodes.subtracting(store.acknowledgedSigningKeyChangeEventCodes).isEmpty {
      eventSigningKeyFailure = nil
    }
  }

  private func notifySigningKeyChange(forEventCode eventCode: String) {
    guard !store.acknowledgedSigningKeyChangeEventCodes.contains(eventCode),
          isSigningKeyChangeAcknowledged?(eventCode) != true,
          notifiedSigningKeyChangeEvents.insert(eventCode).inserted else { return }
    let reason = store.signingDiscardReason(forEventCode: eventCode)
    onSigningKeyChange?(eventCode, reason)
    recordSigningKeyFailure(reason.failure)
  }

  private func recordSigningKeyFailure(_ failure: EventSigningKeyFailure) {
    eventSigningKeyFailure = failure
    onEventSigningKeyFailure?(failure)
  }

  private static let log = Logger(subsystem: "org.levarac.beid", category: "submission")

  private let eventSigningCryptography: any SensingCryptography
  private let definitionProvider: any EventDefinitionContextProvider
  private let store: ReportSubmissionStore
  private let client: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionClient
  private let retryController: ReportSubmissionRetryController
  private let allowInsecureLoopbackForTests: Bool
  private var inFlight = Set<UUID>()
  private var resolvingCaptures = Set<UUID>()
  /// Membership only; durable inputs remain in the existing capture store.
  private var activeSessionCaptureIds = Set<UUID>()

  func endSigningSession() {
    activeSessionCaptureIds.removeAll()
  }

  #if DEBUG
  /// Test-only crash boundary: returning false leaves the durable record in
  /// SUBMITTING after a verified operator response, exactly like a process
  /// death before the receipt write.
  var receiptPersistenceGate: (() -> Bool)?
  var activeSubmissionCountForTesting: Int { inFlight.count }

  enum PostStageForTesting: String, CaseIterable, Sendable {
    case beforePost
    // The Kotlin client invokes its completion with the result of verification.
    case verifiedReceiptResult
    case clientResultWithoutVerifiedReceipt
    case mainActorCallback
  }

  var postStageObserverForTesting: (@Sendable (PostStageForTesting) -> Void)?
  #endif

  private init(
    eventSigningCryptography: any SensingCryptography,
    definitionProvider: any EventDefinitionContextProvider,
    store: ReportSubmissionStore,
    client: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionClient,
    retryScheduler: any ReportSubmissionRetryScheduler,
    now: @escaping () -> TimeInterval,
    retryJitter: @escaping () -> Double,
    hasViewedFirstUploadNotice: @escaping () -> Bool,
    markFirstUploadNoticeViewed: @escaping () -> Void,
    allowInsecureLoopbackForTests: Bool
  ) {
    self.eventSigningCryptography = eventSigningCryptography
    self.definitionProvider = definitionProvider
    self.store = store
    self.notifiedSigningKeyChangeEvents = store.signingKeyChangeEventCodes
    if let eventCode = store.signingKeyChangeEventCodes
      .subtracting(store.acknowledgedSigningKeyChangeEventCodes).sorted().first {
      self.eventSigningKeyFailure = store.signingDiscardReason(forEventCode: eventCode).failure
    }
    self.client = client
    self.retryController = ReportSubmissionRetryController(scheduler: retryScheduler, now: now, jitter: retryJitter)
    self.allowInsecureLoopbackForTests = allowInsecureLoopbackForTests
    self.hasViewedFirstUploadNotice = hasViewedFirstUploadNotice
    self.markFirstUploadNoticeViewed = markFirstUploadNoticeViewed
  }

  static func makeIfEnabled(
    hasViewedFirstUploadNotice: (() -> Bool)? = nil,
    bundle: Bundle = .main,
    eventSigningCryptography: any SensingCryptography,
    definitionProvider: (any EventDefinitionContextProvider)? = nil,
    store: ReportSubmissionStore? = nil,
    fileURL: URL? = nil,
    retryScheduler: (any ReportSubmissionRetryScheduler)? = nil,
    now: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
    retryJitter: @escaping () -> Double = { Double.random(in: 0...1) },
    markFirstUploadNoticeViewed: (() -> Void)? = nil,
    noticeDefaults: UserDefaults = .standard,
    allowInsecureLoopbackForTests: Bool = false
  ) -> ReportSubmissionRuntime? {
    guard isEnabled(bundle: bundle), let definitionProvider else { return nil }

    return ReportSubmissionRuntime(
      eventSigningCryptography: eventSigningCryptography,
      definitionProvider: definitionProvider,
      store: store ?? ReportSubmissionStore(fileURL: fileURL),
      client: ExportedKotlinPackages.org.levarac.parallax.submission.createSubmissionClient(),
      retryScheduler: retryScheduler ?? DefaultReportSubmissionRetryScheduler(),
      now: now,
      retryJitter: retryJitter,
      hasViewedFirstUploadNotice: hasViewedFirstUploadNotice ?? {
        noticeDefaults.bool(forKey: firstUploadNoticeKey)
      },
      markFirstUploadNoticeViewed: markFirstUploadNoticeViewed ?? {
        noticeDefaults.set(true, forKey: firstUploadNoticeKey)
      },
      allowInsecureLoopbackForTests: allowInsecureLoopbackForTests
    )
  }

  func captureAndQueueWindow(
    id: UUID,
    eventCode: String,
    eventIdHex: String?,
    enin: Int,
    peerRpids: Set<String>,
    reporterRpid: String?,
    participantCommitment: Data?,
    eventSigningPublicKey: Data? = nil
  ) {
    guard !retryController.isStopped else { return }
    // A missing reporter RPID means this window has only legacy/count-style
    // evidence. It is deliberately ineligible and is never synthesized into
    // an Observation from the peer count.
    guard let reporterRpid else {
      Self.log.error("Skipped canonical submission for a window without reporter RPID")
      let exclusion = ReportSubmissionExclusion(
        id: id,
        eventCode: eventCode,
        eventIdHex: eventIdHex,
        enin: enin,
        peerCount: peerRpids.count,
        // ObservationModels.kt's LEGACY_COUNT_ONLY wire name; the exported
        // factory cannot accept nil reporter RPID, so classification is native.
        reasonCode: "legacy-count-only",
        createdAt: Date()
      )
      do {
        try store.addExclusion(exclusion)
      } catch {
        Self.log.error(
          "Unable to persist count-only exclusion: \(String(describing: error), privacy: .public)"
        )
      }
      submitPendingOnNaturalTrigger()
      return
    }

    // Persist the close-window inputs before any registry lookup. A process
    // boundary or a failed definition fetch must not erase the only copy of
    // the RPID set and timing needed to reconstruct the Observation.
    let capture = ReportSubmissionCapture(
      id: id,
      eventCode: eventCode,
      eventIdHex: eventIdHex,
      enin: enin,
      peerRpids: peerRpids.sorted(),
      reporterRpid: reporterRpid,
      participantCommitment: participantCommitment,
      eventSigningPublicKey: eventSigningPublicKey,
      finalizedAt: Date().timeIntervalSince1970
    )
    do {
      try store.addPendingCapture(capture)
    } catch {
      Self.log.error("Unable to persist raw close-window capture: \(String(describing: error), privacy: .public)")
      return
    }
    activeSessionCaptureIds.insert(capture.id)
    processPendingCapture(capture)
    submitPendingOnNaturalTrigger()
  }

  private func processPendingCapture(_ capture: ReportSubmissionCapture) {
    if store.record(id: capture.id) != nil {
      do {
        try store.removePendingCapture(id: capture.id)
      } catch {
        Self.log.error("Unable to remove a completed raw close-window capture: \(String(describing: error), privacy: .public)")
      }
      return
    }
    guard store.hasReadableExclusions else {
      recordSigningKeyFailure(.discardFailed)
      return
    }
    // The exclusion is the terminal decision, including a crash between its
    // write and removal of the raw input. Such an input must never sign.
    if store.exclusions.contains(where: { $0.id == capture.id && $0.signingDiscardReason != nil }) {
      removeExcludedCapture(capture)
      return
    }
    guard resolvingCaptures.insert(capture.id).inserted else { return }
    let signingCryptography: any SensingCryptography
    do {
      let snapshot: any SensingCryptography
      if activeSessionCaptureIds.contains(capture.id) {
        snapshot = try eventSigningCryptography.signingSnapshot()
      } else {
        snapshot = try eventSigningCryptography.recoverySigningSnapshot()
        onRecoveryDeviceKeyRead?()
      }
      signingCryptography = try snapshot.signingSnapshot(
        eventCode: capture.eventCode, matching: capture.eventSigningPublicKey
      )
    } catch let error as EventSigningKeyContinuityError {
      resolvingCaptures.remove(capture.id)
      discardCapture(capture, reason: error.discardReason)
      return
    } catch {
      resolvingCaptures.remove(capture.id)
      recordSigningKeyFailure(.unavailable)
      Self.log.error("Deferred canonical submission while the device signing key is unavailable")
      return
    }
    guard let eventIdHex = capture.eventIdHex,
          eventIdHex.normalizedCanonicalEventIdHex != nil
    else {
      resolvingCaptures.remove(capture.id)
      Self.log.error("Deferred canonical submission without a canonical Event ID")
      return
    }
    definitionProvider.resolveReportingTerminalCode(eventIdHex: eventIdHex) { [weak self] verified, terminalCode in
      Task { @MainActor [weak self] in
        guard let self, !self.retryController.isStopped else { return }
        self.resolvingCaptures.remove(capture.id)
        if verified == nil, let terminalCode {
          // Saved evidence stays; only the unsent notice stops counting it.
          do {
            try self.store.markCaptureDefinitionUnavailable(id: capture.id, code: terminalCode)
          } catch {
            Self.log.error("Unable to record a terminal definition outcome: \(String(describing: error), privacy: .public)")
          }
        }
        self.prepareAndQueueWindow(capture: capture, verified: verified, signingCryptography: signingCryptography)
      }
    }
  }

  private func discardCapture(_ capture: ReportSubmissionCapture, reason: EventSigningDiscardReason) {
    do {
      try store.addExclusion(ReportSubmissionExclusion(
        id: capture.id, eventCode: capture.eventCode, eventIdHex: capture.eventIdHex,
        enin: capture.enin, peerCount: capture.peerRpids.count,
        reasonCode: reason == .keyChanged ? "signing-key-changed" : "signing-key-unverifiable", createdAt: Date(),
        signingKeyChangeNoticeAcknowledged: isSigningKeyChangeAcknowledged?(capture.eventCode) == true
      ))
      try store.removePendingCapture(id: capture.id)
      notifySigningKeyChange(forEventCode: capture.eventCode)
    } catch {
      recordSigningKeyFailure(.discardFailed)
      Self.log.error("Unable to remove an unsigned window that could not be saved")
    }
  }

  private func removeExcludedCapture(_ capture: ReportSubmissionCapture) {
    do {
      try store.removePendingCapture(id: capture.id)
      notifySigningKeyChange(forEventCode: capture.eventCode)
    } catch {
      recordSigningKeyFailure(.discardFailed)
      Self.log.error("Unable to remove an excluded unsigned window")
    }
  }

  private func prepareAndQueueWindow(
    capture: ReportSubmissionCapture,
    verified: VerifiedSubmissionDefinition?,
    signingCryptography: any SensingCryptography
  ) {
    guard let verified,
          let eventId = verified.configuration.eventId,
          let definitionDigest = verified.configuration.eventDefinitionDigest,
          let requestedEventIdHex = capture.eventIdHex
    else {
      Self.log.error("Deferred canonical submission without a verified Event Definition")
      return
    }

    let reporterRpid = capture.reporterRpid
    let eventIdHex = Data(bytesFromKotlinByteArray: eventId.toByteArray()).hexString
    guard requestedEventIdHex.normalizedCanonicalEventIdHex == eventIdHex else {
      Self.log.error("Deferred canonical submission whose definition Event ID did not match the requested Event ID")
      return
    }
    let definitionDigestHex = Data(
      bytesFromKotlinByteArray: definitionDigest.toByteArray()
    ).hexString
    let observerHex: String
    do {
      observerHex = try signingCryptography.eventSigningPublicKey(eventCode: capture.eventCode).hexString
    } catch {
      recordSigningKeyFailure(.unavailable)
      Self.log.error("Deferred canonical submission while the device signing key is unavailable")
      return
    }
    let observedRpidHexes = capture.peerRpids.map { $0.lowercased() }.sorted()
    let evidence = ExportedKotlinPackages.org.levarac.parallax.observation
      .createMutualSensingWindowEvidence(
        idHex: capture.id.hexString,
        eventIdHex: eventIdHex,
        eventDefinitionDigestHex: definitionDigestHex,
        observerHex: observerHex,
        finalizedAt: capture.finalizedAt,
        reporterRpidHex: reporterRpid,
        enin: Int64(capture.enin),
        observedRpidHexes: observedRpidHexes,
        rpidClaimHex: nil,
        participantCommitmentHex: capture.participantCommitment?.hexString,
        legacyPeerCount: nil
      )
    guard let evidence else {
      Self.log.error("Skipped canonical submission with malformed close-window evidence")
      return
    }

    let preparation = ExportedKotlinPackages.org.levarac.parallax.observation
      .prepareMutualSensingObservation(evidence: evidence)
    guard let eligible = preparation as?
      ExportedKotlinPackages.org.levarac.parallax.observation.ObservationPreparationResult.Eligible
    else {
      Self.log.error("Skipped an ineligible canonical close-window observation")
      return
    }

    let signatureInput = Data(
      bytesFromKotlinByteArray: eligible.prepared.signatureStructure.toByteArray()
    )
    let signature: SensingRecoverableSignature
    do {
      signature = try signingCryptography.signWindowReport(eventCode: capture.eventCode, bytes: signatureInput)
    } catch {
      recordSigningKeyFailure(.unavailable)
      Self.log.error("Deferred canonical submission while the device signing key is unavailable")
      return
    }
    let signed = eligible.prepared.signWithCompactSignatureHex(
      rHex: signature.r.hexString,
      sHex: signature.s.hexString
    )
    let stored = ExportedKotlinPackages.org.levarac.parallax.submission
      .storeSignedObservation(signed: signed)
    let record = ReportSubmissionRecord(
      id: capture.id,
      eventCode: capture.eventCode,
      endpoint: verified.configuration.submissionEndpoint,
      receiptPublicKeyHex: Data(
        bytesFromKotlinByteArray: verified.configuration.receiptPublicKey.toByteArray()
      ).hexString,
      eventIdHex: eventIdHex,
      eventDefinitionDigestHex: definitionDigestHex,
      validFrom: verified.configuration.validFrom,
      validUntil: verified.configuration.validUntil,
      signedObservationHex: Data(
        bytesFromKotlinByteArray: stored.signedBytes.toByteArray()
      ).hexString,
      observationDigestHex: Data(
        bytesFromKotlinByteArray: stored.observationDigest.toByteArray()
      ).hexString,
      operatorIdHex: Data(
        bytesFromKotlinByteArray: verified.configuration.operatorId.toByteArray()
      ).hexString,
      createdAt: capture.createdAt
    )

    do {
      try store.add(record)
      try store.removePendingCapture(id: capture.id)
    } catch {
      Self.log.error("Unable to persist canonical Observation: \(String(describing: error), privacy: .public)")
    }
    submitPending()
  }

  func submissionState(forEventCode eventCode: String) -> ReportSubmissionState? {
    store.records
      .filter { $0.eventCode == eventCode }
      .max { $0.submissionState.progressRank < $1.submissionState.progressRank }?
      .submissionState
  }

  func excludedWindowCount(forEventCode eventCode: String) -> Int {
    store.exclusions.filter { $0.eventCode == eventCode }.count
  }

  func labRecordProjection() -> Result<[LabRecordMetadata], ReportSubmissionStore.LabRecordProjectionError> {
    store.labRecordProjection()
  }

  func submitPending() {
    submitPending(allowEarlyProbe: false)
  }

  func submitPendingOnNaturalTrigger() {
    submitPending(allowEarlyProbe: true)
  }

  private func submitPending(allowEarlyProbe: Bool) {
    guard !retryController.isStopped else { return }
    for capture in store.pendingCaptures {
      processPendingCapture(capture)
    }
    guard inFlight.isEmpty else { return }
    let oldestFirst = store.pendingRecords.sorted {
      if $0.createdAt != $1.createdAt { return $0.createdAt < $1.createdAt }
      return $0.id.uuidString < $1.id.uuidString
    }
    for record in oldestFirst {
      guard let origin = submissionOperatorOrigin(record.endpoint) else {
        Self.log.error("Skipped a persisted submission with invalid operator origin")
        continue
      }
      guard retryController.canBeginAttempt(operatorOrigin: origin, allowEarlyProbe: allowEarlyProbe) else { continue }
      guard let stored = ExportedKotlinPackages.org.levarac.parallax.submission
        .restoreStoredObservation(signedBytesHex: record.signedObservationHex) else {
        Self.log.error("Skipped a persisted submission with invalid queue bytes")
        continue
      }
      guard Data(bytesFromKotlinByteArray: stored.observationDigest.toByteArray())
        .hexString.caseInsensitiveCompare(record.observationDigestHex) == .orderedSame else {
        Self.log.error("Skipped a persisted submission with mismatched queue digest")
        continue
      }
      guard let configuration = makeConfiguration(for: record) else {
        Self.log.error("Skipped a persisted submission with invalid queue metadata")
        continue
      }
      guard hasViewedFirstUploadNotice() else {
        firstUploadNoticeRequested = true
        onFirstUploadNoticeRequired?()
        return
      }
      guard retryController.beginAttempt(operatorOrigin: origin, allowEarlyProbe: allowEarlyProbe) else { continue }
      inFlight.insert(record.id)
      if record.submissionState == .submitting {
        lookupReceipt(
          for: record,
          stored: stored,
          configuration: configuration
        )
      } else {
        beginPost(
          for: record,
          stored: stored,
          configuration: configuration
        )
      }
      return
    }
    retryController.schedulePendingRetry()
  }

  func stop() {
    guard !retryController.isStopped else { return }
    retryController.stop()
    client.close()
    inFlight.removeAll()
    resolvingCaptures.removeAll()
  }

  isolated deinit {
    stop()
  }

  private func beginPost(
    for record: ReportSubmissionRecord,
    stored: ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1,
    configuration: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration
  ) {
    do {
      _ = try store.markSubmitting(for: record.id)
    } catch {
      inFlight.remove(record.id)
      Self.log.error("Unable to persist SUBMITTING state: \(String(describing: error), privacy: .public)")
      retryController.schedulePendingRetry()
      return
    }
    post(
      for: record,
      stored: stored,
      configuration: configuration
    )
  }

  private func lookupReceipt(
    for record: ReportSubmissionRecord,
    stored: ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1,
    configuration: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration
  ) {
    client.lookupReceipt(observation: stored, configuration: configuration) { [weak self] result in
      Task { @MainActor [weak self] in
        guard let self, !self.retryController.isStopped else { return }
        let decision = ReportSubmissionResultDecision(result, phase: .RECEIPT_LOOKUP)
        switch decision {
        case .persistReceipt:
          guard let receipt = result.receipt else {
            return self.finishFailedSubmission(result, decision: .retryLater, for: record)
          }
          self.persistAcceptedReceipt(receipt, for: record)
        case .postAfterMissingReceipt:
          // A durable SUBMITTING state means a POST may have reached the
          // operator. Only an explicit missing receipt permits the POST.
          self.post(for: record, stored: stored, configuration: configuration)
        case .retryLater, .stopTerminal:
          self.finishFailedSubmission(result, decision: decision, for: record)
        }
      }
    }
  }

  private func post(
    for record: ReportSubmissionRecord,
    stored: ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1,
    configuration: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration
  ) {
    #if DEBUG
    let observePostStage = postStageObserverForTesting
    observePostStage?(.beforePost)
    #endif
    client.submit(observation: stored, configuration: configuration) { [weak self] result in
      #if DEBUG
      if let observePostStage {
        let hasVerifiedReceipt = result.isSuccess && result.receipt != nil
        observePostStage(hasVerifiedReceipt ? .verifiedReceiptResult : .clientResultWithoutVerifiedReceipt)
      }
      #endif
      Task { @MainActor [weak self] in
        #if DEBUG
        observePostStage?(.mainActorCallback)
        #endif
        guard let self, !self.retryController.isStopped else { return }
        let decision = ReportSubmissionResultDecision(result, phase: .POST)
        guard decision == .persistReceipt, let receipt = result.receipt else {
          // A POST result is never a missing-receipt answer; if one ever were,
          // keep the record rather than guess.
          let failure: ReportSubmissionResultDecision = decision == .stopTerminal ? .stopTerminal : .retryLater
          self.finishFailedSubmission(result, decision: failure, for: record)
          return
        }
        #if DEBUG
        if let receiptPersistenceGate = self.receiptPersistenceGate,
           !receiptPersistenceGate() {
          self.inFlight.remove(record.id)
          return
        }
        #endif
        self.persistAcceptedReceipt(receipt, for: record)
      }
    }
  }

  private func persistAcceptedReceipt(
    _ receipt: ExportedKotlinPackages.org.levarac.parallax.submission.AcceptanceReceipt,
    for record: ReportSubmissionRecord
  ) {
    var shouldDrain = false
    defer {
      inFlight.remove(record.id)
      if shouldDrain { submitPending() }
    }
    do {
      _ = try store.storeReceipt(
        for: record.id,
        signedReceiptHex: Data(
          bytesFromKotlinByteArray: receipt.signedBytes.toByteArray()
        ).hexString
      )
      if let origin = submissionOperatorOrigin(record.endpoint) { retryController.finish(operatorOrigin: origin) }
      shouldDrain = true
    } catch {
      Self.log.error("Unable to persist verified AcceptanceReceipt: \(String(describing: error), privacy: .public)")
      retryController.schedulePendingRetry()
    }
  }

  /// Applies a `retryLater` or `stopTerminal` decision; any other decision is
  /// treated as `retryLater` so the record is kept.
  private func finishFailedSubmission(
    _ result: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult,
    decision: ReportSubmissionResultDecision,
    for record: ReportSubmissionRecord
  ) {
    var shouldDrain = false
    defer {
      inFlight.remove(record.id)
      if shouldDrain { submitPending() }
    }
    if decision != .stopTerminal {
      do {
        try store.markRetryableSendFailure(for: record.id)
      } catch {
        Self.log.error("Unable to persist waiting-notice metadata")
      }
      if let origin = submissionOperatorOrigin(record.endpoint) {
        retryController.retry(operatorOrigin: origin) { [weak self] in self?.submitPending() }
      }
      shouldDrain = true
      return
    }
    do {
      _ = try store.markTerminalFailure(
        for: record.id,
        code: ExportedKotlinPackages.org.levarac.beid.shared.report.terminalSubmissionErrorCode(errorCode: result.errorCode)
      )
      if let origin = submissionOperatorOrigin(record.endpoint) { retryController.finish(operatorOrigin: origin) }
      shouldDrain = true
    } catch {
      Self.log.error("Unable to persist terminal submission failure: \(String(describing: error), privacy: .public)")
      retryController.schedulePendingRetry()
    }
  }

  private func makeConfiguration(
    for record: ReportSubmissionRecord
  ) -> ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration? {
    ExportedKotlinPackages.org.levarac.parallax.submission
      .createSubmissionOperatorConfigurationWithOperatorId(
        endpoint: record.endpoint,
        receiptPublicKeyHex: record.receiptPublicKeyHex,
        operatorIdHex: record.operatorIdHex,
        eventIdHex: record.eventIdHex,
        eventDefinitionDigestHex: record.eventDefinitionDigestHex,
        validFrom: record.validFrom,
        validUntil: record.validUntil,
        allowInsecureLoopbackForTests: allowInsecureLoopbackForTests
      )
  }

  private static func isEnabled(bundle: Bundle) -> Bool {
    guard let raw = bundle.object(forInfoDictionaryKey: "BeidReportSubmissionEnabled") as? String else {
      return false
    }
    return ["1", "yes", "true", "on"].contains(
      raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    )
  }

  /// Exposes the same `BeidReportSubmissionEnabled` build-flag check
  /// `makeIfEnabled(bundle:...)` already gates on, for callers (gh#291's
  /// Daily Summary screen) that need to state the submission pipeline's
  /// on/off status in words without constructing a runtime instance. Reuses
  /// `isEnabled(bundle:)` rather than re-reading the Info.plist key a second
  /// time, so the two can never disagree about what "enabled" means.
  static func isSubmissionEnabled(bundle: Bundle = .main) -> Bool {
    isEnabled(bundle: bundle)
  }
}

private extension Data {
  init(bytesFromKotlinByteArray bytes: ExportedKotlinPackages.kotlin.ByteArray) {
    self.init((0..<Int(bytes.size)).map { index in
      UInt8(bitPattern: bytes[Int32(index)])
    })
  }

  var hexString: String {
    map { String(format: "%02x", $0) }.joined()
  }
}

private extension UUID {
  var hexString: String {
    var copy = self
    return withUnsafeBytes(of: &copy) { Data($0).hexString }
  }
}

private extension ReportSubmissionState {
  /// Ordering for `submissionState(forEventCode:)`'s "most advanced state
  /// wins" rule: an event with both a `.submitting` and an `.accepted`
  /// record must report `.accepted`, not whichever record happened to be
  /// stored first.
  var progressRank: Int {
    switch self {
    case .prepared: return 0
    case .submitting: return 1
    case .accepted: return 2
    }
  }
}

private extension String {
  var normalizedCanonicalEventIdHex: String? {
    let value = hasPrefix("0x") || hasPrefix("0X") ? String(dropFirst(2)) : self
    guard value.count == 64,
          value.allSatisfy({
            ($0 >= "0" && $0 <= "9") ||
              ($0 >= "a" && $0 <= "f") ||
              ($0 >= "A" && $0 <= "F")
          })
    else {
      return nil
    }
    return value.lowercased()
  }
}
