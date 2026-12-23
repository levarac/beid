package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowDefinitionRuleTest {
    @Test
    fun theClosingTimeIsRoundedDownToTheWholeSecond() {
        assertEquals(1_800_000_000L, windowObservedAtEpochSeconds(1_800_000_000.0))
        assertEquals(1_800_000_000L, windowObservedAtEpochSeconds(1_800_000_000.999))
    }

    @Test
    fun theFirstAndTheLastSecondBelongToThePeriod() {
        assertFalse(knownDefinitionCoversWindow(FROM - 1, FROM, UNTIL))
        assertTrue(knownDefinitionCoversWindow(FROM, FROM, UNTIL))
        assertTrue(knownDefinitionCoversWindow(UNTIL, FROM, UNTIL))
        assertFalse(knownDefinitionCoversWindow(UNTIL + 1, FROM, UNTIL))
    }

    @Test
    fun anAnswerSignsOnlyTheWindowItsPeriodContains() {
        listOf(FROM - 1 to false, FROM to true, UNTIL to true, UNTIL + 1 to false).forEach { (observedAt, signs) ->
            val decision = windowDefinitionDecision(observedAt, FROM, UNTIL, null, observedAt + 30L * DAY)
            assertEquals(signs, decision.canSign, "observedAt=$observedAt")
            assertFalse(decision.hasNoDefinition)
            assertFalse(decision.isFinal, "a definition for another time says nothing about this window")
        }
    }

    @Test
    fun aSuccessfulAnswerWithoutAPeriodSignsNothing() {
        listOf<Pair<Long?, Long?>>(null to null, FROM to null, null to UNTIL).forEach { (from, until) ->
            val decision = windowDefinitionDecision(FROM, from, until, null, FROM)
            assertFalse(decision.canSign)
            assertFalse(decision.isFinal)
        }
    }

    @Test
    fun noDefinitionIsFinalOnlyMoreThan24HoursAfterTheClosingTime() {
        listOf("definition_validity_mismatch", "definition_not_found").forEach { code ->
            val atTheLimit = windowDefinitionDecision(FROM, null, null, code, FROM + DAY)
            assertFalse(atTheLimit.canSign)
            assertTrue(atTheLimit.hasNoDefinition, code)
            assertFalse(atTheLimit.isFinal, code)
            val after = windowDefinitionDecision(FROM, null, null, code, FROM + DAY + 1)
            assertFalse(after.canSign)
            assertTrue(after.isFinal, code)
        }
    }

    @Test
    fun aRegistryThatCannotBeReadIsNeverFinal() {
        listOf(
            "timeout", "rate_limited", "server_error", "http_error", "no_endpoint",
            "definition_http_error", "definition_hash_mismatch", "finalized_block_unavailable", "a_code_of_tomorrow",
        ).forEach { code ->
            val decision = windowDefinitionDecision(FROM, null, null, code, FROM + 365L * DAY)
            assertFalse(decision.canSign, code)
            assertFalse(decision.hasNoDefinition, code)
            assertFalse(decision.isFinal, code)
        }
    }

    @Test
    fun onlyAFailedChainReadStopsTheQuestionsForOtherWindows() {
        listOf("timeout", "rate_limited", "server_error", "http_error", "no_endpoint").forEach {
            assertTrue(isRegistryUnreachable(it), it)
        }
        listOf(
            null, "definition_http_error", "definition_key_set_http_error",
            "definition_validity_mismatch", "definition_not_found",
        ).forEach {
            assertFalse(isRegistryUnreachable(it), it)
        }
    }

    @Test
    fun inTheFirstHourAfterTheClosingAQuestionIsDueEveryTenMinutes() {
        assertTrue(isDefinitionQuestionDue(FROM, null, FROM), "never answered")
        assertFalse(isDefinitionQuestionDue(FROM, FROM, FROM))
        assertFalse(isDefinitionQuestionDue(FROM, FROM, FROM + 599L))
        assertTrue(isDefinitionQuestionDue(FROM, FROM, FROM + 600L))
    }

    @Test
    fun afterTheFirstHourAQuestionIsDueEveryHour() {
        val answeredAt = FROM + 5_000L
        assertFalse(isDefinitionQuestionDue(FROM, answeredAt, answeredAt + 600L))
        assertFalse(isDefinitionQuestionDue(FROM, answeredAt, answeredAt + 3_599L))
        assertTrue(isDefinitionQuestionDue(FROM, answeredAt, answeredAt + 3_600L))
    }

    /** The age of the window at the time of the question decides, not its age at the last answer. */
    @Test
    fun theLongerIntervalBeginsExactlyAnHourAfterTheClosing() {
        assertTrue(isDefinitionQuestionDue(FROM, FROM + 2_999L, FROM + 3_599L))
        assertFalse(isDefinitionQuestionDue(FROM, FROM + 2_999L, FROM + 3_600L))
        assertTrue(isDefinitionQuestionDue(FROM, FROM + 2_999L, FROM + 6_599L))
    }

    @Test
    fun aClockThatWasSetBackMakesAQuestionDue() {
        assertTrue(isDefinitionQuestionDue(FROM, FROM + 100L, FROM + 99L))
        assertTrue(isDefinitionQuestionDue(FROM, FROM + 5_000L, FROM + 4_999L))
    }

    private companion object {
        const val FROM = 1_800_000_000L
        const val UNTIL = 1_800_003_599L
        const val DAY = 86_400L
    }
}
