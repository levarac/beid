// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Foundation
import XCTest
@testable import Beid

/// beid#999: the retry budget and the result decision moved from
/// `ReportSubmissionRuntime.swift` into shared (`SubmissionRetryBudget.kt`).
/// This proves the move changed nothing observable: the same scripted events
/// under fake time drive the frozen pre-move controller
/// (`LegacyReportSubmissionRetryControllerOracle`, a verbatim copy of the
/// Swift class at 94b09dc7) and the shipping one, and the two transition
/// traces (attempt verdicts, every timer armed or cancelled with its delay,
/// every retry callback delivered) must be identical. The scripts cover
/// backoff growth to saturation, independent origins, early probes,
/// cancellation, stale and duplicate timer delivery, early delivery, stop,
/// relaunch and repeated failures. The result decision is compared over the
/// whole input matrix the operator client can produce.
@MainActor
final class ReportSubmissionRetryParityTests: XCTestCase {
  func testEveryScriptGivesIdenticalTracesBeforeAndAfterTheMove() {
    for (name, script) in Self.scripts {
      let legacy = RetryTraceHarness(makeController: { scheduler, now, jitter in
        LegacyReportSubmissionRetryControllerOracle(scheduler: scheduler, now: now, jitter: jitter)
      }).run(script)
      let shipping = RetryTraceHarness(makeController: { scheduler, now, jitter in
        ReportSubmissionRetryController(scheduler: scheduler, now: now, jitter: jitter)
      }).run(script)
      XCTAssertFalse(legacy.isEmpty, name)
      XCTAssertEqual(legacy, shipping, "\(name): traces differ\nlegacy:\n\(legacy.joined(separator: "\n"))\nshipping:\n\(shipping.joined(separator: "\n"))")
    }
  }

  /// The scripts must exercise what they claim, or equal traces prove little.
  func testScriptsReachEveryTransition() {
    let all = Self.scripts.flatMap { _, script in
      RetryTraceHarness(makeController: { scheduler, now, jitter in
        ReportSubmissionRetryController(scheduler: scheduler, now: now, jitter: jitter)
      }).run(script)
    }.joined(separator: "\n")
    for marker in [
      "-> true", "-> false", "schedule ", "cancel ", "action", "rearm-or-ignore",
      "after 300.0", "after 150.0", "stale ", "relaunch"
    ] {
      XCTAssertTrue(all.contains(marker), "no script reaches \(marker)")
    }
  }

  func testResultDecisionMatchesThePreMoveRuntimeForEveryInput() {
    typealias Shared = ExportedKotlinPackages.org.levarac.beid.shared.report
    let codes: [String?] = [nil, "receipt_not_found", "http_error", "timeout", "rate_limited", "server_error",
                            "invalid_receipt", "submission_failed", ""]
    var compared = 0
    for lookup in [true, false] {
      for isSuccess in [true, false] {
        for hasReceipt in [true, false] {
          for statusCode in [0, 200, 404, 429, 500] {
            for isRetryable in [true, false] {
              for code in codes {
                let legacy = Self.legacyDecision(
                  lookup: lookup, isSuccess: isSuccess, hasReceipt: hasReceipt,
                  statusCode: statusCode, isRetryable: isRetryable, errorCode: code
                )
                let shipping = Shared.decideSubmissionResult(
                  phase: lookup ? .RECEIPT_LOOKUP : .POST,
                  isSuccess: isSuccess, hasReceipt: hasReceipt, statusCode: Int32(statusCode),
                  isRetryable: isRetryable, errorCode: code
                )
                XCTAssertEqual(legacy, ReportSubmissionResultDecision(shipping), "\(lookup) \(isSuccess) \(hasReceipt) \(statusCode) \(isRetryable) \(String(describing: code))")
                XCTAssertEqual(code ?? "submission_failed", Shared.terminalSubmissionErrorCode(errorCode: code))
                compared += 1
              }
            }
          }
        }
      }
    }
    XCTAssertEqual(compared, 2 * 2 * 2 * 5 * 2 * codes.count)
  }

  /// Swift Export renders a Kotlin enum as a class, so a switch over it cannot
  /// be exhaustive. A case added in Kotlin must break this test instead of
  /// landing silently on the mapping's fallback.
  func testEverySharedDecisionHasItsOwnNativeCase() {
    typealias Decision = ExportedKotlinPackages.org.levarac.beid.shared.report.SubmissionResultDecision
    let mapped = Decision.allCases.map(ReportSubmissionResultDecision.init)
    XCTAssertEqual(Decision.allCases.count, ReportSubmissionResultDecision.allCases.count)
    XCTAssertEqual(Set(mapped), Set(ReportSubmissionResultDecision.allCases))
    XCTAssertEqual(ExportedKotlinPackages.org.levarac.beid.shared.report.SubmissionAttemptPhase.allCases.count, 2)
  }

  // MARK: - Pre-move decision (verbatim logic of lookupReceipt/post/finishFailedSubmission at 94b09dc7)

  private static func legacyDecision(
    lookup: Bool, isSuccess: Bool, hasReceipt: Bool, statusCode: Int, isRetryable: Bool, errorCode: String?
  ) -> ReportSubmissionResultDecision {
    if isSuccess && hasReceipt { return .persistReceipt }
    if lookup && errorCode == "receipt_not_found" { return .postAfterMissingReceipt }
    let isNoResponseTransportFailure = statusCode == 0 && errorCode == "http_error"
    if isRetryable || isNoResponseTransportFailure { return .retryLater }
    return .stopTerminal
  }

  // MARK: - Scripts

  private static let scripts: [(String, [RetryTraceStep])] = [
    ("backoff grows then saturates", (0..<12).flatMap { _ in
      [RetryTraceStep.begin("A"), .retry("A"), .advance(400)]
    }),
    ("two origins keep one earliest timer", [
      .begin("A"), .retry("A"), .begin("B"), .retry("B"), .begin("B"), .retry("B"),
      .canBegin("A"), .canBegin("B"), .advance(1), .canBegin("A"), .finish("A"),
      .advance(5), .canBegin("B"), .begin("B"), .finish("B"), .schedulePending
    ]),
    ("early probe ignores the deadline", [
      .begin("A"), .retry("A"), .canBegin("A"), .canBegin("A", early: true),
      .begin("A", early: true), .retry("A"), .begin("A"), .advance(10), .begin("A")
    ]),
    ("stale and duplicate timer delivery", [
      .begin("A"), .retry("A"), .begin("B"), .deliverLatestAgain, .retry("B"),
      .advance(3), .deliverLatestAgain, .deliverAll, .begin("A"), .retry("A"), .deliverAll
    ]),
    ("early delivery rearms", [
      .begin("A"), .retry("A"), .deliverLatestEarly, .advance(0.5), .deliverLatestEarly, .advance(10)
    ]),
    ("stop refuses everything", [
      .begin("A"), .retry("A"), .stop, .begin("A"), .canBegin("A"), .retry("A"), .finish("A"),
      .schedulePending, .deliverAll, .advance(400)
    ]),
    ("relaunch forgets in-memory backoff", [
      .begin("A"), .retry("A"), .begin("A"), .retry("A"), .relaunch, .canBegin("A"), .begin("A"),
      .retry("A"), .advance(400), .begin("A")
    ]),
    ("partial failure keeps the same deadline", [
      .begin("A"), .schedulePending, .retry("A"), .schedulePending, .schedulePending, .finish("Z"),
      .retry("Z"), .retry("A"), .advance(400)
    ]),
    ("repeated failure delivery recomputes", [
      .begin("A"), .retry("A"), .retry("A"), .retry("A"), .advance(1), .advance(400)
    ])
  ]
}

enum RetryTraceStep {
  case begin(String, early: Bool = false)
  case canBegin(String, early: Bool = false)
  case retry(String)
  case finish(String)
  case schedulePending
  case advance(TimeInterval)
  /// Delivers the most recently armed timer's callback again, cancelled or not.
  case deliverLatestAgain
  /// Delivers every armed timer's callback once more, cancelled or not.
  case deliverAll
  /// Delivers the most recent timer's callback before its deadline.
  case deliverLatestEarly
  case stop
  /// Drops the controller and creates a fresh one, as a process restart does.
  case relaunch
}

@MainActor
protocol RetryControllerUnderTest: AnyObject {
  func beginAttempt(operatorOrigin: String, allowEarlyProbe: Bool) -> Bool
  func canBeginAttempt(operatorOrigin: String, allowEarlyProbe: Bool) -> Bool
  func retry(operatorOrigin: String, action: @escaping @MainActor () -> Void)
  func finish(operatorOrigin: String)
  func schedulePendingRetry()
  func stop()
}

extension ReportSubmissionRetryController: RetryControllerUnderTest {}
extension LegacyReportSubmissionRetryControllerOracle: RetryControllerUnderTest {}

@MainActor
private final class RetryTraceHarness {
  final class Entry: ReportSubmissionRetryCancellation {
    let id: Int
    let deadline: TimeInterval
    let action: @MainActor () -> Void
    weak var harness: RetryTraceHarness?
    private(set) var cancelled = false

    init(id: Int, deadline: TimeInterval, action: @escaping @MainActor () -> Void) {
      self.id = id
      self.deadline = deadline
      self.action = action
    }

    func cancel() {
      guard !cancelled else { return }
      cancelled = true
      // The controllers cancel only on the main actor.
      MainActor.assumeIsolated { harness?.trace.append("cancel #\(id)") }
    }
  }

  final class Scheduler: ReportSubmissionRetryScheduler {
    weak var harness: RetryTraceHarness?

    func schedule(after delay: TimeInterval, action: @escaping @MainActor () -> Void) -> any ReportSubmissionRetryCancellation {
      harness!.arm(delay: delay, action: action)
    }
  }

  private let makeController: (Scheduler, @escaping () -> TimeInterval, @escaping () -> Double) -> any RetryControllerUnderTest
  private let scheduler = Scheduler()
  private var controller: (any RetryControllerUnderTest)?
  private var entries: [Entry] = []
  private var now: TimeInterval = 1_000
  private var jitterIndex = 0
  private static let jitters: [Double] = [1, 0, 0.5, 0.25, 0.75, 0.1, 0.9, 0.333, 1, 0]
  fileprivate var trace: [String] = []

  init(makeController: @escaping (Scheduler, @escaping () -> TimeInterval, @escaping () -> Double) -> any RetryControllerUnderTest) {
    self.makeController = makeController
  }

  func run(_ script: [RetryTraceStep]) -> [String] {
    scheduler.harness = self
    controller = newController()
    for step in script { apply(step) }
    controller = nil
    return trace
  }

  private func newController() -> any RetryControllerUnderTest {
    makeController(scheduler, { [unowned self] in self.now }, { [unowned self] in
      let value = Self.jitters[self.jitterIndex % Self.jitters.count]
      self.jitterIndex += 1
      return value
    })
  }

  fileprivate func arm(delay: TimeInterval, action: @escaping @MainActor () -> Void) -> Entry {
    let entry = Entry(id: entries.count, deadline: now + delay, action: action)
    entry.harness = self
    entries.append(entry)
    trace.append("schedule #\(entry.id) after \(delay)")
    return entry
  }

  private func apply(_ step: RetryTraceStep) {
    guard let controller else { return }
    switch step {
    case .begin(let origin, let early):
      trace.append("begin \(origin) early=\(early) -> \(controller.beginAttempt(operatorOrigin: origin, allowEarlyProbe: early))")
    case .canBegin(let origin, let early):
      trace.append("canBegin \(origin) early=\(early) -> \(controller.canBeginAttempt(operatorOrigin: origin, allowEarlyProbe: early))")
    case .retry(let origin):
      trace.append("retry \(origin)")
      controller.retry(operatorOrigin: origin) { [weak self] in self?.trace.append("action") }
    case .finish(let origin):
      trace.append("finish \(origin)")
      controller.finish(operatorOrigin: origin)
    case .schedulePending:
      trace.append("schedulePending")
      controller.schedulePendingRetry()
    case .advance(let duration):
      now += duration
      trace.append("advance to \(now)")
      for entry in entries where !entry.cancelled && entry.deadline <= now {
        entry.cancel()
        trace.append("fire #\(entry.id)")
        entry.action()
      }
    case .deliverLatestAgain:
      guard let entry = entries.last else { return }
      trace.append("stale #\(entry.id)")
      entry.action()
    case .deliverAll:
      for entry in entries {
        trace.append("stale #\(entry.id)")
        entry.action()
      }
    case .deliverLatestEarly:
      guard let entry = entries.last, !entry.cancelled else { return }
      trace.append("rearm-or-ignore #\(entry.id) at \(now)")
      entry.cancel()
      entry.action()
    case .stop:
      trace.append("stop")
      controller.stop()
    case .relaunch:
      trace.append("relaunch")
      self.controller = nil
      self.controller = newController()
    }
  }
}
