// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Combine
import Foundation

#if DEBUG
import BarnardCore

/// Two screenshot-only samples; production code never compiles this type.
enum EventCodeScreenshotFixture {
  case entry
  case error

  var code: String {
    switch self {
    case .entry: return "ETH-TOKYO-26"
    case .error: return "ETH-TOKY0-26"
    }
  }

  var hasError: Bool {
    if case .error = self { return true }
    return false
  }
}

private struct HomeClockFixtureDateSource: TrustedDateSource {
  func fetchDateHeader() async -> String? {
    "Wed, 16 Sep 2026 11:58:53 GMT"
  }
}

/// S47 fault inputs only. STOP, persistence, and presentation stay on their
/// existing paths. Each launch retains its artifacts in a fresh directory.
@MainActor
final class StopOutcomeUITestFixture {
  private final class WriteCounter { var count = 0 }
  enum Mode: String {
    case saveFailure = "save-failure"
    case saveFailureWithEndpoints = "save-failure-with-endpoints"
    case nilSignature = "nil-signature"
    case signingError = "signing-error"
    case detecting
  }

  static func selectedMode(arguments: [String]) -> Mode? {
    guard arguments.contains("-beid-ui-test"),
      let index = arguments.firstIndex(of: "-beid-stop-outcome-fixture"),
      arguments.indices.contains(index + 1)
    else { return nil }
    return Mode(rawValue: arguments[index + 1])
  }

  static func fromLaunchArguments() -> StopOutcomeUITestFixture? {
    selectedMode(arguments: ProcessInfo.processInfo.arguments).map { StopOutcomeUITestFixture(mode: $0) }
  }

  let mode: Mode
  let directory: URL
  let proofStore: ProofStore
  let selfProofStore: SelfProofStore
  let checkpointStore: SelfProofCheckpointStore
  let sensingCoordinator: SensingCoordinator
  private let cryptography: StopOutcomeUITestCryptography
  private let recordWrites: WriteCounter
  private(set) var proofID: UUID?
  var signingCallCount: Int { cryptography.signingCallCount }
  var recordWriteCount: Int { recordWrites.count }

  init(mode: Mode) {
    self.mode = mode
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("beid-stop-outcome-\(UUID().uuidString)", isDirectory: true)
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    } catch {
      preconditionFailure("Unable to create isolated STOP fixture directory: \(error)")
    }
    self.directory = directory
    let recordWrites = WriteCounter()
    self.recordWrites = recordWrites
    let proofStore = ProofStore(
      fileURL: directory.appendingPathComponent("proofs.json"),
      writeData: { data, url in
        recordWrites.count += 1
        if mode == .saveFailure || mode == .saveFailureWithEndpoints { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: .atomic)
      }
    )
    let selfProofStore = SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json"))
    let checkpointStore = SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json"))
    let cryptography = StopOutcomeUITestCryptography(mode: mode)
    // Reuse the existing no-radio adapter; no permissions, SDK, or network fault.
    let engine = NearbyJoinUITestEngine()
    self.proofStore = proofStore
    self.selfProofStore = selfProofStore
    self.checkpointStore = checkpointStore
    self.cryptography = cryptography
    sensingCoordinator = SensingCoordinator(
      windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("windows.json")),
      selfProofStore: selfProofStore,
      selfProofCheckpointStore: checkpointStore,
      bindingRecordStore: BindingRecordStore(fileURL: directory.appendingPathComponent("bindings.json")),
      sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("aggregate.json")),
      unsentWindowLedgerRuntime: nil,
      sensingCryptography: cryptography,
      eventJoinControl: engine,
      participantRelayControl: engine,
      proofStore: proofStore
    )
  }

  func prepare() async {
    // Zero-delay existing demo primitives establish the same inputs as
    // SensingStopFlowTests. The scan opens only after they have settled.
    let sample = EventSession.demoSample
    let event = EventSession(id: sample.id, name: sample.name, venue: sample.venue)
    if mode == .detecting {
      // Exercise stopping after a sighting but before recording.
      let previous = BeidConfig.eventConfirmThresholdOverrideForTesting
      BeidConfig.eventConfirmThresholdOverrideForTesting = 3
      defer { BeidConfig.eventConfirmThresholdOverrideForTesting = previous }
      sensingCoordinator.runDemoScenario(
        DemoScenario.appReviewGolden.replacingEvent(event), stepDelayNanos: 0, stopWhenPhaseReaches: .eventFound
      )
      await sensingCoordinator.waitForDemoScenarioPreviewToSettle()
    } else if mode == .saveFailure {
      // Omit demo ENIN-advance inputs, then stop at the first recording
      // decision. No timestamps are invented for the missing endpoints.
      // With endpoints present the real ProofStore admission check already
      // raises .discardFailed; do not suppress or duplicate that alert.
      let scenario = DemoScenario(
        identifier: "stopSaveFailureBeforeWindow", event: event,
        steps: DemoScenario.appReviewGolden.steps.filter { $0 != .advanceDemoWindow }
      )
      sensingCoordinator.runDemoScenario(scenario, stepDelayNanos: 0, stopWhenPhaseReaches: .recording)
      await sensingCoordinator.waitForDemoScenarioPreviewToSettle()
    } else {
      sensingCoordinator.runDemoSequence(demoEvent: event, stepDelayNanos: 0)
      await sensingCoordinator.waitForDemoSequenceToFinish()
    }
    proofID = sensingCoordinator.currentProofID
    cryptography.failKeyRead = mode == .signingError
  }
}

/// The existing native protocol is the fault boundary, as in the unit oracle.
/// Fixed bytes are test inputs, never signatures used by a normal app launch.
private final class StopOutcomeUITestCryptography: SensingCryptography {
  private let mode: StopOutcomeUITestFixture.Mode
  var failKeyRead = false
  private(set) var signingCallCount = 0

  init(mode: StopOutcomeUITestFixture.Mode) { self.mode = mode }

  func eventSigningPublicKey(eventCode: String) throws -> Data {
    if failKeyRead { throw CocoaError(.fileReadNoPermission) }
    return Data([0x02] + [UInt8](repeating: 0x33, count: 32))
  }

  func ownerPublicKey() -> Data { Data([0x03] + [UInt8](repeating: 0x44, count: 32)) }

  func signWindowReport(eventCode: String, bytes: Data) -> SensingRecoverableSignature {
    SensingRecoverableSignature(r: Data(repeating: 0x11, count: 32), s: Data(repeating: 0x22, count: 32), v: 0)
  }

  func signSelfProof(
    eventIdHash: Data, eventSigningPublicKey: Data, eninStart: UInt64, eninEnd: UInt64
  ) -> SensingRecoverableSignature? {
    signingCallCount += 1
    if mode == .nilSignature { return nil }
    return SensingRecoverableSignature(r: Data(repeating: 0x55, count: 32), s: Data(repeating: 0x66, count: 32), v: 1)
  }

  func signWalletAcknowledgement(walletAddress: Data, walletSignature: Data) -> SensingRecoverableSignature? { nil }
}
#endif

/// Presentation-only receipt for one consumed STOP confirmation.
struct SensingStopOutcome: Equatable {
  let id = UUID()
  let sessionID: UUID
}

/// Root routing for onboarding and the collection home.
@MainActor
final class AppCoordinator: ObservableObject {
  @Published var screen: AppScreen = .welcome {
    didSet {
      guard oldValue == .home, screen != .home else { return }
      pendingAccountSensingNavigationID = nil
      if !accountSheetPresented, accountSheetUntilDismissed { accountSheetUntilDismissed = false }
    }
  }
  /// Diagnostics wait for this. The Bluetooth recovery screens have no way to
  /// reach the switch, so a saved choice must not send from behind them.
  var canTurnOffDiagnostics: Bool { screen == .home }
  @Published var welcomeAboutSensingPresented = false {
    didSet { if welcomeAboutSensingPresented { welcomeAboutSensingUntilDismissed = true } }
  }
  @Published var welcomeAboutSensingUntilDismissed = false
  @Published var accountSheetUntilDismissed = false {
    didSet {
      guard !accountSheetUntilDismissed, let requestID = pendingAccountSensingNavigationID else { return }
      defer { pendingAccountSensingNavigationID = nil }
      guard screen == .home, !accountSheetPresented,
        requestID == sensingCoordinator.sensingNavigationRequestID else { return }
      scanPresented = true
    }
  }
  @Published private var pendingAccountSensingNavigationID: UUID?
  private var sensingNavigationObservation: AnyCancellable?
  @Published var homeEventCodeSheetUntilDismissed = false
  @Published var walletAddress: String?
  /// The address from this process's live connector session, if any — the
  /// only wallet-address value the former event-binding sheet was
  /// allowed to read for its "already connected" fast path (beid#315
  /// structural containment; see `LiveWalletAddress`'s doc comment in
  /// `WalletConnector.swift`). `walletAddress` above stays a plain,
  /// freely-settable `String?` for display only (previews/tests already
  /// assign it directly) and is never read on that path.
  @Published private(set) var liveWalletAddress: LiveWalletAddress?
  @Published var scanPresented = false {
    didSet {
      if scanPresented, !oldValue {
        scanRouteID = UUID()
        stopAlertHandoffRouteID = nil
      }
    }
  }
  /// Each native destination lifetime owns its departure callback. Reopening
  /// cancels any previous STOP handoff, including an interrupted pop.
  private(set) var scanRouteID = UUID()
  @Published private var stopAlertHandoffRouteID: UUID?

  var canPresentRootEventSigningKeyFailure: Bool {
    !scanPresented && pendingAccountSensingNavigationID == nil && stopAlertHandoffRouteID == nil
  }

  func scanRouteDidDisappear(_ routeID: UUID) {
    guard !scanPresented, stopAlertHandoffRouteID == routeID else { return }
    stopAlertHandoffRouteID = nil
  }

  @Published var selectedHomeTab: HomeTab = .now
  @Published private(set) var homeStandby = HomeStandbyState()
  @Published private(set) var homeStandbyDiscoveryActive = false
  /// True after an explicit Stop until the person taps Look for events or
  /// joins an event. While true, Now never restarts nearby-event discovery,
  /// across foreground/background and tab changes (beid#892).
  @Published private(set) var homeDiscoveryHeldAfterStop = false {
    didSet {
      if !homeDiscoveryHeldAfterStop {
        stoppedSessionRecordID = nil
        periodEndedWithoutRecord = false
      }
    }
  }
  /// The durable Record the explicit Stop left behind, whether or not it was
  /// signed. Now uses it to tell a saved Record from no Record; the sealed
  /// screen still depends on `sealedSnapshot` alone.
  @Published private(set) var stoppedSessionRecordID: UUID?
  @Published private(set) var periodEndedWithoutRecord = false
  @Published private(set) var nowEventRegistration: HomeEventRegistration?
  #if DEBUG
  @Published private(set) var homeStandbyFixtureTime: TimeInterval = 0
  @Published private(set) var homeStandbyFixtureHasCandidate = false
  let stopOutcomeUITestFixture: StopOutcomeUITestFixture?
  #endif
  @Published private(set) var stopConfirmSnapshot: SensingStopConfirmSnapshot?
  @Published private(set) var stopOutcome: SensingStopOutcome?
  @Published private(set) var sealedSnapshot: SensingSealedSnapshot?
  @Published var selectedProof: Proof?
  #if DEBUG
  /// Frame 09 stores a sample record in isolation. Its signature and
  /// counts are display values only, with no signing or reporting writes.
  private(set) var proofDetailScreenshotPresentation: ProofDetailPresentation?
  #endif
  @Published var accountSheetPresented = false {
    didSet {
      if accountSheetPresented, !oldValue {
        pendingAccountSensingNavigationID = nil
        accountSheetUntilDismissed = true
      }
      // The same event stays open in Records across a visit to Account.
      if oldValue, !accountSheetPresented, recordsRejoinGeneration != joinAttemptGeneration {
        cancelPendingJoinAttempt()
      }
    }
  }
  @Published var walletConnectSheetPresented = false
  @Published var eventCodeEntrySheetPresented = false
  /// Home's 04b code sheet. Closing it cancels a pending lookup, whatever
  /// closed it: swipe-to-dismiss writes `false` through the sheet's binding
  /// and runs no other code, so the cancellation lives on the write itself,
  /// synchronously (PR #716 review). A completed join also closes it.
  /// In that case the extra generation bump
  /// has no attempt left to supersede.
  @Published var homeEventCodeSheetPresented = false {
    didSet {
      if homeEventCodeSheetPresented { homeEventCodeSheetUntilDismissed = true }
      if oldValue, !homeEventCodeSheetPresented {
        cancelPendingJoinAttempt()
      }
    }
  }

  private(set) var walletConnector: (any WalletConnector)?

  let onboardingMode = OnboardingMode.current
  let proofStore: ProofStore
  /// Shared by the report producer and every reader in this app process.
  let reportSubmissionStore: ReportSubmissionStore
  /// beid#701's report-to-Proof table. Written only by `sensingCoordinator`
  /// at window close; screens read it. Never reaches the submission runtime.
  let reportProofLinkStore: ReportProofLinkStore
  let registryClient: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient?
  let sensingCoordinator: SensingCoordinator
  let supportDiagnostics: SupportDiagnostics
  private let joinDiagnosticLog: (String) -> Void
  let bluetoothMonitor: BluetoothMonitor
  /// beid#464's device-clock preflight, checked each time the scan flow opens.
  let clockPreflight: ClockPreflightController
  private let userDefaults: UserDefaults
  private let permissionEvaluation: (() async -> BluetoothAuthorizationState)?
  private var bluetoothStateObservation: AnyCancellable?

  private static let hasCompletedOnboardingKey = "beid.hasCompletedOnboarding"

  #if DEBUG
  /// Screen 13/13b samples are reachable only by UI tests bearing both the
  /// general test gate and the frame-specific launch argument.
  nonisolated static var eventCodeScreenshotFixture: EventCodeScreenshotFixture? {
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test") else { return nil }
    if arguments.contains("-beid-shot-13b") { return .error }
    if arguments.contains("-beid-shot-13") { return .entry }
    return nil
  }
  #endif

  /// `registryClient` defaults to the production, Info.plist-driven
  /// resolution (`RegistryDependencies.createClient()`), evaluated fresh at
  /// each call site with no override — mirroring `walletConnector`/
  /// `proofStore`'s existing injectability so tests can point the coordinator
  /// at a fake/stub registry without touching `Bundle.main`. An explicit
  /// `nil` here is a meaningful test input (an app build with no registry
  /// configured), not "use the default" — so this is a plain default
  /// expression, not a `?? RegistryDependencies.createClient()` fallback.
  init(
    walletConnector: (any WalletConnector)? = nil,
    proofStore: ProofStore? = nil,
    sensingCoordinator injectedSensingCoordinator: SensingCoordinator? = nil,
    reportSubmissionStore: ReportSubmissionStore? = nil,
    reportProofLinkStore: ReportProofLinkStore? = nil,
    registryClient: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient? =
      RegistryDependencies.createClient(),
    userDefaults: UserDefaults = .standard,
    permissionEvaluation: (() async -> BluetoothAuthorizationState)? = nil,
    bluetoothMonitor injectedBluetoothMonitor: BluetoothMonitor? = nil,
    joinDiagnosticLog: @escaping (String) -> Void = SensingCoordinator.defaultJoinDiagnosticLog
  ) {
    let bluetoothMonitor = injectedBluetoothMonitor ?? BluetoothMonitor()
    let reportStore: ReportSubmissionStore
    #if DEBUG
    let reportArguments = ProcessInfo.processInfo.arguments
    if reportArguments.contains("-beid-ui-test") &&
      (reportArguments.contains("-beid-event-detail-frame-08") ||
        reportArguments.contains("-beid-event-detail-frame-08c") ||
        reportArguments.contains("-beid-pending-record-fixture"))
    {
      // Screenshot records stay in an isolated file that normal launches cannot read.
      let reportURL = FileManager.default.temporaryDirectory.appendingPathComponent(
        "beid-event-detail-reports-\(UUID().uuidString).json"
      )
      reportStore = ReportSubmissionStore(fileURL: reportURL)
    } else {
      reportStore = reportSubmissionStore ?? ReportSubmissionStore()
    }
    #else
    reportStore = reportSubmissionStore ?? ReportSubmissionStore()
    #endif
    let linkStore: ReportProofLinkStore
    #if DEBUG
    if let reportProofLinkStore {
      linkStore = reportProofLinkStore
    } else if reportArguments.contains("-beid-ui-test") {
      // Every UI-test launch starts from its own empty link file, so no UI
      // test reads a previous launch's links or ever writes the real file.
      let linkURL = FileManager.default.temporaryDirectory.appendingPathComponent(
        "beid-report-proof-links-\(UUID().uuidString).json"
      )
      linkStore = ReportProofLinkStore(fileURL: linkURL)
    } else {
      linkStore = ReportProofLinkStore()
    }
    #else
    linkStore = reportProofLinkStore ?? ReportProofLinkStore()
    #endif
    #if DEBUG
    let stopFixture = proofStore == nil && injectedSensingCoordinator == nil
      ? StopOutcomeUITestFixture.fromLaunchArguments() : nil
    self.stopOutcomeUITestFixture = stopFixture
    let resolvedProofStore: ProofStore
    if let store = proofStore ?? stopFixture?.proofStore {
      resolvedProofStore = store
    } else if Self.isProofDetailScreenshot {
      let url = FileManager.default.temporaryDirectory.appendingPathComponent("beid-frame-09-\(UUID().uuidString).json")
      resolvedProofStore = ProofStore(fileURL: url)
    } else {
      resolvedProofStore = ProofStore()
    }
    #else
    let resolvedProofStore = proofStore ?? ProofStore()
    #endif
    self.registryClient = registryClient
    self.reportSubmissionStore = reportStore
    self.joinDiagnosticLog = joinDiagnosticLog
    self.reportProofLinkStore = linkStore
    // An injected coordinator (tests) wins over the nearby-join UI fixture.
    if let injectedSensingCoordinator {
      self.sensingCoordinator = injectedSensingCoordinator
    } else {
      #if DEBUG
      if let stopFixture {
        self.sensingCoordinator = stopFixture.sensingCoordinator
      } else if reportArguments.contains("-beid-ui-test"),
        reportArguments.contains("-beid-event-detail-frame-08"),
        reportArguments.contains("-beid-record-legacy-binding-fixture")
      {
        // One stored-shape legacy binding, with no SelfProofRecord. Placeholder
        // signature bytes exercise lookup/presentation, never cryptographic verification.
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(
          "beid-legacy-record-\(UUID().uuidString)", isDirectory: true
        )
        do {
          try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        } catch {
          preconditionFailure("Unable to create isolated legacy-record fixture")
        }
        let proofId = UUID(uuidString: "00000000-0000-4000-8000-000000000631")!
        let binding = BindingRecord(
          proofId: proofId, eventCode: "ETHTOKYO2026",
          walletAddress: "0x" + String(repeating: "00", count: 20),
          eventSigningPublicKey: Data(repeating: 1, count: 33),
          ownerPublicKey: Data(repeating: 2, count: 33), chainId: 1,
          nonce: Data(repeating: 0, count: 16), issuedAt: "2026-03-25T13:02:00Z",
          walletSignatureHex: String(repeating: "00", count: 65),
          deviceSignature: BarnardCoreRecoverableSignature(
            r: [UInt8](repeating: 1, count: 32), s: [UInt8](repeating: 2, count: 32), v: 0
          )
        )
        let bindingURL = directory.appendingPathComponent("binding-records.json")
        BindingRecordStore(fileURL: bindingURL).add(binding)
        let fixture = SensingCoordinator(
          windowReportStore: WindowReportStore(fileURL: directory.appendingPathComponent("reports.json")),
          selfProofStore: SelfProofStore(fileURL: directory.appendingPathComponent("self-proofs.json")),
          selfProofCheckpointStore: SelfProofCheckpointStore(fileURL: directory.appendingPathComponent("checkpoint.json")),
          bindingRecordStore: BindingRecordStore(fileURL: bindingURL),
          sessionAggregateSnapshotStore: SessionAggregateSnapshotStore(fileURL: directory.appendingPathComponent("snapshots.json")),
          unsentWindowLedgerFileURL: directory.appendingPathComponent("ledger.snapshot"),
          sensingCryptography: BarnardSensingCryptography(),
          reportProofLinkStore: linkStore, proofStore: resolvedProofStore
        )
        precondition(fixture.bindingRecord(forProofId: proofId) == binding)
        precondition(fixture.selfProofRecord(forProofId: proofId) == nil)
        self.sensingCoordinator = fixture
      } else if NearbyJoinUITestFixture.isEnabled {
        self.sensingCoordinator = NearbyJoinUITestFixture.makeCoordinator()
      } else {
        self.sensingCoordinator = SensingCoordinator(
          registryClient: registryClient, reportSubmissionStore: reportStore,
          reportProofLinkStore: linkStore,
          joinDiagnosticLog: joinDiagnosticLog,
          proofStore: resolvedProofStore
        )
      }
      #else
      self.sensingCoordinator = SensingCoordinator(
        registryClient: registryClient, reportSubmissionStore: reportStore,
        reportProofLinkStore: linkStore,
        joinDiagnosticLog: joinDiagnosticLog,
        proofStore: resolvedProofStore
      )
      #endif
    }
    self.supportDiagnostics = SupportDiagnostics(
      phases: sensingCoordinator.$phase.eraseToAnyPublisher(),
      refusalReasons: sensingCoordinator.$joinRefusalReasonKey.eraseToAnyPublisher(),
      ownerKeyFailures: sensingCoordinator.$ownerKeyOperationFailure.eraseToAnyPublisher()
    )
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-ui-test"), arguments.contains("-beid-home-frame-04c") {
      // A three-minute wall-clock skew passes through the real controller
      // and shared verdict. The fixture never injects a presentation key.
      self.clockPreflight = ClockPreflightController(
        source: HomeClockFixtureDateSource(),
        wallMillis: { 1_789_559_933_000 + 180_000 },
        monotonicMillis: { 1_000 }
      )
    } else {
      self.clockPreflight = ClockPreflightController(
        source: OperatorDateHeaderSource(origin: Self.clockPreflightOrigin())
      )
    }
    #else
    self.clockPreflight = ClockPreflightController(
      source: OperatorDateHeaderSource(origin: Self.clockPreflightOrigin())
    )
    #endif
    self.walletConnector = walletConnector
    self.proofStore = resolvedProofStore
    self.userDefaults = userDefaults
    self.bluetoothMonitor = bluetoothMonitor
    #if DEBUG
    if permissionEvaluation == nil,
      ProcessInfo.processInfo.arguments.contains("-beid-ui-test")
    {
      // UI tests run without a real CoreBluetooth daemon. Keep their existing
      // onboarding contract deterministic while production and normal Debug
      // launches continue to wait for the real authorization callback.
      let arguments = ProcessInfo.processInfo.arguments
      let bluetoothOffFixture = arguments.contains("-beid-bluetooth-off-fixture")
      let bluetoothDeniedFixture = arguments.contains("-beid-bluetooth-denied-fixture")
      self.permissionEvaluation = {
        bluetoothDeniedFixture ? .denied : bluetoothOffFixture ? .poweredOff : .granted
      }
    } else {
      self.permissionEvaluation = permissionEvaluation
    }
    #else
    self.permissionEvaluation = permissionEvaluation
    #endif
    #if DEBUG
    if ProcessInfo.processInfo.arguments.contains("-beid-ui-test"),
      ProcessInfo.processInfo.arguments.contains("-beid-account-connected-fixture")
    {
      // Display-only Account screenshot fixture. It cannot stand in for a
      // live connector address on the binding path (beid#315).
      walletAddress = "0x7aF31234567890abcdef1234567890abcdef9E2b"
    }
    #endif
    if proofStore == nil, shouldResetProofStoreForUITesting {
      self.proofStore.resetForUITesting()
      // beid#653: stored presence belongs to records; it is reset with them.
      self.sensingCoordinator.resetSigilPresenceForUITesting()
      seedHomeFrameForUITesting()
      seedPendingRecordForUITesting()
      seedEventDetailFrameForUITesting()
    }
    self.sensingCoordinator.onRecordingPeriodEnded = { [weak self] in
      self?.endRegisteredSession()
    }
    self.sensingCoordinator.onProofCollected = { [weak self] proof in
      self?.proofStore.add(proof)
    }
    self.sensingCoordinator.onPeersVerifiedChanged = { [weak self] proofId, peersVerified in
      self?.proofStore.updatePeersVerified(for: proofId, to: peersVerified)
    }
    sensingNavigationObservation = sensingCoordinator.$sensingNavigationRequestID.sink { [weak self] requestID in
      guard let self, let pendingID = self.pendingAccountSensingNavigationID, pendingID != requestID else { return }
      self.pendingAccountSensingNavigationID = nil
    }
    bluetoothStateObservation = bluetoothMonitor.$state.sink { [weak self] state in
      guard let self else { return }
      self.sensingCoordinator.receiveBluetoothState(state)
      guard self.screen == .bluetoothDenied,
        state == .granted || state == .poweredOff else { return }
      // @Published emits in willSet; use the delivered value, not the cached state.
      self.applyBluetoothState(state)
    }
    if hasCompletedOnboardingPersisted {
      restoreAfterOnboarding()
    }
    #if DEBUG
    #if targetEnvironment(simulator)
    if SensingDemoControl.port() != nil { screen = .home }
    #endif
    let captureArguments = ProcessInfo.processInfo.arguments
    if captureArguments.contains("-beid-ui-test"), captureArguments.contains("-beid-now-capture") {
      screen = .home
    }
    #endif
  }

  deinit {
    registryClient?.close()
  }

  // MARK: - Onboarding

  /// Gates the restore *read* behind `-beid-ui-test` (mirroring
  /// `SensingCoordinator.demoStepDelayNanos`'s existing use of the same
  /// launch argument) so a UI test launch always starts at `.welcome`
  /// regardless of what a prior launch left in `UserDefaults.standard` — see
  /// #194's cross-UI-test pollution risk (`BeidIPadLayoutTests` reuses one
  /// installed app's container across `testPrimaryFlowInPortrait` and
  /// `testPrimaryFlowInLandscape`). Release builds never receive
  /// `-beid-ui-test`, so the `#if DEBUG` split does not change Release
  /// behavior.
  private var hasCompletedOnboardingPersisted: Bool {
    #if DEBUG
    guard !ProcessInfo.processInfo.arguments.contains("-beid-ui-test") else { return false }
    #endif
    return userDefaults.bool(forKey: Self.hasCompletedOnboardingKey)
  }

  /// Reset the default store for independent UI-test launches (beid#244).
  /// Use `-beid-keep-store` on a relaunch to skip the reset and fixture seeding.
  private var shouldResetProofStoreForUITesting: Bool {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && !arguments.contains("-beid-keep-store")
    #else
    return false
    #endif
  }

  /// Deterministic Home screenshot data, available only to a Debug UI-test
  /// launch. Production and ordinary Debug launches still read the real
  /// ProofStore and sensing state. 04 deliberately includes a stored Proof
  /// for the active event: the Home list must hide that entire event group.
  private func seedHomeFrameForUITesting() {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test") else { return }
    let isEvents = arguments.contains("-beid-home-frame-04")
    let isEmpty = arguments.contains("-beid-home-frame-04b")
    let isClock = arguments.contains("-beid-home-frame-04c")
    guard isEvents || isEmpty || isClock else { return }

    walletAddress = "0x7aF3c2D451eA0B7684f6A23D87c9e910f13b9E2b"
    let periodEnded = arguments.contains("-beid-period-ended")
    if isEmpty, periodEnded {
      homeDiscoveryHeldAfterStop = true
      periodEndedWithoutRecord = true
    }
    guard !isEmpty else { return }
    proofStore.add(Proof(
      eventName: "DeFi Summit Singapore", date: Date(timeIntervalSince1970: 1_726_315_200),
      peersVerified: 2, eventCode: "DEFI-SINGAPORE"
    ))
    proofStore.add(Proof(
      eventName: "ETH Denver 2025", date: Date(timeIntervalSince1970: 1_740_751_200),
      peersVerified: 3, eventCode: "ETH-DENVER"
    ))
    proofStore.add(Proof(
      eventName: "DevCon Bangkok 2025", date: Date(timeIntervalSince1970: 1_763_380_800),
      peersVerified: 3, eventCode: "DEVCON-BANGKOK"
    ))
    proofStore.add(Proof(
      eventName: "DevCon Bangkok 2025", date: Date(timeIntervalSince1970: 1_763_467_200),
      peersVerified: 4, eventCode: "DEVCON-BANGKOK"
    ))
    proofStore.add(Proof(
      eventName: "ETH Tokyo 2026", date: Date(timeIntervalSince1970: 1_774_526_400),
      peersVerified: 4, eventCode: "ACTIVE-EVENT"
    ))
    if isEvents {
      if arguments.contains("-beid-now-capture-sealed"),
         let record = proofStore.proofs.first(where: { $0.eventCode == "ACTIVE-EVENT" }) {
        // Presentation-only sample: this does not exercise signing or STOP.
        homeDiscoveryHeldAfterStop = true
        stoppedSessionRecordID = record.id
        sealedSnapshot = SensingSealedSnapshot(
          recordID: record.id,
          event: EventSession(id: "ACTIVE-EVENT", name: record.eventName, venue: nil),
          aggregate: nil, detectedDeviceCount: record.peersVerified,
          firstSightingAt: periodEnded ? record.date.addingTimeInterval(-3_840) : nil,
          sealedAt: record.date, isDemo: true, periodEnded: periodEnded
        )
        if periodEnded { scanPresented = true }
      } else {
        sensingCoordinator.injectHomeRecordingForUITesting()
      }
    }
    #endif
  }

  func unsentNoticeNow(_ liveNow: Date) -> Date {
    #if DEBUG
    if isPendingRecordFixture { return Self.pendingFixtureCreatedAt + pendingRecordClockOffset }
    #endif
    return liveNow
  }

  #if DEBUG
  @Published private var pendingRecordClockOffset: TimeInterval = 0
  private static let pendingFixtureCreatedAt = Date(timeIntervalSince1970: 1_800_000_000)
  private static let stoppedReport899FixtureID = UUID(uuidString: "00000000-0000-4000-8000-000000000639")!
  private static let stoppedReport899LinkedProofID = UUID(uuidString: "00000000-0000-4000-8000-000000000631")!
  private static let stoppedReport899RepresentativeProofID = UUID(uuidString: "00000000-0000-4000-8000-000000000633")!

  var isStoppedReport899UITestFixture: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && arguments.contains("-beid-stopped-report-899-fixture")
  }

  func stopReport899FixtureForUITesting() {
    guard isStoppedReport899UITestFixture else { return }
    do {
      try reportSubmissionStore.markTerminalFailure(
        for: Self.stoppedReport899FixtureID, code: "local-terminal-error"
      )
    } catch {
      assertionFailure("Unable to stop isolated report fixture: \(error)")
    }
  }

  func advancePendingRecordClockForUITesting(by seconds: TimeInterval) {
    guard isPendingRecordFixture else { return }
    pendingRecordClockOffset += seconds
  }

  var isPendingRecordFixture: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && arguments.contains("-beid-pending-record-fixture")
  }

  private static let pendingFixtureID = UUID(uuidString: "00000000-0000-4000-8000-000000000857")!

  func acceptPendingRecordForUITesting() {
    guard isPendingRecordFixture else { return }
    // Simulates the store write following a verified receipt, not a network
    // response or signature check. The fixture has no submission runtime.
    do {
      try reportSubmissionStore.storeReceipt(for: Self.pendingFixtureID, signedReceiptHex: "aabb")
    } catch {
      assertionFailure("Unable to accept isolated pending record fixture: \(error)")
    }
  }

  var isRecordSaveFixture: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && arguments.contains("-beid-record-save-fixture")
  }

  /// Saves a record of another event, newer than every stored one, while
  /// Records is on screen. No session runs and nothing is signed.
  func saveRecordForUITesting() {
    guard isRecordSaveFixture else { return }
    let number = proofStore.proofs.filter { $0.eventCode?.hasPrefix("SAVED-") == true }.count + 1
    let newest = proofStore.proofs.map(\.date).max() ?? Date(timeIntervalSince1970: 1_774_526_400)
    proofStore.add(Proof(
      eventName: "Saved event \(number)", date: newest.addingTimeInterval(86_400),
      peersVerified: 1, eventCode: "SAVED-\(number)"
    ))
  }
  #endif

  private func seedPendingRecordForUITesting() {
    #if DEBUG
    guard isPendingRecordFixture else { return }
    let record = ReportSubmissionRecord(
      id: Self.pendingFixtureID, eventCode: "PENDING-RECORD",
      endpoint: "https://example.invalid/observations",
      receiptPublicKeyHex: String(repeating: "a", count: 64),
      eventIdHex: String(repeating: "b", count: 64),
      eventDefinitionDigestHex: String(repeating: "c", count: 64),
      validFrom: nil, validUntil: nil, signedObservationHex: "d28440a04040",
      observationDigestHex: String(repeating: "d", count: 64), submissionState: .prepared,
      createdAt: Self.pendingFixtureCreatedAt
    )
    do {
      try reportSubmissionStore.add(record)
    } catch {
      assertionFailure("Unable to seed isolated pending record fixture: \(error)")
    }
    #endif
  }

  /// Screens 08/08c/11 use real Proof grouping and the shared aggregate codec.
  /// Their submission metadata lives at an isolated temporary URL, so a
  /// synthetic PREPARED fixture cannot be read or sent by a normal launch.
  private func seedEventDetailFrameForUITesting() {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test") else { return }
    let hasReport = arguments.contains("-beid-event-detail-frame-08")
    let noReports = arguments.contains("-beid-event-detail-frame-08c")
    let observationDetail = arguments.contains("-beid-observation-frame-11")
    let hasStoppedReport = arguments.contains("-beid-stopped-report-899-fixture")
    guard hasReport || noReports || observationDetail else { return }

    let eventCode = "ETHTOKYO2026"
    let fixtureEventName = arguments.contains("-beid-long-record-name-fixture")
      ? "International Community Gathering and Technology Festival Tokyo 2026"
      : "ETH Tokyo 2026"
    let starts: [TimeInterval] = [1_774_486_920, 1_774_498_500, 1_774_510_200]
    let reportID = Self.stoppedReport899FixtureID
    let linkObservedWindow = hasReport && arguments.contains("-beid-report-delivery-time-observed-window")
    let deviceCounts = [23, 18, 31]
    let sessionCount: Int
    if arguments.contains("-beid-unsaved-only-session") {
      sessionCount = 1
    } else if arguments.contains("-beid-unsaved-second-session") {
      sessionCount = 2
    } else {
      sessionCount = starts.count
    }
    for (index, start) in starts.prefix(sessionCount).enumerated() {
      if sessionCount < starts.count && index == sessionCount - 1 { proofStore.suspendPersistenceForUITesting() }
      let proof = Proof(
        id: UUID(uuidString: "00000000-0000-4000-8000-00000000063\(index + 1)")!,
        eventName: fixtureEventName, date: Date(timeIntervalSince1970: start),
        peersVerified: 0, eventCode: eventCode,
        selfProofDiscardedForKeyChange: index == 0 && arguments.contains("-beid-record-incomplete-fixture"),
        signingKeyChangeNoticeAcknowledged: true
      )
      proofStore.add(proof)
      // 08c and 11 deliberately omit one snapshot so the single unavailable
      // state is testable. The 11 fixture's first session has six sparse,
      // measured-count windows; no signed/report artifact is made for it.
      if observationDetail && index == 0 {
        sensingCoordinator.injectObservationDetailSnapshotForUITesting(
          proofId: proof.id, firstWindowIndex: Int64(start / 900)
        )
      } else if hasReport || index < 2 {
        sensingCoordinator.injectEventDetailSnapshotForUITesting(
          proofId: proof.id, deviceCount: deviceCounts[index], windowIndex: Int64(start / 900),
          reportID: linkObservedWindow && index == 0 ? reportID : nil,
          includeSigilPresence: hasStoppedReport && (
            proof.id == Self.stoppedReport899LinkedProofID
              || proof.id == Self.stoppedReport899RepresentativeProofID
          )
        )
      }
    }

    if hasReport {
      let record = ReportSubmissionRecord(
        id: reportID,
        eventCode: eventCode,
        endpoint: "https://example.invalid/observations",
        receiptPublicKeyHex: String(repeating: "a", count: 64),
        eventIdHex: String(repeating: "b", count: 64),
        eventDefinitionDigestHex: String(repeating: "c", count: 64),
        validFrom: nil,
        validUntil: nil,
        signedObservationHex: "d28440a04040",
        observationDigestHex: String(repeating: "d", count: 64),
        submissionState: .prepared,
        createdAt: Date(timeIntervalSince1970: starts[0])
      )
      do {
        try reportSubmissionStore.add(record)
        let hasDeliveryTime = arguments.contains("-beid-record-delivery-time-fixture")
        if hasDeliveryTime ||
            arguments.contains("-beid-record-legacy-delivery-time-fixture") {
          try reportSubmissionStore.storeReceipt(
            for: record.id,
            signedReceiptHex: String(repeating: "ab", count: 24),
            sentAt: hasDeliveryTime ? Date(timeIntervalSince1970: 1_774_487_280) : nil
          )
        }
      } catch {
        assertionFailure("Unable to seed isolated Event Detail submission fixture: \(error)")
      }
      // beid#701: links the report to Session 1 only, in the isolated link
      // file every UI-test launch gets. Sessions 2 and 3 stay unlinked.
      if arguments.contains("-beid-report-links-701") || hasStoppedReport {
        do {
          try reportProofLinkStore.add(
            windowId: record.id,
            proofId: Self.stoppedReport899LinkedProofID
          )
        } catch {
          assertionFailure("Unable to seed isolated report-to-proof link fixture: \(error)")
        }
      }
    }
    #endif
  }

  /// Restores a previously set-up device past `.welcome` on cold launch
  /// (#194) by re-driving the same `beginOnboarding()` → (guestFirst)
  /// `requestBluetoothPermission()` → `evaluateBluetoothState()` path a
  /// first-run user takes, so a currently-powered-off radio still correctly
  /// routes to `.bluetoothOff` instead of `.home` (the failure mode this
  /// exists to prevent — a restored user must never be dropped onto `.home`
  /// with a dead radio).
  ///
  private func restoreAfterOnboarding() {
    beginOnboarding()
    if screen == .bluetoothPermission {
      requestBluetoothPermission()
    }
  }

  func beginOnboarding() {
    screen = .bluetoothPermission
  }

  /// Legacy compatibility entry for a settled connector session.
  /// v1.1 onboarding has no wallet-connect step.
  func completeWalletConnect(address: LiveWalletAddress, connector: (any WalletConnector)? = nil) {
    recordWalletConnection(address: address, connector: connector)
    screen = .bluetoothPermission
  }

  /// Takes `LiveWalletAddress`, not a plain `String`, so compatibility
  /// callers must supply a connector's successful `connect()` or
  /// `connectAndSign()` result. v1.1 has no wallet-connect UI. This is part of
  /// beid#315's structural containment: a bare `String` (e.g. read from a
  /// `CachedWalletHint`) cannot be passed here without first being wrapped in
  /// a visible `LiveWalletAddress(...)` construction.
  func recordWalletConnection(address: LiveWalletAddress, connector: (any WalletConnector)? = nil) {
    if let connector {
      walletConnector = connector
    }
    liveWalletAddress = address
    walletAddress = address.address
  }

  /// The way back out of `EventCodeEntryView` for a user who doesn't
  /// actually have a code — this is a root-switch screen (not a modal
  /// push), so there is no system back affordance without this.
  ///
  /// Also abandons any join attempt still resolving its lookup: without
  /// this, a user who taps this while a code-entry lookup is in flight and
  /// then leaves code entry could later be silently yanked into
  /// `.bluetoothPermission` when that stale lookup finally completes and
  /// `joinEvent` succeeds — a screen change the user never asked for, for
  /// an event they explicitly walked away from (beid#258 P1-1 round-2 fix).
  func returnToBluetoothPermission() {
    cancelPendingJoinAttempt()
    screen = .bluetoothPermission
  }

  /// Validates and joins the manually entered event code
  /// (`EventCodeEntryView`), calling into the Barnard SDK's join
  /// API via `SensingCoordinator`. On success, advances onboarding exactly
  /// where `completeWalletConnect()` does, without ever setting
  /// `walletAddress`.
  @discardableResult
  func joinEvent(
    code rawCode: String,
    canonicalEventIdHex: String? = nil,
    lookupErrorCode: String? = nil
  ) -> EventCodeJoinError? {
    if let error = attemptJoinEvent(
      code: rawCode,
      canonicalEventIdHex: canonicalEventIdHex,
      lookupErrorCode: lookupErrorCode
    ) {
      return error
    }
    screen = .bluetoothPermission
    return nil
  }

  /// Validates and joins the manually entered event code from
  /// `EventCodeEntryView` presented as a sheet over the Account sheet (see
  /// `AccountSheetView`'s `eventCodeEntrySheetPresented` binding). Unlike
  /// `joinEvent(code:)`, success here just dismisses the sheet — it never
  /// touches `screen`, since the user is already past onboarding. It then
  /// finishes like every other post-onboarding code join
  /// (`startSensingAfterSuccessfulJoin`).
  @discardableResult
  func joinEventFromAccountSheet(
    code rawCode: String,
    canonicalEventIdHex: String? = nil,
    lookupErrorCode: String? = nil
  ) -> EventCodeJoinError? {
    joinEventFromPostOnboardingSheet(
      code: rawCode, canonicalEventIdHex: canonicalEventIdHex, lookupErrorCode: lookupErrorCode, fromAccount: true
    )
  }

  private func joinEventFromPostOnboardingSheet(
    code rawCode: String, canonicalEventIdHex: String?, lookupErrorCode: String?, fromAccount: Bool
  ) -> EventCodeJoinError? {
    if let error = attemptJoinEvent(
      code: rawCode,
      canonicalEventIdHex: canonicalEventIdHex,
      lookupErrorCode: lookupErrorCode
    ) {
      return error
    }
    startSensingAfterSuccessfulJoin(waitForAccountDismissal: fromAccount && accountSheetPresented)
    return nil
  }

  /// The one way a successful post-onboarding code join finishes (home code
  /// sheet, Account sheet, Rejoin): v1.1 has no separate start-sensing
  /// button, so the join itself must start sensing and show the sensing
  /// screen from the Now tab.
  private func startSensingAfterSuccessfulJoin(waitForAccountDismissal: Bool = false) {
    // Start the session now. The Account sheet's onDismiss owns the push
    // when the native sheet would still cover the sensing controls.
    let requestID = waitForAccountDismissal && screen == .home && !scanPresented ? UUID() : nil
    pendingAccountSensingNavigationID = requestID
    homeDiscoveryHeldAfterStop = false
    stopOutcome = nil
    homeEventCodeSheetPresented = false
    eventCodeEntrySheetPresented = false
    accountSheetPresented = false
    nowEventRegistration = nil
    sealedSnapshot = nil
    selectedHomeTab = .now
    sensingCoordinator.startSensing(navigationRequestID: requestID)
    if requestID == nil { scanPresented = true }
  }

  /// Best-effort code -> canonical registry Event ID lookup, via the
  /// deployment-configured operator lookup endpoint (beid#258 P1-1 interim
  /// mechanism — see dispatch#21 for the durable, cryptographically-bound
  /// replacement). This is a routing hint only, never a trust boundary: a
  /// wrong or malicious answer can only point the caller at a different
  /// *registered* event, because whatever ID comes back still has to pass
  /// `RegistryClient.resolveEventDefinition`'s full on-chain and
  /// authority-signature verification before anything derived from it is
  /// trusted. Never throws: a missing client, unconfigured lookup, or any
  /// network failure all resolve to `nil`, which is `attemptJoinEvent`'s
  /// existing fail-closed default — callers do not need their own fallback.
  ///
  /// Takes `code` as a plain value, not read from a caller's live `@State` —
  /// this method's own body is the only place that reads it, exactly once,
  /// before the `await` below. A caller that instead re-reads a mutable
  /// binding after awaiting a sibling composed method (below) would pair a
  /// lookup result for one code with a join for whatever the binding holds
  /// by the time the lookup returns, which need not be the same code.
  /// Test-only override point: when set, replaces this method's real
  /// `registryClient` call entirely. Production code never sets this — the
  /// default `nil` means "use the real lookup" and nothing else in this
  /// file reads it. It exists solely so a test can control exactly when a
  /// lookup resumes (via its own `CheckedContinuation`), to deterministically
  /// exercise `joinAttemptGeneration` supersession under a genuine
  /// concurrent race — `createSepoliaRegistryClient` refuses loopback HTTP
  /// for every URL template, so there is no other way to get a real,
  /// test-controllable suspension point here without either a flaky
  /// wall-clock-dependent test or this seam (beid#258 P1-1 round-3).
  /// Returns the whole lookup, not just the id: a test that cannot express
  /// "the registry answered with this error code" cannot reach the reasons
  /// beid#472 exists to show, and the shape here should be the shape
  /// production produces.
  var resolveCanonicalEventIdHexOverride: ((String) async -> CanonicalEventIdLookup)?

  #if DEBUG
  /// UI-only failure input: nonempty selection currently cannot fail, but
  /// frame 13 must restore its controls if a current attempt ever does.
  /// Installed only by the doubly gated code-entry progress fixture.
  var eventCodeJoinErrorForUITesting: (() -> EventCodeJoinError?)?
  #endif

  /// What a code-to-id lookup produced: the id when it answered, and the
  /// registry's own `errorCode` when it did not.
  ///
  /// The error code used to be dropped on the floor here. That is what made
  /// "you are offline" and "no such event" indistinguishable to the caller,
  /// and so to the participant — the one distinction `shared/`'s
  /// `eventJoinFailureReasonForRegistryErrorCode` exists to draw, and which
  /// Android has drawn since beid#463 (beid#472).
  struct CanonicalEventIdLookup {
    let eventIdHex: String?
    /// `nil` when the lookup answered, or when there was nothing to ask
    /// (no registry configured, code not normalizable) — those are not
    /// registry error codes and must not be classified as if they were.
    let errorCode: String?

    static let noAnswer = CanonicalEventIdLookup(eventIdHex: nil, errorCode: nil)
  }

  func resolveCanonicalEventIdHex(forCode rawCode: String) async -> String? {
    await lookUpCanonicalEventId(forCode: rawCode).eventIdHex
  }

  func lookUpCanonicalEventId(forCode rawCode: String) async -> CanonicalEventIdLookup {
    if resolveCanonicalEventIdHexOverride == nil {
      guard BeidSharedKit.event.normalizedEventCodeOrNull(rawEventCode: rawCode) != nil else {
        emitJoinStageDiagnostic(
          joinDiagnosticLog, eventIdHex: nil, stage: "registry_resolution", outcome: "rejected_invalid_code"
        )
        return .noAnswer
      }
      // Selection has not requested sensing yet. The sensing preflight owns
      // the missing-registry refusal and emits it once when joining is tried.
      guard registryClient != nil else { return .noAnswer }
    }
    emitJoinStageDiagnostic(
      joinDiagnosticLog, eventIdHex: nil, stage: "registry_lookup", outcome: "started", attempt: "1"
    )
    let lookup = await readCanonicalEventId(forCode: rawCode)
    emitJoinStageDiagnostic(
      joinDiagnosticLog, eventIdHex: lookup.eventIdHex, stage: "registry_lookup",
      outcome: lookup.eventIdHex != nil ? "success" : joinRegistryFailureDiagnosticOutcome(lookup.errorCode),
      attempt: "1"
    )
    return lookup
  }

  private func readCanonicalEventId(forCode rawCode: String) async -> CanonicalEventIdLookup {
    if let resolveCanonicalEventIdHexOverride {
      return await resolveCanonicalEventIdHexOverride(rawCode)
    }
    guard let registryClient else { return .noAnswer }
    guard let normalized = BeidSharedKit.event.normalizedEventCodeOrNull(rawEventCode: rawCode) else {
      return .noAnswer
    }
    return await withCheckedContinuation { continuation in
      registryClient.resolveEventId(code: normalized) { resolution in
        continuation.resume(
          returning: CanonicalEventIdLookup(
            eventIdHex: resolution.isSuccess ? resolution.eventIdHex : nil,
            errorCode: resolution.isSuccess ? nil : resolution.errorCode
          )
        )
      }
    }
  }

  /// Monotonic counter guarding every composed "resolve, then join" attempt
  /// below against a newer attempt superseding it mid-flight — the user
  /// double-taps Join, edits the code field while a lookup is in flight,
  /// taps a different past-events row before an earlier lookup returns, or
  /// leaves the join surface entirely (`cancelPendingJoinAttempt`). Only one
  /// shared counter across all composed methods: they all fight over
  /// the same single-slot join state (`SensingCoordinator.joinedEventCode`),
  /// so the latest attempt or cancellation from any of them should win, not
  /// just the latest within its own surface.
  private var joinAttemptGeneration = 0
  private var recordsRejoinGeneration: Int?

  /// Result of a composed "resolve, then join" attempt below.
  /// `.superseded` means exactly that and nothing else: the attempt neither
  /// succeeded nor failed, because a newer attempt (or an explicit
  /// cancellation) started first. Callers must not treat `.superseded` as
  /// `.completed(nil)` — both are "no error to show", but only the second
  /// means *this* attempt actually ran and its caller's UI state should
  /// reflect it. Collapsing the two let a stale attempt's late completion
  /// silently clear a newer attempt's error message (beid#258 P1-1 round-2
  /// fix) — the whole reason this is a dedicated type and not `T?`.
  enum JoinAttemptOutcome: Equatable {
    case superseded
    case completed(EventCodeJoinError?)
  }

  /// Bumps `joinAttemptGeneration` with no new attempt starting — the
  /// explicit "the user left this join surface" signal. Any composed
  /// attempt already in flight will see its generation stale when its
  /// lookup resumes and report `.superseded` instead of joining or touching
  /// UI state on the caller's behalf.
  private func cancelPendingJoinAttempt() {
    joinAttemptGeneration += 1
  }

  /// Composes `resolveCanonicalEventIdHex` with `joinEvent(code:canonicalEventIdHex:)`
  /// for one code, snapshotted once as `code` itself — see that function's
  /// own doc comment for why this matters. Returns `.superseded` with no
  /// join attempted at all if a newer call to any of the three composed
  /// methods (or an explicit cancellation) started before this one's lookup
  /// finished.
  func joinEventResolvingCanonicalId(code: String) async -> JoinAttemptOutcome {
    joinAttemptGeneration += 1
    let generation = joinAttemptGeneration
    let lookup = await lookUpCanonicalEventId(forCode: code)
    guard generation == joinAttemptGeneration else { return .superseded }
    return .completed(
      joinEvent(
        code: code,
        canonicalEventIdHex: lookup.eventIdHex,
        lookupErrorCode: lookup.errorCode
      )
    )
  }

  /// Same composition as `joinEventResolvingCanonicalId`, for the
  /// account-sheet join surface.
  func joinEventFromAccountSheetResolvingCanonicalId(code: String) async -> JoinAttemptOutcome {
    await joinEventFromPostOnboardingSheetResolvingCanonicalId(code: code, fromAccount: true)
  }

  private func joinEventFromPostOnboardingSheetResolvingCanonicalId(
    code: String, fromAccount: Bool
  ) async -> JoinAttemptOutcome {
    joinAttemptGeneration += 1
    let generation = joinAttemptGeneration
    let lookup = await lookUpCanonicalEventId(forCode: code)
    guard generation == joinAttemptGeneration else { return .superseded }
    return .completed(
      joinEventFromPostOnboardingSheet(
        code: code,
        canonicalEventIdHex: lookup.eventIdHex,
        lookupErrorCode: lookup.errorCode,
        fromAccount: fromAccount
      )
    )
  }

  /// Home's 04b entry has its own sheet flag so the Account sheet cannot
  /// race to present its private wrapper for the same coordinator binding.
  func joinEventFromHomeResolvingCanonicalId(code: String) async -> JoinAttemptOutcome {
    await joinEventFromPostOnboardingSheetResolvingCanonicalId(code: code, fromAccount: false)
  }

  /// Manual rescue from the nearby-event scan surface. It preserves the same
  /// operator-lookup evidence path as every other typed-code join, then starts
  /// sensing inside the already-presented scan flow only after selection
  /// succeeds. The later engine call still goes through the capability-only
  /// `EventJoinControlling.joinAndStart` boundary.
  func joinEventFromScanFlowResolvingCanonicalId(code: String) async -> JoinAttemptOutcome {
    joinAttemptGeneration += 1
    let generation = joinAttemptGeneration
    let lookup = await lookUpCanonicalEventId(forCode: code)
    guard generation == joinAttemptGeneration else { return .superseded }
    let error = attemptJoinEvent(
      code: code,
      canonicalEventIdHex: lookup.eventIdHex,
      lookupErrorCode: lookup.errorCode
    )
    if error == nil {
      sensingCoordinator.startSensing()
    }
    return .completed(error)
  }

  /// Call when the account-sheet join surface is dismissed (Cancel or
  /// swipe) while a lookup may still be in flight — see
  /// `cancelPendingJoinAttempt`'s doc comment and `returnToBluetoothPermission`'s
  /// onboarding-side equivalent.
  func cancelPendingAccountSheetJoinAttempt() {
    // Closing Home after a successful join also invalidates the lookup
    // generation. Only an abandoned submission should cancel Not now.
    sensingCoordinator.endSendingDeferralIfIdle()
    cancelPendingJoinAttempt()
  }

  /// Same composition as `joinEventResolvingCanonicalId`, for rejoining a
  /// past event. `rejoinPastEvent` has no return value to discard on a
  /// superseded attempt; the guard here still prevents it from firing at all.
  func rejoinPastEventResolvingCanonicalId(code: String) async {
    guard !Task.isCancelled else { return }
    joinAttemptGeneration += 1
    let generation = joinAttemptGeneration
    if selectedHomeTab == .records && !accountSheetPresented {
      recordsRejoinGeneration = generation
    }
    defer {
      if recordsRejoinGeneration == generation { recordsRejoinGeneration = nil }
    }
    let lookup = await lookUpCanonicalEventId(forCode: code)
    // Keep the result in the Records task so Back or a new selection can
    // still cancel it through the sheet's dismissal animation.
    while recordsRejoinGeneration == generation && accountSheetUntilDismissed {
      guard !Task.isCancelled, generation == joinAttemptGeneration else { return }
      var dismissal = $accountSheetUntilDismissed.filter { !$0 }.values.makeAsyncIterator()
      _ = await dismissal.next()
    }
    guard !Task.isCancelled, generation == joinAttemptGeneration else { return }
    rejoinPastEvent(code: code, canonicalEventIdHex: lookup.eventIdHex, lookupErrorCode: lookup.errorCode)
  }

  /// Shared join attempt behind both `joinEvent(code:)` and
  /// `joinEventFromAccountSheet(code:)` — validates and calls into
  /// `SensingCoordinator`, without deciding what happens on success.
  ///
  /// Canonicalization (surrounding whitespace trimmed, then case folded) is
  /// `BeidSharedKit.event.normalizedEventCodeOrNull(rawEventCode:)`
  /// (beid#226, DECISIONS 2026-08-20) — a `shared/` decision so iOS and
  /// Android derive the same RPID from the same typed text, not a native
  /// `.trimmingCharacters` check.
  private func attemptJoinEvent(
    code rawCode: String,
    canonicalEventIdHex: String? = nil,
    lookupErrorCode: String? = nil
  ) -> EventCodeJoinError? {
    guard let normalized = BeidSharedKit.event.normalizedEventCodeOrNull(rawEventCode: rawCode) else {
      return .emptyCode
    }
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-ui-test"), arguments.contains("-beid-code-entry-progress-fixture"),
      let error = eventCodeJoinErrorForUITesting?() {
      return error
    }
    #endif
    guard sensingCoordinator.joinEvent(
      normalized,
      canonicalEventIdHex: canonicalEventIdHex,
      lookupErrorCode: lookupErrorCode
    ) else {
      return .joinFailed
    }
    return nil
  }

  /// Clears a manually joined event code, mirroring `joinEvent(code:)`.
  func leaveEvent() {
    sensingCoordinator.leaveEvent()
  }

  /// Rejoins a previously joined event by an already-known `Proof.eventCode`
  /// (beid#230's past-events list), instead of retyping it through
  /// `EventCodeEntryView`. A no-op while a join or session is in progress
  /// (`SensingCoordinator.canSelectEventToJoin`) — the single-slot invariant
  /// "Join event" enforces; the caller is expected to disable its control the
  /// same way, but this does not rely on that as its only guard. A joined
  /// code survives STOP, so an idle coordinator may rejoin and replaces it.
  ///
  /// Routes through `attemptJoinEvent(code:)` (beid#226, DECISIONS
  /// 2026-08-20) so there is exactly one iOS call site into
  /// `normalizedEventCodeOrNull`, not two. A `Proof.eventCode` stored before
  /// this change may carry surrounding whitespace or mixed case that a fresh
  /// join of the same text would no longer produce; sharing
  /// `attemptJoinEvent`'s normalization here means a legacy-cased stored
  /// code rejoins to the same RPID a fresh join of the same text derives
  /// today, instead of reproducing whatever it happened to canonicalize to
  /// under the old, platform-diverging rule. A failed attempt has no separate
  /// UI to report to, so it simply does nothing; a successful one finishes
  /// like every other code join (`startSensingAfterSuccessfulJoin`).
  func rejoinPastEvent(code: String, canonicalEventIdHex: String? = nil, lookupErrorCode: String? = nil) {
    guard sensingCoordinator.canSelectEventToJoin else { return }
    guard attemptJoinEvent(
      code: code, canonicalEventIdHex: canonicalEventIdHex, lookupErrorCode: lookupErrorCode
    ) == nil else {
      sensingCoordinator.endSendingDeferralIfIdle()
      return
    }
    startSensingAfterSuccessfulJoin()
  }

  /// Presents `EventCodeEntryView` in account-sheet mode as a sheet over the
  /// Account sheet — see `AccountSheetView`'s `eventCodeEntrySheetPresented`
  /// binding, analogous to `connectWalletFromAccountSheet()`.
  func openEventCodeEntryFromAccountSheet() {
    eventCodeEntrySheetPresented = true
  }

  @discardableResult
  func requestBluetoothPermission() -> Task<Void, Never> {
    bluetoothMonitor.start()
    let permissionEvaluation = permissionEvaluation
    let bluetoothMonitor = bluetoothMonitor
    return Task { [weak self] in
      let state: BluetoothAuthorizationState
      if let permissionEvaluation {
        state = await permissionEvaluation()
      } else {
        state = await bluetoothMonitor.waitForAuthorizationResolution()
      }
      // A newer callback can arrive after the waiter captures its result,
      // including while the denied-screen recovery sink is not active yet.
      // Read the monitor after suspension so that stale completions cannot win.
      let latestState = bluetoothMonitor.state
      self?.applyBluetoothState(latestState == .notDetermined ? state : latestState)
    }
  }

  func evaluateBluetoothState() {
    applyBluetoothState(bluetoothMonitor.state)
  }

  private func applyBluetoothState(_ state: BluetoothAuthorizationState) {
    guard state != .notDetermined else {
      screen = .bluetoothPermission
      return
    }

    userDefaults.set(true, forKey: Self.hasCompletedOnboardingKey)
    switch state {
    case .denied:
      screen = .bluetoothDenied
    case .poweredOff:
      screen = .bluetoothOff
    case .granted:
      screen = .home
    case .notDetermined:
      screen = .bluetoothPermission
    }
  }

  /// Presents the real WalletConnect pairing flow as a sheet over the
  /// Account sheet — see `AccountSheetView`'s `walletConnectSheetPresented`
  /// binding.
  func connectWalletFromAccountSheet() {
    walletConnectSheetPresented = true
  }

  /// Clears the connected address and resets the recorded connector's local
  /// state back to `.idle` (falling back to `MetaMaskConnector` when no
  /// connector was ever recorded), so reopening the pairing sheet shows
  /// the "Connect Wallet" button again instead of a stale `.connected`
  /// screen. Does not tear down the underlying wallet session with the
  /// wallet (session teardown is out of scope for this slice).
  ///
  /// This is the one production call site that clears the persisted
  /// `CachedWalletHint` (beid#315 / dispatch#26 condition 3) — the
  /// explicit "Disconnect Wallet" action in `AccountSheetView`. Cancel, Try
  /// Again, and Start Over all route through
  /// `WalletConnector.cancelPendingOperation()` instead (dispatch#26
  /// condition 3); the binding sheet's own decline path routes through
  /// `SensingCoordinator.declineBinding()`, which never touches the
  /// connector at all. Neither touches `WalletHintStore`, and
  /// `cancelPendingOperation()` additionally never reaches the wallet
  /// SDK's own persisted session, unlike `disconnect()`.
  func disconnectWallet() {
    walletAddress = nil
    liveWalletAddress = nil
    (walletConnector ?? MetaMaskConnector.shared).disconnect()
    walletConnector = nil
    WalletHintStore().clear()
  }

  // MARK: - Scan flow

  /// The operator origin the preflight reads `Date` from — the event code
  /// lookup template's origin, the same operator the join flow already
  /// depends on. `-beid-clock-preflight-fixture` removes it in DEBUG so a UI
  /// test drives the real controller and shared decision to "undeterminable"
  /// without depending on the network.
  private static func clockPreflightOrigin(bundle: Bundle = .main) -> URL? {
#if DEBUG
    if StopOutcomeUITestFixture.selectedMode(arguments: ProcessInfo.processInfo.arguments) != nil { return nil }
    if NearbyJoinUITestFixture.isEnabled { return nil }
    if ProcessInfo.processInfo.arguments.contains("-beid-clock-preflight-fixture") {
      return nil
    }
#endif
    return OperatorDateHeaderSource.origin(
      fromTemplate: bundle.object(forInfoDictionaryKey: "BeidEventCodeLookupURLTemplate") as? String
    )
  }

  var homeStandbyNow: TimeInterval {
    #if DEBUG
    if isHomeStandbyFixture { return homeStandbyFixtureTime }
    #endif
    return ProcessInfo.processInfo.systemUptime
  }

  #if DEBUG && targetEnvironment(simulator)
  @Published var demoControlBluetoothIsOff = false
  #endif

  var homeBluetoothIsOff: Bool {
    #if DEBUG && targetEnvironment(simulator)
    if demoControlBluetoothIsOff { return true }
    #endif
    #if DEBUG
    if ProcessInfo.processInfo.arguments.contains("-beid-ui-test"),
      ProcessInfo.processInfo.arguments.contains("-beid-now-bluetooth-off-fixture") { return true }
    // The demo cannot be joined with Bluetooth off, so this one waits for the Record.
    if ProcessInfo.processInfo.arguments.contains("-beid-ui-test"),
      ProcessInfo.processInfo.arguments.contains("-beid-bluetooth-off-while-recording"),
      case .recording = sensingCoordinator.phase { return true }
    #endif
    return bluetoothMonitor.isPoweredOff
  }

  var homeHasDemoCandidate: Bool {
    #if DEBUG
    if stopOutcomeUITestFixture != nil { return true }
    if isHomeStandbyFixture { return homeStandbyFixtureHasCandidate }
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-ui-test"),
      arguments.contains("-beid-home-frame-04b") || arguments.contains("-beid-home-frame-04c") {
      return false
    }
    #endif
    return sensingCoordinator.homeDemoEventAvailable
  }

  /// Starts only discovery while Now's root is visible and interactive.
  /// An Account JOIN awaiting sheet dismissal still owns its refusal reason.
  /// Joining owns its own in-flight evidence; leaving that phase must not
  /// clear a candidate before the permission completion consumes it.
  func updateHomeStandby(isVisible: Bool, isSceneActive: Bool) {
    let isIdle: Bool
    if case .idle = sensingCoordinator.phase { isIdle = true } else { isIdle = false }
    // A new session ends the hold; the previous session's advertising callback does not.
    if homeDiscoveryHeldAfterStop && !isIdle {
      homeDiscoveryHeldAfterStop = false
    }
    let gateIsOpen = isVisible && isSceneActive && screen == .home
      && selectedHomeTab == .now && !scanPresented && !accountSheetPresented
      && pendingAccountSensingNavigationID == nil
      && !homeEventCodeSheetPresented && !homeBluetoothIsOff && !sensingCoordinator.isAdvertising
      && !homeDiscoveryHeldAfterStop
    let isEnabled = gateIsOpen && isIdle
    if isEnabled && !homeStandbyDiscoveryActive {
      homeStandbyDiscoveryActive = true
      #if DEBUG
      if !isHomeStandbyFixture && stopOutcomeUITestFixture == nil {
        sensingCoordinator.startHomeStandbyDiscovery()
      }
      #else
      sensingCoordinator.startHomeStandbyDiscovery()
      #endif
    } else if !isEnabled {
      let wasActive = homeStandbyDiscoveryActive
      if wasActive { homeStandbyDiscoveryActive = false }
      sensingCoordinator.reconcileHomeStandbyDiscoveryStop(wasActive: wasActive, gateIsOpen: gateIsOpen)
    }
    // Same projection the Now tab renders: a card whose JOIN control is
    // disabled (no registration-verified event) must not stop the timer.
    let nearbyCards = NearbyEventCardListPresentation(
      candidates: sensingCoordinator.nearbyEventCandidates,
      nowEpochSeconds: sensingCoordinator.nearbyDiscoveryNowEpochSeconds
    ).cards
    let hasJoinableCandidates = nearbyCards.contains { $0.joinActionEventCodeHashHex != nil }
      || homeHasDemoCandidate
    homeStandby.update(
      isEnabled: isEnabled,
      hasJoinableCandidates: hasJoinableCandidates,
      now: homeStandbyNow
    )
  }

  /// Ends the stopped state and lets Now search for nearby events again.
  func lookForEvents() {
    homeDiscoveryHeldAfterStop = false
    sealedSnapshot = nil
  }

  func joinNearbyEventFromHome(_ card: NearbyEventCard) {
    guard card.joinActionEventCodeHashHex != nil else { return }
    homeDiscoveryHeldAfterStop = false
    stopOutcome = nil
    sealedSnapshot = nil
    nowEventRegistration = homeRegistration(for: card)
    sensingCoordinator.joinNearbyEvent(card: card, clockPreflight: clockPreflight)
    scanPresented = true
  }

  func homeRegistration(for card: NearbyEventCard) -> HomeEventRegistration? {
    guard let context = ExportedKotlinPackages.org.levarac.parallax.discovery
      .RegistryVerifiedJoinContext.Companion.shared.fromNearbyCandidate(
        candidates: sensingCoordinator.nearbyEventCandidates,
        eventCodeHashHex: card.eventCodeHashHex,
        nowEpochSeconds: Int64(Date().timeIntervalSince1970.rounded(.down))
      ), let name = context.eventName,
      let starts = card.displayValidFromEpochSeconds,
      let ends = card.displayValidUntilEpochSeconds else { return nil }
    return HomeEventRegistration(
      name: name,
      startsAt: Date(timeIntervalSince1970: TimeInterval(starts)),
      endsAt: Date(timeIntervalSince1970: TimeInterval(ends))
    )
  }

  func joinDemoEventFromHome() {
    nowEventRegistration = nil
    startScan()
  }

  #if DEBUG
  var isHomeStandbyFixture: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    return arguments.contains("-beid-ui-test") && arguments.contains("-beid-now-standby-fixture")
  }

  func advanceHomeStandbyFixture(by seconds: TimeInterval) {
    guard isHomeStandbyFixture else { return }
    homeStandbyFixtureTime += seconds
  }

  func setHomeStandbyFixtureCandidate(_ present: Bool) {
    guard isHomeStandbyFixture else { return }
    homeStandbyFixtureHasCandidate = present
  }

  private static var isProofDetailScreenshot: Bool {
    let arguments = ProcessInfo.processInfo.arguments
    guard arguments.contains("-beid-ui-test"),
      let index = arguments.firstIndex(of: "-beid-sensing-shot"),
      arguments.indices.contains(index + 1) else { return false }
    return arguments[index + 1] == "09"
  }

  func showProofDetailScreenshot() {
    proofDetailScreenshotPresentation = ProofDetailPresentation(
      method: "Bluetooth Sensing",
      hasSelfProof: true,
      hasBinding: true,
      deviceCount: 15,
      windowCount: 6,
      sessionCount: 1
    )
    let proof = Proof(
      id: UUID(uuidString: "9C410000-0000-4000-8000-00000000E2A7")!,
      eventName: "ETH Tokyo 2026",
      date: Date(timeIntervalSince1970: 1_800_000_000),
      peersVerified: 0
    )
    proofStore.add(proof)
    selectedProof = proof
  }
  #endif

  func startScan() {
    homeDiscoveryHeldAfterStop = false
    stopOutcome = nil
    selectedHomeTab = .now
    stopConfirmSnapshot = nil
    sealedSnapshot = nil
    #if DEBUG
    proofDetailScreenshotPresentation = nil
    if Self.isProofDetailScreenshot {
      showProofDetailScreenshot()
      return
    }
    #endif
    #if DEBUG
    if let stopOutcomeUITestFixture {
      Task {
        await stopOutcomeUITestFixture.prepare()
        scanPresented = true
      }
      return
    }
    #endif
    scanPresented = true
    #if DEBUG
    if sensingCoordinator.injectSensingScreenshotFixture() {
      // Gated by -beid-ui-test and a known frame code inside the fixture.
      // A tour capture must not race a network clock check or BLE discovery.
      return
    }
    #endif
    Task { await clockPreflight.check() }
#if DEBUG
    if NearbyJoinUITestFixture.isEnabled { return }
    if ProcessInfo.processInfo.arguments.contains("-beid-clock-preflight-fixture") {
      // Stays on the pre-join Scan screen: no discovery, so the Simulator's
      // DemoEvent script cannot move the phase past it.
      return
    }
    if ProcessInfo.processInfo.arguments.contains("-beid-join-refusal-fixture") {
      sensingCoordinator.injectJoinRefusalForUITesting()
      return
    }
    if ProcessInfo.processInfo.arguments.contains("-beid-continuous-sensing-fixture") {
      sensingCoordinator.injectContinuousSensingForUITesting()
      return
    }
#endif
    // Since beid#410, `startSensing()` correctly starts nothing when no event
    // has been selected. Calling it here had therefore turned Collection's
    // "Sense Event" button into a real-device no-op. This entry point means
    // discovery again: Central-only B005 scanning, with no join or recording.
    sensingCoordinator.startNearbyEventDiscovery()
  }

  /// Frame 04c moves the clock notice to Home. Other launch points continue
  /// checking independently because a clock can change after Home appeared.
  func checkClockOnHome() async {
    #if DEBUG
    let arguments = ProcessInfo.processInfo.arguments
    if arguments.contains("-beid-ui-test"),
      arguments.contains("-beid-home-frame-04") || arguments.contains("-beid-home-frame-04b") {
      // Screenshot fixtures 04 and 04b represent the no-warning states;
      // avoid a live network result changing their pixels between runs.
      return
    }
    #endif
    await clockPreflight.check()
  }

  /// Retained for callers that explicitly request the stop flow.
  func finishScan() {
    requestScanClose()
  }

  func resetAndDismissScan() {
    homeDiscoveryHeldAfterStop = true
    stoppedSessionRecordID = nil
    stopConfirmSnapshot = nil
    sealedSnapshot = nil
    cancelPendingJoinAttempt()
    scanPresented = false
    sensingCoordinator.stopNearbyEventDiscovery()
    sensingCoordinator.stopSensing()
  }

  /// Only STOP SENSING ends participation. The Bluetooth-off screen is also
  /// reached from the Now tab while an event session is active, so opening
  /// Settings from there must not reset (finalize) that session.
  var shouldResetSensingBeforeOpeningBluetoothSettings: Bool {
    Self.shouldResetSensing(
      beforeOpeningBluetoothSettingsIn: sensingCoordinator.phase,
      joinedEventCode: sensingCoordinator.joinedEventCode
    )
  }

  static func shouldResetSensing(
    beforeOpeningBluetoothSettingsIn phase: ScanPhase,
    joinedEventCode: String?
  ) -> Bool {
    switch phase {
    case .idle: return true
    case .sensing: return joinedEventCode == nil
    case .eventFound, .recording, .signalLost: return false
    }
  }

  private func endRegisteredSession() {
    stopConfirmSnapshot = nil
    selectedHomeTab = .now
    switch sensingCoordinator.phase {
    case .idle, .sensing:
      resetAndDismissScan()
      periodEndedWithoutRecord = true
    case .eventFound(let event), .recording(let event, _), .signalLost(let event, _):
      scanPresented = true
      finalizeStop(
        askedSessionID: event.sessionID, askedProofID: sensingCoordinator.currentProofID,
        periodEnded: true
      )
    }
  }

  /// Returning with Back never calls this method. Only an explicit stop
  /// requests confirmation for the current participation.
  func requestScanClose() {
    guard sensingCoordinator.prepareForManualStop() else { return }
    guard sealedSnapshot == nil,
      stopConfirmSnapshot == nil, stopOutcome == nil else { return }
    sensingCoordinator.recordDiagnostic(.lifecycle(.stopRequested))
    let proofID = sensingCoordinator.currentProofID
    let request = BeidSharedKit.sensing.stopRequest(
      currentPhase: sensingCoordinator.currentPhaseKind, currentRecordId: proofID?.uuidString
    )
    if request == .STOP_NOW {
      // With no detection at the tap, Stop is final. Radio shutdown must not create an unseen Record.
      resetAndDismissScan()
      return
    }
    guard let event = sensingCoordinator.currentEventSession else { return }
    stopConfirmSnapshot = SensingStopConfirmSnapshot(
      proofID: proofID, event: event, hasRecord: request == .ASK_WITH_RECORD
    )
    selectedHomeTab = .now
    scanPresented = true
  }

  func requestHomeStopSensing() {
    requestScanClose()
  }

  func keepSensing() {
    stopConfirmSnapshot = nil
  }

  /// Consume the confirmation before performing effects so repeated taps
  /// cannot finalize twice. A different session cannot use an old request.
  func confirmStopSensing() {
    guard let snapshot = stopConfirmSnapshot else { return }
    stopConfirmSnapshot = nil
    guard sensingCoordinator.prepareForManualStop() else { return }
    finalizeStop(askedSessionID: snapshot.event.sessionID, askedProofID: snapshot.proofID, periodEnded: false)
  }

  private func finalizeStop(askedSessionID: UUID, askedProofID: UUID?, periodEnded: Bool) {
    let event = sensingCoordinator.currentEventSession
    guard BeidSharedKit.sensing.stopStillApplies(
      askedEventId: askedSessionID.uuidString,
      askedRecordId: askedProofID?.uuidString,
      currentPhase: sensingCoordinator.currentPhaseKind,
      currentEventId: event?.sessionID.uuidString,
      currentRecordId: sensingCoordinator.currentProofID?.uuidString
    ), let event else {
      if event == nil {
        homeDiscoveryHeldAfterStop = true
        stoppedSessionRecordID = nil
        scanPresented = false
      }
      return
    }
    if !periodEnded, !sensingCoordinator.stopRadioForConfirmedStop() { return }
    let proofID = sensingCoordinator.currentProofID
    if !periodEnded { sensingCoordinator.recordDiagnostic(.lifecycle(.stopConfirmed)) }
    let aggregate = sensingCoordinator.sessionAggregate
    let detectedDeviceCount = sensingCoordinator.devicesVerified
    let span = sensingCoordinator.detectionSpan
    let firstSightingAt = span.map { Date(timeIntervalSince1970: $0.first) }
    let sealedAt = span.map { Date(timeIntervalSince1970: $0.last) }
    let isDemo = sensingCoordinator.demoWindowBarsIndex != nil
    let demoBarsFirstSightingAt = sensingCoordinator.demoBarsFirstSightingAt
    homeDiscoveryHeldAfterStop = true
    cancelPendingJoinAttempt()
    sensingCoordinator.stopNearbyEventDiscovery()
    let stopResult = sensingCoordinator.stopSensingWithResult()
    let storedRecordID = proofID.flatMap { proofStore.proof(withId: $0)?.id }
    stoppedSessionRecordID = storedRecordID
    let presentation = Self.stopPresentation(
      attemptedRecordID: proofID,
      signedRecordID: stopResult.selfProof?.proofId,
      storedRecordID: storedRecordID,
      hasExplainingAlert: stopResult.hasExplainingAlert
    )
    if presentation == .noRecordSaved {
      stopOutcome = SensingStopOutcome(sessionID: event.sessionID)
      return
    }
    guard presentation == .sealed, let proofID else {
      if stopResult.hasExplainingAlert, scanPresented {
        // The desired route changes before the native destination leaves.
        // Keep this STOP's existing explanation off the root until it does.
        stopAlertHandoffRouteID = scanRouteID
      }
      scanPresented = false
      return
    }
    sealedSnapshot = SensingSealedSnapshot(
      recordID: proofID,
      event: event,
      aggregate: aggregate,
      detectedDeviceCount: detectedDeviceCount,
      firstSightingAt: firstSightingAt,
      sealedAt: sealedAt,
      isDemo: isDemo,
      demoBarsFirstSightingAt: demoBarsFirstSightingAt,
      periodEnded: periodEnded,
      firstRingsPicture: stopResult.firstRingsPicture
    )
  }

  enum StopPresentation: Equatable { case sealed, noRecordSaved, dismiss }

  /// Called only after this confirmation's session/record ownership guards
  /// and the existing finalization attempt. Signing output is not evidence
  /// that a Record was durably saved; a nil signature is not evidence of loss.
  static func stopPresentation(
    attemptedRecordID: UUID?, signedRecordID: UUID?, storedRecordID: UUID?, hasExplainingAlert: Bool
  ) -> StopPresentation {
    let outcome = BeidSharedKit.sensing.stopOutcome(
      attemptedRecordId: attemptedRecordID?.uuidString,
      signedRecordId: signedRecordID?.uuidString,
      storedRecordId: storedRecordID?.uuidString,
      hasExplainingAlert: hasExplainingAlert
    )
    if outcome == .SEALED { return .sealed }
    if outcome == .NO_RECORD_SAVED { return .noRecordSaved }
    return .dismiss
  }

  func dismissStopOutcome() {
    guard stopOutcome != nil else { return }
    stopOutcome = nil
    scanPresented = false
    selectedHomeTab = .now
  }

  /// Close the sealed screen without saving or signing the record again.
  func doneWithSealedRecord() {
    guard scanPresented, let recordID = sealedSnapshot?.recordID else { return }
    if !proofStore.hasPersistedProof(withId: recordID) {
      sealedSnapshot = nil
      stoppedSessionRecordID = nil
    }
    scanPresented = false
    selectedHomeTab = .now
  }

  // MARK: - Item detail

  func openProof(_ proof: Proof) {
    #if DEBUG
    proofDetailScreenshotPresentation = nil
    #endif
    selectedProof = proof
  }
}
