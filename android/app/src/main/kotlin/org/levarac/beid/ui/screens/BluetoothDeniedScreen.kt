package org.levarac.beid.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidStateScreen
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidTheme

object BluetoothDeniedScreenTestTags {
    const val OPEN_SETTINGS_BUTTON = "bluetooth_denied_open_settings_button"
}

/**
 * Permission-denied recovery — mirrors iOS's `BluetoothDeniedView`
 * (`ios/Beid/Views/BluetoothDeniedView.swift`, release/1.1.0): the
 * `BeidStatusLayout` title and message with no glyph, and one action, "Open
 * Settings" ([onOpenSettings], this app's settings page). The text scrolls
 * above the pinned action and the title scales down after three lines
 * (iOS f6ac88be, DESIGN.md §11 #894); see [BeidStateScreen].
 *
 * There is no in-screen re-check: as on iOS, granting the permission in
 * Settings returns the app to where it belongs on the next resume
 * (DECISIONS 2026-11-19, `AppNavHost`). No event cards are rendered here.
 */
@Composable
fun BluetoothDeniedScreen(onOpenSettings: () -> Unit) {
    BeidStateScreen(
        title = stringResource(R.string.bluetooth_denied_title),
        message = stringResource(R.string.bluetooth_denied_message),
        tint = BeidTheme.colors.actionPrimary,
        footer = {
            BeidPrimaryButton(
                text = stringResource(R.string.bluetooth_denied_open_settings_button),
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = onOpenSettings,
                modifier = Modifier.testTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON),
            )
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun BluetoothDeniedScreenPreview() {
    BeidAppTheme {
        BluetoothDeniedScreen(onOpenSettings = {})
    }
}
