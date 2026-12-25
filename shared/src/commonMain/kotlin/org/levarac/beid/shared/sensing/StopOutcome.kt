package org.levarac.beid.shared.sensing

/** What an explicit Stop leaves behind, as both apps present it. */
public enum class StopOutcome {
    /** The attempted record is stored and its self-proof is signed. */
    SEALED,

    /** A record was due, but the attempted record is not in the store. */
    NO_RECORD_SAVED,

    /** Nothing to report: no record was due, an alert already explains the Stop, or the stored record is unsigned. */
    STOPPED,
}

/**
 * Decides what a Stop left behind, after the host has tried to finish the record.
 *
 * Only a stored record that is the attempted one counts as saved. A signature is
 * no evidence that the record was stored, and a missing signature is no evidence
 * that it was lost. An alert that already explains the Stop comes first.
 */
public fun stopOutcome(
    attemptedRecordId: String?,
    signedRecordId: String?,
    storedRecordId: String?,
    hasExplainingAlert: Boolean,
): StopOutcome = when {
    hasExplainingAlert || attemptedRecordId == null -> StopOutcome.STOPPED
    storedRecordId != attemptedRecordId -> StopOutcome.NO_RECORD_SAVED
    signedRecordId == attemptedRecordId -> StopOutcome.SEALED
    else -> StopOutcome.STOPPED
}
