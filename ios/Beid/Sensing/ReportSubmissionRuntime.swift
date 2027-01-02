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
  /// Asks which definition is in force at `observedAt`, the closing time of a
  /// window. A failed question reports the registry client's error code.
  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  )
}

/// Native adapter from the registry module's verified EventDefinitionContext
/// to the shared submission configuration. The endpoint, receipt key, event
/// identity, digest, and validity all come from one context object.
@MainActor
final class RegistryEventDefinitionContextProvider: EventDefinitionContextProvider {
  typealias Lookup = (
    String,
    Int64,
    @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) -> Void

  private let lookup: Lookup

  init(
    client: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient,
    allowInsecureLoopbackForTests: Bool = false
  ) {
    self.lookup = { eventIdHex, observedAt, completion in
      client.resolveEventDefinition(
        eventIdHex: eventIdHex,
        pin: ExportedKotlinPackages.org.levarac.parallax.registry.safeRegistryReadPin(),
        useTimeEpochSeconds: observedAt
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
            completion(nil, resolution.errorCode)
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
  init(lookup: @escaping Lookup) {
    self.lookup = lookup
  }

  func resolve(
    eventIdHex: String,
    observedAt: Int64,
    completion: @escaping (VerifiedSubmissionDefinition?, String?) -> Void
  ) {
    guard let normalized = eventIdHex.normalizedCanonicalEventIdHex else {
      completion(nil, nil)
      return
    }
    lookup(normalized, observedAt, completion)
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
final class DefaultReportSubmissionRetryScheduler: ReportSubmissionRetryScheduler {
  func schedule(
    after delay: TimeInterval,
    action: @escaping @MainActor () -> Void
  ) -> any ReportSubmissionRetryCancellation {
    ReportSubmissionRetryTask(Task { @MainActor in
      do {
        // The controller checks the deadline again after each wakeup.
        try await Task.sleep(nanoseconds: UInt64(min(delay, 86_400) * 1_000_000_000))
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
        let scheme = url.scheme?.lowercased(), let host = url.host?.lowercased(), !host.isEmpty,
        scheme == "https" || scheme == "http" else { return nil }
  let port = url.port ?? (scheme == "https" ? 443 : 80)
  return "\(scheme)://\(host):\(port)"
}

@MainActor
final class ReportSubmissionRetryController {
  // One retry budget per origin, irrespective of that operator's queue size.
  // Shared code owns the attempt count and the wait; this class owns the
  // clock, the random factor, the deadlines and the timer.

  private struct ScheduledRetry {
    let token: UUID
    let deadline: TimeInterval
    let cancellation: any ReportSubmissionRetryCancellation
  }

  private let scheduler: any ReportSubmissionRetryScheduler
  private let now: () -> TimeInterval
  private let jitter: () -> Double
  private struct OperatorRetry {
    var attempt: Int32 = 0
    var deadline: TimeInterval?
    var operatorDeadline: TimeInterval = 0

    var wakeup: TimeInterval? {
      deadline.map {
        ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryDeadline(
          localDeadline: $0, operatorDeadline: operatorDeadline
        )
      }
    }
  }

  private var operators: [String: OperatorRetry] = [:]
  private var retryAction: (@MainActor () -> Void)?
  private var scheduled: ScheduledRetry?
  private(set) var isStopped = false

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
    guard canBeginAttempt(operatorOrigin: operatorOrigin, allowEarlyProbe: allowEarlyProbe) else { return false }
    var state = operators[operatorOrigin] ?? OperatorRetry()
    // The runtime owns the single device-wide slot. Suspend the wakeup while
    // that slot is occupied, without erasing another operator's deadline.
    cancelScheduledRetry()
    state.deadline = nil
    state.attempt = ExportedKotlinPackages.org.levarac.parallax.submission.nextSubmissionRetryAttempt(
      previousAttempt: state.attempt
    )
    operators[operatorOrigin] = state
    return true
  }

  func waitForOperator(_ origin: String, seconds: TimeInterval, action: @escaping @MainActor () -> Void) {
    guard !isStopped, seconds > 0 else { return }
    var state = operators[origin] ?? OperatorRetry()
    state.operatorDeadline = max(state.operatorDeadline, now() + seconds)
    state.deadline = state.operatorDeadline
    operators[origin] = state
    retryAction = action
  }

  func isRetry(operatorOrigin: String) -> Bool {
    (operators[operatorOrigin]?.attempt ?? 0) > 1
  }

  func canBeginAttempt(operatorOrigin: String, allowEarlyProbe: Bool = false) -> Bool {
    guard !isStopped else { return false }
    guard let state = operators[operatorOrigin] else { return true }
    guard now() >= state.operatorDeadline else { return false }
    guard let deadline = state.deadline else { return true }
    return allowEarlyProbe || now() >= deadline
  }

  func retry(operatorOrigin: String = "default", action: @escaping @MainActor () -> Void) {
    guard !isStopped, var state = operators[operatorOrigin], state.attempt > 0 else { return }
    let delay = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryDelaySeconds(
      attempt: state.attempt,
      jitterUnit: jitter()
    )
    state.deadline = now() + delay
    operators[operatorOrigin] = state
    retryAction = action
    schedulePendingRetry()
  }

  func finish(operatorOrigin: String = "default") {
    operators.removeValue(forKey: operatorOrigin)
    schedulePendingRetry()
  }

  func schedulePendingRetry() {
    guard !isStopped else { return }
    guard let deadline = operators.values.compactMap(\.wakeup).min(), let action = retryAction else {
      cancelScheduledRetry()
      return
    }
    if scheduled?.deadline != deadline { armRetry(deadline: deadline, action: action) }
  }

  func stop() {
    isStopped = true
    cancelScheduledRetry()
    operators.removeAll()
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

@MainActor
protocol WindowReportSubmissionRuntimeProtocol: AnyObject {
  var hasSendingPermission: Bool { get }
  var onWindowSaveFailure: ((Bool) -> Void)? { get set }
  /// A window whose first save failed, or which was still open at the last exit, is now saved.
  var onLateWindowSave: (() -> Void)? { get set }
  func retryWindowSaves()
  func checkpointWindow(_ capture: ReportSubmissionCapture) -> Bool
  var onFirstUploadNoticeRequired: (() -> Void)? { get set }
  func continueAfterFirstUploadNotice()
  func allowSendingAtJoin()
  func withdrawSendingPermission()
  var onEventSigningKeyFailure: ((EventSigningKeyFailure) -> Void)? { get set }
  var onRecoveryDeviceKeyRead: (() -> Void)? { get set }
  var onSigningKeyChange: ((String, EventSigningDiscardReason) -> Void)? { get set }
  var isSigningKeyChangeAcknowledged: ((String) -> Bool)? { get set }
  var acknowledgedSigningKeyChangeEventCodes: Set<String> { get }
  func acknowledgeSigningKeyChanges() throws
  func acknowledgeSigningKeyChanges(forEventCode eventCode: String) throws
  func hasSavedWindow(id: UUID) -> Bool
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
  func hasSavedWindow(id: UUID) -> Bool { false }
  var hasSendingPermission: Bool { true }
  var onWindowSaveFailure: ((Bool) -> Void)? {
    get { nil }
    set {}
  }
  var onLateWindowSave: (() -> Void)? {
    get { nil }
    set {}
  }
  func retryWindowSaves() {}
  func checkpointWindow(_ capture: ReportSubmissionCapture) -> Bool { false }
  var onFirstUploadNoticeRequired: (() -> Void)? {
    get { nil }
    set {}
  }
  func continueAfterFirstUploadNotice() {}
  func allowSendingAtJoin() {}
  func withdrawSendingPermission() {}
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
  private let clearSendingPermission: () -> Void
  var hasSendingPermission: Bool { hasViewedFirstUploadNotice() }
  private var firstUploadNoticeRequested = false
  var onFirstUploadNoticeRequired: (() -> Void)? {
    didSet {
      if firstUploadNoticeRequested { onFirstUploadNoticeRequired?() }
    }
  }

  func continueAfterFirstUploadNotice() {
    guard firstUploadNoticeRequested else { return }
    allowSendingAtJoin()
  }

  func withdrawSendingPermission() {
    clearSendingPermission()
    firstUploadNoticeRequested = false
  }

  func allowSendingAtJoin() {
    guard !hasSendingPermission else { return }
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
  /// After this answer the unsent notice no longer counts the window.
  private static let noticeExemptDefinitionErrorCode = "definition_validity_mismatch"

  private let eventSigningCryptography: any SensingCryptography
  private let definitionProvider: any EventDefinitionContextProvider
  private let store: ReportSubmissionStore
  private let client: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionClient
  private let retryController: ReportSubmissionRetryController
  private let retryScheduler: any ReportSubmissionRetryScheduler
  private var recoveredWindows: [ReportSubmissionCapture]
  private var recoveryTimer: (any ReportSubmissionRetryCancellation)?
  private var unsaved: [UUID: ReportSubmissionCapture] = [:]
  private var saveTimers: [UUID: any ReportSubmissionRetryCancellation] = [:]
  var onWindowSaveFailure: ((Bool) -> Void)?
  var onLateWindowSave: (() -> Void)?
  /// The phone's date and time: the signed closing time, and the time of a
  /// question about the definition of a window.
  private let wallClock: () -> Date
  private let allowInsecureLoopbackForTests: Bool
  private var failedAttempts: [UUID: Int32] = [:]
  private var inFlight = Set<UUID>()
  /// Closed windows that wait for their definition, in the order of their closing.
  private var definitionQueue: [UnsignedWindow] = []
  private var isDefinitionAnswerPending = false
  /// An occasion to ask came while a question was open, for example because the
  /// app came back to the front after the connection returned.
  private var shouldAskAgain = false
  /// Every definition the registry has answered, by event ID. A past one
  /// cannot change, and the periods of an event do not overlap.
  private var knownDefinitions: [String: [VerifiedSubmissionDefinition]] = [:]
  /// Set once the registry has answered that a window has no definition. In
  /// memory only, so a restarted app asks at once.
  private var lastDefinitionQuestionEndedAt: [UUID: Int64] = [:]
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
  var isResolvingDefinitionsForTesting: Bool { !definitionQueue.isEmpty }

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
    wallClock: @escaping () -> Date,
    retryJitter: @escaping () -> Double,
    hasViewedFirstUploadNotice: @escaping () -> Bool,
    markFirstUploadNoticeViewed: @escaping () -> Void,
    clearSendingPermission: @escaping () -> Void,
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
    self.wallClock = wallClock
    self.retryScheduler = retryScheduler
    self.recoveredWindows = store.loadWindows()
    self.retryController = ReportSubmissionRetryController(scheduler: retryScheduler, now: now, jitter: retryJitter)
    self.allowInsecureLoopbackForTests = allowInsecureLoopbackForTests
    self.hasViewedFirstUploadNotice = hasViewedFirstUploadNotice
    self.markFirstUploadNoticeViewed = markFirstUploadNoticeViewed
    self.clearSendingPermission = clearSendingPermission
    for record in store.pendingRecords {
      if let deadline = record.retryAfterEpochMilliseconds {
        waitForOperator(
          of: record,
          until: ExportedKotlinPackages.org.levarac.parallax.submission.savedSubmissionWaitEpochMilliseconds(
            deadline: deadline, nowEpochMilliseconds: Int64(wallClock().timeIntervalSince1970 * 1_000)
          )
        )
      }
    }
  }

  private func waitForOperator(of record: ReportSubmissionRecord, until deadline: Int64) {
    guard let origin = submissionOperatorOrigin(record.endpoint) else { return }
    let remaining = Double(deadline) / 1_000 - wallClock().timeIntervalSince1970
    retryController.waitForOperator(origin, seconds: remaining) { [weak self] in self?.submitPending() }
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
    wallClock: @escaping () -> Date = { Date() },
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
      wallClock: wallClock,
      retryJitter: retryJitter,
      hasViewedFirstUploadNotice: hasViewedFirstUploadNotice ?? {
        noticeDefaults.bool(forKey: firstUploadNoticeKey)
      },
      markFirstUploadNoticeViewed: markFirstUploadNoticeViewed ?? {
        noticeDefaults.set(true, forKey: firstUploadNoticeKey)
      },
      clearSendingPermission: { noticeDefaults.removeObject(forKey: firstUploadNoticeKey) },
      allowInsecureLoopbackForTests: allowInsecureLoopbackForTests
    )
  }

  // A retained capture is already saved even if the event definition is
  // unavailable, signing failed or the report cannot be sent.
  func hasSavedWindow(id: UUID) -> Bool { store.hasClosedWindow(id: id) }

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

    // A closing is repeated when only its legacy signature was missing. The
    // window keeps its first capture, with the time at which it closed.
    guard unsaved[id] == nil, !store.hasClosedWindow(id: id) else {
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
      finalizedAt: wallClock().timeIntervalSince1970
    )
    activeSessionCaptureIds.insert(id)
    if saveCapture(capture) { submitPendingOnNaturalTrigger() }
  }

  func checkpointWindow(_ capture: ReportSubmissionCapture) -> Bool {
    guard !retryController.isStopped, unsaved[capture.id] == nil,
          !store.hasClosedWindow(id: capture.id) else { return false }
    do {
      try store.saveWindow(capture)
      return true
    } catch {
      Self.log.error("Unable to save the open observation window")
      return false
    }
  }

  /// Only files present at launch belong here. Live windows still have their
  /// own timers and can close earlier on rotation, background or stop.
  private func recoverWindows() {
    guard !recoveredWindows.isEmpty else { return }
    let now = wallClock().timeIntervalSince1970
    recoveryTimer?.cancel()
    recoveryTimer = nil
    let windows = recoveredWindows
    recoveredWindows.removeAll()
    for capture in windows {
      if store.hasClosedWindow(id: capture.id) {
        store.removeWindow(id: capture.id)
      } else if capture.finalizedAt <= now {
        if saveCapture(capture) { onLateWindowSave?() }
      } else {
        recoveredWindows.append(capture)
      }
    }
    if let next = recoveredWindows.map(\.finalizedAt).min() {
      recoveryTimer = retryScheduler.schedule(after: min(30, next - now)) { [weak self] in
        self?.submitPending()
      }
    }
  }

  /// Freeze the inputs at the first close. Each window has its own retry
  /// budget, so an older failure cannot block a newer window.
  private func saveCapture(_ capture: ReportSubmissionCapture, retries: Int = 3) -> Bool {
    let id = capture.id
    do {
      if !store.hasClosedWindow(id: id) { try store.addPendingCapture(capture) }
      store.removeWindow(id: id)
      if unsaved.removeValue(forKey: id) != nil {
        onLateWindowSave?()
        if unsaved.isEmpty { onWindowSaveFailure?(false) }
      }
      return true
    } catch {
      if unsaved.updateValue(capture, forKey: id) == nil {
        // Preserve the actual close time and last batch if only the queue failed.
        try? store.saveWindow(capture)
        onWindowSaveFailure?(true)
      }
      if retries > 0 {
        saveTimers[id] = retryScheduler.schedule(after: 10) { [weak self] in
          guard let self, !self.retryController.isStopped, self.unsaved[id] != nil else { return }
          self.saveTimers[id] = nil
          if self.saveCapture(capture, retries: retries - 1) { self.submitPending() }
        }
      }
      return false
    }
  }

  func retryWindowSaves() {
    guard !retryController.isStopped else { return }
    for capture in unsaved.values {
      saveTimers.removeValue(forKey: capture.id)?.cancel()
      _ = saveCapture(capture)
    }
    if !unsaved.isEmpty { onWindowSaveFailure?(true) }
    submitPending()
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
    guard capture.definitionIsFinal != true else { return }
    guard !definitionQueue.contains(where: { $0.capture.id == capture.id }) else { return }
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
      discardCapture(capture, reason: error.discardReason)
      return
    } catch {
      recordSigningKeyFailure(.unavailable)
      Self.log.error("Deferred canonical submission while the device signing key is unavailable")
      return
    }
    guard let eventIdHex = capture.eventIdHex?.normalizedCanonicalEventIdHex else {
      Self.log.error("Deferred canonical submission without a canonical Event ID")
      return
    }
    let window = UnsignedWindow(
      capture: capture,
      eventIdHex: eventIdHex,
      observedAt: BeidSharedKit.report.windowObservedAtEpochSeconds(closedAtEpochSeconds: capture.finalizedAt),
      signingCryptography: signingCryptography
    )
    if let known = knownDefinition(for: window) {
      prepareAndQueueWindow(capture: capture, verified: known, signingCryptography: signingCryptography)
      return
    }
    guard BeidSharedKit.report.isDefinitionQuestionDue(
      observedAt: window.observedAt,
      lastQuestionEndedAt: lastDefinitionQuestionEndedAt[capture.id],
      now: Int64(wallClock().timeIntervalSince1970)
    ) else { return }
    definitionQueue.append(window)
  }

  private struct UnsignedWindow {
    let capture: ReportSubmissionCapture
    let eventIdHex: String
    /// The closing time as the signed Observation carries it.
    let observedAt: Int64
    /// The key read before the question. The same one signs after the answer.
    let signingCryptography: any SensingCryptography
  }

  private func knownDefinition(for window: UnsignedWindow) -> VerifiedSubmissionDefinition? {
    knownDefinitions[window.eventIdHex]?.first { known in
      guard let validFrom = known.configuration.validFrom,
            let validUntil = known.configuration.validUntil else { return false }
      return BeidSharedKit.report.knownDefinitionCoversWindow(
        observedAt: window.observedAt, validFrom: validFrom, validUntil: validUntil
      )
    }
  }

  /// Works on one waiting window at a time. The windows that an earlier answer
  /// covers come first, each in its own turn so that signing many of them does
  /// not block the screen. Only then is the registry asked again.
  private func advanceDefinitionQueue() {
    guard !isDefinitionAnswerPending,
          let window = definitionQueue.first(where: { knownDefinition(for: $0) != nil }) ?? definitionQueue.first
    else { return }
    isDefinitionAnswerPending = true
    shouldAskAgain = false
    let askedAt = Int64(wallClock().timeIntervalSince1970)
    let finish: (VerifiedSubmissionDefinition?, String?) -> Void = { [weak self] definition, errorCode in
      Task { @MainActor [weak self] in
        guard let self, !self.retryController.isStopped else { return }
        self.isDefinitionAnswerPending = false
        self.finishDefinitionAnswer(
          for: window, definition: definition, errorCode: errorCode, askedAt: askedAt
        )
        self.advanceDefinitionQueue()
      }
    }
    if let known = knownDefinition(for: window) {
      finish(known, nil)
    } else {
      definitionProvider.resolve(
        eventIdHex: window.eventIdHex, observedAt: window.observedAt, completion: finish
      )
    }
  }

  private func finishDefinitionAnswer(
    for window: UnsignedWindow,
    definition: VerifiedSubmissionDefinition?,
    errorCode: String?,
    askedAt: Int64
  ) {
    let id = window.capture.id
    let decision = BeidSharedKit.report.windowDefinitionDecision(
      observedAt: window.observedAt,
      answerValidFrom: definition?.configuration.validFrom,
      answerValidUntil: definition?.configuration.validUntil,
      errorCode: errorCode,
      // iOS can suspend the app between an answer and this line. The time of the
      // question is never too late, so an old answer cannot become final.
      answeredAt: askedAt
    )
    definitionQueue.removeAll { $0.capture.id == id }
    if decision.hasNoDefinition || lastDefinitionQuestionEndedAt[id] != nil {
      lastDefinitionQuestionEndedAt[id] = Int64(wallClock().timeIntervalSince1970)
    }
    do {
      try store.markCaptureDefinitionUnavailable(
        id: id,
        code: errorCode == Self.noticeExemptDefinitionErrorCode ? errorCode : nil,
        isFinal: decision.isFinal
      )
    } catch {
      Self.log.error("Unable to record a missing definition: \(String(describing: error), privacy: .public)")
    }
    if BeidSharedKit.report.isRegistryUnreachable(errorCode: errorCode) {
      // The other questions would fail too. Their windows stay in the store
      // until the next occasion, which may have come during this question.
      definitionQueue.removeAll()
      if shouldAskAgain { submitPending() }
      return
    }
    guard decision.canSign, let definition else {
      Self.log.error("Deferred canonical submission without a verified Event Definition")
      return
    }
    if knownDefinition(for: window) == nil {
      knownDefinitions[window.eventIdHex, default: []].append(definition)
    }
    prepareAndQueueWindow(
      capture: window.capture, verified: definition, signingCryptography: window.signingCryptography
    )
    if store.record(id: id) != nil { submitPending() }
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
    verified: VerifiedSubmissionDefinition,
    signingCryptography: any SensingCryptography
  ) {
    guard let eventId = verified.configuration.eventId,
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
    // A matching definition ends the exemption even if signing or saving fails.
    if capture.definitionUnavailableCode != nil {
      do {
        try store.clearCaptureDefinitionMismatch(id: capture.id)
      } catch {
        Self.log.error("Unable to clear a recovered definition mismatch")
      }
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
    guard !retryController.isStopped else { return }
    for capture in unsaved.values where saveTimers[capture.id] == nil {
      _ = saveCapture(capture, retries: 0)
    }
    submitPending(allowEarlyProbe: true)
  }

  private func submitPending(allowEarlyProbe: Bool) {
    guard !retryController.isStopped else { return }
    recoverWindows()
    for capture in store.pendingCaptures {
      processPendingCapture(capture)
    }
    // Only now, so that an unreachable registry ends the round for all of them.
    if isDefinitionAnswerPending { shouldAskAgain = true }
    advanceDefinitionQueue()
    guard inFlight.isEmpty else { return }
    let pending = store.pendingRecords.sorted {
      let left = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryRound(
        failedAttempts: failedAttempts[$0.id] ?? 0
      )
      let right = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryRound(
        failedAttempts: failedAttempts[$1.id] ?? 0
      )
      if left != right { return left < right }
      if $0.createdAt != $1.createdAt { return $0.createdAt < $1.createdAt }
      return $0.id.uuidString < $1.id.uuidString
    }
    for record in pending {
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
      guard let signed = ExportedKotlinPackages.org.levarac.parallax.submission
        .storedObservationDefinition(stored: stored),
        signed.eventDefinitionDigestHex == record.eventDefinitionDigestHex?.lowercased() else { continue }
      // Older records can lack both bounds. Leave their decision to the operator.
      let canPost: Bool
      if let start = record.validFrom, let end = record.validUntil {
        canPost = BeidSharedKit.report.knownDefinitionCoversWindow(
          observedAt: signed.observedAtEpochSeconds, validFrom: start, validUntil: end
        )
      } else {
        canPost = true
      }
      if !canPost && record.submissionState != .submitting {
        _ = persistTerminalFailure(for: record, code: "invalid_configuration")
        continue
      }
      guard let configuration = makeConfiguration(for: record) else {
        Self.log.error("Skipped a persisted submission with invalid queue metadata")
        continue
      }
      guard hasSendingPermission else {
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
          configuration: configuration,
          canPost: canPost
        )
      } else {
        beginPost(
          for: record,
          lookupFirst: failedAttempts[record.id] == nil && retryController.isRetry(operatorOrigin: origin),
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
    recoveryTimer?.cancel()
    for timer in saveTimers.values { timer.cancel() }
    saveTimers.removeAll()
    client.close()
    inFlight.removeAll()
    definitionQueue.removeAll()
  }

  isolated deinit {
    stop()
  }

  private func retrySubmission(for record: ReportSubmissionRecord) {
    guard let origin = submissionOperatorOrigin(record.endpoint) else { return }
    failedAttempts[record.id, default: 0] += 1
    retryController.retry(operatorOrigin: origin) { [weak self] in self?.submitPending() }
  }

  private func beginPost(
    for record: ReportSubmissionRecord,
    lookupFirst: Bool,
    stored: ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1,
    configuration: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration
  ) {
    do {
      _ = try store.markSubmitting(for: record.id)
    } catch {
      inFlight.remove(record.id)
      Self.log.error("Unable to persist SUBMITTING state: \(String(describing: error), privacy: .public)")
      retrySubmission(for: record)
      return
    }
    // Keep the same receipt probe when another record takes the retry slot.
    // A record that may not be posted never gets here.
    if lookupFirst {
      lookupReceipt(for: record, stored: stored, configuration: configuration, canPost: true)
    } else {
      post(for: record, stored: stored, configuration: configuration)
    }
  }

  private func lookupReceipt(
    for record: ReportSubmissionRecord,
    stored: ExportedKotlinPackages.org.levarac.parallax.submission.StoredObservationV1,
    configuration: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration,
    canPost: Bool
  ) {
    client.lookupReceipt(observation: stored, configuration: configuration) { [weak self] result in
      Task { @MainActor [weak self] in
        guard let self, !self.retryController.isStopped else { return }
        if result.isSuccess, let receipt = result.receipt {
          self.persistAcceptedReceipt(receipt, for: record)
        } else if result.errorCode == "receipt_not_found" {
          // A durable SUBMITTING state means a POST may have reached the
          // operator. Only an explicit missing receipt permits the POST.
          guard canPost else {
            self.inFlight.remove(record.id)
            if self.persistTerminalFailure(for: record, code: "invalid_configuration") {
              self.submitPending()
            }
            return
          }
          // Permission may have changed while the lookup was in flight.
          // Keep SUBMITTING so a later grant checks for a receipt again.
          guard self.hasSendingPermission else {
            self.inFlight.remove(record.id)
            if let origin = submissionOperatorOrigin(record.endpoint) {
              self.retryController.finish(operatorOrigin: origin)
            }
            return
          }
          self.post(for: record, stored: stored, configuration: configuration)
        } else {
          self.finishFailedSubmission(result, for: record)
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
    // Sample the device wall clock at dispatch of each POST. Shared code
    // decides whether the answer makes it the send time.
    let postSentAt = Date()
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
        guard result.isSuccess, let receipt = result.receipt else {
          self.finishFailedSubmission(result, for: record)
          return
        }
        #if DEBUG
        if let receiptPersistenceGate = self.receiptPersistenceGate,
           !receiptPersistenceGate() {
          self.inFlight.remove(record.id)
          return
        }
        #endif
        let establishesSendTime = ExportedKotlinPackages.org.levarac.parallax.submission.submissionEstablishesSendTime(result: result)
        self.persistAcceptedReceipt(receipt, for: record, sentAt: establishesSendTime ? postSentAt : nil)
      }
    }
  }

  private func persistAcceptedReceipt(
    _ receipt: ExportedKotlinPackages.org.levarac.parallax.submission.AcceptanceReceipt,
    for record: ReportSubmissionRecord,
    sentAt: Date? = nil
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
        ).hexString,
        sentAt: sentAt
      )
      failedAttempts.removeValue(forKey: record.id)
      if let origin = submissionOperatorOrigin(record.endpoint) { retryController.finish(operatorOrigin: origin) }
      shouldDrain = true
    } catch {
      Self.log.error("Unable to persist verified AcceptanceReceipt: \(String(describing: error), privacy: .public)")
      retrySubmission(for: record)
    }
  }

  private func finishFailedSubmission(
    _ result: ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionResult,
    for record: ReportSubmissionRecord
  ) {
    var shouldDrain = false
    defer {
      inFlight.remove(record.id)
      if shouldDrain { submitPending() }
    }
    let disposition = ExportedKotlinPackages.org.levarac.parallax.submission.failedSubmissionDisposition(
      isRetryable: result.isRetryable,
      statusCode: result.statusCode,
      errorCode: result.errorCode
    )
    if disposition == .RETRY {
      let deadline = ExportedKotlinPackages.org.levarac.parallax.submission.submissionRetryAfterEpochMilliseconds(
        result: result, nowEpochMilliseconds: Int64((wallClock().timeIntervalSince1970 * 1_000).rounded(.up))
      )
      if deadline > 0 { waitForOperator(of: record, until: deadline) }
      do {
        try store.markRetryableSendFailure(for: record.id, retryAfterEpochMilliseconds: deadline > 0 ? deadline : nil)
      } catch {
        Self.log.error("Unable to persist waiting-notice metadata")
      }
      retrySubmission(for: record)
      shouldDrain = true
      return
    }
    shouldDrain = persistTerminalFailure(for: record, code: result.errorCode ?? "submission_failed")
  }

  private func persistTerminalFailure(for record: ReportSubmissionRecord, code: String) -> Bool {
    do {
      try store.markTerminalFailure(for: record.id, code: code)
      failedAttempts.removeValue(forKey: record.id)
      if let origin = submissionOperatorOrigin(record.endpoint) { retryController.finish(operatorOrigin: origin) }
      return true
    } catch {
      Self.log.error("Unable to persist terminal submission failure: \(String(describing: error), privacy: .public)")
      retrySubmission(for: record)
      return false
    }
  }

  private func makeConfiguration(
    for record: ReportSubmissionRecord
  ) -> ExportedKotlinPackages.org.levarac.parallax.submission.SubmissionOperatorConfiguration? {
    ExportedKotlinPackages.org.levarac.parallax.submission
      .restoreSubmissionOperatorConfiguration(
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
