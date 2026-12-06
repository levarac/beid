// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

// Merge queue validation fixture: R1-H1.

import SwiftUI

/// Explains how to turn Bluetooth back on before checking its state again.
struct BluetoothOffView: View {
  @EnvironmentObject private var coordinator: AppCoordinator
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    BluetoothOnboardingLayout(
      actionTitle: "Check again",
      actionIdentifier: "bluetooth.off.check-again",
      action: { coordinator.evaluateBluetoothState() }
    ) {
      VStack(spacing: DS.Space.l) {
        BluetoothNearbyIllustration(isOff: true)

        VStack(spacing: DS.Space.s + DS.Space.xs) {
          Text("Bluetooth is off")
            .beidTextStyle(DS.Font.Library.title19)
            .accessibilityAddTraits(.isHeader)
          Text("beid can’t find nearby events or record observations while Bluetooth is off.")
            .beidTextStyle(DS.Font.Library.body15)
            .multilineTextAlignment(dynamicTypeSize.isAccessibilitySize ? .leading : .center)
            .frame(maxWidth: .infinity, alignment: dynamicTypeSize.isAccessibilitySize ? .leading : .center)
        }
        .foregroundStyle(DS.Color.textPrimary)
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)

        Text("Turn on Bluetooth in Settings > Bluetooth, then return to beid.")
          .beidTextStyle(DS.Font.Library.body13)
          .foregroundStyle(DS.Color.textSecondary)
          .multilineTextAlignment(dynamicTypeSize.isAccessibilitySize ? .leading : .center)
          .frame(maxWidth: .infinity, alignment: dynamicTypeSize.isAccessibilitySize ? .leading : .center)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
  }
}

#Preview {
  BluetoothOffView().environmentObject(AppCoordinator())
}
