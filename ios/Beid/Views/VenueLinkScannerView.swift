// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import AVFoundation
import SwiftUI
import UIKit
import VisionKit

/// Reads a venue handoff link from a QR code with the platform camera (beid#597).
///
/// `DataScannerViewController` rather than a third-party scanner: the venue link
/// carrier is defined by `protocol/spec/v0.1/venue-bundle.md` as an ordinary QR
/// code, so nothing here needs a decoder the system does not already have.
///
/// Availability is checked, never assumed. `isSupported` is false on a device
/// without the Neural Engine and on the Simulator, and `isAvailable` is false when
/// camera access has been refused. The paste field is therefore the path that always
/// works, and this is an accelerator for it — a venue operator who cannot scan must
/// never be stuck.
///
/// The scanner does not decide whether a payload is a venue link. It hands back the
/// string; the view model asks `shared/` what it is. Deciding here would be a second
/// opinion about a link's validity, on one platform.
@MainActor
enum VenueLinkScanner {
  /// Whether this device can scan at all. Hardware only, and nothing an operator
  /// does changes it.
  ///
  /// `DataScannerViewController.isAvailable` is deliberately NOT part of this.
  /// Apple defines it as "whether a person grants your app access to the camera
  /// and doesn't have any restrictions to using the camera" — it is false before
  /// anyone has been asked. Gating the button on it makes a fresh install a dead
  /// end: the button is hidden until access is granted, and access is only ever
  /// requested by starting the camera, which requires the button. That is the
  /// venue device's first run, on the one device class the Simulator cannot
  /// stand in for, so it would have been found at the venue.
  ///
  /// Permission is therefore asked for explicitly, by `authorize()`, rather than
  /// inferred from a property that answers a different question.
  static var isSupported: Bool { DataScannerViewController.isSupported }

  enum Authorization {
    case granted
    /// Asked and refused, or refused by a restriction such as Screen Time.
    /// Fixable, so the screen offers Settings.
    case denied
    /// Camera access is granted and the scanner is still unavailable. Left
    /// separate because it is not something Settings' camera switch fixes.
    case unavailableAnyway
  }

  /// Asks for camera access if nobody has been asked yet, then reports whether
  /// scanning can actually begin.
  ///
  /// `requestAccess` returns immediately with the stored answer when the status
  /// is already settled, so this is safe to call on every tap.
  static func authorize() async -> Authorization {
    switch AVCaptureDevice.authorizationStatus(for: .video) {
    case .authorized:
      break
    case .notDetermined:
      guard await AVCaptureDevice.requestAccess(for: .video) else { return .denied }
    case .denied, .restricted:
      return .denied
    @unknown default:
      return .denied
    }
    // Access is granted; anything still blocking is a restriction of its own.
    return DataScannerViewController.isAvailable ? .granted : .unavailableAnyway
  }
}

/// Flat 2b screen 14d. Only the camera surface is swapped for an inert Debug
/// tour fixture; the production branch always hosts DataScannerViewController.
struct VenueScannerScreen: View {
  let isFixture: Bool
  let onCancel: () -> Void
  let onScan: (String) -> Void
  let onStartFailure: (String) -> Void

  var body: some View {
    NavigationStack {
      VStack(spacing: 0) {
        ZStack {
          if isFixture {
            DS.Color.strokeHairlineOnInk
          } else {
            VenueLinkScannerView(onScan: onScan, onStartFailure: onStartFailure)
          }
          RoundedRectangle(cornerRadius: DS.Radius.nowCard)
            .strokeBorder(DS.Color.actionInverse, lineWidth: DS.Size.venueScannerGuideStroke)
            .frame(width: DS.Size.venueScannerGuide, height: DS.Size.venueScannerGuide)
            .accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)

        Text("Point at the organizer's QR code")
          .beidTextStyle(DS.Font.Library.labelMono10)
          .foregroundStyle(DS.Color.textSecondaryOnInk)
          .accessibilityIdentifier("venue.scanner.caption")
          .frame(maxWidth: .infinity, minHeight: DS.Size.primaryButtonMinHeight * 2)
      }
      .foregroundStyle(DS.Color.actionInverse)
      .background(DS.Color.textPrimary)
      // The title uses the iOS system font like every navigation title (#856).
      .navigationTitle("Scan QR code")
      .navigationBarTitleDisplayMode(.inline)
      .toolbarBackground(DS.Color.textPrimary, for: .navigationBar)
      .toolbarBackground(.visible, for: .navigationBar)
      .toolbarColorScheme(.dark, for: .navigationBar)
      .toolbar {
        ToolbarItem(placement: .topBarTrailing) {
          // The OS's own close item (DESIGN.md §12).
          Button(role: .close, action: onCancel)
            .accessibilityLabel("Cancel scan")
            .accessibilityIdentifier("Cancel scan")
        }
      }
    }
  }
}

struct VenueLinkScannerView: UIViewControllerRepresentable {
  /// Called with the first recognised payload. The view dismisses itself first so
  /// a second frame cannot deliver a different link into a screen already acting on
  /// the first one.
  let onScan: (String) -> Void
  /// Return to paste if scanning fails at startup or becomes unavailable later.
  let onStartFailure: (String) -> Void

  func makeCoordinator() -> Coordinator {
    Coordinator(onScan: onScan, onStartFailure: onStartFailure)
  }

  func makeUIViewController(context: Context) -> VenueLinkScannerHost {
    VenueLinkScannerHost(delegate: context.coordinator, onStartFailure: context.coordinator.fail)
  }

  func updateUIViewController(_ host: VenueLinkScannerHost, context: Context) {}

  static func dismantleUIViewController(_ host: VenueLinkScannerHost, coordinator: Coordinator) {
    host.scanner.stopScanning()
  }

  /// Hosts the scanner and starts it from `viewDidAppear`.
  ///
  /// `startScanning()` throws if the controller is not yet in a window, and a
  /// representable's `updateUIViewController` can run before it is. Swallowing
  /// that error there leaves a camera that simply never starts — at a venue, on a
  /// device where the Simulator cannot reproduce it, because scanning is
  /// unavailable there at all. `DataScannerViewController` is not `open`, so this
  /// is a container rather than a subclass.
  @MainActor
  final class VenueLinkScannerHost: UIViewController {
    let scanner: DataScannerViewController
    private let onStartFailure: (String) -> Void

    init(delegate: DataScannerViewControllerDelegate, onStartFailure: @escaping (String) -> Void) {
      self.onStartFailure = onStartFailure
      scanner = DataScannerViewController(
        recognizedDataTypes: [.barcode(symbologies: [.qr])],
        qualityLevel: .balanced,
        recognizesMultipleItems: false,
        isHighFrameRateTrackingEnabled: false,
        isHighlightingEnabled: true
      )
      super.init(nibName: nil, bundle: nil)
      scanner.delegate = delegate
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not available from a storyboard") }

    override func viewDidLoad() {
      super.viewDidLoad()
      addChild(scanner)
      scanner.view.frame = view.bounds
      scanner.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
      view.addSubview(scanner.view)
      scanner.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
      super.viewDidAppear(animated)
      guard !scanner.isScanning else { return }
      do {
        try scanner.startScanning()
      } catch {
        // Reported, not swallowed. The camera never appears either way; the
        // difference is whether the operator is told to fall back to pasting or
        // left looking at a black sheet deciding the device is broken.
        onStartFailure(String(describing: error))
      }
    }
  }

  @MainActor
  final class Coordinator: NSObject, DataScannerViewControllerDelegate {
    private let onScan: (String) -> Void
    private let onStartFailure: (String) -> Void
    /// One outcome per presentation. Without this the delegate fires again while
    /// the sheet is still dismissing, and the second link supersedes the first
    /// request the operator already saw start.
    private var hasDelivered = false

    init(onScan: @escaping (String) -> Void, onStartFailure: @escaping (String) -> Void) {
      self.onScan = onScan
      self.onStartFailure = onStartFailure
    }

    func fail(_ description: String) {
      guard !hasDelivered else { return }
      hasDelivered = true
      onStartFailure(description)
    }

    func dataScanner(
      _ scanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable
    ) {
      fail(String(describing: error))
    }

    func dataScanner(_ scanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
      deliver(from: addedItems, scanner: scanner)
    }

    func dataScanner(_ scanner: DataScannerViewController, didTapOn item: RecognizedItem) {
      deliver(from: [item], scanner: scanner)
    }

    private func deliver(from items: [RecognizedItem], scanner: DataScannerViewController) {
      guard !hasDelivered else { return }
      for item in items {
        guard case .barcode(let barcode) = item, let payload = barcode.payloadStringValue else { continue }
        hasDelivered = true
        scanner.stopScanning()
        onScan(payload)
        return
      }
    }
  }
}
