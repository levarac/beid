// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import SwiftUI

struct RootView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.horizontalSizeClass) private var horizontalSizeClass

  /// Beside iPad's tab bar, Now's first layout inside this animation puts the
  /// Account button on a row of its own, and it stays there until the next
  /// visit to another screen (beid#1155). In regular width Home appears at once.
  private var screenAnimation: Animation? {
    if reduceMotion || (coordinator.screen == .home && horizontalSizeClass == .regular) { return nil }
    return DS.Motion.screenTransition
  }

  var body: some View {
    Group {
      switch coordinator.screen {
      case .welcome:
        WelcomeView()
      case .eventCodeEntry:
        EventCodeEntryView()
      case .bluetoothPermission:
        BluetoothPermissionView()
      case .bluetoothDenied:
        BluetoothDeniedView()
      case .bluetoothOff:
        BluetoothOffView()
      case .home:
        CollectionHomeView()
      }
    }
    // Home's visible tab/destination owns its state-colored backing instead.
    .beidScreenBackground(DS.Color.surfaceCanvas, updatesBacking: coordinator.screen != .home)
    // SwiftUI presents only the outermost `.alert` modifier on a view, so the
    // three alert presenters cannot be stacked on this one: the two owner-key
    // alerts below would never appear. Each gets its own host view.
    .background {
      EmptyView().modifier(OwnerKeyRestorationNoticePresenter(
        sensingCoordinator: coordinator.sensingCoordinator
      ))
    }
    .background {
      EmptyView().modifier(OwnerKeyFailurePresenter(sensingCoordinator: coordinator.sensingCoordinator))
    }
    .background {
      EmptyView().modifier(EventSigningKeyFailurePresenter(
        sensingCoordinator: coordinator.sensingCoordinator,
        isActive: coordinator.canPresentRootEventSigningKeyFailure
      ))
    }
    .modifier(FirstUploadNoticePresenter(
      coordinator: coordinator, sensingCoordinator: coordinator.sensingCoordinator
    ))
    .tint(DS.Color.actionPrimary)
    .animation(screenAnimation, value: coordinator.screen)
    #if DEBUG
    .background {
      if ProcessInfo.processInfo.arguments.contains("-beid-ui-test") {
        AdaptiveLayoutUITestHost(sensing: coordinator.sensingCoordinator)
          .allowsHitTesting(false)
      }
    }
    #endif
  }
}

private struct FirstUploadNoticePresenter: ViewModifier {
  @ObservedObject var coordinator: AppCoordinator
  @ObservedObject var sensingCoordinator: SensingCoordinator
  @Environment(\.scenePhase) private var scenePhase

  private var canPresent: Bool {
    scenePhase == .active && coordinator.canPresentRootEventSigningKeyFailure &&
      !coordinator.accountSheetPresented && !coordinator.homeEventCodeSheetPresented &&
      !coordinator.welcomeAboutSensingPresented &&
      !coordinator.accountSheetUntilDismissed && !coordinator.homeEventCodeSheetUntilDismissed &&
      !coordinator.welcomeAboutSensingUntilDismissed &&
      sensingCoordinator.ownerKeyRestorationNotice == nil &&
      sensingCoordinator.ownerKeyOperationFailure == nil && sensingCoordinator.eventSigningKeyFailure == nil
  }

  func body(content: Content) -> some View {
    content.sheet(isPresented: Binding(
      get: { canPresent && !sensingCoordinator.windowSaveFailed && sensingCoordinator.firstUploadNoticeRequested },
      set: { if !$0 && canPresent { sensingCoordinator.dismissFirstUploadNotice() } }
    )) {
      FirstUploadNoticeView(joining: false) { allow in
        if allow { sensingCoordinator.continueAfterFirstUploadNotice() }
        else { sensingCoordinator.dismissFirstUploadNotice() }
      }
    }
  }
}

/// Each Join surface presents from its own sheet or navigation stack.
/// Resume only after dismissal so the next screen cannot replace the prompt.
@MainActor
final class JoinObservationChoice: ObservableObject {
  @Published var presented = false
  private var pending: (() -> Void)?
  private var allow = false

  func ask(_ sensing: SensingCoordinator, then join: @escaping () -> Void) {
    guard pending == nil else { return }
    guard !sensing.hasReportSendingPermission else { return join() }
    pending = join
    allow = false
    presented = true
  }

  func choose(_ accepted: Bool) {
    guard presented else { return }
    allow = accepted
    presented = false
  }

  func finish(_ sensing: SensingCoordinator) {
    guard let join = pending else { return }
    pending = nil
    sensing.resolveSendingChoiceAtJoin(allow: allow)
    join()
  }
}

extension View {
  func observationChoice(_ choice: JoinObservationChoice, sensing: SensingCoordinator) -> some View {
    sheet(isPresented: Binding(get: { choice.presented }, set: { choice.presented = $0 }),
          onDismiss: { choice.finish(sensing) }) {
      FirstUploadNoticeView(joining: true, decide: choice.choose)
    }
  }
}

struct FirstUploadNoticeView: View {
  @Environment(\.dynamicTypeSize) private var size
  @Environment(\.diagnosticsController) private var diagnostics
  let joining: Bool
  let decide: (Bool) -> Void

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: DS.Space.m) {
          VStack(spacing: DS.Space.s) {
            Image(systemName: "iphone.radiowaves.left.and.right")
              .font(DS.Font.sendingSymbol)
              .foregroundStyle(DS.Color.textSecondary)
              .accessibilityHidden(true)
            Text("Send observations?")
              .font(size.isAccessibilitySize ? DS.Font.accessibleSendingTitle : DS.Font.sendingTitle)
              .fixedSize(horizontal: false, vertical: true)
              .accessibilityAddTraits(.isHeader)
            if joining { Text("You can join either way.") }
          }
          .multilineTextAlignment(.center)
          .frame(maxWidth: .infinity)
          Text("With your permission, beid sends saved and future Bluetooth observations to each event’s operator so others can check which devices detected each other. This applies to all events on this device.")
          Text("Observations you send are public. Once published, anyone can download them and see device counts and connections, even at small events. They record what devices observed, not that a person attended.")
          Text("Sent observations stay available: deleting a Record or the app doesn’t remove them, and Levarac doesn’t delete them on a schedule.")
          ViewThatFits(in: .horizontal) {
            HStack(spacing: DS.Space.l) { links }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading) { links }
          }
          Text("“Not now” keeps observations on this device. beid will ask again later. Observations sent after an event ends may not be accepted.")
          if size.isAccessibilitySize { actions }
        }
        .frame(maxWidth: 600, alignment: .leading)
        .padding()
      }
      .accessibilityIdentifier("firstUpload.notice")
      .safeAreaInset(edge: .bottom, spacing: 0) {
        if !size.isAccessibilitySize {
          actions
            .frame(maxWidth: 600)
            .padding(.horizontal)
            .padding(.vertical, DS.Space.s)
            .background(DS.Color.surfaceCanvas)
        }
      }
      .navigationBarTitleDisplayMode(.inline)
    }
  }

  @ViewBuilder private var links: some View {
    NavigationLink {
      FirstUploadDetails()
    } label: {
      Text("Learn more").frame(minHeight: 44)
    }
    .accessibilityIdentifier("firstUpload.details")
    Link(destination: URL(string: "https://levarac.org/privacy")!) {
      BeidTextControlLabel("Privacy Policy", glyph: .trailing("→", announcing: "Privacy Policy"))
    }
    .accessibilityIdentifier("firstUpload.privacyPolicy")
  }

  private var actions: some View {
    VStack(spacing: DS.Space.s) {
      Button { decide(true) } label: {
        Text("Allow sending").frame(maxWidth: .infinity, minHeight: 44)
      }
      .buttonStyle(.borderedProminent)
      .accessibilityIdentifier("firstUpload.continue")
      Button { decide(false) } label: {
        Text("Not now").frame(maxWidth: .infinity, minHeight: 44)
      }
      .buttonStyle(.bordered)
      .accessibilityIdentifier("firstUpload.close")
      if joining, let diagnostics {
        DiagnosticsDisclosureLink(diagnostics: diagnostics)
      }
    }
  }
}

private struct FirstUploadDetails: View {
  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: DS.Space.m) {
        Text("Publication can be delayed. The operator keeps sent observations. The raw, signed observations become downloadable once published through the operator's public verification API. Without a timely entry on the public ledger, you may still be able to download the observations, but the service cannot verify them or show verified totals. Anyone can use the pseudonymous device IDs to reconstruct which devices detected each other within an event.")
        Text("Device counts and observed relationships are public even at small events. These records show what nearby devices observed about one another. They do not establish that a person attended.")
        Text("Records stay on your device until you delete the local data or delete the app. Backups may retain a copy, depending on your settings.")
        Text("Deleting a Record on your device or deleting the app does not delete observations you already sent. For events that use the Levarac observation operator, there is currently no automatic deletion period. Other operators set their own retention and may also keep observations indefinitely. We cannot guarantee removal of sent records, third-party copies, or records on public chains.")
        Text("For access or deletion requests, contact hi@levarac.org.")
        Text("This permission applies across events. beid can send each event's observations to its operator without asking again on this device. To stop new uploads, turn off Send observations in Account. An upload already in progress may still arrive.")
      }
      .frame(maxWidth: 600, alignment: .leading)
      .padding()
    }
    .accessibilityIdentifier("firstUpload.details.content")
    .navigationTitle("Sending observations")
    .navigationBarTitleDisplayMode(.inline)
  }
}


private struct OwnerKeyFailurePresenter: ViewModifier {
  @ObservedObject var sensingCoordinator: SensingCoordinator

  func body(content: Content) -> some View {
    content.alert(item: failureBinding) { failure in
      Alert(
        title: Text(verbatim: failure.title),
        message: Text(verbatim: failure.message),
        primaryButton: .default(Text(String(localized: "ownerKeyFailure.retry", defaultValue: "Try again"))) {
          sensingCoordinator.retryOwnerKeyOperation()
        },
        secondaryButton: .cancel(Text(String(localized: "ownerKeyFailure.dismiss", defaultValue: "Close")))
      )
    }
  }

  private var failureBinding: Binding<OwnerKeyOperationFailure?> {
    Binding(get: { sensingCoordinator.ownerKeyOperationFailure }, set: { _ in })
  }
}

/// Observes `SensingCoordinator` directly because `AppCoordinator` owns it as
/// a plain property and does not republish nested changes. Keeping the alert
/// at the root lets a startup notice appear on whichever onboarding or home
/// screen is current without changing any route.
private struct OwnerKeyRestorationNoticePresenter: ViewModifier {
  @ObservedObject var sensingCoordinator: SensingCoordinator

  func body(content: Content) -> some View {
    content.alert(item: noticeBinding) { notice in
      Alert(
        title: Text(verbatim: notice.title),
        message: Text(verbatim: notice.message),
        dismissButton: .default(Text(closeWarningTitle))
      )
    }
  }

  private var noticeBinding: Binding<OwnerKeyRestorationNotice?> {
    Binding(
      get: { sensingCoordinator.ownerKeyRestorationNotice },
      set: { notice in
        if notice == nil {
          sensingCoordinator.acknowledgeOwnerKeyRestorationNotice()
        }
      }
    )
  }

  private var closeWarningTitle: String {
    String(
      localized: "ownerKeyRestoration.dismiss",
      defaultValue: "Close warning",
      comment: "Button that closes an owner-key restoration warning after the user has read it."
    )
  }
}

private struct PresentedEventSigningKeyFailure: Identifiable {
  let failure: EventSigningKeyFailure
  let eventCode: String?
  var id: String { eventCode.map { "\(failure.id):\($0)" } ?? failure.id }
}

struct EventSigningKeyFailurePresenter: ViewModifier {
  @ObservedObject var sensingCoordinator: SensingCoordinator
  let isActive: Bool

  private var presentedFailure: PresentedEventSigningKeyFailure? {
    sensingCoordinator.eventSigningKeyFailure.map {
      PresentedEventSigningKeyFailure(failure: $0, eventCode: sensingCoordinator.eventSigningKeyNoticeEventCode)
    }
  }

  func body(content: Content) -> some View {
    let presented = presentedFailure
    return content.alert(item: Binding(
      get: { isActive ? presented : nil },
      set: {
        if isActive, $0 == nil, presented?.id == presentedFailure?.id {
          sensingCoordinator.dismissEventSigningKeyFailure()
        }
      }
    )) { notice in
      let failure = notice.failure
      return Alert(
        title: Text(verbatim: failure.title),
        message: Text(verbatim: failure.message),
        dismissButton: .default(Text(String(localized: "eventSigningKeyFailure.dismiss", defaultValue: "Close")))
      )
    }
    .alert("Not saved", isPresented: Binding(
      get: { isActive && presented == nil && sensingCoordinator.windowSaveFailed },
      set: { if isActive && !$0 { sensingCoordinator.windowSaveFailed = false } }
    )) {
      Button("Try again") { sensingCoordinator.retryWindowSaves() }
      Button("Close", role: .cancel) {}
    }
  }
}
