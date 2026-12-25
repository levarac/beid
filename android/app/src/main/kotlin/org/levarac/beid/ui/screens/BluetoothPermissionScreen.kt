package org.levarac.beid.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BluetoothOnboardingContent
import org.levarac.beid.ui.designsystem.BluetoothOnboardingLayout
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidTheme

object BluetoothPermissionScreenTestTags {
    const val CONTINUE_BUTTON = "bluetooth_permission_continue_button"
    const val MESSAGE = "bluetooth_permission_message"
}

/**
 * Screen 02: Bluetooth permission — mirrors iOS's `BluetoothPermissionView`
 * (`ios/Beid/Views/BluetoothPermissionView.swift`, release/1.1.0, #864) on
 * [BluetoothOnboardingLayout]: the two-device illustration, "Allow Bluetooth
 * access", the purpose text, the "Your device may ask for permission." note
 * and the "Continue" action. iOS's native capsule button is
 * [BeidPrimaryButton] here (PM decision Q2).
 *
 * [onContinue] runs the permission request; navigation decides what follows.
 */
@Composable
fun BluetoothPermissionScreen(onContinue: () -> Unit) {
    BluetoothOnboardingLayout(
        actions = {
            BeidPrimaryButton(
                text = stringResource(R.string.bluetooth_permission_continue),
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = onContinue,
                modifier = Modifier.testTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON),
            )
        },
    ) {
        BluetoothOnboardingContent(
            title = stringResource(R.string.bluetooth_permission_title),
            message = stringResource(R.string.bluetooth_permission_message),
            note = stringResource(R.string.bluetooth_permission_note),
            isOff = false,
            messageModifier = Modifier.testTag(BluetoothPermissionScreenTestTags.MESSAGE),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun BluetoothPermissionScreenPreview() {
    BeidAppTheme {
        BluetoothPermissionScreen(onContinue = {})
    }
}
