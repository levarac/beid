package org.levarac.parallax.observation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Known-answer tests for [Secp256k1.verify] and
 * [Secp256k1.isValidCompressedPublicKey].
 *
 * The Wycheproof bitcoin variant requires low s, as this verifier does. Its
 * DER-only cases cannot be expressed through a compact r || s API and are
 * left out by the converter; the fixture header lists what was skipped and why.
 */
class Secp256k1KnownAnswerTest {
    @Test
    fun wycheproofBitcoinVectorsGiveTheExpectedDecision() {
        val lines = readVectorResource(WYCHEPROOF).lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .toList()
        assertEquals(232, lines.size, "the converted Wycheproof fixture changed size")
        var valid = 0
        val mismatches = mutableListOf<String>()
        for (line in lines) {
            val (tcId, key, digest, r, s, expected) = line.split(' ')
            val accepted = Secp256k1.verify(
                digest = digest.hexBytes(),
                signature = CompactEs256kSignature(r.hexBytes(), s.hexBytes()),
                publicKey = key.hexBytes(),
            )
            if (accepted) valid++
            if (accepted != (expected == "valid")) mismatches += "tcId $tcId expected $expected"
        }
        assertEquals(emptyList(), mismatches)
        assertEquals(162, valid)
    }

    @Test
    fun boundaryScalarsAndKeysAreDecidedLikeTheSpec() {
        val key = GENERATOR_COMPRESSED.hexBytes()
        val digest = ByteArray(32) { 0x11 }
        val (r, s) = KNOWN_SIGNATURE
        assertTrue(Secp256k1.verify(KNOWN_DIGEST.hexBytes(), signature(r, s), KNOWN_KEY.hexBytes()))
        // r and s must lie in [1, n - 1], and s must be at most n / 2.
        for ((badR, badS) in listOf(ZERO to s, r to ZERO, ORDER to s, r to ORDER, MAX to s, r to MAX, r to HALF_ORDER_PLUS_ONE)) {
            assertFalse(Secp256k1.verify(KNOWN_DIGEST.hexBytes(), signature(badR, badS), KNOWN_KEY.hexBytes()), "$badR $badS")
        }
        // Malformed digests and keys are rejected rather than thrown.
        assertFalse(Secp256k1.verify(ByteArray(31), signature(r, s), key))
        assertFalse(Secp256k1.verify(digest, signature(r, s), key.copyOf(32)))
        assertFalse(Secp256k1.verify(digest, signature(r, s), byteArrayOf(4) + key.copyOfRange(1, 33)))
        assertTrue(Secp256k1.isValidCompressedPublicKey(key))
        assertTrue(Secp256k1.isValidCompressedPublicKey(byteArrayOf(3) + key.copyOfRange(1, 33)))
        assertFalse(Secp256k1.isValidCompressedPublicKey(byteArrayOf(4) + key.copyOfRange(1, 33)))
        assertFalse(Secp256k1.isValidCompressedPublicKey(byteArrayOf(2) + FIELD_PRIME.hexBytes()))
        // x = 5 has no y on the curve: 5^3 + 7 = 132 is not a square mod p.
        assertFalse(Secp256k1.isValidCompressedPublicKey(byteArrayOf(2) + ByteArray(31) + byteArrayOf(5)))
        assertFalse(Secp256k1.isValidCompressedPublicKey(key.copyOf(34)))
    }

    private fun signature(r: String, s: String) = CompactEs256kSignature(r.hexBytes(), s.hexBytes())

    private operator fun <T> List<T>.component6(): T = this[5]

    private fun String.hexBytes(): ByteArray = ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private companion object {
        const val WYCHEPROOF = "vectors/upstream/wycheproof-ecdsa-secp256k1-sha256-bitcoin.txt"
        const val GENERATOR_COMPRESSED = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val FIELD_PRIME = "fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"
        const val ORDER = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141"
        const val HALF_ORDER_PLUS_ONE = "7fffffffffffffffffffffffffffffff5d576e7357a4501ddfe92f46681b20a1"
        const val ZERO = "0000000000000000000000000000000000000000000000000000000000000000"
        const val MAX = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"

        // The first valid (low-s) case of the converted Wycheproof file.
        val KNOWN_KEY: String
        val KNOWN_DIGEST: String
        val KNOWN_SIGNATURE: Pair<String, String>

        init {
            val line = readVectorResource(WYCHEPROOF).lineSequence()
                .first { !it.startsWith("#") && it.endsWith(" valid") }
                .split(' ')
            KNOWN_KEY = line[1]
            KNOWN_DIGEST = line[2]
            KNOWN_SIGNATURE = line[3] to line[4]
        }
    }
}
