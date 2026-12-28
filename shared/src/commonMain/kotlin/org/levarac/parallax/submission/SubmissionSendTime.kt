package org.levarac.parallax.submission

/*
 * When the send time of a stored Observation is known, and when a screen may
 * show it. Moved from iOS `ReportSubmissionRuntime.swift` and
 * `ReportDetailView.swift`. Both apps store the time by the first rule. Only
 * iOS shows it today.
 *
 * The host reads its own clock just before each POST and stores the time in its
 * own record. The time is not an input here, because converting it could change
 * the stored value.
 */

/**
 * Whether the time read just before this POST is the send time of the
 * Observation.
 *
 * Only a verified receipt with status 201 says that this POST delivered it.
 * With 200 the operator already had it from an earlier POST. A receipt lookup
 * also ends with 200, so it never supplies a time.
 */
public fun submissionEstablishesSendTime(result: SubmissionResult): Boolean =
    result.isSuccess && result.receipt != null && result.statusCode == 201

/**
 * Whether a stored send time may be shown as the delivery time.
 *
 * The host also needs a stored time. An Observation accepted through a lookup
 * or saved by an older version has none.
 */
public fun isSubmissionSendTimeShown(
    isStopped: Boolean,
    isAccepted: Boolean,
    hasStoredReceipt: Boolean,
): Boolean = !isStopped && isAccepted && hasStoredReceipt
