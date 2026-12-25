// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import XCTest
@testable import Beid

/// Shared code owns Home's 30-second rule. A native copy of the decision, even
/// an equivalent one, must turn one of these tests red.
final class HomeStandbyOwnershipTests: XCTestCase {
  func testAdapterOnlyPassesClockReadingsToSharedDecisions() throws {
    let source = try SharedOwnershipSource("Beid/Navigation/HomeStandbyState.swift")
    let expected = try SharedOwnershipSource.normalized("""
      struct HomeStandbyState: Equatable {
        private(set) var listeningStartedAt: TimeInterval?

        mutating func update(isEnabled: Bool, hasJoinableCandidates: Bool, now: TimeInterval) {
          let action = BeidSharedKit.event.homeStandbyIntervalAction(
            isListening: listeningStartedAt != nil,
            isEnabled: isEnabled,
            hasJoinableCandidates: hasJoinableCandidates
          )
          if action == .START {
            listeningStartedAt = now
          } else if action == .RESET {
            listeningStartedAt = nil
          }
        }

        func elapsed(at now: TimeInterval) -> TimeInterval {
          guard let listeningStartedAt else { return 0 }
          return max(0, now - listeningStartedAt)
        }

        func codeEntryStyle(at now: TimeInterval) -> BeidSharedKit.event.HomeStandbyCodeEntryStyle {
          BeidSharedKit.event.homeStandbyCodeEntryStyle(
            isListening: listeningStartedAt != nil,
            elapsedSeconds: elapsed(at: now)
          )
        }
      }
      """)
    XCTAssertEqual(try source.declaration("struct HomeStandbyState: Equatable {"), expected)
  }

  /// `HomeStandbyState` keeps the start for every action it does not name, so
  /// an action added in Kotlin needs a decision there and an entry here.
  func testEverySharedActionIsMapped() {
    typealias Action = BeidSharedKit.event.HomeStandbyIntervalAction
    let mapped: [Action] = [.START, .KEEP, .RESET]
    XCTAssertEqual(Action.allCases.count, mapped.count)
    for action in Action.allCases {
      XCTAssertTrue(mapped.contains { $0 == action }, "Missing mapping for \(action)")
    }
  }

  /// Starts at zero, because adding the neighbors of 30 to a larger start
  /// rounds them to exactly 30 elapsed seconds.
  func testCodeEntryBoundaryIsExactToTheNearestDouble() {
    var state = HomeStandbyState()
    state.update(isEnabled: true, hasJoinableCandidates: false, now: 0)
    XCTAssertEqual(state.elapsed(at: 30.0.nextDown), 30.0.nextDown)
    XCTAssertEqual(state.elapsed(at: 30.0.nextUp), 30.0.nextUp)
    XCTAssertEqual(state.codeEntryStyle(at: 30.0.nextDown), .COMPACT)
    XCTAssertEqual(state.codeEntryStyle(at: 30), .PRIMARY)
    XCTAssertEqual(state.codeEntryStyle(at: 30.0.nextUp), .PRIMARY)
  }

  func testAdapterAnswersWithTheSharedDecisions() {
    let action = BeidSharedKit.event.homeStandbyIntervalAction(
      isListening: false, isEnabled: true, hasJoinableCandidates: false
    )
    XCTAssertEqual(
      ObjectIdentifier(type(of: action)),
      ObjectIdentifier(BeidSharedKit.event.HomeStandbyIntervalAction.self)
    )

    for isListening in [false, true] {
      for isEnabled in [false, true] {
        for hasJoinableCandidates in [false, true] {
          var state = HomeStandbyState()
          if isListening { state.update(isEnabled: true, hasJoinableCandidates: false, now: 100) }
          state.update(isEnabled: isEnabled, hasJoinableCandidates: hasJoinableCandidates, now: 110)

          let shared = BeidSharedKit.event.homeStandbyIntervalAction(
            isListening: isListening, isEnabled: isEnabled, hasJoinableCandidates: hasJoinableCandidates
          )
          let expectedStart: TimeInterval?
          if shared == .START {
            expectedStart = 110
          } else if shared == .RESET {
            expectedStart = nil
          } else {
            expectedStart = isListening ? 100 : nil
          }
          XCTAssertEqual(state.listeningStartedAt, expectedStart)

          for seconds in [0, 19.5, 20, 29, 30, 31, 300] {
            let now = (state.listeningStartedAt ?? 0) + seconds
            XCTAssertEqual(
              state.codeEntryStyle(at: now),
              BeidSharedKit.event.homeStandbyCodeEntryStyle(
                isListening: state.listeningStartedAt != nil, elapsedSeconds: state.elapsed(at: now)
              ),
              "listening=\(isListening) enabled=\(isEnabled) joinable=\(hasJoinableCandidates) after \(seconds) s"
            )
          }
        }
      }
    }
  }
}
