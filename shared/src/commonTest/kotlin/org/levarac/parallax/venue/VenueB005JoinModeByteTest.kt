package org.levarac.parallax.venue

import org.levarac.parallax.registry.EventJoinMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ported from the iOS testBarnardJoinModeMapsOpenAndGatedAndFailsClosedOnNil (beid#999). */
class VenueB005JoinModeByteTest {
    @Test
    fun openAndGatedMapToTheirB005BytesAndNoModeHasNone() {
        assertEquals(0, venueB005JoinModeByte(EventJoinMode.OPEN))
        assertEquals(1, venueB005JoinModeByte(EventJoinMode.GATED))
        assertNull(venueB005JoinModeByte(null))
    }

    @Test
    fun everyJoinModeHasAByte() {
        assertEquals(EventJoinMode.entries.size, EventJoinMode.entries.mapNotNull(::venueB005JoinModeByte).toSet().size)
    }
}
