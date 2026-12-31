package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The whole table of iOS `SensingStopFlowTests`
 * `testStopPresentationRequiresADurableMatchingRecordAndGivesAlertsPriority`.
 * iOS `.dismiss` is [StopOutcome.STOPPED].
 */
class StopOutcomeTest {
    private val attempted = "attempted"
    private val other = "other"
    private val anySignature = listOf(null, attempted, other)

    @Test
    fun aRecordThatIsNotStoredWasNotSavedWhateverWasSigned() {
        for (signed in anySignature) {
            assertEquals(StopOutcome.NO_RECORD_SAVED, stopOutcome(attempted, signed, null, false), "signed $signed")
        }
    }

    @Test
    fun anotherStoredRecordDoesNotStandInForTheAttemptedOne() {
        for (signed in anySignature) {
            assertEquals(StopOutcome.NO_RECORD_SAVED, stopOutcome(attempted, signed, other, false), "signed $signed")
        }
    }

    @Test
    fun aStoredRecordIsSealedOnlyByItsOwnSignature() {
        assertEquals(StopOutcome.STOPPED, stopOutcome(attempted, null, attempted, false))
        assertEquals(StopOutcome.SEALED, stopOutcome(attempted, attempted, attempted, false))
        assertEquals(StopOutcome.STOPPED, stopOutcome(attempted, other, attempted, false))
    }

    @Test
    fun anExplainingAlertIsTheOnlyExplanation() {
        for (signed in anySignature) {
            for (stored in listOf(null, attempted, other)) {
                assertEquals(
                    StopOutcome.STOPPED,
                    stopOutcome(attempted, signed, stored, true),
                    "signed $signed, stored $stored",
                )
            }
        }
    }

    @Test
    fun stoppingBeforeARecordWasDueIsAnOrdinaryStop() {
        assertEquals(StopOutcome.STOPPED, stopOutcome(null, null, null, false))
    }
}
