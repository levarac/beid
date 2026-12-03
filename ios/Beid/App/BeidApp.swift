// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit
#if DEBUG && targetEnvironment(simulator)
import Darwin
#endif

@main
struct BeidApp: App {
  @StateObject private var coordinator: AppCoordinator
  #if DEBUG && targetEnvironment(simulator)
  private let firstUploadFixture: FirstUploadNoticeUITestFixture?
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
      .onOpenURL { url in
        MetaMaskConnector.shared.handle(url: url)
      }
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
