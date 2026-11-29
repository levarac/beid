// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Foundation
@testable import Beid

/// FROZEN ORACLE, do not edit. A verbatim copy of `ReportSubmissionRetryController`
/// from `ios/Beid/Sensing/ReportSubmissionRuntime.swift` at 94b09dc7, before
/// its decision state moved to shared `SubmissionRetryBudget` (beid#999). Only
/// the type name changed. `ReportSubmissionRetryParityTests` drives this and
/// the shipping controller through the same scripts and requires identical
/// traces. Never change it to make a parity test pass: a difference is a
/// behaviour change in the shipping controller.
@MainActor
final class LegacyReportSubmissionRetryControllerOracle {
  // One retry budget per origin, irrespective of that operator's queue size.
  // Saturate only the exponent: durable records remain retryable indefinitely.
  private static let maximumBackoffAttempt = 9
  private static let maximumDelay: TimeInterval = 300

  private struct ScheduledRetry {
    let token: UUID
    let deadline: TimeInterval
    let cancellation: any ReportSubmissionRetryCancellation
  }

  private let scheduler: any ReportSubmissionRetryScheduler
  private let now: () -> TimeInterval
  private let jitter: () -> Double
  private struct OperatorRetry {
    var attempt = 0
    var deadline: TimeInterval?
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
    state.attempt = min(state.attempt + 1, Self.maximumBackoffAttempt)
    operators[operatorOrigin] = state
    return true
  }

  func canBeginAttempt(operatorOrigin: String, allowEarlyProbe: Bool = false) -> Bool {
    guard !isStopped else { return false }
    guard let deadline = operators[operatorOrigin]?.deadline else { return true }
    return allowEarlyProbe || now() >= deadline
  }

  func retry(operatorOrigin: String = "default", action: @escaping @MainActor () -> Void) {
    guard !isStopped, var state = operators[operatorOrigin], state.attempt > 0 else { return }
    let backoff = min(2 * pow(2, Double(state.attempt - 1)), Self.maximumDelay)
    // Equal jitter keeps a non-zero minimum wait and spreads device retries.
    let delay = backoff * (0.5 + 0.5 * jitter())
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
    guard let deadline = operators.values.compactMap(\.deadline).min(), let action = retryAction else {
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
