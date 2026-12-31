// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import BeidSharedKit
import Darwin
import SwiftUI
import UIKit

@main
struct BeidApp: App {
  @StateObject private var coordinator: AppCoordinator
  @StateObject private var diagnostics = DiagnosticsController.live()
  @Environment(\.scenePhase) private var scenePhase
  #if DEBUG && targetEnvironment(simulator)
  private let firstUploadFixture: FirstUploadNoticeUITestFixture?
  @State private var demoControl: SensingDemoControlServer?
  #endif

  init() {
    #if DEBUG && targetEnvironment(simulator)
    if UITestStandardStreams.shouldRedirect(arguments: ProcessInfo.processInfo.arguments) {
      UITestStandardStreams.redirectToNull()
    }
    let fixture = FirstUploadNoticeUITestFixture.fromLaunchEnvironment()
    firstUploadFixture = fixture
    _coordinator = StateObject(wrappedValue: fixture?.coordinator ?? AppCoordinator())
    #else
    _coordinator = StateObject(wrappedValue: AppCoordinator())
    #endif
    DeviceSecretKeychainStore.removeLegacyUserDefaultsCopy(from: .standard)
    let appearance = UINavigationBarAppearance()
    appearance.configureWithOpaqueBackground()
    appearance.backgroundColor = UIColor(DS.Color.surfaceCanvas)
    // UIKit draws the navigation bar's shadow at its bottom edge.
    appearance.shadowColor = UIColor(DS.Color.strokeHairline)

    let navigationBar = UINavigationBar.appearance()
    navigationBar.standardAppearance = appearance
    navigationBar.scrollEdgeAppearance = appearance
    navigationBar.compactAppearance = appearance
    navigationBar.compactScrollEdgeAppearance = appearance
  }

  var body: some Scene {
    WindowGroup {
      #if DEBUG && targetEnvironment(simulator)
      if let firstUploadFixture {
        FirstUploadNoticeUITestRoot(fixture: firstUploadFixture)
          .environment(\.diagnosticsController, diagnostics)
      } else {
        appRoot
      }
      #else
      appRoot
      #endif
    }
  }

  private var appRoot: some View {
    RootView()
      .environmentObject(coordinator)
      .environment(\.diagnosticsController, diagnostics)
      .onAppear {
        coordinator.sensingCoordinator.diagnostics = diagnostics
        coordinator.clockPreflight.diagnostics = diagnostics
        diagnostics.refreshClock = { [weak clock = coordinator.clockPreflight] in
          await clock?.check(force: true)
        }
        #if DEBUG && targetEnvironment(simulator)
        if demoControl == nil, let port = SensingDemoControl.port() {
          demoControl = SensingDemoControlServer(port: port, control: SensingDemoControl(coordinator: coordinator))
        }
        #endif
      }
      .onChange(of: scenePhase, initial: true) { _, phase in
        if phase == .active {
          coordinator.sensingCoordinator.reconcileRecordingPeriod()
        }
        Self.updateDiagnosticsForeground(diagnostics, coordinator: coordinator, phase: phase)
      }
      .onChange(of: coordinator.canTurnOffDiagnostics) {
        if scenePhase == .active {
          Self.updateDiagnosticsForeground(diagnostics, coordinator: coordinator, phase: scenePhase)
        }
      }
      .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
        coordinator.sensingCoordinator.reconcileRecordingPeriod()
      }
      .onOpenURL { url in
        MetaMaskConnector.shared.handle(url: url)
      }
  }

  static func updateDiagnosticsForeground(
    _ diagnostics: DiagnosticsController, coordinator: AppCoordinator, phase: ScenePhase
  ) {
    if phase == .active { diagnostics.setForeground(coordinator.canTurnOffDiagnostics) }
    if phase == .background { diagnostics.setForeground(false) }
  }
}

#if DEBUG && targetEnvironment(simulator)
enum UITestStandardStreams {
  static func shouldRedirect(arguments: [String]) -> Bool {
    arguments.contains("-beid-ui-test-quiet-streams")
  }

  static func redirectToNull() {
    let descriptor = Darwin.open("/dev/null", O_WRONLY | O_CLOEXEC)
    guard descriptor >= 0 else { return }
    defer {
      if descriptor != STDOUT_FILENO && descriptor != STDERR_FILENO {
        _ = Darwin.close(descriptor)
      }
    }
    _ = Darwin.dup2(descriptor, STDOUT_FILENO)
    _ = Darwin.dup2(descriptor, STDERR_FILENO)
  }
}
#endif

private extension DiagnosticsController {
  static func live() -> DiagnosticsController {
    let bundle = Bundle.main
    let base = URL.applicationSupportDirectory
    let isolated = ProcessInfo.processInfo.arguments.contains("-beid-ui-test")
    let directory = (isolated ? FileManager.default.temporaryDirectory : base)
      .appendingPathComponent("SensingDiagnostics-v1", isDirectory: true)
    let build = bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String
    let source = bundle.object(forInfoDictionaryKey: "BeidDiagnosticsSourceSHA") as? String
    let validSource = source.flatMap {
      $0.utf8.count == 40 && $0.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
        ? $0 : nil
    }
    var machine = utsname()
    let model = uname(&machine) == 0
      ? withUnsafeBytes(of: &machine.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
      : "unknown"
    let metadata = DiagnosticsMetadata(
      model: String(model.prefix(64)), osVersion: String(UIDevice.current.systemVersion.prefix(32)),
      appBuild: String((build ?? "unknown").prefix(64)),
      sourceSHA: validSource
    )
    let queue = DiagnosticsQueue(directory: directory, metadata: metadata)
    #if DEBUG && targetEnvironment(simulator)
    if isolated && ProcessInfo.processInfo.arguments.contains("-beid-diagnostics-receiver-fixture") {
      let testQueue = DiagnosticsQueue(
        directory: directory.appendingPathComponent(UUID().uuidString), metadata: metadata
      )
      return DiagnosticsController(queue: testQueue, enroll: { nil }, upload: { _ in 204 })
    }
    #endif
    let available = bundle.object(forInfoDictionaryKey: "BeidDiagnosticsAvailable") as? String == "YES"
    let transport = (isolated || !available) ? nil : DiagnosticsTransport(
      origin: bundle.object(forInfoDictionaryKey: "BeidDiagnosticsOrigin") as? String,
      writeToken: bundle.object(forInfoDictionaryKey: "BeidDiagnosticsWriteToken") as? String
    )
    guard let transport else { return DiagnosticsController(queue: queue, upload: nil) }
    return DiagnosticsController(queue: queue, enroll: {
      let before = DiagnosticsTimestamp.now()
      guard let (window, header) = try await transport.enroll() else { return nil }
      let after = DiagnosticsTimestamp.now()
      guard let sample = BeidSharedKit.clock.clockOffsetSampleFromHttpDate(
        requestWallMillis: before.wall, requestMonotonicMillis: before.monotonic,
        responseMonotonicMillis: after.monotonic, dateHeader: header
      ) else { throw URLError(.badServerResponse) }
      let width = sample.highMillis - sample.lowMillis
      return DiagnosticsEnrollment(
        trial: window.trial, started: window.started, ended: window.ended, uploadUntil: window.uploadUntil,
        sample: DiagnosticsClockCorrection(
          sampledAt: .init(wall: sample.wallAtMillis, monotonic: sample.monotonicAtMillis),
          offset: -(sample.lowMillis + width / 2), uncertainty: (width + 1) / 2
        )
      )
    }, upload: { body in try await transport.upload(body) })
  }
}
