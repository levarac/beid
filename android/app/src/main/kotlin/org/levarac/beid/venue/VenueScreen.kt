package org.levarac.beid.venue

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.levarac.beid.R
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidScreen
import org.levarac.beid.ui.designsystem.BeidSecondaryButton
import org.levarac.beid.ui.designsystem.BeidTextField
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Venue broadcast, in the order and the words of iOS's `VenueSignedServingView`: a checked pack
 * comes before the ways to replace it, and the one main action stays below the scrolling content.
 * Scanning and pasting feed the same link import, and neither starts the radio.
 *
 * DESIGN.md §11 names what differs from iOS and why.
 */
@Composable
internal fun VenueScreen(
    controller: VenueController,
    scanner: VenueQrLinkScanner = UnavailableVenueQrLinkScanner,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    var link by remember { mutableStateOf("") }
    var linkFieldRequested by remember { mutableStateOf(false) }
    val action = state.primaryAction
    KeepScreenOnWhileBroadcasting(state.isServing)
    BeidScreen(
        footer = if (action == null || action == VenuePrimaryAction.NEW_LINK) null else {
            {
                Footer(
                    action = action,
                    label = stringResource(state.label()),
                    onCheck = controller::checkSavedPack,
                    onStart = controller::start,
                    onStop = {
                        controller.stop()
                        link = ""
                    },
                )
            }
        },
    ) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = BeidSpacing.l)) {
            VenueText(
                stringResource(R.string.venue_title),
                BeidFont.Library.title17,
                Modifier.padding(bottom = BeidSpacing.l).semantics { heading() },
            )
            if (state.showsStatusFirst) {
                StatusSection(state, Modifier.padding(bottom = BeidSpacing.l))
            } else {
                VenueText(
                    stringResource(R.string.venue_intro),
                    BeidFont.Library.body15,
                    Modifier.testTag("venue-intro").padding(bottom = BeidSpacing.m),
                    BeidTheme.colors.textSecondary,
                )
            }
            LinkSection(
                link = link,
                onLinkChange = { link = it },
                linkIsNext = action == VenuePrimaryAction.NEW_LINK,
                fieldRequested = linkFieldRequested,
                onFieldRequestedChange = { linkFieldRequested = it },
                failure = state.linkFailure,
                scanner = scanner,
                onUseLink = controller::useLink,
            )
            if (!state.showsStatusFirst) StatusSection(state, Modifier.padding(top = BeidSpacing.xl))
            Details(state.permit, Modifier.padding(top = BeidSpacing.l))
        }
    }
}

@Composable
private fun Footer(
    action: VenuePrimaryAction,
    label: String,
    onCheck: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Column(
        modifier = Modifier.padding(bottom = BeidSpacing.l),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        when (action) {
            VenuePrimaryAction.NEW_LINK -> Unit
            VenuePrimaryAction.CHECK -> MainButton(stringResource(R.string.venue_check_saved), "venue-check-saved", onCheck)
            VenuePrimaryAction.CHECK_AGAIN ->
                MainButton(stringResource(R.string.venue_check_again), "venue-check-saved", onCheck)
            VenuePrimaryAction.START -> MainButton(stringResource(R.string.venue_start), "venue-start", onStart)
            VenuePrimaryAction.WAIT -> Progress(label)
            VenuePrimaryAction.WAIT_FOR_START -> {
                Progress(label)
                StopButton(onStop)
            }
            VenuePrimaryAction.STOP -> StopButton(onStop)
        }
    }
}

@Composable
private fun MainButton(text: String, tag: String, onClick: () -> Unit) {
    BeidPrimaryButton(
        text = text,
        containerColor = BeidTheme.colors.actionPrimary,
        contentColor = BeidTheme.colors.labelOnActionPrimary,
        onClick = onClick,
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun StopButton(onStop: () -> Unit) {
    BeidSecondaryButton(
        text = stringResource(R.string.venue_stop),
        contentColor = BeidTheme.colors.textPrimary,
        borderColor = BeidTheme.colors.strokeHairline,
        onClick = onStop,
        modifier = Modifier.testTag("venue-stop"),
    )
}

@Composable
private fun Progress(label: String) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("venue-progress").clearAndSetSemantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        CircularProgressIndicator(color = BeidTheme.colors.actionPrimary)
        VenueText(label, BeidFont.Library.body15, color = BeidTheme.colors.textSecondary)
    }
}

/** Scan comes first as on iOS, but is never the filled main action: Android has no scanner yet. */
@Composable
private fun LinkSection(
    link: String,
    onLinkChange: (String) -> Unit,
    linkIsNext: Boolean,
    fieldRequested: Boolean,
    onFieldRequestedChange: (Boolean) -> Unit,
    failure: VenueLinkFailure?,
    scanner: VenueQrLinkScanner,
    onUseLink: (String) -> Unit,
) {
    var isScanning by remember { mutableStateOf(false) }
    var scanUnavailable by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
        VenueActionRow(stringResource(R.string.venue_scan), "venue-scan", enabled = !isScanning) {
            isScanning = true
            scanUnavailable = false
            scope.launch {
                try {
                    when (val result = scanner.scan()) {
                        is VenueQrScanResult.Link -> {
                            onLinkChange(result.value)
                            // A refusal is explained at the field.
                            onFieldRequestedChange(true)
                            onUseLink(result.value)
                        }
                        VenueQrScanResult.Cancelled -> Unit
                        VenueQrScanResult.Unavailable -> scanUnavailable = true
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    scanUnavailable = true
                } finally {
                    isScanning = false
                }
                if (scanUnavailable) onFieldRequestedChange(true)
            }
        }
        if (scanUnavailable) {
            VenueOutcome(
                stringResource(R.string.venue_scan_unavailable_title),
                stringResource(R.string.venue_scan_unavailable),
                "venue-scan-unavailable",
            )
        }
        if (!linkIsNext) {
            VenueTextControl(
                title = stringResource(R.string.venue_show_link),
                tag = "venue-show-link",
                modifier = Modifier.fillMaxWidth(),
                color = BeidTheme.colors.textSecondary,
                hasArrow = true,
                onClick = { onFieldRequestedChange(!fieldRequested) },
            )
        }
        if (linkIsNext || fieldRequested) {
            LinkField(link, onLinkChange, failure) {
                scanUnavailable = false
                onUseLink(link)
            }
        }
    }
}

@Composable
private fun LinkField(link: String, onLinkChange: (String) -> Unit, failure: VenueLinkFailure?, onUse: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val label = stringResource(R.string.venue_link_label)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The field itself has this name for TalkBack, so it is not read twice.
            VenueText(
                label,
                BeidFont.Library.labelMono10,
                Modifier.weight(1f).clearAndSetSemantics {},
                BeidTheme.colors.textSecondary,
            )
            VenueTextControl(
                title = stringResource(R.string.venue_paste),
                tag = "venue-paste",
                spoken = stringResource(R.string.venue_paste_spoken),
                onClick = { clipboard.getText()?.let { onLinkChange(it.text) } },
            )
        }
        BeidTextField(
            value = link,
            onValueChange = onLinkChange,
            placeholder = stringResource(R.string.venue_link_prompt),
            isError = failure != null,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
            ),
            accessibilityLabel = label,
            modifier = Modifier.testTag("venue-link"),
        )
        failure?.problem()?.let {
            VenueOutcome(stringResource(it.title), it.message, "venue-link-message", Modifier.padding(top = BeidSpacing.s))
        }
        VenueActionRow(stringResource(R.string.venue_use_link), "venue-use-link", enabled = link.isNotBlank(), onClick = onUse)
    }
}

@Composable
private fun StatusSection(state: VenueUiState, modifier: Modifier) {
    val problem = state.problem()
    val label = state.label()
    Column(modifier) {
        state.permit?.let { permit ->
            if (permit.displayName.isNotBlank()) {
                VenueText(
                    permit.displayName,
                    BeidFont.Library.title19,
                    Modifier.testTag("venue-event-name").padding(bottom = BeidSpacing.s).semantics { heading() },
                )
            }
            VenueTextRow(
                stringResource(R.string.venue_permit_end_label), venueTime(permit.stopAtUnixSeconds), "venue-permit-end",
            )
        }
        // The Bluetooth row says it during a broadcast, and some problems have the label as their title.
        if (!state.isServing && label != problem?.title) {
            VenueText(
                stringResource(label),
                BeidFont.Library.labelMono10,
                Modifier.testTag("venue-status").padding(vertical = BeidSpacing.s)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                BeidTheme.colors.textSecondary,
            )
        }
        problem?.let {
            VenueOutcome(
                stringResource(it.title), it.message, "venue-message", Modifier.padding(vertical = BeidSpacing.s),
            )
        }
        if (state.status == VenueServingStatus.Idle) UncheckedPack(state.savedPack)
        BluetoothRow(state.radio)
        if (state.permit != null && state.savedPack is SavedPackState.NotSaved) {
            VenueOutcome(
                stringResource(R.string.venue_not_saved_title),
                stringResource(R.string.venue_not_saved),
                "venue-not-saved",
                Modifier.padding(top = BeidSpacing.m),
                BeidTheme.colors.statusPending,
            )
        }
        if (state.isServing) {
            Note(
                stringResource(R.string.venue_interruption_warning),
                Modifier.testTag("venue-interruption-warning").padding(top = BeidSpacing.m),
            )
        }
    }
}

/** Never says that the pack is ready, because a saved pack has to be checked every time. */
@Composable
private fun UncheckedPack(savedPack: SavedPackState?) {
    val modifier = Modifier.padding(vertical = BeidSpacing.s)
    when (savedPack) {
        null -> SavedPackText(stringResource(R.string.venue_reading_saved))
        SavedPackState.None -> Column(
            modifier.testTag("venue-saved-pack"),
            verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
        ) {
            VenueText(stringResource(R.string.venue_no_pack_title), BeidFont.Library.title17)
            Note(stringResource(R.string.venue_no_pack))
        }
        SavedPackState.Unreadable -> VenueOutcome(
            stringResource(R.string.venue_saved_unreadable_title),
            stringResource(R.string.venue_saved_unreadable),
            "venue-saved-pack",
            modifier,
        )
        is SavedPackState.Saved -> {
            SavedPackText(stringResource(R.string.venue_saved_unchecked))
            SourceRow(savedPack.source)
            VenueTextRow(
                stringResource(R.string.venue_saved_at_label), venueSavedTime(savedPack.storedAtEpochMillis), "venue-saved-at",
            )
        }
        is SavedPackState.NotSaved -> {
            SavedPackText(stringResource(R.string.venue_unsaved_unchecked))
            SourceRow(savedPack.source)
        }
    }
}

@Composable
private fun SavedPackText(text: String) {
    VenueText(text, BeidFont.Library.body13, Modifier.testTag("venue-saved-pack").padding(vertical = BeidSpacing.s))
}

@Composable
private fun SourceRow(host: String) {
    VenueTextRow(
        stringResource(R.string.venue_source_label), stringResource(R.string.venue_source, host), "venue-source",
    )
}

/** Nothing here may claim more than that the system was asked: it does not confirm a broadcast. */
@Composable
private fun BluetoothRow(radio: VenueRadioUpdate) {
    val (shown, spoken) = when (radio) {
        VenueRadioUpdate.Stopped -> R.string.venue_bluetooth_stopped to R.string.venue_bluetooth_stopped_spoken
        VenueRadioUpdate.WaitingForBluetooth -> R.string.venue_bluetooth_waiting to R.string.venue_bluetooth_waiting_spoken
        VenueRadioUpdate.AdvertisingRequested -> R.string.venue_bluetooth_asked to R.string.venue_bluetooth_asked_spoken
        is VenueRadioUpdate.Failed -> R.string.venue_bluetooth_failed to R.string.venue_bluetooth_failed_spoken
    }
    val dotColor = when (radio) {
        VenueRadioUpdate.Stopped, is VenueRadioUpdate.Failed -> BeidTheme.colors.statusOff
        VenueRadioUpdate.WaitingForBluetooth, VenueRadioUpdate.AdvertisingRequested -> BeidTheme.colors.statusPending
    }
    VenueRow(
        stringResource(R.string.venue_bluetooth_label), "venue-bluetooth", stringResource(spoken), announcesChanges = true,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VenueDot(dotColor)
            VenueText(stringResource(shown), BeidFont.Library.labelMono11)
        }
    }
    if (radio == VenueRadioUpdate.AdvertisingRequested) {
        // The row above already says it to TalkBack.
        Note(
            stringResource(R.string.venue_unconfirmed),
            Modifier.testTag("venue-unconfirmed").clearAndSetSemantics {}.padding(top = BeidSpacing.s),
        )
    }
}

@Composable
private fun Details(permit: VenueServePermit?, modifier: Modifier) {
    Column(modifier) {
        if (permit != null) {
            EventIdRow(permit.eventIdHex)
            VenueTextRow(stringResource(R.string.venue_registrar_label), permit.registrarHex, "venue-registrar")
            VenueTextRow(
                stringResource(R.string.venue_digest_label),
                permit.bundleDigestHex.shortened(),
                "venue-digest",
                spokenValue = permit.bundleDigestHex,
            )
            VenueTextRow(
                stringResource(R.string.venue_delivery_label),
                if (permit.relayHopCount == 0) {
                    stringResource(R.string.venue_delivery_direct)
                } else {
                    stringResource(R.string.venue_delivery_relayed, permit.relayHopCount)
                },
                "venue-delivery",
            )
            if (permit.scheduleEndsAtUnixSeconds > permit.stopAtUnixSeconds) {
                VenueTextRow(
                    stringResource(R.string.venue_schedule_end_label),
                    venueTime(permit.scheduleEndsAtUnixSeconds),
                    "venue-schedule-end",
                )
            }
        }
        VenueTextRow(
            stringResource(R.string.venue_battery_label),
            batteryLevel()?.let { NumberFormat.getPercentInstance().format(it) }
                ?: stringResource(R.string.venue_battery_unknown),
            "venue-battery",
        )
        Note(stringResource(R.string.venue_pack_note), Modifier.padding(top = BeidSpacing.m))
    }
}

@Composable
private fun EventIdRow(eventIdHex: String) {
    val clipboard = LocalClipboardManager.current
    val spoken = stringResource(R.string.venue_copy_event_id_spoken)
    val copy = { clipboard.setText(AnnotatedString(eventIdHex)) }
    VenueRow(stringResource(R.string.venue_event_id_label), "venue-event-id-row", spoken = null) {
        Row(
            modifier = Modifier.testTag("venue-event-id").clickable(onClick = copy)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    stateDescription = eventIdHex
                    role = Role.Button
                    onClick { copy(); true }
                }
                .heightIn(min = BeidSpacing.xxl),
            horizontalArrangement = Arrangement.spacedBy(BeidSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VenueText(eventIdHex.shortened(), BeidFont.Library.labelMono11Time)
            VenueText("·", BeidFont.Library.labelMono11)
            VenueText(stringResource(R.string.venue_copy), BeidFont.Library.labelMono11)
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    VenueText(text, BeidFont.Library.body13, modifier, BeidTheme.colors.textSecondary)
}

/** From 0 to 1, or null if the system has not said it. */
@Composable
private fun batteryLevel(): Double? {
    val context = LocalContext.current
    var level by remember { mutableStateOf<Double?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                level = intent.batteryLevel()
            }
        }
        // The system keeps the last value, so it is returned at once.
        level = ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )?.batteryLevel()
        onDispose { context.unregisterReceiver(receiver) }
    }
    return level
}

private fun Intent.batteryLevel(): Double? {
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level in 0..scale && scale > 0) level.toDouble() / scale else null
}

/**
 * Without a foreground service Android may stop the broadcast once the screen turns off.
 * Puts the earlier value back when the broadcast ends, on pause and when the screen is left.
 */
@Composable
private fun KeepScreenOnWhileBroadcasting(isBroadcasting: Boolean) {
    val view = LocalView.current
    LifecycleResumeEffect(view, isBroadcasting) {
        val previous = view.keepScreenOn
        if (isBroadcasting) view.keepScreenOn = true
        onPauseOrDispose { if (isBroadcasting) view.keepScreenOn = previous }
    }
}

private fun String.shortened(): String = if (length > 12) "${take(4)}…${takeLast(4)}" else this
