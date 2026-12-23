package org.levarac.parallax.submission

import kotlin.test.Test
import kotlin.test.assertEquals

/** `SubmissionClientTest` covers [submissionEstablishesSendTime] with real client results. */
class SubmissionSendTimeTest {
    @Test
    fun aSendTimeIsShownOnlyForAnAcceptedReportWithAReceiptThatDidNotStop() {
        val flags = listOf(false, true)
        for (isStopped in flags) for (isAccepted in flags) for (hasStoredReceipt in flags) {
            val state = listOf(isStopped, isAccepted, hasStoredReceipt)
            assertEquals(
                state == listOf(false, true, true),
                isSubmissionSendTimeShown(isStopped, isAccepted, hasStoredReceipt),
                "stopped, accepted, receipt: $state",
            )
        }
    }
}
