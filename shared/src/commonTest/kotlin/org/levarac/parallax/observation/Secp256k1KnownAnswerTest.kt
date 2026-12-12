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

    /**
     * Valid signatures at the verifier's edges, built from the signature side
     * with plain integer arithmetic outside this module: pick R, r, s and the
     * digest z, then the key Q = r^-1 (sR - zG), so that u1 G + u2 Q = R.
     * Each rejected case uses a key built the same way, so the ECDSA equation
     * holds and only the rule named in the case refuses it.
     */
    @Test
    fun validSignaturesAtTheEdgesVerifyAndTheirOutOfRangeTwinsDoNot() {
        val edges = listOf(
            "largest low s, s = floor(n / 2), verifies" to Edge("0229526c14182d8befb9b4ec299c7163dad9aca9b3ae2db5736d042ece39823f6d", "a02bff2f31bfa6af28b58ab4d47a9a78c4e08e67b822b63b4e6980ee651011cb", "ddfc627f6c9357e5357f36d7854c92e6628dfd68e353f7aea8caa806c7897866", "7fffffffffffffffffffffffffffffff5d576e7357a4501ddfe92f46681b20a0", true),
            "smallest high s, s = floor(n / 2) + 1, is rejected" to Edge("02b769f506027435266e38374bfaba505fd0421d84d574e7927be4377d9b4de353", "a02bff2f31bfa6af28b58ab4d47a9a78c4e08e67b822b63b4e6980ee651011cb", "ddfc627f6c9357e5357f36d7854c92e6628dfd68e353f7aea8caa806c7897866", "7fffffffffffffffffffffffffffffff5d576e7357a4501ddfe92f46681b20a1", false),
            "digest = n (reduces to 0) verifies" to Edge("0286af84a25b2f84e9a2c82573c14dd06ab9be158a384c4c44a15459c274907535", "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", "1c4946ad7464f61b2ccc62f773d1c65b1e97d40f4c9608db56041d0869909f19", "0098ecdb9d4615766cd44f91fda536a3a434d6f9e7fb3f46c9374388167dd69b", true),
            "digest = n + 1 verifies" to Edge("028def2eb7eb3eb8b2ee4d549ef46ec7c4783d24ffa534ea14c2cec7160e9ad6e3", "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364142", "1c4946ad7464f61b2ccc62f773d1c65b1e97d40f4c9608db56041d0869909f19", "0098ecdb9d4615766cd44f91fda536a3a434d6f9e7fb3f46c9374388167dd69b", true),
            "digest = 2^256 - 1 verifies" to Edge("03193a205704092c7f41bd33cdbf6fd812e15bc91ce0404bfd87f6d00d96bb119b", "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", "1c4946ad7464f61b2ccc62f773d1c65b1e97d40f4c9608db56041d0869909f19", "0098ecdb9d4615766cd44f91fda536a3a434d6f9e7fb3f46c9374388167dd69b", true),
            "point x = n + 2 verifies with r = x - n" to Edge("0342e6c6187164ba564b85e98a5a1bf6bf642e0d2fa348e76d6ea6b402cea85c9e", "95c43054d031f0fbc96d793e37c6f9aa9a1dfac40445af0491d644844a8f8e61", "0000000000000000000000000000000000000000000000000000000000000002", "4debf9c53ddab6b5edb6ce2f0d8eb596c8965f789eb22b5a9059e86a9d97fce7", true),
            "point x = n + 2 is rejected with r = x, which is out of range" to Edge("0342e6c6187164ba564b85e98a5a1bf6bf642e0d2fa348e76d6ea6b402cea85c9e", "95c43054d031f0fbc96d793e37c6f9aa9a1dfac40445af0491d644844a8f8e61", "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364143", "4debf9c53ddab6b5edb6ce2f0d8eb596c8965f789eb22b5a9059e86a9d97fce7", false),
        )
        for ((name, edge) in edges) {
            assertEquals(
                edge.valid,
                Secp256k1.verify(edge.digest.hexBytes(), signature(edge.r, edge.s), edge.key.hexBytes()),
                name,
            )
        }
    }

    private class Edge(val key: String, val digest: String, val r: String, val s: String, val valid: Boolean)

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
