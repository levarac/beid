package org.levarac.parallax.venue

import org.levarac.parallax.registry.RegistryDefinitionRecord
import org.levarac.parallax.registry.RegistryEventContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * When a pack can first be served, with its verified schedule (beid#543).
 *
 * The fixture's event starts at 1,799,997,000, the first second of ENIN 5,999,990
 * at 300 seconds. Moved by 60 seconds, its first complete ENIN is 5,999,991, which
 * begins at 1,799,997,300.
 */
class VenueFirstEninTest {
    @Test
    fun startInsideAnEninIsNotStartedUntilTheNextEninBegins() {
        // Before validFrom, at validFrom, and in the last second before the boundary.
        for (clock in listOf(1_799_997_000L, 1_799_997_059L, 1_799_997_060L, 1_799_997_299L)) {
            assertNotStarted(recheckAt = 1_799_997_300, evaluate(MOVED_START, clock), "at $clock")
        }
        val lease = assertNotNull(evaluate(MOVED_START, 1_799_997_300, verified = envelope(5_999_991, 6_000_003)).lease)
        assertEquals(5_999_991L, lease.currentEnin)
        assertEquals(1_799_997_600L, lease.stopAtUnixSeconds)
    }

    @Test
    fun theCheckThatNotStartedPlansIsTheOneThatServes() {
        val clock = 1_799_997_050L
        val blocked = evaluate(MOVED_START, clock)
        val wait = venueRecheckWaitSeconds(
            blocked.blockCode, blocked.recheckAtUnixSeconds, broadcastWasStarted = true, packWasRefused = false,
            endsAtUnixSeconds = 1_800_003_300, nowUnixSeconds = clock,
        )
        assertEquals(250L, wait)
        assertNotNull(evaluate(MOVED_START, clock + 250, verified = envelope(5_999_991, 6_000_003)).lease)
    }

    @Test
    fun startOnAnEninBoundaryAnswersAsWithoutASchedule() {
        val first = envelope(5_999_990, 6_000_002)
        for (clock in listOf(1_799_996_999L, 1_799_997_000L, 1_799_997_299L)) {
            val verified = first.takeIf { clock >= 1_799_997_000 }
            val with = evaluate(FIXTURE_START, clock, verified)
            val without = evaluateVenueCurrentLease(identity(FIXTURE_START, FIXTURE_END), listOf(verified), clock)
            assertEquals(without.blockCode, with.blockCode, "at $clock")
            assertEquals(without.recheckAtUnixSeconds, with.recheckAtUnixSeconds, "at $clock")
            assertEquals(without.lease?.stopAtUnixSeconds, with.lease?.stopAtUnixSeconds, "at $clock")
        }
        assertNotStarted(recheckAt = 1_799_997_000, evaluate(FIXTURE_START, 1_799_996_999))
        assertEquals(1_799_997_300L, evaluate(FIXTURE_START, 1_799_997_000, first).lease?.stopAtUnixSeconds)
    }

    @Test
    fun clockThatGoesBackOverTheBoundaryNamesTheSameBoundaryAgain() {
        assertNotNull(evaluate(MOVED_START, 1_799_997_301, verified = envelope(5_999_991, 6_000_003)).lease)
        for (clock in listOf(1_799_997_299L, 1_799_997_296L, 1_799_997_030L)) {
            assertNotStarted(recheckAt = 1_799_997_300, evaluate(MOVED_START, clock), "back at $clock")
        }
    }

    @Test
    fun theEninLengthIsTheOneOfTheVerifiedEnvelopes() {
        // At 600 seconds the first complete ENIN is 2,999,996.
        val tenMinutes = listOf(VenueVerifiedScheduling(2_999_996, 3_000_004, 3_000_004, 600, 2_999_996))
        val schedule = assertNotNull(verifyVenueBundleSchedule(tenMinutes, MOVED_START, FIXTURE_END).schedule)
        val decision = evaluateVenueCurrentLease(
            identity(MOVED_START, FIXTURE_END), listOf(null), 1_799_997_300, schedule,
        )
        assertNotStarted(recheckAt = 1_799_997_600, decision)
    }

    @Test
    fun afterTheStartARefusedPackIsStillRefused() {
        val decision = evaluate(MOVED_START, 1_799_997_300)
        assertEquals("envelopeRejected", decision.blockCode)
        assertNull(decision.recheckAtUnixSeconds)
    }

    @Test
    fun eventThatEndsBeforeItsFirstCompleteEninIsExpiredAfterItsEnd() {
        // 60 to 200 seconds into ENIN 5,999,990. Barnard agrees to no envelope for such an event, so an
        // app refuses its pack at import. Shared alone must still not name a start for an event that is over.
        val end = 1_799_997_200L
        val schedule = assertNotNull(
            verifyVenueBundleSchedule(listOf(envelope(5_999_991, 5_999_992)), MOVED_START, end).schedule,
        )
        val decision = evaluateVenueCurrentLease(identity(MOVED_START, end), listOf(null), end + 1, schedule)
        assertEquals("expired", decision.blockCode)
        assertNull(decision.recheckAtUnixSeconds)
    }

    @Test
    fun withoutAScheduleTheAnswersStayAsTheyWere() {
        val moved = identity(MOVED_START, FIXTURE_END)
        assertNotStarted(recheckAt = 1_799_997_060, evaluateVenueCurrentLease(moved, listOf(null), 1_799_997_059))
        assertEquals("envelopeRejected", evaluateVenueCurrentLease(moved, listOf(null), 1_799_997_060).blockCode)
    }

    private fun assertNotStarted(recheckAt: Long, decision: VenueCurrentLeaseDecision, message: String? = null) {
        assertNull(decision.lease, message)
        assertEquals("notStarted", decision.blockCode, message)
        assertEquals(recheckAt, decision.recheckAtUnixSeconds, message)
    }

    /** [verified] is null when Barnard refuses the envelope, as it does before the first ENIN. */
    private fun evaluate(start: Long, clock: Long, verified: VenueVerifiedScheduling? = null): VenueCurrentLeaseDecision {
        val firstEnin = if (start == FIXTURE_START) 5_999_990L else 5_999_991L
        val schedule = verifyVenueBundleSchedule(
            listOf(envelope(firstEnin, 6_000_002), envelope(6_000_002, 6_000_010)), start, FIXTURE_END,
        ).schedule
        return evaluateVenueCurrentLease(identity(start, FIXTURE_END), listOf(verified), clock, assertNotNull(schedule))
    }

    private fun envelope(from: Long, to: Long) = VenueVerifiedScheduling(from, 6_000_010, to, 300, from)

    /** The fixture's identity with a record of another window. The window is all that the decision reads from it. */
    private fun identity(validFrom: Long, validUntil: Long): VenueBundleIdentity {
        val signed = venueLeaseIdentity()
        val record = venueLeaseVector().venueDefinitionRecord()
        val context = RegistryEventContext(
            schemaVersion = 1, registration = venueLeaseVector().venueRegistration(), definitionState = 1,
            latestSequence = 1,
            definitions = listOf(
                RegistryDefinitionRecord(
                    sequence = record.sequence, previousDefinitionDigestHex = record.previousDefinitionDigestHex,
                    definitionDigestHex = record.definitionDigestHex, validFrom = validFrom, validUntil = validUntil,
                    anchoredAt = record.anchoredAt,
                ),
            ),
        )
        return VenueBundleIdentity(signed.bundle, signed.definition, signed.readKey, context)
    }

    private companion object {
        const val FIXTURE_START = 1_799_997_000L
        const val MOVED_START = 1_799_997_060L
        const val FIXTURE_END = 1_800_003_299L
    }
}
