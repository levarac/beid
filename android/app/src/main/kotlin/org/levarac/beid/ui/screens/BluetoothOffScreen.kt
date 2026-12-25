package org.levarac.beid.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.designsystem.BluetoothOnboardingContent
import org.levarac.beid.ui.designsystem.BluetoothOnboardingLayout
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidTheme

object BluetoothOffScreenTestTags {
    const val CHECK_AGAIN_BUTTON = "bluetooth_off_check_again_button"
    const val OPEN_SETTINGS_BUTTON = "bluetooth_off_open_settings_button"
}

/**
 * Screen 03: Bluetooth off — mirrors iOS's `BluetoothOffView`
 * (`ios/Beid/Views/BluetoothOffView.swift`, release/1.1.0, #864) on
 * [BluetoothOnboardingLayout]: the illustration with its crossed `statusOff`
 * mark, "Bluetooth is off", iOS's text, and "Check again" as the primary
 * action. [onCheckAgain] re-reads the radio; navigation decides what follows,
 * as iOS's `evaluateBluetoothState()` does.
 *
 * Deliberate differences from iOS (PM decision C2, recorded in DESIGN.md):
 * Android adds "Open Settings" ([onOpenSettings], the system Bluetooth
 * settings), because Android can open them and iOS cannot; and the note reads
 * "Turn on Bluetooth, then return to beid." instead of iOS's
 * "Settings > Bluetooth" path, because Android's settings path varies by
 * vendor. Open Settings is the secondary action below Check again.
 */
@Composable
fun BluetoothOffScreen(onCheckAgain: () -> Unit, onOpenSettings: () -> Unit) {
    BluetoothOnboardingLayout(
        actions = {
            BeidPrimaryButton(
                text = stringResource(R.string.bluetooth_off_check_again_button),
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = onCheckAgain,
                modifier = Modifier.testTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON),
            )
            BeidSecondaryButton(
                text = stringResource(R.string.bluetooth_off_open_settings_button),
                contentColor = BeidTheme.colors.textPrimary,
                borderColor = BeidTheme.colors.strokeHairline,
                onClick = onOpenSettings,
                modifier = Modifier.testTag(BluetoothOffScreenTestTags.OPEN_SETTINGS_BUTTON),
            )
        },
    ) {
        BluetoothOnboardingContent(
            title = stringResource(R.string.bluetooth_off_title),
            message = stringResource(R.string.bluetooth_off_message),
            note = stringResource(R.string.bluetooth_off_note),
            isOff = true,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun BluetoothOffScreenPreview() {
    BeidAppTheme {
        BluetoothOffScreen(onCheckAgain = {}, onOpenSettings = {})
    }
}
