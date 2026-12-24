package org.levarac.beid.shared.report

import kotlin.math.floor

/*
 * Which Event Definition a closed observation window is signed with (beid#1150,
 * beid#1120).
 *
 * An event has one definition for each period of time, and the periods do not
 * overlap. The invariant: a window is signed only with the definition whose
 * period contains the time at which the window closed (`observedAt`), also when
 * it is signed much later. The first and the last second belong to a period.
 *
 * `shared` owns the comparison and what an answer of the registry means. The
 * host owns the clock, the storage of the windows and the registry request.
 */

/** The closing time as the signed observation carries it: whole seconds, rounded down. */
public fun windowObservedAtEpochSeconds(closedAtEpochSeconds: Double): Long =
    floor(closedAtEpochSeconds).toLong()

/** Whether a definition the host already has may sign a window. If not, the host asks the registry for [observedAt]. */
public fun knownDefinitionCoversWindow(
    observedAt: Long,
    validFrom: Long,
    validUntil: Long,
): Boolean = observedAt in validFrom..validUntil

/**
 * What an answer of the registry means for one window. If neither [canSign]
 * nor [isFinal] is set, the host keeps the window and asks again later.
 */
public class WindowDefinitionDecision internal constructor(
    /** The definition in the answer signs the window. */
    public val canSign: Boolean,
    /** The registry answered that there is no definition for this time. See [isDefinitionQuestionDue]. */
    public val hasNoDefinition: Boolean,
    /** The host keeps the window, but never asks for it or signs it again. */
    public val isFinal: Boolean,
)

/**
 * Decides on the answer to the question which definition is in force at
 * [observedAt]. [errorCode] is the wire name of the registry client, or `null`
 * for a successful answer with the period [answerValidFrom] to
 * [answerValidUntil].
 *
 * Two codes are an answer: the event has definitions but none for this time,
 * or it has none at all. A new definition can become visible some minutes
 * after its registration, so such an answer is final only when it arrives, at
 * [answeredAt], more than 24 hours after [observedAt]. The registry refuses a
 * definition that starts in the past, so a missing one cannot appear later.
 * [answeredAt] comes from the clock of the phone, as [observedAt] does, so a
 * clock that is set far ahead in between makes a window final too early.
 *
 * Every other code, also one this version does not know, means that the
 * registry could not be reached or read. It says nothing about the period and
 * is never final. The same holds for a successful answer whose period does not
 * contain [observedAt].
 */
public fun windowDefinitionDecision(
    observedAt: Long,
    answerValidFrom: Long?,
    answerValidUntil: Long?,
    errorCode: String?,
    answeredAt: Long,
): WindowDefinitionDecision = when (errorCode) {
    null -> WindowDefinitionDecision(
        canSign = answerValidFrom != null &&
            answerValidUntil != null &&
            knownDefinitionCoversWindow(observedAt, answerValidFrom, answerValidUntil),
        hasNoDefinition = false,
        isFinal = false,
    )
    "definition_validity_mismatch",
    "definition_not_found",
    -> WindowDefinitionDecision(
        canSign = false,
        hasNoDefinition = true,
        isFinal = answeredAt - observedAt > SECONDS_UNTIL_NO_DEFINITION_IS_FINAL,
    )
    else -> WindowDefinitionDecision(canSign = false, hasNoDefinition = false, isFinal = false)
}

/**
 * Whether [errorCode] says that the chain could not be reached at all. A
 * question for another window would fail in the same way, so the host stops
 * asking until its next occasion. A failed download of one signed definition
 * is not among these codes, because other windows can need another file.
 */
public fun isRegistryUnreachable(errorCode: String?): Boolean = when (errorCode) {
    "timeout",
    "rate_limited",
    "server_error",
    "http_error",
    "no_endpoint",
    -> true
    else -> false
}

/**
 * Whether the host may ask at [now] for the definition of a window that closed
 * at [observedAt]. [lastQuestionEndedAt] is `null` until the registry has
 * answered once that there is none. From then on it is the time at which the
 * last question for this window ended, with any answer or with a failure.
 *
 * In the first hour after the closing a question is due every ten minutes. An
 * event that is extended late becomes visible about 12 minutes after its
 * registration, and the reports should arrive before a short extension is
 * over. After that hour a question is due every hour. A session that goes on
 * after the end of the event closes a window every five minutes, and each of
 * them would otherwise make the host ask again for all earlier ones.
 *
 * A clock that was set back makes the question due, because the time since the
 * last question can no longer be measured.
 */
public fun isDefinitionQuestionDue(observedAt: Long, lastQuestionEndedAt: Long?, now: Long): Boolean {
    if (lastQuestionEndedAt == null || now < lastQuestionEndedAt) return true
    val interval = if (now - observedAt < ONE_HOUR_SECONDS) TEN_MINUTES_SECONDS else ONE_HOUR_SECONDS
    return now - lastQuestionEndedAt >= interval
}

private const val TEN_MINUTES_SECONDS = 10L * 60L
private const val ONE_HOUR_SECONDS = 60L * 60L
private const val SECONDS_UNTIL_NO_DEFINITION_IS_FINAL = 24L * 60L * 60L
