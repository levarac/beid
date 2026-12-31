package org.levarac.parallax.venue

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A test that has a counterpart in `VenueSignedServingViewModelTests` names it.
 */
class VenueRecheckTest {
    /** `testCheckAgainThatFailsKeepsWaitingAndTheStartedBroadcast`: a check at 304 seconds plans one at 334. */
    @Test
    fun aStartedBroadcastWithoutAnAnswerIsCheckedAgainAfterThirtySeconds() {
        assertEquals(30L, wait("registryUnavailable", now = NOW))
        assertEquals(30L, wait("registryUnavailable", now = NOW + 304))
    }

    @Test
    fun theLastWaitEndsWithThePackAndNoneFollowsIt() {
        listOf(
            // seconds until the end, wait
            31L to 30L,
            30L to 30L,
            29L to 29L,
            2L to 2L,
            1L to 1L,
            0L to null,
            // `testAPackThatEndsDuringAFailedCheckIsReplacedByANewerOneOrEndsTheInterruption`
            -10L to null,
        ).forEach { (left, expected) ->
            assertEquals(expected, wait("registryUnavailable", endsAt = NOW + left), "$left seconds left")
        }
    }

    @Test
    fun anUnknownEndDoesNotLimitTheWait() {
        assertEquals(30L, wait("registryUnavailable", endsAt = null))
    }

    /** `testAFailedCheckWithoutAClockIsRepeatedAfterThirtySeconds` */
    @Test
    fun theThirtySecondsNeedNoClock() {
        assertEquals(30L, wait("registryUnavailable", now = null))
        assertEquals(30L, wait("registryUnavailable", endsAt = null, now = null))
    }

    /** `testUnreachableRegistryBeforeStartPlansNoCheck` and `testAFailedCheckAfterARefusalIsNotRepeated` */
    @Test
    fun withoutAnAnswerOnlyAStartedBroadcastThatWasNotRefusedIsCheckedAgain() {
        assertNull(wait("registryUnavailable", started = false))
        assertNull(wait("registryUnavailable", refused = true))
        assertNull(wait("registryUnavailable", started = false, now = null))
        assertNull(wait("registryUnavailable", refused = true, now = null))
    }

    /** `testAPermitThatStartsLaterContinuesTheBroadcastByTimeOrByCheckAgain` waits until 305 seconds. */
    @Test
    fun notStartedIsCheckedAgainAtTheTimeItNames() {
        for (started in listOf(true, false)) {
            assertEquals(5L, wait("notStarted", recheckAt = NOW + 305, started = started, now = NOW + 300))
            assertEquals(1L, wait("notStarted", recheckAt = NOW + 305, started = started, now = NOW + 304))
            // Neither the 30 seconds nor the end of the pack limits this wait.
            assertEquals(86_400L, wait("notStarted", recheckAt = NOW + 86_400, started = started))
        }
    }

    /** `testAStartTimeThatPassesDuringTheCheckIsCheckedAgain` and `testW19NonfutureNotStartedDoesNotArmAnImmediateLoop` */
    @Test
    fun aStartTimeThatHasPassedIsCheckedAgainOnlyForAStartedBroadcast() {
        for (passed in listOf(0L, 1L, 500L)) {
            assertEquals(1L, wait("notStarted", recheckAt = NOW - passed), "$passed seconds ago")
            assertNull(wait("notStarted", recheckAt = NOW - passed, started = false), "$passed seconds ago")
        }
    }

    @Test
    fun notStartedNeedsItsTimeAndAClock() {
        assertNull(wait("notStarted", recheckAt = null))
        assertNull(wait("notStarted", recheckAt = NOW + 305, now = null))
    }

    /** A refusal before `notStarted` ends neither wait on iOS. */
    @Test
    fun notStartedAfterARefusalKeepsItsTime() {
        assertEquals(305L, wait("notStarted", recheckAt = NOW + 305, refused = true))
        assertEquals(1L, wait("notStarted", recheckAt = NOW, refused = true))
    }

    @Test
    fun onlyAnInconclusiveCheckOfAStartedBroadcastIsRepeated() {
        val inconclusive = listOf(
            "registry_unavailable", "registry_source_mismatch", "definition_not_registered", "malformed_or_out_of_bounds",
        )
        for (code in inconclusive) {
            assertEquals(30L, wait(code), code)
            assertNull(wait(code, started = false), code)
            assertNull(wait(code, refused = true), code)
            assertEquals(5L, wait(code, endsAt = NOW + 5), code)
            assertNull(wait(code, endsAt = NOW), code)
        }
        for (code in listOf("invalid_definition", "deployment_mismatch", "handoff_mismatch", "gated_event_unsupported")) {
            assertNull(wait(code), code)
        }
    }

    @Test
    fun noOtherCodeIsCheckedAgain() {
        for (code in listOf("clockUnavailable", "staleDefinition", "expired", "noCurrentEnvelope", "envelopeRejected", "unknown", null)) {
            assertNull(wait(code), "$code")
            assertNull(wait(code, recheckAt = NOW + 305), "$code")
        }
    }

    private fun wait(
        blockCode: String?,
        recheckAt: Long? = null,
        started: Boolean = true,
        refused: Boolean = false,
        endsAt: Long? = NOW + 3_600,
        now: Long? = NOW,
    ): Long? = venueRecheckWaitSeconds(blockCode, recheckAt, started, refused, endsAt, now)

    private companion object {
        const val NOW = 1_800_000_000L
    }
}
