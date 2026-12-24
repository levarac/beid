package org.levarac.beid.shared.report

/**
 * What the person has decided about sending observations, and whether to ask
 * now (beid#951). The rules are those of iOS, which still has its own copy in
 * `ReportSubmissionRuntime.swift` and `SensingCoordinator.swift`.
 *
 * Without [isAllowed] an app contacts no operator, neither to send an
 * observation nor to look up a receipt. The observations stay stored.
 *
 * [isAsking] means that a stored report is due and the permission is missing.
 */
public class SendingChoice internal constructor(
    public val isAllowed: Boolean,
    public val isAsking: Boolean,
    internal val isQuietForSession: Boolean,
)

public fun sendingChoiceAtStart(isAllowed: Boolean): SendingChoice =
    SendingChoice(isAllowed = isAllowed, isAsking = false, isQuietForSession = false)

/**
 * The answer given before joining an event. A "no" also covers the session
 * that follows, so the reports of that session do not ask again.
 */
public fun sendingChoiceAfterJoinAnswer(choice: SendingChoice, allows: Boolean): SendingChoice =
    SendingChoice(
        isAllowed = choice.isAllowed || allows,
        isAsking = false,
        isQuietForSession = !allows,
    )

/** A stored report is due. */
public fun sendingChoiceWhenReportWaits(choice: SendingChoice): SendingChoice {
    if (choice.isAllowed || choice.isAsking || choice.isQuietForSession) return choice
    return SendingChoice(isAllowed = false, isAsking = true, isQuietForSession = false)
}

/** A session has ended, or a join has failed. From here on a waiting report asks again. */
public fun sendingChoiceAfterSession(choice: SendingChoice): SendingChoice =
    SendingChoice(isAllowed = choice.isAllowed, isAsking = choice.isAsking, isQuietForSession = false)

/** The answer to the question outside a join. During a session a "no" lasts until its end. */
public fun sendingChoiceAfterAnswer(choice: SendingChoice, allows: Boolean, isInSession: Boolean): SendingChoice =
    SendingChoice(
        isAllowed = choice.isAllowed || allows,
        isAsking = false,
        isQuietForSession = !allows && isInSession && (choice.isAsking || choice.isQuietForSession),
    )

/** The person has turned sending off. */
public fun sendingChoiceAfterWithdrawal(isInSession: Boolean): SendingChoice =
    SendingChoice(isAllowed = false, isAsking = false, isQuietForSession = isInSession)
