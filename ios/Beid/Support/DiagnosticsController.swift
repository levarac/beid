// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Combine
import Foundation

struct DiagnosticsEnrollment {
  let trial: DiagnosticsTrial
  let started: Int64
  let ended: Int64
  let uploadUntil: Int64
  let sample: DiagnosticsClockCorrection

  func contains(wall: Int64, correction: DiagnosticsClockCorrection) -> Bool {
    let (utc, overflow) = wall.addingReportingOverflow(correction.offset)
    guard !overflow, utc >= started, utc < ended, correction.uncertainty >= 0 else { return false }
    return utc - started >= correction.uncertainty && ended - utc > correction.uncertainty
  }

  // The accepted interval must contain the whole clock uncertainty range.
  // The monotonic delta keeps a wall-clock adjustment from extending consent.
  func remaining(at now: DiagnosticsTimestamp) -> Int64? {
    guard started > 0, started < ended, ended <= 9_007_199_254_740_991,
      ended - started <= 3_600_000, uploadUntil >= ended, uploadUntil - ended <= 86_400_000,
      sample.uncertainty >= 0, sample.uncertainty < 3_600_000,
      now.monotonic >= sample.sampledAt.monotonic, !now.needsNewAnchor(relativeTo: sample.sampledAt)
    else { return nil }
    let elapsed = now.monotonic - sample.sampledAt.monotonic
    let (anchor, overflow) = sample.sampledAt.wall.addingReportingOverflow(sample.offset)
    guard !overflow, anchor > 0, anchor <= ended, elapsed < ended - anchor else { return nil }
    let utc = anchor + elapsed
    guard utc - sample.uncertainty >= started, utc + sample.uncertainty < ended else { return nil }
    return ended - utc - sample.uncertainty
  }
}

@MainActor
final class DiagnosticsController: ObservableObject {
  typealias Upload = @MainActor (Data) async throws -> Int

  typealias Enroll = @MainActor () async throws -> DiagnosticsEnrollment?

  private static let finalFlushLead: Int64 = 15_000

  enum StopReason { case authorization, unknownTrial, expired, limit, cleanup, unavailable, idle }
  @Published private(set) var isOptedIn: Bool
  @Published private(set) var resumeTime: Date?
  @Published private(set) var isChecking = false
  var refreshClock: (@MainActor () async -> Void)?
  private let enroll: Enroll?
  private var enrollment: DiagnosticsEnrollment?
  private var checkID: UUID?
  private let verificationRetryDelay: Duration
  private let sleepBeforeVerification: @MainActor (Duration) async throws -> Void
  private var verification: Task<Void, Never>?
  private var nextEnrollmentAt: Int64?
  private var deadline: Task<Void, Never>?
  @Published private(set) var stopReason: StopReason?
  @Published private(set) var isEnabled: Bool
  private let queue: DiagnosticsQueue
  private let upload: Upload?
  private var cadence: Task<Void, Never>?
  private var clockRefresh: Task<Void, Never>?
  private var lastRefreshStart: Int64?
  private var request: Task<Void, Never>?
  private var requestID: UUID?
  private var retryCount = 0
  private var retryAfter: TimeInterval = 0
  private var isForeground = false
  private var radarAliases: [String: (alias: DiagnosticsAlias, lastSeen: Int64)] = [:]
  private var renderedAliases: [String: DiagnosticsAlias] = [:]

  init(
    queue: DiagnosticsQueue, enroll: Enroll? = nil,
    verificationRetryDelay: Duration = .seconds(30),
    sleepBeforeVerification: @escaping @MainActor (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
    upload: Upload?
  ) {
    self.verificationRetryDelay = verificationRetryDelay
    self.sleepBeforeVerification = sleepBeforeVerification
    self.queue = queue
    self.upload = upload
    self.enroll = enroll
    isOptedIn = queue.isOptedIn
    isEnabled = false
    // A grant from the code flow was never consent to share across runs.
    if !isOptedIn || (queue.isEnabled && queue.enrolledTrial == nil) {
      do { try queue.revoke() } catch { stopReason = .cleanup }
    } else if !canUpload {
      dropRun(.authorization)
    }
  }

  // Saved preference permits enrollment. No capture or drain until it succeeds.
  var isPaused: Bool { isOptedIn && !isEnabled }
  var canUpload: Bool { upload != nil && enroll != nil }
  var consentGeneration: UUID? { isEnabled ? queue.generation : nil }

  func enable() async throws {
    guard canUpload else { throw DiagnosticsQueue.Failure.uploadUnavailable }
    guard !isOptedIn else { return }
    try queue.setOptedIn(true)
    isOptedIn = true
    startVerification(onEnable: true)
    await waitForCurrentVerification()
  }

  func waitForCurrentVerification() async {
    await verification?.value
  }

  private func startVerification(after delay: Duration = .zero, onEnable: Bool = false) {
    guard isPaused, canUpload, verification == nil, isForeground || onEnable else { return }
    let now = queue.now.monotonic
    let wait = max(delay, .milliseconds(max(0, (nextEnrollmentAt ?? now) - now)))
    verification = Task { [weak self, sleepBeforeVerification] in
      do {
        if wait > .zero { try await sleepBeforeVerification(wait) }
        try Task.checkCancellation()
      } catch { return }
      await self?.verifyEnrollment()
    }
  }

  private func cancelVerification() {
    verification?.cancel()
    verification = nil
    checkID = nil
    isChecking = false
  }

  private func verifyEnrollment() async {
    guard let enroll else { return }
    let id = UUID()
    checkID = id
    isChecking = true
    // The promised time has come. A failed check must show its own reason.
    resumeTime = nil
    defer {
      if checkID == id {
        verification = nil
        checkID = nil
        isChecking = false
        startVerification(after: verificationRetryDelay)
      }
    }

    expireSavedRunIfNeeded()
    if queue.isEnabled { queue.pruneExpiredBatches() }

    do {
      let approval = try await enroll()
      guard checkID == id, !Task.isCancelled else { return }
      receiveEnrollment(approval)
    } catch let rejection as DiagnosticsTransport.EnrollmentRejection {
      guard checkID == id, !Task.isCancelled else { return }
      switch rejection {
      case .authorization: dropRun(.authorization)
      case .expired: dropRun(.expired)
      case .limit: dropRun(.limit)
      }
    } catch DiagnosticsQueue.Failure.inactiveTrial {
      if checkID == id, !Task.isCancelled { dropRun(.expired) }
    } catch {
      guard checkID == id, !Task.isCancelled else { return }
      expireSavedRunIfNeeded()
      if stopReason != .cleanup { stopReason = .unavailable }
    }
  }

  private func receiveEnrollment(_ approval: DiagnosticsEnrollment?) {
    // The saved grant can expire while the enrollment request is in flight.
    expireSavedRunIfNeeded()
    guard let approval else {
      dropRun(.idle)
      return
    }
    guard let remaining = approval.remaining(at: queue.now) else {
      if stopReason == nil { stopReason = .unavailable }
      return
    }

    queue.pruneRetiredRuns(beforeUTC: approval.started, current: approval.trial)

    // A relaunch can resume only the original run and key. A new run must
    // reserve its own ID and start with an empty queue.
    if queue.enrolledTrial != approval.trial {
      if queue.isEnabled { dropRun(.expired) }
      do {
        try queue.enable(
          trial: approval.trial, captureBudget: remaining + 2 * approval.sample.uncertainty,
          uploadUntilUTC: approval.uploadUntil
        )
      } catch DiagnosticsQueue.Failure.revokedTrial {
        resumeTime = Date(timeIntervalSince1970: Double(approval.ended) / 1_000)
        waitForNextRun(approval, remaining: remaining)
        stopReason = .expired
        return
      } catch {
        stopReason = .cleanup
        return
      }
    }

    activate(approval)
  }

  private func expireSavedRunIfNeeded() {
    if queue.isEnabled && queue.verificationTimeRemaining <= .zero { dropRun(.expired) }
  }

  private func activate(_ approval: DiagnosticsEnrollment) {
    guard let remaining = approval.remaining(at: queue.now) else {
      dropRun(.expired)
      return
    }
    enrollment = approval
    queue.setClockCorrection(approval.sample)
    nextEnrollmentAt = nil
    resumeTime = nil
    stopReason = nil
    isEnabled = true
    deadline = Task { [weak self] in
      do {
        let lead = min(Self.finalFlushLead, remaining / 2)
        try await Task.sleep(for: .milliseconds(remaining - lead))
        self?.flush()
        try await Task.sleep(for: .milliseconds(lead))
        if !Task.isCancelled { self?.stop(.expired) }
      } catch { return }
    }
    startCadence()
    if isForeground { drain() }
  }

  private func waitForNextRun(_ approval: DiagnosticsEnrollment, remaining: Int64) {
    // Wait until even the latest plausible boundary has passed before retrying.
    nextEnrollmentAt = queue.now.monotonic + remaining + 2 * approval.sample.uncertainty
  }

  private func stop(_ reason: StopReason) {
    if let enrollment, let remaining = enrollment.remaining(at: queue.now) {
      waitForNextRun(enrollment, remaining: remaining)
    }
    dropRun(reason)
    startVerification()
  }

  private func dropRun(_ reason: StopReason) {
    resetRun()
    resumeTime = nil
    do {
      try queue.revoke()
      stopReason = reason
    } catch {
      stopReason = .cleanup
    }
  }

  private func active(at time: DiagnosticsTimestamp) -> Bool {
    guard isEnabled else { return false }
    guard enrollment?.remaining(at: time) != nil else {
      queue.seal()
      stop(.expired)
      return false
    }
    return true
  }

  func revoke() throws {
    cancelVerification()
    isOptedIn = false
    nextEnrollmentAt = nil
    resumeTime = nil
    stopReason = nil
    resetRun()
    let preferenceResult = Result { try queue.setOptedIn(false) }
    do {
      try queue.revoke()
      try preferenceResult.get()
    } catch {
      stopReason = .cleanup
      throw error
    }
  }

  private func resetRun() {
    deadline?.cancel()
    deadline = nil
    enrollment = nil
    isEnabled = false
    cadence?.cancel()
    cadence = nil
    clockRefresh?.cancel()
    clockRefresh = nil
    lastRefreshStart = nil
    cancelUpload()
    retryCount = 0
    retryAfter = 0
    resetRadarAssociations()
  }

  @discardableResult
  func record(_ event: DiagnosticsObservation) -> Bool {
    let now = queue.now
    guard active(at: now), let enrollment else { return false }
    // Background BLE callbacks can run long after the foreground timer stops.
    if !isForeground { refreshClockIfNeeded() }
    guard let correction = queue.clockCorrection, correction.isUsable(at: now) else {
      queue.seal()
      queue.noteDroppedObservation()
      return false
    }
    guard enrollment.contains(wall: now.wall, correction: correction) else {
      queue.seal()
      return false
    }
    if case .lastDetectionUpdated(_, let wall, _) = event,
      wall > now.wall || !enrollment.contains(wall: wall, correction: correction)
    {
      queue.seal()
      return false
    }
    // The receiver reconstructs UTC from the batch anchor and the monotonic delta.
    // A small wall-clock adjustment can put that time outside the trial.
    if let anchor = queue.draftAnchor,
      !enrollment.contains(wall: anchor.wall + (now.monotonic - anchor.monotonic), correction: correction)
    {
      queue.seal()
    }
    let accepted = queue.record(event, at: now)
    if isForeground && queue.hasSealedBatch { drain() }
    return accepted
  }

  @discardableResult
  func recordSelfAlias(
    payload: Data, generatedAt: Date, rotationStartedAt: Date, rotationEndsAt: Date
  ) -> Bool {
    let timestamp = queue.now
    guard active(at: timestamp), let enrollment,
      let correction = queue.clockCorrection, correction.isUsable(at: timestamp),
      let rotationStart = Self.milliseconds(rotationStartedAt),
      let rotationEnd = Self.milliseconds(rotationEndsAt),
      let generated = Self.milliseconds(generatedAt),
      rotationStart < rotationEnd, rotationEnd - rotationStart <= 3_600_000,
      let consentStart = queue.consentStartedAt, consentStart >= 0,
      generated >= consentStart, generated >= rotationStart, generated < rotationEnd,
      generated <= timestamp.wall,
      timestamp.wall - generated <= rotationEnd - rotationStart,
      enrollment.contains(wall: generated, correction: correction),
      enrollment.contains(wall: timestamp.wall, correction: correction)
    else { return false }

    let (startWithoutOffset, startOverflow) = enrollment.started.subtractingReportingOverflow(correction.offset)
    let (lowerBound, lowerOverflow) = startWithoutOffset.addingReportingOverflow(correction.uncertainty)
    let (endWithoutOffset, endOverflow) = enrollment.ended.subtractingReportingOverflow(correction.offset)
    let (upperBound, upperOverflow) = endWithoutOffset.subtractingReportingOverflow(correction.uncertainty)
    guard !startOverflow, !lowerOverflow, !endOverflow, !upperOverflow else { return false }

    let validFrom = max(rotationStart, consentStart, lowerBound)
    // Leave room for the final scheduled flush before the run expires.
    // Never extend a claim past the rotation or send a future consent window.
    let margin = Self.finalFlushLead + 2 * enrollment.sample.uncertainty
    guard upperBound > margin else { return false }
    let validUntil = min(rotationEnd, upperBound - margin)
    guard validFrom <= generated, generated < validUntil, validUntil > validFrom else { return false }

    let accepted = queue.recordSelfAlias(
      payload: payload, rotationStart: rotationStart,
      validFrom: validFrom, validUntil: validUntil, at: timestamp
    )
    if accepted, isForeground && queue.hasSealedBatch { drain() }
    return accepted
  }

  private static func milliseconds(_ date: Date) -> Int64? {
    let value = date.timeIntervalSince1970 * 1_000
    guard value.isFinite, value >= 0, value < Double(Int64.max) else { return nil }
    return Int64(value.rounded(.towardZero))
  }

  func recordLastDetection(
    displayID: String, rpid: String, timestamp: Date, reason: DiagnosticsDetectionReason
  ) {
    guard isEnabled else { return }
    guard let alias = queue.alias(forRpid: rpid) else {
      radarAliases.removeValue(forKey: displayID)
      return
    }
    let wall = Int64(timestamp.timeIntervalSince1970 * 1_000)
    guard record(.lastDetectionUpdated(alias, wall: wall, reason: reason)) else {
      radarAliases.removeValue(forKey: displayID)
      return
    }
    // This short-lived association stays in memory with the live radar.
    if radarAliases[displayID] == nil, radarAliases.count >= 512,
      let oldest = radarAliases.min(by: { $0.value.lastSeen < $1.value.lastSeen })?.key
    {
      radarAliases.removeValue(forKey: oldest)
    }
    radarAliases[displayID] = (alias, wall)
  }

  // Display IDs stay on the device. A peer can rotate its alias without leaving the radar.
  func radarProjection(for visible: Set<String>) -> [String: DiagnosticsAlias]? {
    guard isEnabled, isForeground, queue.clockCorrection?.isUsable(at: queue.now) == true else { return nil }
    var projection = [String: DiagnosticsAlias]()
    for id in visible { projection[id] = radarAliases[id]?.alias }
    return projection
  }

  // Hiding the radar ends the display interval, not the underlying sensing session.
  func recordRadarProjection(_ visible: Set<String>) {
    guard let projection = radarProjection(for: visible) else { return }
    for id in renderedAliases.keys.sorted() {
      guard let prior = renderedAliases[id], prior != projection[id] else { continue }
      if record(.radarPeerRemoved(prior)) {
        renderedAliases.removeValue(forKey: id)
      }
    }
    for id in projection.keys.sorted() {
      guard renderedAliases[id] == nil, let alias = projection[id] else { continue }
      if record(.radarPeerRendered(alias)) { renderedAliases[id] = alias }
    }
  }

  func resetRadarAssociations() {
    // Close visible aliases before the view can lose them. Opt-out disables recording before reset.
    recordRadarProjection([])
    renderedAliases.removeAll()
    radarAliases.removeAll()
  }

  func setClockCorrection(_ correction: DiagnosticsClockCorrection?) {
    queue.setClockCorrection(correction)
  }

  func setForeground(_ active: Bool) {
    guard isForeground != active else { return }
    isForeground = active
    if isPaused {
      if active { startVerification() } else { cancelVerification() }
      return
    }
    guard isEnabled else { return }
    if active {
      record(.lifecycle(.foreground))
      startCadence()
    } else {
      cadence?.cancel()
      cadence = nil
      record(.lifecycle(.background))
    }
    flush()
  }

  func flush() {
    guard active(at: queue.now) else { return }
    queue.seal()
    drain()
  }

  func cancelUpload() {
    requestID = nil
    request?.cancel()
    request = nil
  }

  private func startCadence() {
    guard isEnabled, isForeground, cadence == nil else { return }
    cadence = Task { [weak self] in
      guard !Task.isCancelled, self?.isEnabled == true, self?.isForeground == true else { return }
      self?.refreshClockIfNeeded()
      while !Task.isCancelled {
        do { try await Task.sleep(for: .seconds(30)) } catch { return }
        guard let self else { return }
        self.flush()
        guard self.isEnabled, self.isForeground else { return }
        self.refreshClockIfNeeded()
      }
    }
  }

  private func refreshClockIfNeeded() {
    guard clockRefresh == nil, let refreshClock, let generation = consentGeneration else { return }
    let now = queue.now
    if let correction = queue.clockCorrection, correction.isUsable(at: now),
      now.monotonic - correction.sampledAt.monotonic < 240_000
    { return }
    if let lastRefreshStart, now.monotonic - lastRefreshStart < 30_000 { return }
    clockRefresh = Task { [weak self] in
      guard let self, !Task.isCancelled, consentGeneration == generation else { return }
      let start = queue.now
      guard active(at: start) else { return }
      lastRefreshStart = start.monotonic
      await refreshClock()
      if consentGeneration == generation { clockRefresh = nil }
    }
  }

  private func activeBeforeDispatch() -> Bool { active(at: queue.now) }

  private func drain() {
    guard active(at: queue.now), request == nil, let upload, let generation = queue.generation,
      ProcessInfo.processInfo.systemUptime >= retryAfter,
      // The earliest possible server time comes from the verified enrollment
      // anchor plus elapsed monotonic time, less its uncertainty.
      let enrollment, let remaining = enrollment.remaining(at: queue.now),
      let batch = queue.nextBatch(
        sealingDraft: false, throughUTC: enrollment.ended - remaining - 2 * enrollment.sample.uncertainty
      )
    else { return }
    let id = UUID()
    requestID = id
    request = Task { [weak self] in
      guard self?.queue.generation == generation, self?.requestID == id, !Task.isCancelled else { return }
      guard self?.activeBeforeDispatch() == true else { return }
      let status = try? await upload(batch.body)
      guard let self, !Task.isCancelled, queue.generation == generation, requestID == id else { return }
      request = nil
      requestID = nil
      let terminal: StopReason? = switch status {
      case 401: .authorization
      case 404: .unknownTrial
      case 410: .expired
      case 422: .limit
      default: nil
      }
      if let terminal {
        stop(terminal)
        return
      }
      // The transport refuses redirects. The original upload is still pending.
      let retry = status.map { (300...399).contains($0) || $0 == 429 || (500...599).contains($0) } ?? true
      if retry || !queue.removeBatch(batch.id) {
        retryCount = min(retryCount + 1, 8)
        let delay = TimeInterval(1 << retryCount)
        retryAfter = ProcessInfo.processInfo.systemUptime + delay * Double.random(in: 0.5...1)
      } else {
        retryCount = 0
        retryAfter = 0
        if isForeground { drain() }
      }
    }
  }
}

/// Uses a short-lived, non-background session and blocks redirects of the write credential.
final class DiagnosticsTransport: NSObject, URLSessionTaskDelegate {
  private let endpoint: URL
  private let writeToken: String
  private let protocolClasses: [AnyClass]?

  init?(origin: String?, writeToken: String?, protocolClasses: [AnyClass]? = nil) {
    guard let origin, var url = URLComponents(string: origin),
      url.scheme == "https", let host = url.host, !host.isEmpty,
      url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
      url.path.isEmpty || url.path == "/",
      let writeToken, !writeToken.isEmpty, !writeToken.hasPrefix("$("),
      !writeToken.contains(where: { $0.isWhitespace })
    else { return nil }
    url.path = "/v1/diagnostics/batches"
    guard let endpoint = url.url else { return nil }
    self.endpoint = endpoint
    self.writeToken = writeToken
    self.protocolClasses = protocolClasses
  }

  func upload(_ body: Data) async throws -> Int {
    try await post(body, to: endpoint).1.statusCode
  }

  struct Window: Decodable {
    let trial: DiagnosticsTrial
    let started: Int64
    let ended: Int64
    let uploadUntil: Int64

    private enum CodingKeys: String, CodingKey {
      case runID = "run_id"
      case key
      case started = "started_ms"
      case ended = "ended_ms"
      case uploadUntil = "upload_until_ms"
    }

    init(from decoder: Decoder) throws {
      let values = try decoder.container(keyedBy: CodingKeys.self)
      let runID = try values.decode(String.self, forKey: .runID)
      let keyHex = try values.decode(String.self, forKey: .key)
      guard let trial = DiagnosticsTrial(runID: runID, keyHex: keyHex) else {
        throw URLError(.badServerResponse)
      }
      self.trial = trial
      started = try values.decode(Int64.self, forKey: .started)
      ended = try values.decode(Int64.self, forKey: .ended)
      uploadUntil = try values.decode(Int64.self, forKey: .uploadUntil)
    }
  }

  enum EnrollmentRejection: Error { case authorization, expired, limit }

  func enroll() async throws -> (window: Window, date: String)? {
    let url = endpoint.deletingLastPathComponent().appendingPathComponent("enrollment")
    let (data, response) = try await post(Data(), to: url)
    switch response.statusCode {
    case 200:
      guard let date = response.value(forHTTPHeaderField: "Date"),
        let window = try? JSONDecoder().decode(Window.self, from: data)
      else { throw URLError(.badServerResponse) }
      return (window, date)
    case 204: return nil
    case 401: throw EnrollmentRejection.authorization
    case 410: throw EnrollmentRejection.expired
    case 422: throw EnrollmentRejection.limit
    default: throw URLError(.badServerResponse)
    }
  }

  private func post(_ body: Data, to url: URL) async throws -> (Data, HTTPURLResponse) {
    try Task.checkCancellation()
    var request = URLRequest(url: url, timeoutInterval: 15)
    request.httpMethod = "POST"
    request.httpBody = body
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.setValue("Bearer \(writeToken)", forHTTPHeaderField: "Authorization")

    let config = URLSessionConfiguration.ephemeral
    config.httpShouldSetCookies = false
    config.urlCredentialStorage = nil
    config.urlCache = nil
    if let protocolClasses { config.protocolClasses = protocolClasses }
    let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
    defer { session.invalidateAndCancel() }
    let (data, response) = try await session.data(for: request)
    guard let response = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
    return (data, response)
  }

  func urlSession(
    _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void
  ) {
    completionHandler(nil)
  }
}
