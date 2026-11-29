package org.levarac.parallax.observation

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Direct test of Secp256k1's modular multiply (limb product plus folding
 * reduction) against the double-and-add loop it replaced, kept here as the
 * oracle. Runs on the JVM and on Kotlin/Native.
 */
class Secp256k1ModMultiplyTest {
    @Test
    fun multiplyMatchesTheDoubleAndAddOracleForBoundaryAndRandomOperands() {
        for (modulus in Secp256k1ModMultiplyCases.moduli) {
            val folds = IntArray(6)
            var cases = 0
            for ((left, right) in Secp256k1ModMultiplyCases.pairs(modulus)) {
                val (product, rounds) = Secp256k1.modMultiplyForTesting(left.decodeTestHex(), right.decodeTestHex(), modulus.isField)
                assertEquals(
                    DoubleAndAddOracle.multiply(left, right, modulus.hex),
                    product.encodeTestHex(),
                    "${modulus.name}: $left * $right",
                )
                folds[rounds]++
                cases++
            }
            assertTrue(folds[modulus.deepestFold + 1] == 0, "${modulus.name}: a fold deeper than ${modulus.deepestFold}: ${folds.toList()}")
            println("Secp256k1ModMultiplyTest ${modulus.name}: cases=$cases foldHistogram=${folds.toList()}")
        }
    }

    /**
     * (m - 1)^2 = 1 mod m: its folded value is m + 1, so only the final
     * subtraction makes it canonical. (m - 1)(m - c) = c mod m and takes the
     * deepest folding: 3 rounds for p, 4 for n (one of them without shrinking).
     */
    @Test
    fun identitiesCoverTheFinalSubtractionAndTheDeepestFolding() {
        for (modulus in Secp256k1ModMultiplyCases.moduli) {
            val mMinusOne = Hex.subtract(modulus.hex, ONE)
            val mMinusC = Hex.subtract(modulus.hex, modulus.cHex)

            val (square, squareRounds) = Secp256k1.modMultiplyForTesting(
                mMinusOne.decodeTestHex(), mMinusOne.decodeTestHex(), modulus.isField,
            )
            assertEquals(ONE, square.encodeTestHex(), "${modulus.name}: (m - 1)^2")
            assertEquals(if (modulus.isField) 2 else 3, squareRounds, "${modulus.name}: (m - 1)^2 fold rounds")

            val (product, productRounds) = Secp256k1.modMultiplyForTesting(
                mMinusOne.decodeTestHex(), mMinusC.decodeTestHex(), modulus.isField,
            )
            assertEquals(modulus.cHex, product.encodeTestHex(), "${modulus.name}: (m - 1)(m - c)")
            assertEquals(modulus.deepestFold, productRounds, "${modulus.name}: (m - 1)(m - c) fold rounds")

            for ((left, right) in listOf(mMinusOne to mMinusOne, mMinusOne to mMinusC)) {
                assertEquals(
                    DoubleAndAddOracle.multiply(left, right, modulus.hex),
                    Secp256k1.modMultiplyForTesting(left.decodeTestHex(), right.decodeTestHex(), modulus.isField)
                        .first.encodeTestHex(),
                )
            }
        }
    }

    @Test
    fun constructedProductsReachTheDeepestFoldRound() {
        for (modulus in Secp256k1ModMultiplyCases.moduli) {
            for ((left, expectedRounds) in modulus.deepFoldLefts) {
                val right = Secp256k1ModMultiplyCases.ALL_ONES
                val (product, rounds) = Secp256k1.modMultiplyForTesting(left.decodeTestHex(), right.decodeTestHex(), modulus.isField)
                assertEquals(expectedRounds, rounds, "${modulus.name}: fold rounds for $left * 2^256-1")
                assertEquals(DoubleAndAddOracle.multiply(left, right, modulus.hex), product.encodeTestHex(), "${modulus.name}: $left")
            }
            assertTrue(
                modulus.deepFoldLefts.count { it.second == modulus.deepestFold } >= 4,
                "${modulus.name}: too few vectors at the deepest fold",
            )
        }
    }

    private companion object {
        const val ONE = "0000000000000000000000000000000000000000000000000000000000000001"
    }
}

/** Operands shared by the commonTest oracle test and the JVM BigInteger test. */
internal object Secp256k1ModMultiplyCases {
    const val ALL_ONES = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"

    class Modulus(
        val name: String,
        val hex: String,
        val cHex: String,
        val isField: Boolean,
        val deepestFold: Int,
        /** Left operands whose product with 2^256 - 1 needs the given number of fold rounds. */
        val deepFoldLefts: List<Pair<String, Int>>,
    )

    // right = 2^256 - 1 makes the product a * 2^256 - a, so the first fold is
    // 2^256 - c + a * (c - 1) and choosing a places it exactly; each a below
    // was solved so the later folds overflow again (generator in the report).
    val moduli = listOf(
        Modulus(
            name = "p",
            hex = "fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f",
            cHex = "00000000000000000000000000000000000000000000000000000001000003d1",
            isField = true,
            deepestFold = 3,
            deepFoldLefts = listOf(
                "00000000fffffc30000e88ffc895b0d3454dda87c72eda589d5f8e2803b20772" to 3,
                "0000fffffc30000e88ffc895b0d3454dda87c72eda589d5f8e2803b20770e945" to 3,
                "7ffffe180007447fe44ad869a2a6ed43e3976d2c4eafc71401d903b874a1cedc" to 3,
                "ffffffff000003cffff17700376a4f2cbab2257838d125a762a071d6fc4df4c0" to 3,
            ),
        ),
        Modulus(
            name = "n",
            hex = "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141",
            cHex = "000000000000000000000000000000014551231950b75fc4402da1732fc9bebf",
            isField = false,
            deepestFold = 4,
            deepFoldLefts = listOf(
                "9e87383ed50ad6e290b6e3cd8d592675b7f7c0d073596dbe3f911a42dfc34453" to 4,
                "9e87383ed50ad6e290b6e3cd8d592675b7f7c0d073596dbe3f911a42dfc34454" to 3,
                "9e87383ed50ad6e290b6e3cd8d592676816ba9bd2d927dc7b50b281d8d7d6a4c" to 4,
                "9e87383ed50ad6e290b6e3cd8d592676816ba9bd2d927dc7b50b281d8d7d6a4d" to 3,
                "9e87383ed50ad6e290b6e3cd8d5926774adf92a9e7cb8dd12a8535f83b379044" to 4,
                "9e87383ed50ad6e290b6e3cd8d5926774adf92a9e7cb8dd12a8535f83b379045" to 3,
                "9e87383ed50ad6e290b6e3cd8d592678ddc764835c3dade4157951ad96abdc35" to 4,
                "9e87383ed50ad6e290b6e3cd8d592678ddc764835c3dade4157951ad96abdc36" to 3,
            ),
        ),
    )

    /** Boundary values for [modulus]; the caller keeps left operands below the modulus. */
    fun boundaries(modulus: Modulus): List<String> {
        val m = modulus.hex
        val c = modulus.cHex
        val values = mutableListOf(
            ZERO, ONE, small(2),
            c, Hex.subtract(c, ONE), Hex.add(c, ONE),
            Hex.subtract(m, ONE), Hex.subtract(m, small(2)),
        )
        for (k in listOf(1, 15, 16, 17, 31, 32, 33, 64, 127, 128, 129, 192, 224, 255)) {
            values += Hex.powerOfTwo(k)
            values += Hex.subtract(Hex.powerOfTwo(k), ONE)
        }
        // Limb patterns of all 0xffff: every limb, alternating limbs both ways, upper half.
        values += "ffff0000".repeat(8)
        values += "0000ffff".repeat(8)
        values += "f".repeat(32) + "0".repeat(32)
        values += "ffff".repeat(15) + "0000"
        return values.distinct()
    }

    /** Every boundary pair, 2^256 - 1 as a right operand only, plus seeded random pairs. */
    fun pairs(modulus: Modulus): List<Pair<String, String>> {
        val bounds = boundaries(modulus)
        val lefts = bounds.filter { Hex.compare(it, modulus.hex) < 0 }
        val rights = bounds + ALL_ONES + modulus.hex
        val result = mutableListOf<Pair<String, String>>()
        for (left in lefts) for (right in rights) result += left to right
        val random = Random(20261129 + if (modulus.isField) 1 else 2)
        repeat(RANDOM_PAIRS) {
            var left: String
            do { left = random.nextBytes(32).encodeTestHex() } while (Hex.compare(left, modulus.hex) >= 0)
            result += left to random.nextBytes(32).encodeTestHex()
        }
        return result
    }

    private const val RANDOM_PAIRS = 400
    private const val ZERO = "0000000000000000000000000000000000000000000000000000000000000000"
    private const val ONE = "0000000000000000000000000000000000000000000000000000000000000001"

    private fun small(value: Int): String = value.toString(16).padStart(64, '0')
}

/**
 * The replaced implementation, kept as the oracle: left * right as 256
 * double-and-add steps of a modular add. Requires left below the modulus,
 * as the original did through its modAdd.
 */
internal object DoubleAndAddOracle {
    fun multiply(leftHex: String, rightHex: String, modulusHex: String): String {
        val modulus = Limbs.of(modulusHex)
        var addend = Limbs.of(leftHex)
        val right = Limbs.of(rightHex)
        require(Limbs.compare(addend, modulus) < 0)
        var result = IntArray(16)
        for (bit in 0 until 256) {
            if ((right[bit / 16] ushr (bit % 16)) and 1 != 0) result = modAdd(result, addend, modulus)
            addend = modAdd(addend, addend, modulus)
        }
        return Limbs.hex(result)
    }

    /** (left + right) mod m for left, right < m, computed modulo 2^256 like the original's threshold form. */
    private fun modAdd(left: IntArray, right: IntArray, modulus: IntArray): IntArray {
        require(Limbs.compare(left, modulus) < 0 && Limbs.compare(right, modulus) < 0)
        val threshold = Limbs.subtract(modulus, right)
        return if (Limbs.compare(left, threshold) >= 0) Limbs.subtract(left, threshold) else Limbs.add(left, right)
    }
}

/** 256-bit values as 16 little-endian 16-bit limbs. */
private object Limbs {
    fun of(hex: String): IntArray = IntArray(16) { index ->
        hex.substring(64 - 4 * (index + 1), 64 - 4 * index).toInt(16)
    }

    fun hex(limbs: IntArray): String = buildString {
        for (index in 15 downTo 0) append(limbs[index].toString(16).padStart(4, '0'))
    }

    fun compare(left: IntArray, right: IntArray): Int {
        for (index in 15 downTo 0) if (left[index] != right[index]) return left[index] - right[index]
        return 0
    }

    fun add(left: IntArray, right: IntArray): IntArray {
        val result = IntArray(16)
        var carry = 0
        for (index in 0 until 16) {
            val sum = left[index] + right[index] + carry
            result[index] = sum and 0xffff
            carry = sum ushr 16
        }
        require(carry == 0)
        return result
    }

    fun subtract(left: IntArray, right: IntArray): IntArray {
        require(compare(left, right) >= 0)
        val result = IntArray(16)
        var borrow = 0
        for (index in 0 until 16) {
            var difference = left[index] - right[index] - borrow
            borrow = if (difference < 0) 1 else 0
            if (difference < 0) difference += 0x10000
            result[index] = difference
        }
        return result
    }
}

/** Hex helpers for building boundary values. */
private object Hex {
    fun compare(left: String, right: String): Int = Limbs.compare(Limbs.of(left), Limbs.of(right))
    fun add(left: String, right: String): String = Limbs.hex(Limbs.add(Limbs.of(left), Limbs.of(right)))
    fun subtract(left: String, right: String): String = Limbs.hex(Limbs.subtract(Limbs.of(left), Limbs.of(right)))
    fun powerOfTwo(k: Int): String = Limbs.hex(IntArray(16).also { it[k / 16] = 1 shl (k % 16) })
}

internal fun String.decodeTestHex(): ByteArray = ByteArray(length / 2) { index ->
    substring(index * 2, index * 2 + 2).toInt(16).toByte()
}

internal fun ByteArray.encodeTestHex(): String = joinToString("") { byte ->
    (byte.toInt() and 0xff).toString(16).padStart(2, '0')
}
