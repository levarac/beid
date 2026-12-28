package org.levarac.beid.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import org.levarac.beid.ui.AppVersion
import org.levarac.beid.R
import org.levarac.beid.sensing.BluetoothRadioMonitor
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSize
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Compose test tags for [AccountScreen] — not user-facing copy, same
 * convention as [EventJoinScreenTestTags].
 */
object AccountScreenTestTags {
    const val BLUETOOTH_STATUS_TEXT = "account_bluetooth_status_text"
    const val BLUETOOTH_ROW = "account_bluetooth_row"
    const val BLUETOOTH_PAUSED_NOTE = "account_bluetooth_paused_note"
    const val ABOUT_SENSING_BUTTON = "account_about_sensing_button"
    const val VENUE_BROADCAST_BUTTON = "account_venue_broadcast_button"
    const val RELAY_NOTE = "account_relay_note"
    const val VERSION_TEXT = "account_version_text"
    const val PRIVACY_POLICY_BUTTON = "account_privacy_policy_button"
}

/**
 * Account screen (beid#126) — mirrors iOS's `AccountSheetView` at
 * release/1.1.0 d1ef71a9, at the subset currently in scope on Android. As on
 * iOS (H1, "removes all wallet rows in v1.1"), Account shows no wallet; the
 * stored wallet hint and the wallet flow itself (#124) are unaffected. Records
 * and event-code entry are reached from Now, not from here.
 *
 * This screen deliberately receives no session or coordinator handle. Ending
 * an active session belongs to the confirmed Stop action in the sensing UI;
 * Account must not provide an unconfirmed finalization bypass.
 */
@Composable
fun AccountScreen(
    isBluetoothOn: Boolean,
    onOpenVenue: () -> Unit = {},
    onShareSupport: () -> Unit = {},
    onOpenPrivacyPolicy: () -> Unit = {},
    onOpenAboutSensing: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
    observationSending: @Composable () -> Unit = {},
) {
    Scaffold(containerColor = BeidTheme.colors.surfaceCanvas) { innerPadding ->
        // innerPadding = system bars ∪ display cutout (all sides): the list's
        // top clears the status bar and the footer clears the navigation bar.
        // The list takes the remaining height, so it ends at the footer's top
        // rather than scrolling underneath it.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(BeidSpacing.pageMargin)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(BeidSpacing.l),
            ) {
                Text(
                    text = stringResource(R.string.account_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = BeidTheme.colors.textPrimary,
                )

                // Plain Row + colored dot + Text — not BeidStatusPill, whose tones carry
                // sensing/proof states rather than this generic on/off radio-power toggle.
                // Mirrors iOS's own hand-rolled Label + Circle + Text in AccountSheetView
                // for the same reason. The dot carries the semantic color; the words use
                // textPrimary (DESIGN.md §5, #628: semantic colors are never text on bg).
                AccountBluetoothRow(isBluetoothOn = isBluetoothOn, onOpenBluetoothSettings = onOpenBluetoothSettings)

                // iOS AccountBluetoothRow's footer: the paused note while the radio is
                // off, then the relay note, which is always shown — relay is on whenever
                // this device is sensing at an event it joined (beid#367), and it is
                // stated rather than hidden because the device transmits on someone
                // else's behalf (DECISIONS 2026-09-26, 2026-10-15).
                Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
                    if (!isBluetoothOn) {
                        Text(
                            text = stringResource(R.string.account_bluetooth_paused_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = BeidTheme.colors.textSecondary,
                            modifier = Modifier.testTag(AccountScreenTestTags.BLUETOOTH_PAUSED_NOTE),
                        )
                    }
                    Text(
                        text = stringResource(R.string.account_relay_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = BeidTheme.colors.textSecondary,
                        modifier = Modifier.testTag(AccountScreenTestTags.RELAY_NOTE),
                    )
                }

                // Row order (owner decision of 2026-12-23: follow iOS AccountSheetView at
                // d1ef71a9): the Bluetooth row and its notes above, then About sensing,
                // Privacy Policy, the rows for sending observations, Share support
                // information with its description, and Venue broadcast alone and last,
                // where iOS puts Organizer tools.
                BeidSecondaryButton(
                    text = stringResource(R.string.account_about_sensing),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.strokeHairline,
                    onClick = onOpenAboutSensing,
                    modifier = Modifier.testTag(AccountScreenTestTags.ABOUT_SENSING_BUTTON),
                )

                BeidSecondaryButton(
                    text = stringResource(R.string.account_privacy_policy_button),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.strokeHairline,
                    onClick = onOpenPrivacyPolicy,
                    modifier = Modifier.testTag(AccountScreenTestTags.PRIVACY_POLICY_BUTTON),
                )

                observationSending()

                BeidSecondaryButton(
                    text = stringResource(R.string.account_support_share),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.strokeHairline,
                    onClick = onShareSupport,
                    modifier = Modifier.testTag("account_support_share"),
                )
                Text(
                    text = stringResource(R.string.account_support_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = BeidTheme.colors.textSecondary,
                )

                BeidSecondaryButton(
                    text = stringResource(R.string.venue_title),
                    contentColor = BeidTheme.colors.textPrimary,
                    borderColor = BeidTheme.colors.strokeHairline,
                    onClick = onOpenVenue,
                    modifier = Modifier.testTag(AccountScreenTestTags.VENUE_BROADCAST_BUTTON),
                )
            }

            VersionFooter()
        }
    }
}

/**
 * iOS `AccountBluetoothRow` (release/1.1.0 `AccountSheetView.swift:306-364`):
 * "Bluetooth", then the status dot and "Active" or, while the radio is off,
 * "Off · Fix". Off, the whole row is a button announced as "Open Bluetooth
 * Settings". iOS opens its Settings app, which is all iOS can open; Android
 * opens the system Bluetooth settings, the same intent as Now's OPEN SETTINGS
 * and the Bluetooth-off screen's Open Settings.
 */
@Composable
private fun AccountBluetoothRow(isBluetoothOn: Boolean, onOpenBluetoothSettings: () -> Unit) {
    val statusColor = if (isBluetoothOn) BeidTheme.colors.statusOn else BeidTheme.colors.statusOff
    val statusText = stringResource(
        if (isBluetoothOn) R.string.account_bluetooth_status_on else R.string.account_bluetooth_status_off,
    )
    val openSettingsLabel = stringResource(R.string.account_bluetooth_open_settings)
    val rowModifier = if (isBluetoothOn) {
        Modifier
    } else {
        Modifier
            .clickable(onClick = onOpenBluetoothSettings)
            .clearAndSetSemantics {
                contentDescription = openSettingsLabel
                role = Role.Button
            }
    }
    Row(
        // The tag goes before `clearAndSetSemantics`, which clears what follows it.
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = BeidSize.minHitTarget)
            .testTag(AccountScreenTestTags.BLUETOOTH_ROW)
            .then(rowModifier),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.account_bluetooth_label),
            style = MaterialTheme.typography.bodyLarge,
            color = BeidTheme.colors.textPrimary,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(BeidSize.statusDot)
                    .background(color = statusColor, shape = CircleShape),
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = BeidTheme.colors.textPrimary,
                modifier = Modifier.testTag(AccountScreenTestTags.BLUETOOTH_STATUS_TEXT),
            )
        }
    }
}

/**
 * beid#491: the build position. Two builds showing the same height came
 * from the same commit, which is what lets a tester report about Android
 * and one about iOS be matched up.
 *
 * Ports iOS `AccountSheetView`'s footer (release/1.1.0,
 * `.safeAreaInset(edge: .bottom)`): pinned below the scrolling list rather
 * than its last row, centered, `Library.labelMono9` (uppercased, as iOS's
 * `.textCase(.uppercase)` does), "beid <displayString>", `DS.Space.s` above
 * and below, [BeidColorScheme.textSecondary] on
 * [BeidColorScheme.surfaceCanvas] — iOS's `DS.Color.textSecondary` on
 * `DS.Color.surfaceCanvas`. The footer's fill is the screen's own
 * background, as on iOS, so the bar reads as part of the page, not a
 * separate strip.
 *
 * Insets (the app is edge-to-edge on Android 15+, targetSdk 36): the
 * footer gets none of its own. It sits inside the Column that takes the
 * Scaffold's `innerPadding` — Material3's default `contentWindowInsets`,
 * system bars ∪ display cutout on all four sides — so it ends above the
 * navigation/gesture bar, where iOS's safe-area inset ends above the home
 * indicator. It is not the Scaffold `bottomBar`, which Material3 leaves to
 * apply its own insets.
 */
@Composable
private fun VersionFooter() {
    val style = BeidFont.Library.labelMono9
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(BeidTheme.colors.surfaceCanvas)
            .padding(vertical = BeidSpacing.s),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = style.cased(stringResource(R.string.account_version_footer, AppVersion.displayString())),
            style = style.textStyle,
            color = BeidTheme.colors.textSecondary,
            modifier = Modifier.testTag(AccountScreenTestTags.VERSION_TEXT),
        )
    }
}

/**
 * [isBluetoothOn] is live: `AppNavHost` passes its `BluetoothStateMonitor`'s
 * radio state, so the row follows the radio while Account is open, as iOS's
 * `AccountBluetoothRow` observes `BluetoothMonitor`. Without it (a caller
 * outside the nav graph) the radio is read once per screen entry through
 * [BluetoothRadioMonitor].
 *
 * Without [reportSending] there are no rows for sending observations.
 */
@Composable
fun AccountRoute(
    onOpenVenue: () -> Unit = {},
    onShareSupport: () -> Unit = {},
    onOpenAboutSensing: () -> Unit = {},
    isBluetoothOn: Boolean? = null,
    onOpenBluetoothSettings: (() -> Unit)? = null,
    reportSending: ReportSending? = null,
) {
    val context = LocalContext.current
    val bluetoothMonitor = remember { BluetoothRadioMonitor(context) }
    val radioReadOnce = remember { bluetoothMonitor.isOn }
    AccountScreen(
        isBluetoothOn = isBluetoothOn ?: radioReadOnce,
        onOpenAboutSensing = onOpenAboutSensing,
        onOpenBluetoothSettings = onOpenBluetoothSettings ?: {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        },
        onOpenVenue = onOpenVenue,
        onShareSupport = onShareSupport,
        onOpenPrivacyPolicy = { openPrivacyPolicy(context) },
        observationSending = { if (reportSending != null) AccountObservationSending(reportSending) },
    )
}
