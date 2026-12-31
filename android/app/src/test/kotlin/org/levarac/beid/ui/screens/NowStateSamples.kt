package org.levarac.beid.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.time.Instant
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.shared.nowstate.NowState
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.shared.nowstate.resolveNowState
import org.levarac.beid.shared.sensing.ScanPhaseKind

/** One drawn Now state; [draw] reports every action it triggers by name. */
internal class NowStateSample(val name: String, val draw: @Composable (onAction: (String) -> Unit) -> Unit)

/** The state shared resolves for the inputs that lead to [kind]. */
internal fun nowState(kind: NowStateKind): NowState {
    fun standby(bluetoothOff: Boolean = false, code: Boolean = false, joinable: Boolean = false) =
        resolve(ScanPhaseKind.IDLE, bluetoothOff, code, joinable)
    return when (kind) {
        NowStateKind.LISTENING -> standby()
        NowStateKind.LISTENING_PAUSED -> standby(bluetoothOff = true)
        NowStateKind.EVENT_NEARBY -> standby(joinable = true)
        NowStateKind.NOT_FOUND_YET -> standby(code = true)
        NowStateKind.JOINING -> resolve(ScanPhaseKind.SENSING)
        NowStateKind.EVENT_FOUND -> resolve(ScanPhaseKind.EVENT_FOUND)
        NowStateKind.RECORDING -> resolve(ScanPhaseKind.RECORDING)
        NowStateKind.RECORDING_PAUSED -> resolve(ScanPhaseKind.RECORDING, bluetoothOff = true)
        NowStateKind.SIGNAL_LOST -> resolve(ScanPhaseKind.SIGNAL_LOST)
        NowStateKind.SENSING_CONTINUES -> resolve(ScanPhaseKind.IDLE, advertising = true)
        NowStateKind.SENSING_CONTINUES_PAUSED ->
            resolve(ScanPhaseKind.IDLE, bluetoothOff = true, advertising = true)
        NowStateKind.STOPPED -> resolve(ScanPhaseKind.IDLE, stopped = true)
        NowStateKind.SAVED -> resolve(ScanPhaseKind.IDLE, saved = true, stopped = true)
    }.also { check(it.kind == kind) { "$kind resolved to ${it.kind}" } }
}

internal fun resolve(
    phase: ScanPhaseKind,
    bluetoothOff: Boolean = false,
    code: Boolean = false,
    joinable: Boolean = false,
    saved: Boolean = false,
    stopped: Boolean = false,
    advertising: Boolean = false,
): NowState = resolveNowState(
    phase = phase,
    isBluetoothOff = bluetoothOff,
    offersCodeEntry = code,
    hasJoinableCandidate = joinable,
    hasSavedRecord = saved,
    isStopped = stopped,
    isAdvertising = advertising,
)

internal const val BLUETOOTH_SLOT = "(Bluetooth-off card goes here)"
internal const val HOW_SENSING_WORKS_SLOT = "(HOW SENSING WORKS goes here)"

internal val joinable = NowStateCandidate(
    eventCodeHashHex = "aaaa",
    name = "Design review",
    status = NowStateCandidate.Status.Joinable,
    validFromEpochSeconds = Instant.parse("2026-12-23T01:00:00Z").epochSecond,
    validUntilEpochSeconds = Instant.parse("2026-12-23T09:30:00Z").epochSecond,
)

internal fun candidate(hash: String, name: String?, status: NowStateCandidate.Status) =
    NowStateCandidate(eventCodeHashHex = hash, name = name, status = status)

@Composable
internal fun SampleStandby(
    state: NowState,
    onAction: (String) -> Unit,
    candidates: List<NowStateCandidate> = emptyList(),
    elapsedSeconds: Long = 7,
    omitsEvents: Boolean = false,
    codeEntryStyle: HomeStandbyCodeEntryStyle =
        if (state.kind == NowStateKind.NOT_FOUND_YET) HomeStandbyCodeEntryStyle.PRIMARY else HomeStandbyCodeEntryStyle.COMPACT,
) = NowStateStandbyContent(
    state = state,
    elapsedSeconds = elapsedSeconds,
    codeEntryStyle = codeEntryStyle,
    candidates = candidates,
    omitsEvents = omitsEvents,
    onJoin = { onAction("join:$it") },
    onEnterCode = { onAction("enterCode") },
    bluetoothWarning = { Text(BLUETOOTH_SLOT) },
    howSensingWorks = { Text(HOW_SENSING_WORKS_SLOT) },
)

@Composable
internal fun SampleLive(
    kind: NowStateKind,
    onAction: (String) -> Unit,
    recordCreated: Boolean = false,
    eventName: String = "Design review",
    metrics: NowStateMetrics = NowStateMetrics(recentDevices = 4, totalDevices = 12, elapsedSeconds = 754),
) = NowStateLiveContent(
    state = nowState(kind),
    eventName = eventName,
    recordCreated = recordCreated,
    metrics = metrics,
    onOpenDetails = { onAction("details") },
    bluetoothWarning = { Text(BLUETOOTH_SLOT) },
)

@Composable
internal fun SampleJoining(kind: NowStateKind, eventName: String?, onAction: (String) -> Unit) =
    NowStateJoiningContent(
        state = nowState(kind),
        eventName = eventName,
        onOpenDetails = { onAction("details") },
        bluetoothWarning = { Text(BLUETOOTH_SLOT) },
    )

@Composable
private fun SampleContinues(kind: NowStateKind, onAction: (String) -> Unit) = NowStateSensingContinuesContent(
    state = nowState(kind),
    onOpenDetails = { onAction("details") },
    bluetoothWarning = { Text(BLUETOOTH_SLOT) },
)

/** Every Now state, and the variants whose parts differ. */
internal val nowStateSamples: List<NowStateSample> = listOf(
    NowStateSample("listening") { SampleStandby(nowState(NowStateKind.LISTENING), it) },
    NowStateSample("listening-unjoinable-events") {
        SampleStandby(
            nowState(NowStateKind.LISTENING), it,
            candidates = listOf(
                candidate("bbbb", "Morning meetup", NowStateCandidate.Status.Checking),
                candidate("cccc", "Open studio", NowStateCandidate.Status.Retrying),
                candidate("dddd", null, NowStateCandidate.Status.NotRegistered),
                candidate("eeee", "Last week", NowStateCandidate.Status.NoLongerAvailable),
            ),
        )
    },
    NowStateSample("listening-paused") { SampleStandby(nowState(NowStateKind.LISTENING_PAUSED), it) },
    NowStateSample("event-nearby") {
        SampleStandby(
            nowState(NowStateKind.EVENT_NEARBY), it,
            candidates = listOf(joinable, candidate("bbbb", "Morning meetup", NowStateCandidate.Status.Checking)),
            omitsEvents = true,
        )
    },
    NowStateSample("not-found-yet") {
        SampleStandby(nowState(NowStateKind.NOT_FOUND_YET), it, elapsedSeconds = 65)
    },
    NowStateSample("joining") { SampleJoining(NowStateKind.JOINING, "Design review", it) },
    NowStateSample("joining-without-a-name") { SampleJoining(NowStateKind.JOINING, null, it) },
    NowStateSample("event-found") { SampleJoining(NowStateKind.EVENT_FOUND, "Design review", it) },
    NowStateSample("recording") { SampleLive(NowStateKind.RECORDING, it) },
    NowStateSample("recording-record-created") {
        SampleLive(NowStateKind.RECORDING, it, recordCreated = true)
    },
    NowStateSample("recording-paused") {
        SampleLive(NowStateKind.RECORDING_PAUSED, it, recordCreated = true)
    },
    NowStateSample("signal-lost") { SampleLive(NowStateKind.SIGNAL_LOST, it) },
    NowStateSample("sensing-continues") { SampleContinues(NowStateKind.SENSING_CONTINUES, it) },
    NowStateSample("sensing-continues-paused") { SampleContinues(NowStateKind.SENSING_CONTINUES_PAUSED, it) },
    NowStateSample("stopped-with-record") {
        NowStateStoppedContent(
            onViewRecord = { it("viewRecord") },
            onWhatWeSend = { it("whatWeSend") },
            onLookForEvents = { it("look") },
        )
    },
    NowStateSample("stopped-without-record") {
        NowStateStoppedContent(onViewRecord = null, onWhatWeSend = null, onLookForEvents = { it("look") })
    },
    NowStateSample("saved") {
        NowStateSavedContent(
            eventName = "Design review",
            onViewRecord = { it("viewRecord") },
            onLookForEvents = { it("look") },
            onWhatWeSend = { it("whatWeSend") },
        )
    },
)

internal fun nowStateSample(name: String): NowStateSample = nowStateSamples.single { it.name == name }

/**
 * What TalkBack is given, in reading order: one entry per element of the
 * merged tree, its label followed by its state and the traits in brackets.
 */
internal fun spokenElements(node: SemanticsNode): List<String> {
    val config = node.config
    val label = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
    val own = label?.let {
        buildString {
            append(it)
            config.getOrNull(SemanticsProperties.StateDescription)?.let { state -> append(", $state") }
            if (config.contains(SemanticsProperties.Heading)) append(" [heading]")
            if (config.getOrNull(SemanticsProperties.Role) == Role.Button) append(" [button]")
            if (config.contains(SemanticsProperties.Disabled)) append(" [disabled]")
        }
    }
    return listOfNotNull(own) + node.children.flatMap(::spokenElements)
}
