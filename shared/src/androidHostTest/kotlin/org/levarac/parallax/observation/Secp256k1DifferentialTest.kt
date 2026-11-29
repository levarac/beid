package org.levarac.parallax.observation

import java.math.BigInteger
import java.util.Random
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Differential test of [Secp256k1] against BouncyCastle, an implementation
 * that shares no code with it.
 *
 * The reference applies the same documented preconditions as the shared
 * verifier (32-byte digest, 33-byte compressed key with prefix 02 or 03 that
 * decodes to a curve point, r and s in [1, n - 1], low s) and leaves the curve
 * arithmetic and the ECDSA equation to BouncyCastle. Inputs are seeded, so a
 * failure names a reproducible case.
 */
class Secp256k1DifferentialTest {
    private val params = CustomNamedCurves.getByName("secp256k1")
    private val domain = ECDomainParameters(params.curve, params.g, params.n, params.h)
    private val n: BigInteger = params.n
    private val p: BigInteger = params.curve.field.characteristic
    private val halfN: BigInteger = n.shiftRight(1)

    @Test
    fun verifyAgreesWithBouncyCastleOnRandomAndEdgeInputs() {
        val random = Random(SEED)
        var accepted = 0
        var rejected = 0
        var keysChecked = 0
        repeat(KEYS) { round ->
            val privateKey = BigInteger(256, random).mod(n.subtract(BigInteger.ONE)).add(BigInteger.ONE)
            val key = params.g.multiply(privateKey).normalize().getEncoded(true)
            val otherKey = params.g.multiply(privateKey.add(BigInteger.ONE)).normalize().getEncoded(true)
            val digest = ByteArray(32).also(random::nextBytes)
            val (r, s) = sign(privateKey, digest)
            val lowS = if (s > halfN) n.subtract(s) else s
            val highS = n.subtract(lowS)
            val cases = mutableListOf(
                Case(digest, r, lowS, key),
                Case(digest, r, highS, key),
                Case(digest.flipped(random), r, lowS, key),
                Case(digest, r.xor(BigInteger.ONE.shiftLeft(random.nextInt(256))), lowS, key),
                Case(digest, r, lowS.xor(BigInteger.ONE.shiftLeft(random.nextInt(255))), key),
                Case(digest, r, lowS, otherKey),
                Case(digest, r, lowS, key.withPrefix(if (key[0].toInt() == 2) 3 else 2)),
                Case(digest, BigInteger.ZERO, lowS, key),
                Case(digest, r, BigInteger.ZERO, key),
                Case(digest, n, lowS, key),
                Case(digest, r, n, key),
                Case(digest, r.add(n).takeIf { it.bitLength() <= 256 } ?: r, lowS, key),
                Case(digest, BigInteger(256, random), BigInteger(256, random), key),
                Case(digest, r, lowS, randomXKey(random)),
                Case(digest, r, lowS, byteArrayOf(2) + p.add(BigInteger.valueOf(random.nextInt(1000).toLong())).toFixed32()),
                Case(digest, r, lowS, key.withPrefix(listOf(0, 1, 4, 5, 6, 7).random(random(round)))),
                Case(digest.copyOf(31), r, lowS, key),
                Case(digest, r, lowS, key.copyOf(32)),
            )
            if (round % 8 == 0) {
                // s exactly n / 2 is the largest accepted s; n / 2 + 1 is the smallest rejected.
                cases += Case(digest, r, halfN, key)
                cases += Case(digest, r, halfN.add(BigInteger.ONE), key)
                // A digest at or above n is reduced modulo n by both.
                cases += Case(n.add(BigInteger.valueOf(round.toLong())).toFixed32(), r, lowS, key)
            }
            for (case in cases) {
                val expected = reference(case)
                val actual = Secp256k1.verify(
                    digest = case.digest,
                    signature = CompactEs256kSignature(case.r.toFixed32(), case.s.toFixed32()),
                    publicKey = case.key,
                )
                assertEquals(expected, actual, "seed $SEED round $round: $case")
                if (actual) accepted++ else rejected++
            }
            for (candidate in listOf(key, otherKey, randomXKey(random), key.withPrefix(4), key.copyOf(32))) {
                assertEquals(referenceKey(candidate), Secp256k1.isValidCompressedPublicKey(candidate), "seed $SEED round $round")
                keysChecked++
            }
        }
        assertTrue(accepted >= KEYS, "too few accepted cases: $accepted")
        assertTrue(rejected >= KEYS * 10, "too few rejected cases: $rejected")
        println("Secp256k1DifferentialTest: seed=$SEED accepted=$accepted rejected=$rejected keys=$keysChecked")
    }

    /**
     * Per-verify timing on this JVM, for comparing implementations. Runs only
     * with BEID_SECP256K1_BENCH=1 so it adds nothing to normal test time.
     */
    @Test
    fun benchmarkVerify() {
        assumeTrue(System.getenv("BEID_SECP256K1_BENCH") == "1")
        val random = Random(SEED)
        val privateKey = BigInteger(255, random).add(BigInteger.ONE)
        val key = params.g.multiply(privateKey).normalize().getEncoded(true)
        val digest = ByteArray(32).also(random::nextBytes)
        val (r, s) = sign(privateKey, digest)
        val signature = CompactEs256kSignature(r.toFixed32(), (if (s > halfN) n.subtract(s) else s).toFixed32())
        repeat(WARMUP) { assertTrue(Secp256k1.verify(digest, signature, key)) }
        val start = System.nanoTime()
        repeat(MEASURED) { assertTrue(Secp256k1.verify(digest, signature, key)) }
        val perVerify = (System.nanoTime() - start) / MEASURED / 1_000_000.0
        val keyStart = System.nanoTime()
        repeat(MEASURED) { assertTrue(Secp256k1.isValidCompressedPublicKey(key)) }
        val perKey = (System.nanoTime() - keyStart) / MEASURED / 1_000_000.0
        println("Secp256k1 benchmark: verify=%.3f ms isValidCompressedPublicKey=%.3f ms (warmup $WARMUP, measured $MEASURED)".format(perVerify, perKey))
    }

    private fun reference(case: Case): Boolean {
        if (case.digest.size != 32) return false
        if (!referenceKey(case.key)) return false
        if (case.r.signum() <= 0 || case.r >= n || case.s.signum() <= 0 || case.s >= n) return false
        if (case.s > halfN) return false
        val point = params.curve.decodePoint(case.key)
        val verifier = ECDSASigner()
        verifier.init(false, ECPublicKeyParameters(point, domain))
        return verifier.verifySignature(case.digest, case.r, case.s)
    }

    private fun referenceKey(key: ByteArray): Boolean {
        if (key.size != 33 || (key[0].toInt() != 2 && key[0].toInt() != 3)) return false
        return try {
            params.curve.decodePoint(key).isValid
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun sign(privateKey: BigInteger, digest: ByteArray): Pair<BigInteger, BigInteger> {
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(privateKey, domain))
        val (r, s) = signer.generateSignature(digest)
        return r to s
    }

    private fun randomXKey(random: Random): ByteArray =
        byteArrayOf((2 + random.nextInt(2)).toByte()) + ByteArray(32).also(random::nextBytes)

    private fun random(round: Int) = kotlin.random.Random(SEED + round)

    private fun ByteArray.flipped(random: Random): ByteArray = copyOf().also {
        val bit = random.nextInt(256)
        it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte()
    }

    private fun ByteArray.withPrefix(prefix: Int): ByteArray = copyOf().also { it[0] = prefix.toByte() }

    private fun BigInteger.toFixed32(): ByteArray {
        val bytes = toByteArray()
        return when {
            bytes.size == 32 -> bytes
            bytes.size > 32 -> bytes.copyOfRange(bytes.size - 32, bytes.size)
            else -> ByteArray(32 - bytes.size) + bytes
        }
    }

    private class Case(val digest: ByteArray, val r: BigInteger, val s: BigInteger, val key: ByteArray) {
        override fun toString(): String =
            "digest=${digest.toHex()} r=${r.toString(16)} s=${s.toString(16)} key=${key.toHex()}"
    }

    private companion object {
        const val SEED = 20261129L
        const val KEYS = 400
        const val WARMUP = 20
        const val MEASURED = 50
    }
}
