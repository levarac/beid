package org.levarac.beid.shared.nowstate

import org.levarac.beid.shared.sensing.ScanPhaseKind

/**
 * The one state Now is in. Each value has one headline on screen; the text,
 * colors and symbols belong to the native screens.
 */
public enum class NowStateKind {
    /** Standby: waiting for a nearby event. */
    LISTENING,

    /** Standby with Bluetooth off, so discovery is paused. */
    LISTENING_PAUSED,

    /** Standby with at least one event that can be joined. */
    EVENT_NEARBY,

    /** Standby after the wait ran out: event-code entry is offered. */
    NOT_FOUND_YET,

    /** A join is under way and no event has been identified yet. */
    JOINING,

    /** The joined event was identified but is not confirmed yet; still joining. */
    EVENT_FOUND,

    RECORDING,

    /** Recording with Bluetooth off. */
    RECORDING_PAUSED,

    SIGNAL_LOST,

    /** No session is active, but this device is still advertising. */
    SENSING_CONTINUES,

    /** As [SENSING_CONTINUES], with Bluetooth off. */
    SENSING_CONTINUES_PAUSED,

    /** The last Stop ended the session and left no saved and signed Record. */
    STOPPED,

    /** The last Stop left a saved and signed Record. */
    SAVED,
}

/** What the state card on Now stands for; native maps each role to its style. */
public enum class NowCardRole {
    LISTENING,
    FOUND_OR_JOINING,
    SENSING,
    SIGNAL_LOST,
    NOT_FOUND_YET,
    SAVED,
}

/**
 * Everything a screen needs to choose Now's headline, card and Bluetooth
 * warning without looking at the inputs again.
 *
 * [card] is null when no card carries the state: after a plain Stop, and in
 * standby with Bluetooth off and nothing to join, where the warning is the only
 * card. The warning itself is reported by [showsBluetoothWarning] alone because
 * it can accompany another card.
 */
public class NowState internal constructor(
    public val kind: NowStateKind,
    public val card: NowCardRole?,
    public val showsBluetoothWarning: Boolean,
    public val isRecordingPaused: Boolean = kind == NowStateKind.RECORDING_PAUSED,
)

/**
 * Decides which state Now is in. The oracle is iOS `CollectionHomeView`.
 *
 * Order, first match wins:
 * 1. An active [phase] (anything but `IDLE`) decides alone; what an earlier Stop
 *    left behind and standby are ignored.
 * 2. [hasSavedRecord]: the last Stop left a saved and signed Record that is
 *    still stored.
 * 3. [isStopped]: an explicit Stop still holds discovery.
 * 4. [isAdvertising] or [isRadioPaused] while idle.
 * Radio recovery can outlast Bluetooth being off. Keep the active card and
 * pause its headline without asking the user to turn Bluetooth on again.
 * 5. Standby: [offersCodeEntry], then [hasJoinableCandidate], then
 *    [isBluetoothOff].
 *
 * [hasSavedRecord] and [isStopped] are separate because native holds them as
 * separate facts that are normally both true after a saved Stop; choosing
 * between them is part of this decision.
 *
 * [hasJoinableCandidate] counts only nearby events whose JOIN is enabled. The
 * sample demo event is not one: iOS shows it inside the listening state.
 */
public fun resolveNowState(
    phase: ScanPhaseKind,
    isBluetoothOff: Boolean,
    offersCodeEntry: Boolean,
    hasJoinableCandidate: Boolean,
    hasSavedRecord: Boolean,
    isStopped: Boolean,
    isAdvertising: Boolean,
    isRadioPaused: Boolean = false,
): NowState = when (phase) {
    ScanPhaseKind.SENSING ->
        if (isRadioPaused) {
            NowState(NowStateKind.SENSING_CONTINUES_PAUSED, NowCardRole.SENSING, isBluetoothOff)
        } else {
            NowState(NowStateKind.JOINING, NowCardRole.FOUND_OR_JOINING, showsBluetoothWarning = false)
        }

    ScanPhaseKind.EVENT_FOUND ->
        NowState(NowStateKind.EVENT_FOUND, NowCardRole.FOUND_OR_JOINING, isBluetoothOff, isRadioPaused)

    ScanPhaseKind.RECORDING ->
        NowState(
            if (isBluetoothOff || isRadioPaused) NowStateKind.RECORDING_PAUSED else NowStateKind.RECORDING,
            NowCardRole.SENSING,
            isBluetoothOff,
        )

    ScanPhaseKind.SIGNAL_LOST ->
        NowState(NowStateKind.SIGNAL_LOST, NowCardRole.SIGNAL_LOST, isBluetoothOff, isRadioPaused)

    ScanPhaseKind.IDLE -> when {
        hasSavedRecord -> NowState(NowStateKind.SAVED, NowCardRole.SAVED, showsBluetoothWarning = false)
        isStopped -> NowState(NowStateKind.STOPPED, card = null, showsBluetoothWarning = false)
        isAdvertising || isRadioPaused -> NowState(
            if (isBluetoothOff || isRadioPaused) NowStateKind.SENSING_CONTINUES_PAUSED else NowStateKind.SENSING_CONTINUES,
            NowCardRole.SENSING,
            isBluetoothOff,
        )
        else -> standbyState(isBluetoothOff, offersCodeEntry, hasJoinableCandidate)
    }
}

private fun standbyState(
    isBluetoothOff: Boolean,
    offersCodeEntry: Boolean,
    hasJoinableCandidate: Boolean,
): NowState = NowState(
    kind = when {
        offersCodeEntry -> NowStateKind.NOT_FOUND_YET
        hasJoinableCandidate -> NowStateKind.EVENT_NEARBY
        isBluetoothOff -> NowStateKind.LISTENING_PAUSED
        else -> NowStateKind.LISTENING
    },
    // The headline and the card have different orders: the code entry wins the
    // headline, but a joinable event always brings its own card.
    card = when {
        hasJoinableCandidate -> NowCardRole.FOUND_OR_JOINING
        isBluetoothOff -> null
        offersCodeEntry -> NowCardRole.NOT_FOUND_YET
        else -> NowCardRole.LISTENING
    },
    showsBluetoothWarning = isBluetoothOff,
)
