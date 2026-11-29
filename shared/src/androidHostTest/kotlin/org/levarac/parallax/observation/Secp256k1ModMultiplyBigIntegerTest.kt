package org.levarac.parallax.observation

import java.math.BigInteger
import java.util.Random
import org.junit.Test
import kotlin.test.assertEquals

/** The same operands as Secp256k1ModMultiplyTest, plus more random pairs, against java.math.BigInteger. */
class Secp256k1ModMultiplyBigIntegerTest {
    @Test
    fun multiplyMatchesBigInteger() {
        for (modulus in Secp256k1ModMultiplyCases.moduli) {
            val m = BigInteger(modulus.hex, 16)
            val pairs = Secp256k1ModMultiplyCases.pairs(modulus) +
                modulus.deepFoldLefts.map { it.first to Secp256k1ModMultiplyCases.ALL_ONES }
            val random = Random(20261129L + if (modulus.isField) 11 else 12)
            val extra = List(RANDOM_PAIRS) {
                var left: BigInteger
                do { left = BigInteger(256, random) } while (left >= m)
                left.toString(16).padStart(64, '0') to BigInteger(256, random).toString(16).padStart(64, '0')
            }
            for ((left, right) in pairs + extra) {
                val (product, _) = Secp256k1.modMultiplyForTesting(left.decodeTestHex(), right.decodeTestHex(), modulus.isField)
                val expected = BigInteger(left, 16).multiply(BigInteger(right, 16)).mod(m)
                assertEquals(expected, BigInteger(1, product), "${modulus.name}: $left * $right")
            }
            println("Secp256k1ModMultiplyBigIntegerTest ${modulus.name}: cases=${pairs.size + extra.size}")
        }
    }

    private companion object {
        const val RANDOM_PAIRS = 20_000
    }
}
