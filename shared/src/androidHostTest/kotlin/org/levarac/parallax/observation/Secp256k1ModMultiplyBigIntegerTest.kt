package org.levarac.parallax.observation

import java.math.BigInteger
import java.util.Random
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The production multiply, called directly through the test hook (verify
 * catches Throwable, so only a direct call can surface an arithmetic
 * exception), against java.math.BigInteger a * b mod m for p and n.
 */
class Secp256k1ModMultiplyBigIntegerTest {
    @Test
    fun multiplyMatchesBigIntegerAndIsCanonical() {
        for (modulus in Secp256k1ModMultiplyCases.moduli) {
            val m = BigInteger(modulus.hex, 16)
            val edges = edgeValues(m, BigInteger(modulus.cHex, 16))
            val lefts = edges.filter { it < m }
            val rights = edges
            var count = 0
            fun check(left: BigInteger, right: BigInteger) {
                val (bytes, _) = Secp256k1.modMultiplyForTesting(left.fixed32(), right.fixed32(), modulus.isField)
                val product = BigInteger(1, bytes)
                assertTrue(product < m, "${modulus.name}: not canonical for ${left.toString(16)} * ${right.toString(16)}")
                assertEquals(left.multiply(right).mod(m), product, "${modulus.name}: ${left.toString(16)} * ${right.toString(16)}")
                count++
            }
            for (left in lefts) for (right in rights) check(left, right)
            for ((left, right) in Secp256k1ModMultiplyCases.pairs(modulus)) check(BigInteger(left, 16), BigInteger(right, 16))
            for ((left, _) in modulus.deepFoldLefts) check(BigInteger(left, 16), MAX)
            val random = Random(20261129L + if (modulus.isField) 11 else 12)
            repeat(RANDOM_PAIRS) {
                var left: BigInteger
                do { left = BigInteger(256, random) } while (left >= m)
                check(left, BigInteger(256, random))
            }
            assertTrue(count >= RANDOM_PAIRS + lefts.size * rights.size)
            println("Secp256k1ModMultiplyBigIntegerTest ${modulus.name}: cases=$count edgeValues=${edges.size} edgeLefts=${lefts.size}")
        }
    }

    /**
     * 0, 1, m - 1, m - 2, c - 1, c, c + 1; every 16-bit limb boundary 2^(16k)
     * and its neighbours; sparse values (each single bit, and pairs of bits);
     * alternating, all-maximal and partly maximal limb patterns. Values at or
     * above m (up to 2^256 - 1) are used as right operands only.
     */
    private fun edgeValues(m: BigInteger, c: BigInteger): List<BigInteger> {
        val values = linkedSetOf(
            BigInteger.ZERO, BigInteger.ONE, BigInteger.TWO,
            m.subtract(BigInteger.ONE), m.subtract(BigInteger.TWO), m, m.add(BigInteger.ONE),
            c.subtract(BigInteger.ONE), c, c.add(BigInteger.ONE),
            MAX, MAX.subtract(BigInteger.ONE),
        )
        for (k in 1 until 16) {
            val boundary = BigInteger.ONE.shiftLeft(16 * k)
            values += boundary.subtract(BigInteger.ONE)
            values += boundary
            values += boundary.add(BigInteger.ONE)
        }
        for (bit in 0 until 256 step 5) values += BigInteger.ONE.shiftLeft(bit)
        for (bit in 0 until 256 step 37) values += BigInteger.ONE.shiftLeft(bit).or(BigInteger.ONE.shiftLeft(255 - bit))
        values += BigInteger("ffff0000".repeat(8), 16)
        values += BigInteger("0000ffff".repeat(8), 16)
        values += BigInteger("ffff".repeat(8) + "0000".repeat(8), 16)
        values += BigInteger("0000".repeat(8) + "ffff".repeat(8), 16)
        values += BigInteger("ffff".repeat(15) + "0000", 16)
        values += BigInteger("0000" + "ffff".repeat(15), 16)
        return values.filter { it.signum() >= 0 && it <= MAX }
    }

    private fun BigInteger.fixed32(): ByteArray {
        val bytes = toByteArray()
        return when {
            bytes.size == 32 -> bytes
            bytes.size > 32 -> bytes.copyOfRange(bytes.size - 32, bytes.size)
            else -> ByteArray(32 - bytes.size) + bytes
        }
    }

    private companion object {
        const val RANDOM_PAIRS = 100_000
        val MAX: BigInteger = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)
    }
}
