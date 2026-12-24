package org.levarac.parallax.submission

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StoredObservationDefinitionTest {
    /** The reference bytes are those of `MutualSensingObservationTest`, whose payload contains a `null` claim. */
    @Test
    fun theTimeAndTheDefinitionComeFromTheSignedBytes() {
        val definition = assertNotNull(read(REFERENCE))

        assertEquals(1_800_000_000L, definition.observedAtEpochSeconds)
        assertEquals("22".repeat(32), definition.eventDefinitionDigestHex)
    }

    @Test
    fun anotherTimeAndAnotherDefinitionAreRead() {
        val definition = assertNotNull(
            read(REFERENCE.replace("061a6b49d200", "061a6b49d32b").replace("22".repeat(32), "2a".repeat(32))),
        )

        assertEquals(1_800_000_299L, definition.observedAtEpochSeconds)
        assertEquals("2a".repeat(32), definition.eventDefinitionDigestHex)
    }

    @Test
    fun bytesOfAnotherShapeAreRefused() {
        listOf(
            "f6",
            "d1" + REFERENCE.drop(2),
            REFERENCE.dropLast(2),
            REFERENCE + "00",
            // A payload that does not start with the digest, and one that is not a map of five fields.
            REFERENCE.replace("a5015820", "a5025820"),
            REFERENCE.replace("a5015820", "a4015820"),
        ).forEach { assertNull(read(it), it) }
    }

    private fun read(hex: String): StoredObservationDefinition? =
        storedObservationDefinition(assertNotNull(restoreStoredObservation(hex), hex))

    private companion object {
        const val REFERENCE =
            "d2845839a301382e0378286170706c69636174696f6e2f766e642e6c6576617261632e6f62736572766174696f6e2b63626f72" +
                "04485ef036280edf16eba0590109a80101025000112233445566778899aabbccddeeff0378196c6576617261632e6d757475" +
                "616c2d73656e73696e672f7631045820212121212121212121212121212121212121212121212121212121212121212105" +
                "58210279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798061a6b49d200075101101010101010" +
                "10101010101010101010085875a50158202222222222222222222222222222222222222222222222222222222222222222" +
                "021a005b8d8003825101111111111111111111111111111111115101222222222222222222222222222222220" +
                "4f6055820abababababababababababababababababababababababababababababababab5840d9b39668ed2e92db7226461f" +
                "059a1ecd06a732bd5bfdae0b23d43390a8025349462b3ecfaa8305881ad1a8b8960e9f3f1e6770683e0c178543613de942c8" +
                "b765"
    }
}
