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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
 * Venue broadcast, in the order and the words of iOS's `VenueSignedServingView`: a loaded pack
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
    var link by rememberSaveable { mutableStateOf("") }
    var linkFieldRequested by rememberSaveable { mutableStateOf(false) }
    val action = state.mainAction
    val linkProblem = state.linkProblem()
    BeidScreen(
        // With the screen off the broadcast stops, and nothing brings it back until the operator returns.
        modifier = if (state.isOnAir) Modifier.keepScreenOn() else Modifier,
        footer = if (action == null || action == VenueMainAction.NEW_LINK) null else {
            {
                Footer(action, state, controller) {
                    controller.stop()
                    link = ""
                }
            }
        },
    ) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = BeidSpacing.l)) {
            VenueText(
                stringResource(R.string.venue_title),
                BeidFont.Library.title17,
                Modifier.padding(bottom = BeidSpacing.l).semantics { heading() },
            )
            val hasLoadedPack = state.pack != null
            if (hasLoadedPack) {
                StatusSection(state, controller.clock, Modifier.padding(bottom = BeidSpacing.l))
            } else {
                VenueText(
                    stringResource(R.string.venue_intro),
                    BeidFont.Library.body15,
                    Modifier.testTag("venue-intro").padding(bottom = BeidSpacing.m),
                    BeidTheme.colors.textSecondary,
                )
            }
            LinkSection(
                state = state,
                link = link,
                onLinkChange = { link = it },
                // Whoever has to read why there is no pack, or why a link was refused, needs the field next.
                opensField = action == VenueMainAction.NEW_LINK || linkProblem != null ||
                    (state.refusal != null && !state.isOnAir && !state.isImporting),
                fieldRequested = linkFieldRequested,
                onFieldRequestedChange = { linkFieldRequested = it },
                problem = linkProblem,
                scanner = scanner,
                onUseLink = controller::useLink,
            )
            if (!hasLoadedPack) StatusSection(state, controller.clock, Modifier.padding(top = BeidSpacing.xl))
            Details(state.pack, Modifier.padding(top = BeidSpacing.l))
        }
    }
}

/** The time in seconds, read anew every second. */
@Composable
private fun secondsOf(clock: VenueClock): State<Long> = produceState(clock.nowSeconds(), clock) {
    while (true) {
        value = clock.nowSeconds()
        delay(1_000)
    }
}

@Composable
private fun Footer(action: VenueMainAction, state: VenueUiState, controller: VenueController, onStop: () -> Unit) {
    Column(
        modifier = Modifier.padding(bottom = BeidSpacing.l),
        verticalArrangement = Arrangement.spacedBy(BeidSpacing.s),
    ) {
        // The controller ignores a Start while it loads another link.
        val canStart = !state.isImporting
        when (action) {
            VenueMainAction.NEW_LINK, VenueMainAction.ONLY_STOP -> Unit
            VenueMainAction.WAIT -> Progress(stringResource(state.progressLabel()))
            VenueMainAction.CHECK_SAVED ->
                MainButton(stringResource(R.string.venue_check_saved), "venue-check-saved", controller::checkSavedPack)
            VenueMainAction.CHECK_SAVED_AGAIN ->
                MainButton(stringResource(R.string.venue_check_again), "venue-check-saved", controller::checkSavedPack)
            VenueMainAction.START -> MainButton(stringResource(R.string.venue_start), "venue-start", controller::start)
            VenueMainAction.CHECK_INTERRUPTED ->
                MainButton(stringResource(R.string.venue_check_again), "venue-check-again", controller::start, canStart)
            VenueMainAction.USE_NEW_PACK ->
                MainButton(stringResource(R.string.venue_use_new_pack), "venue-use-new-pack", controller::start, canStart)
        }
        if (state.canStop) StopButton(onStop)
    }
}

@Composable
private fun MainButton(text: String, tag: String, onClick: () -> Unit, enabled: Boolean = true) {
    BeidPrimaryButton(
        text = text,
        containerColor = BeidTheme.colors.actionPrimary,
        contentColor = BeidTheme.colors.labelOnActionPrimary,
        onClick = onClick,
        enabled = enabled,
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
    state: VenueUiState,
    link: String,
    onLinkChange: (String) -> Unit,
    opensField: Boolean,
    fieldRequested: Boolean,
    onFieldRequestedChange: (Boolean) -> Unit,
    problem: VenueProblem?,
    scanner: VenueQrLinkScanner,
    onUseLink: (String) -> Unit,
) {
    var isScanning by remember { mutableStateOf(false) }
    var scanUnavailable by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A new link would silently end the Start or the check that is under way.
    val canUseLink = !state.isStarting
    Column(verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
        VenueActionRow(stringResource(R.string.venue_scan), "venue-scan", enabled = canUseLink && !isScanning) {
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
        if (!opensField) {
            VenueTextControl(
                title = stringResource(R.string.venue_show_link),
                tag = "venue-show-link",
                modifier = Modifier.fillMaxWidth(),
                color = BeidTheme.colors.textSecondary,
                hasArrow = true,
                onClick = { onFieldRequestedChange(!fieldRequested) },
            )
        }
        if (state.isLoadingAPack && state.isOnAir) {
            // Without a broadcast it stands below the content.
            VenueText(
                stringResource(state.importStage.label()),
                BeidFont.Library.labelMono10,
                Modifier.testTag("venue-link-progress").semantics { liveRegion = LiveRegionMode.Polite },
                BeidTheme.colors.textSecondary,
            )
        }
        // Known from the link itself, before anything is fetched. A loaded pack shows its own below.
        state.linkEventIdHex?.takeIf { it != state.pack?.eventIdHex }?.let {
            VenueTextRow(stringResource(R.string.venue_link_event_label), it.shortened(), "venue-link-event", spokenValue = it)
        }
        if (opensField || fieldRequested) {
            LinkField(link, onLinkChange, problem, canUseLink) {
                scanUnavailable = false
                onUseLink(link)
            }
        }
    }
}

@Composable
private fun LinkField(
    link: String,
    onLinkChange: (String) -> Unit,
    problem: VenueProblem?,
    canUseLink: Boolean,
    onUse: () -> Unit,
) {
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
            isError = problem != null,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
            ),
            accessibilityLabel = label,
            modifier = Modifier.testTag("venue-link"),
        )
        problem?.let {
            VenueOutcome(stringResource(it.title), it.message, "venue-link-message", Modifier.padding(top = BeidSpacing.s))
        }
        VenueActionRow(stringResource(R.string.venue_use_link), "venue-use-link", enabled = canUseLink && link.isNotBlank(), onClick = onUse)
    }
}

@Composable
private fun StatusSection(state: VenueUiState, clock: VenueClock, modifier: Modifier) {
    // Read here, so that only this section is drawn anew every second.
    val now by secondsOf(clock)
    Column(modifier) {
        val hasPermit = state.hasPermit(now)
        state.pack?.let { pack ->
            if (pack.displayName.isNotBlank()) {
                VenueText(
                    pack.displayName,
                    BeidFont.Library.title19,
                    Modifier.testTag("venue-event-name").padding(bottom = BeidSpacing.s)
                        .semantics { contentDescription = pack.displayName; heading() },
                )
            }
            if (hasPermit) {
                VenueTextRow(
                    stringResource(R.string.venue_permit_end_label), venueTime(pack.stopAtUnixSeconds), "venue-permit-end",
                )
                // Not announced: it changes every second.
                VenueTextRow(
                    stringResource(R.string.venue_time_left_label), venueTimeLeft(pack.stopAtUnixSeconds - now),
                    "venue-remaining",
                )
            }
        }
        state.label(hasPermit)?.let {
            VenueText(
                stringResource(it),
                BeidFont.Library.labelMono10,
                Modifier.testTag("venue-status").padding(vertical = BeidSpacing.s)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                BeidTheme.colors.textSecondary,
            )
        }
        state.problem()?.let {
            VenueOutcome(
                stringResource(it.title), it.message, "venue-message", Modifier.padding(vertical = BeidSpacing.s),
            )
        }
        if (state.pack == null && !state.isImporting) UncheckedPack(state)
        BluetoothRow(state)
        if (state.pack != null && state.savedPack is SavedPackState.NotSaved) {
            VenueOutcome(
                stringResource(R.string.venue_not_saved_title),
                stringResource(R.string.venue_not_saved),
                "venue-not-saved",
                Modifier.padding(top = BeidSpacing.m),
                BeidTheme.colors.statusPending,
            )
        }
        if (state.isBroadcasting) {
            Note(
                stringResource(R.string.venue_interruption_warning),
                Modifier.testTag("venue-interruption-warning").padding(top = BeidSpacing.m),
            )
        }
        state.pendingPack?.let {
            VenueOutcome(
                it.displayName.ifBlank { it.eventIdHex.shortened() },
                stringResource(R.string.venue_pending),
                "venue-pending",
                Modifier.padding(top = BeidSpacing.m),
                BeidTheme.colors.statusPending,
            )
        }
    }
}

/** Never says that the pack is ready, because a saved pack has to be checked every time. */
@Composable
private fun UncheckedPack(state: VenueUiState) {
    val modifier = Modifier.padding(vertical = BeidSpacing.s)
    // After a refusal the screen says what was wrong, and no longer that there is no pack.
    val wasRefused = state.refusal?.outcome?.isAboutTheLink == false
    val wasChecked = state.refusalOfSavedPack != null
    when (val savedPack = state.savedPack) {
        null -> if (!wasRefused) SavedPackText(stringResource(R.string.venue_reading_saved))
        SavedPackState.None -> if (!wasRefused) {
            Column(modifier.testTag("venue-saved-pack"), verticalArrangement = Arrangement.spacedBy(BeidSpacing.s)) {
                VenueText(stringResource(R.string.venue_no_pack_title), BeidFont.Library.title17)
                Note(stringResource(R.string.venue_no_pack))
            }
        }
        SavedPackState.Unreadable -> if (!wasRefused) {
            VenueOutcome(
                stringResource(R.string.venue_saved_unreadable_title),
                stringResource(R.string.venue_saved_unreadable),
                "venue-saved-pack",
                modifier,
            )
        }
        is SavedPackState.Saved -> {
            if (!wasChecked) SavedPackText(stringResource(R.string.venue_saved_unchecked))
            SourceRow(savedPack.source)
            VenueTextRow(
                stringResource(R.string.venue_saved_at_label), venueSavedTime(savedPack.storedAtEpochMillis), "venue-saved-at",
            )
        }
        is SavedPackState.NotSaved -> {
            if (!wasChecked) SavedPackText(stringResource(R.string.venue_unsaved_unchecked))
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
private fun BluetoothRow(state: VenueUiState) {
    val off = BeidTheme.colors.statusOff
    val pending = BeidTheme.colors.statusPending
    val (shown, spoken, dotColor) = when {
        state.isBroadcasting -> Triple(R.string.venue_requested, R.string.venue_requested_spoken, pending)
        state.radioProblem != null -> Triple(R.string.venue_bluetooth_failed, R.string.venue_bluetooth_failed_spoken, off)
        // The pack has passed, and the permission request is open.
        state.isStarting && !state.isImporting ->
            Triple(R.string.venue_bluetooth_waiting, R.string.venue_bluetooth_waiting_spoken, pending)
        else -> Triple(R.string.venue_bluetooth_stopped, R.string.venue_bluetooth_stopped_spoken, off)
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
    if (state.isBroadcasting) {
        // The row above already says it to TalkBack.
        Note(
            stringResource(R.string.venue_unconfirmed),
            Modifier.testTag("venue-unconfirmed").clearAndSetSemantics {}.padding(top = BeidSpacing.s),
        )
    }
}

@Composable
private fun Details(pack: VenuePack?, modifier: Modifier) {
    Column(modifier) {
        if (pack != null) {
            val details = pack.details
            EventIdRow(pack.eventIdHex)
            VenueTextRow(stringResource(R.string.venue_registrar_label), details.registrarHex, "venue-registrar")
            VenueTextRow(
                stringResource(R.string.venue_digest_label),
                details.bundleDigestHex.shortened(),
                "venue-digest",
                spokenValue = details.bundleDigestHex,
            )
            VenueTextRow(
                stringResource(R.string.venue_delivery_label),
                if (details.relayHopCount == 0) {
                    stringResource(R.string.venue_delivery_direct)
                } else {
                    stringResource(R.string.venue_delivery_relayed, details.relayHopCount)
                },
                "venue-delivery",
            )
            if (details.scheduleEndsAtUnixSeconds > pack.stopAtUnixSeconds) {
                VenueTextRow(
                    stringResource(R.string.venue_schedule_end_label),
                    venueTime(details.scheduleEndsAtUnixSeconds),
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

private fun String.shortened(): String = if (length > 12) "${take(4)}…${takeLast(4)}" else this
