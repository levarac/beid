package org.levarac.beid.shared.sensing

/** What the app does when the person asks to stop sensing. */
public enum class StopRequest {
    /** Nothing was detected yet, so there is nothing to ask about. The session ends at once. */
    STOP_NOW,

    /** Ask first. The session has no Record yet. */
    ASK_WITHOUT_RECORD,

    /** Ask first. The session has a Record. */
    ASK_WITH_RECORD,
}

/** Decides whether a Stop asks first, and what the question may say about a Record. */
public fun stopRequest(currentPhase: ScanPhaseKind, currentRecordId: String?): StopRequest = when {
    !currentPhase.isAfterADetection -> StopRequest.STOP_NOW
    currentRecordId == null -> StopRequest.ASK_WITHOUT_RECORD
    else -> StopRequest.ASK_WITH_RECORD
}

/**
 * Whether the question that was asked still is about the running session. An
 * answer to any other question must not stop anything.
 *
 * The event must be the same one. The host passes what identifies it and never
 * its name, which can arrive later. A Record that existed when the question was
 * asked must still be the same Record. If none existed, one that was created
 * meanwhile belongs to the session that the person wants to stop.
 */
public fun stopStillApplies(
    askedEventId: String,
    askedRecordId: String?,
    currentPhase: ScanPhaseKind,
    currentEventId: String?,
    currentRecordId: String?,
): Boolean =
    currentPhase.isAfterADetection &&
        currentEventId == askedEventId &&
        (askedRecordId == null || currentRecordId == askedRecordId)

private val ScanPhaseKind.isAfterADetection: Boolean
    get() = when (this) {
        ScanPhaseKind.EVENT_FOUND, ScanPhaseKind.RECORDING, ScanPhaseKind.SIGNAL_LOST -> true
        ScanPhaseKind.IDLE, ScanPhaseKind.SENSING -> false
    }
