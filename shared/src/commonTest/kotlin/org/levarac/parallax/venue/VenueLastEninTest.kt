package org.levarac.parallax.venue

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The last complete ENIN of an event, which no envelope covers, with the pack's verified schedule (beid#1269).
 *
 * At 300 seconds, ENIN 6,000,010 runs from 1,800,003,000 through 1,800,003,299. It is the last complete
 * one for each of the three ends below.
 */
class VenueLastEninTest {
    @Test
    fun fromTheLastCompleteEninThroughTheEndNoEnvelopeIsCurrent() {
        // On the last second of the ENIN, on the boundary after it, and inside the next ENIN.
        for (end in listOf(1_800_003_299L, 1_800_003_300L, 1_800_003_450L)) {
            for (clock in listOf(1_800_003_000L, 1_800_003_001L, 1_800_003_299L, end)) {
                assertBlocked("noCurrentEnvelope", evaluate(end, clock), "at $clock, end $end")
            }
            assertBlocked("expired", evaluate(end, end + 1), "after the end $end")
        }
    }

    @Test
    fun theSecondBeforeTheLastCompleteEninIsStillServed() {
        for (end in listOf(1_800_003_299L, 1_800_003_300L, 1_800_003_450L)) {
            val lease = assertNotNull(evaluate(end, 1_800_002_999, envelope(verifiedAt = 6_000_009)).lease, "end $end")
            assertEquals(6_000_009L, lease.currentEnin)
            assertEquals(1_800_003_000L, lease.stopAtUnixSeconds)
        }
    }

    @Test
    fun anEndThatLeavesTheEninIncompleteMovesTheLastCompleteOneBack() {
        // One second short of ENIN 6,000,010, so the last complete one is 6,000,009, from 1,800,002,700.
        val end = 1_800_003_298L
        val signed = VenueVerifiedScheduling(5_999_990, 6_000_009, 6_000_009, 300, 5_999_990)
        val schedule = assertNotNull(verifyVenueBundleSchedule(listOf(signed), EVENT_START, end).schedule)
        assertBlocked("envelopeRejected", evaluate(end, 1_800_002_699, schedule = schedule))
        assertBlocked("noCurrentEnvelope", evaluate(end, 1_800_002_700, schedule = schedule))
        assertBlocked("noCurrentEnvelope", evaluate(end, end, schedule = schedule))
        assertBlocked("expired", evaluate(end, end + 1, schedule = schedule))
    }

    @Test
    fun theEninLengthIsTheOneOfTheVerifiedEnvelopes() {
        // At 600 seconds the last complete ENIN of the same event is 3,000,004, from 1,800,002,400.
        val end = 1_800_003_299L
        val signed = VenueVerifiedScheduling(2_999_995, 3_000_004, 3_000_004, 600, 3_000_003)
        val schedule = assertNotNull(verifyVenueBundleSchedule(listOf(signed), EVENT_START, end).schedule)
        assertEquals(1_800_002_400L, evaluate(end, 1_800_002_399, signed, schedule).lease?.stopAtUnixSeconds)
        assertBlocked("envelopeRejected", evaluate(end, 1_800_002_399, schedule = schedule))
        assertBlocked("noCurrentEnvelope", evaluate(end, 1_800_002_400, schedule = schedule))
        assertBlocked("noCurrentEnvelope", evaluate(end, end, schedule = schedule))
        assertBlocked("expired", evaluate(end, end + 1, schedule = schedule))
    }

    @Test
    fun aRefusedPackIsStillRefusedUntilTheLastCompleteEnin() {
        for (clock in listOf(1_799_997_000L, 1_800_000_000L, 1_800_002_999L)) {
            assertBlocked("envelopeRejected", evaluate(1_800_003_299, clock), "at $clock")
        }
    }

    @Test
    fun theLeaseThatJustEndedIsNotReportedAsExpired() {
        // `expired` asks for a new verification, and in this ENIN none can succeed.
        val decision = evaluate(1_800_003_299, 1_800_003_000, envelope(verifiedAt = 6_000_009))
        assertBlocked("noCurrentEnvelope", decision)
    }

    @Test
    fun anEnvelopeThatBarnardVerifiedForThatEninIsServed() {
        // Barnard verifies none today. If that changes, this decision must not stand in the way.
        val verified = VenueVerifiedScheduling(5_999_990, 6_000_010, 6_000_011, 300, 6_000_010)
        assertEquals(1_800_003_300L, evaluate(1_800_003_299, 1_800_003_000, verified).lease?.stopAtUnixSeconds)
    }

    @Test
    fun noFurtherCheckIsPlanned() {
        val decision = evaluate(1_800_003_299, 1_800_003_000)
        assertBlocked("noCurrentEnvelope", decision)
        assertNull(
            venueRecheckWaitSeconds(
                decision.blockCode, decision.recheckAtUnixSeconds, broadcastWasStarted = true, packWasRefused = false,
                endsAtUnixSeconds = 1_800_003_300, nowUnixSeconds = 1_800_003_000,
            ),
        )
    }

    @Test
    fun aRefusalInTheLastCompleteEninDependsOnTheEventEnd() {
        val longer = assertNotNull(
            verifyVenueBundleSchedule(
                listOf(VenueVerifiedScheduling(5_999_990, 6_000_011, 6_000_011, 300, 5_999_990)),
                EVENT_START, 1_800_003_599,
            ).schedule,
        )
        for (clock in listOf(1_800_003_000L, 1_800_003_299L)) {
            assertBlocked("envelopeRejected", evaluate(1_800_003_599, clock, schedule = longer), "at $clock")
            assertBlocked("noCurrentEnvelope", evaluate(1_800_003_299, clock), "at $clock")
        }
        assertBlocked("expired", evaluate(1_800_003_299, 1_800_003_300))
    }

    private fun assertBlocked(code: String, decision: VenueCurrentLeaseDecision, message: String? = null) {
        assertNull(decision.lease, message)
        assertEquals(code, decision.blockCode, message)
        assertNull(decision.recheckAtUnixSeconds, message)
    }

    /** [verified] is null when Barnard refuses the envelope, as it does in the last complete ENIN. */
    private fun evaluate(
        end: Long,
        clock: Long,
        verified: VenueVerifiedScheduling? = null,
        schedule: VenueVerifiedSchedule = assertNotNull(
            verifyVenueBundleSchedule(listOf(envelope(verifiedAt = 5_999_990)), EVENT_START, end).schedule,
        ),
    ): VenueCurrentLeaseDecision =
        evaluateVenueCurrentLease(venueLeaseIdentityForWindow(EVENT_START, end), listOf(verified), clock, schedule)

    /** Covers the event up to its last complete ENIN, as far as a signed envelope can reach. */
    private fun envelope(verifiedAt: Long) = VenueVerifiedScheduling(5_999_990, 6_000_010, 6_000_010, 300, verifiedAt)

    private companion object {
        const val EVENT_START = 1_799_997_000L
    }
}
