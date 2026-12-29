// Stand-ins for what lies behind the screen: Bluetooth, keys, the registry and
// the rest of the app. Each keeps only the members that the screen calls.
import SwiftUI

@MainActor
final class SensingCoordinator: ObservableObject {
  var hasReportSendingPermission = true
  private(set) var sendingChoices: [Bool] = []

  func resolveSendingChoiceAtJoin(allow: Bool) {
    sendingChoices.append(allow)
    if allow { hasReportSendingPermission = true }
  }

  func endSendingDeferralIfIdle() {}
}

/// Holds every lookup until a test completes it. The generation rule is the one
/// of the real coordinator: a newer attempt or a cancellation supersedes an
/// older attempt.
@MainActor
final class AppCoordinator: ObservableObject {
  enum JoinAttemptOutcome: Equatable {
    case superseded
    case completed(EventCodeJoinError?)
  }

  let sensingCoordinator = SensingCoordinator()
  private(set) var lookups: [String] = []
  private(set) var joined: [String] = []
  private(set) var returnedToPermission = 0
  private var held: [Int: CheckedContinuation<EventCodeJoinError?, Never>] = [:]
  private var generation = 0

  /// Ends the lookup with this index, counted from 0.
  func complete(_ index: Int, error: EventCodeJoinError?) {
    held.removeValue(forKey: index)?.resume(returning: error)
  }

  func cancelPendingAccountSheetJoinAttempt() {
    sensingCoordinator.endSendingDeferralIfIdle()
    generation += 1
  }

  func returnToBluetoothPermission() { returnedToPermission += 1 }

  func joinEventResolvingCanonicalId(code: String) async -> JoinAttemptOutcome { await attempt(code) }
  func joinEventFromAccountSheetResolvingCanonicalId(code: String) async -> JoinAttemptOutcome { await attempt(code) }
  func joinEventFromHomeResolvingCanonicalId(code: String) async -> JoinAttemptOutcome { await attempt(code) }
  func joinEventFromScanFlowResolvingCanonicalId(code: String) async -> JoinAttemptOutcome { await attempt(code) }

  private func attempt(_ code: String) async -> JoinAttemptOutcome {
    generation += 1
    let current = generation
    let index = lookups.count
    lookups.append(code)
    // Like the real lookup, this one does not end early when its task is cancelled.
    let error: EventCodeJoinError? = await withCheckedContinuation { held[index] = $0 }
    guard current == generation else { return .superseded }
    if error == nil { joined.append(code) }
    return .completed(error)
  }
}
