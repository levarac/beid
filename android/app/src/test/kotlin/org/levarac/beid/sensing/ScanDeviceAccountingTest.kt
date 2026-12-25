package org.levarac.beid.sensing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScanDeviceAccountingTest {

    @Test
    fun coPresenceCountsDistinctRpidsWithinTheSameWindow() {
        val accounting = ScanDeviceAccounting()
        accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = null)
        accounting.record(enin = 1, rpid = "rpid-b", detectedDisplayId = null)
        accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = null)

        assertEquals(2, accounting.coPresentDeviceCount)
    }

    @Test
    fun coPresenceClearsAtAWindowBoundaryBeforeCountingTheNewDetection() {
        val accounting = ScanDeviceAccounting()
        accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = null)
        accounting.record(enin = 1, rpid = "rpid-b", detectedDisplayId = null)

        accounting.record(enin = 2, rpid = "rpid-a-rotated", detectedDisplayId = null)

        assertEquals(1, accounting.coPresentDeviceCount, "a lingering device's rotated rpid must not carry into the new window")
    }

    @Test
    fun distinctDeviceCountIsKeyedOnNormalizedDisplayIdAndExcludesNulls() {
        val accounting = ScanDeviceAccounting()

        val firstChanged = accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = "ABCD")
        assertTrue(firstChanged)
        assertEquals(1, accounting.distinctDeviceCount)

        // Same device, different case and a rotated rpid: must not double-count.
        val duplicateChanged = accounting.record(enin = 2, rpid = "rpid-a-rotated", detectedDisplayId = "abcd")
        assertFalse(duplicateChanged)
        assertEquals(1, accounting.distinctDeviceCount)

        // No display id (Barnard B003 unavailable): excluded entirely, never falls back to rpid.
        val unidentifiedChanged = accounting.record(enin = 2, rpid = "rpid-c", detectedDisplayId = null)
        assertFalse(unidentifiedChanged)
        assertEquals(1, accounting.distinctDeviceCount)

        val secondDeviceChanged = accounting.record(enin = 2, rpid = "rpid-d", detectedDisplayId = "EF01")
        assertTrue(secondDeviceChanged)
        assertEquals(2, accounting.distinctDeviceCount)
    }

    @Test
    fun resetClearsBothCountersAndTheWindowBoundary() {
        val accounting = ScanDeviceAccounting()
        accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = "ABCD")

        accounting.reset()

        assertEquals(0, accounting.coPresentDeviceCount)
        assertEquals(0, accounting.distinctDeviceCount)
        // Re-observing the same enin after a reset must still count fresh (no stale window boundary).
        accounting.record(enin = 1, rpid = "rpid-a", detectedDisplayId = "ABCD")
        assertEquals(1, accounting.coPresentDeviceCount)
    }

    /**
     * `firstWindowEnin`/`lastWindowEnin`, the lowest and the highest window
     * observed, feed the self-proof ENIN range (beid#125) — mirrors iOS's
     * `SensingCoordinator.firstWindowEnin`/`lastWindowEnin`, updated at the same co-presence window boundary this
     * class already detects for [ScanDeviceAccounting.record]'s own
     * bookkeeping (not a second, independent shared-decision call site).
     */
    @Test
    fun windowEninRangeIsUnsetBeforeAnyDetection() {
        val accounting = ScanDeviceAccounting()

        assertEquals(null, accounting.firstWindowEnin)
        assertEquals(null, accounting.lastWindowEnin)
    }

    @Test
    fun windowEninRangeFollowsAClockThatMovesForward() =
        assertRangeAfterEach(10L to (10L to 10L), 10L to (10L to 10L), 12L to (10L to 12L))

    @Test
    fun windowEninRangeStartsAtAWindowOneBelowTheFirst() =
        assertRangeAfterEach(7L to (7L to 7L), 6L to (6L to 7L))

    @Test
    fun windowEninRangeStartsAtAWindowFarBelowTheFirst() =
        assertRangeAfterEach(6_000_000L to (6_000_000L to 6_000_000L), 0L to (0L to 6_000_000L))

    @Test
    fun windowEninRangeKeepsBothEndsWhenTheClockMovesForwardAgain() =
        assertRangeAfterEach(
            7L to (7L to 7L), 9L to (7L to 9L), 6L to (6L to 9L), 8L to (6L to 9L), 10L to (6L to 10L),
        )

    /** Each step is a detected ENIN and the range expected after it. */
    private fun assertRangeAfterEach(vararg steps: Pair<Long, Pair<Long, Long>>) {
        val accounting = ScanDeviceAccounting()
        for ((enin, range) in steps) {
            accounting.record(enin = enin, rpid = "rpid", detectedDisplayId = null)
            assertEquals<Pair<Long?, Long?>>(
                range, accounting.firstWindowEnin to accounting.lastWindowEnin, "after ENIN $enin",
            )
        }
    }

    @Test
    fun aWindowSeenAgainAfterTheClockMovedBackCountsItsPeersFresh() {
        val accounting = ScanDeviceAccounting()
        accounting.record(enin = 7, rpid = "rpid-a", detectedDisplayId = null)
        accounting.record(enin = 7, rpid = "rpid-b", detectedDisplayId = null)
        accounting.record(enin = 6, rpid = "rpid-c", detectedDisplayId = null)
        assertEquals(1, accounting.coPresentDeviceCount)
        accounting.record(enin = 7, rpid = "rpid-a", detectedDisplayId = null)
        assertEquals(1, accounting.coPresentDeviceCount, "the boundary is the last window seen, not an end of the range")
    }

    @Test
    fun resetClearsTheWindowEninRange() {
        val accounting = ScanDeviceAccounting()
        accounting.record(enin = 10, rpid = "rpid-a", detectedDisplayId = null)

        accounting.reset()

        assertEquals(null, accounting.firstWindowEnin)
        assertEquals(null, accounting.lastWindowEnin)
    }
}
