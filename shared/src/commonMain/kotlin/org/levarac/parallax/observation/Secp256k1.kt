package org.levarac.parallax.observation

/**
 * Minimal pure-Kotlin secp256k1 verifier used only at the signing boundary.
 * The private key never enters this module; native code supplies compact r || s.
 */
internal object Secp256k1 {
    private val fieldPrime = hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F")
    private val groupOrder = hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141")
    private val groupOrderHalf = hex("7FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF5D576E7357A4501DDFE92F46681B20A0")
    private val generator = Point(
        x = hex("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798"),
        y = hex("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8"),
        z = U256.ONE,
        infinity = false,
    )
    private val generatorMultiples: List<Point> by lazy { windowMultiples(generator) }
    private val fieldSquareRootExponent = hex("3FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFBFFFFF0C")
    private val fieldInverseExponent = hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2D")
    private val orderInverseExponent = hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD036413F")
    private val fieldReduction = PseudoMersenneReduction(fieldPrime)
    private val orderReduction = PseudoMersenneReduction(groupOrder)

    internal fun isValidCompressedPublicKey(publicKey: ByteArray): Boolean {
        return try {
        if (publicKey.size != 33) return false
        val prefix = publicKey[0].toInt() and 0xff
        (prefix == 2 || prefix == 3) && decodeCompressedPublicKey(publicKey, prefix) != null
    } catch (_: Throwable) {
        false
    }
    }

    internal fun verify(
        digest: ByteArray,
        signature: CompactEs256kSignature,
        publicKey: ByteArray,
    ): Boolean {
        return try {
        if (digest.size != 32 || publicKey.size != 33) return false
        val keyPrefix = publicKey[0].toInt() and 0xff
        if (keyPrefix != 2 && keyPrefix != 3) return false

        val r = U256.fromBytes(signature.r.toByteArray())
        val s = U256.fromBytes(signature.s.toByteArray())
        if (r.isZero() || r >= groupOrder || s.isZero() || s >= groupOrder) return false
        if (s > groupOrderHalf) return false

        val key = decodeCompressedPublicKey(publicKey, keyPrefix) ?: return false
        val z = U256.fromBytes(digest).let { if (it >= groupOrder) it - groupOrder else it }
        val w = modPow(s, orderInverseExponent, groupOrder)
        val u1 = modMultiply(z, w, groupOrder)
        val u2 = modMultiply(r, w, groupOrder)
        val point = simultaneousMultiply(u1, key, u2)
        if (point.infinity) return false
        val affine = toAffine(point) ?: return false
        val x = if (affine.x >= groupOrder) affine.x - groupOrder else affine.x
        x == r
    } catch (_: Throwable) {
        false
    }
    }

    private fun decodeCompressedPublicKey(bytes: ByteArray, prefix: Int): Point? {
        val x = U256.fromBytes(bytes.copyOfRange(1, 33))
        if (x >= fieldPrime) return null
        val xSquared = modMultiply(x, x, fieldPrime)
        val xCubed = modMultiply(xSquared, x, fieldPrime)
        val alpha = fieldAdd(xCubed, U256.fromLong(7))
        var y = modPow(alpha, fieldSquareRootExponent, fieldPrime)
        if (modMultiply(y, y, fieldPrime) != alpha) return null
        if (y.isOdd() != (prefix == 3)) y = fieldPrime - y
        return Point(x, y, U256.ONE, infinity = false)
    }

    // Evaluating both scalars in the same 4-bit windows shares the doublings.
    // Each window contributes one precomputed multiple per nonzero digit.
    private fun simultaneousMultiply(u1: U256, key: Point, u2: U256): Point {
        val fixedMultiples = generatorMultiples
        val keyMultiples = windowMultiples(key)
        var result = Point.INFINITY
        for (window in WINDOW_COUNT - 1 downTo 0) {
            repeat(WINDOW_BITS) { result = double(result) }
            val fixedDigit = u1.windowDigit(window)
            val keyDigit = u2.windowDigit(window)
            if (fixedDigit != 0) result = add(result, fixedMultiples[fixedDigit])
            if (keyDigit != 0) result = add(result, keyMultiples[keyDigit])
        }
        return result
    }

    private fun windowMultiples(point: Point): List<Point> = buildList(WINDOW_SIZE) {
        add(Point.INFINITY)
        add(point)
        add(double(point))
        for (digit in 3 until WINDOW_SIZE) {
            add(Secp256k1.add(this[digit - 1], point))
        }
    }

    private fun double(point: Point): Point {
        if (point.infinity || point.y.isZero()) return Point.INFINITY
        val a = modMultiply(point.x, point.x, fieldPrime)
        val b = modMultiply(point.y, point.y, fieldPrime)
        val c = modMultiply(b, b, fieldPrime)
        val xPlusB = fieldAdd(point.x, b)
        val d = fieldDouble(fieldSubtract(fieldSubtract(modMultiply(xPlusB, xPlusB, fieldPrime), a), c))
        val e = fieldAdd(fieldDouble(a), a)
        val f = modMultiply(e, e, fieldPrime)
        val x = fieldSubtract(f, fieldDouble(d))
        val y = fieldSubtract(
            modMultiply(e, fieldSubtract(d, x), fieldPrime),
            fieldDouble(fieldDouble(fieldDouble(c))),
        )
        val z = fieldDouble(modMultiply(point.y, point.z, fieldPrime))
        return Point(x, y, z, infinity = false)
    }

    private fun add(first: Point, second: Point): Point {
        if (first.infinity) return second
        if (second.infinity) return first
        val z1Squared = modMultiply(first.z, first.z, fieldPrime)
        val z2Squared = modMultiply(second.z, second.z, fieldPrime)
        val u1 = modMultiply(first.x, z2Squared, fieldPrime)
        val u2 = modMultiply(second.x, z1Squared, fieldPrime)
        val s1 = modMultiply(first.y, modMultiply(second.z, z2Squared, fieldPrime), fieldPrime)
        val s2 = modMultiply(second.y, modMultiply(first.z, z1Squared, fieldPrime), fieldPrime)
        val h = fieldSubtract(u2, u1)
        val r = fieldSubtract(s2, s1)
        if (h.isZero()) return if (r.isZero()) double(first) else Point.INFINITY

        val twiceH = fieldDouble(h)
        val i = modMultiply(twiceH, twiceH, fieldPrime)
        val j = modMultiply(h, i, fieldPrime)
        val doubledR = fieldDouble(r)
        val v = modMultiply(u1, i, fieldPrime)
        val x = fieldSubtract(
            fieldSubtract(modMultiply(doubledR, doubledR, fieldPrime), j),
            fieldDouble(v),
        )
        val y = fieldSubtract(
            modMultiply(doubledR, fieldSubtract(v, x), fieldPrime),
            fieldDouble(modMultiply(s1, j, fieldPrime)),
        )
        val zSum = fieldAdd(first.z, second.z)
        val z = modMultiply(
            fieldSubtract(fieldSubtract(modMultiply(zSum, zSum, fieldPrime), z1Squared), z2Squared),
            h,
            fieldPrime,
        )
        return Point(x, y, z, infinity = false)
    }

    private fun toAffine(point: Point): Point? {
        if (point.infinity) return null
        val inverse = modPow(point.z, fieldInverseExponent, fieldPrime)
        val inverseSquared = modMultiply(inverse, inverse, fieldPrime)
        val inverseCubed = modMultiply(inverseSquared, inverse, fieldPrime)
        return Point(
            x = modMultiply(point.x, inverseSquared, fieldPrime),
            y = modMultiply(point.y, inverseCubed, fieldPrime),
            z = U256.ONE,
            infinity = false,
        )
    }

    private fun modPow(base: U256, exponent: U256, modulus: U256): U256 {
        var result = U256.ONE
        for (bit in 255 downTo 0) {
            result = modMultiply(result, result, modulus)
            if (exponent.bitAt(bit)) result = modMultiply(result, base, modulus)
        }
        return result
    }

    /**
     * left * right mod modulus, for left < modulus and any 256-bit right (the
     * same contract as the former double-and-add loop, which required
     * left < modulus through modAdd and reduced right implicitly).
     *
     * Both moduli this object uses have the form 2^256 - c with a small c
     * (c = 2^32 + 977 for p, c < 2^129 for n), so the 512-bit product reduces
     * by folding: hi * 2^256 + lo is congruent to hi * c + lo.
     */
    private fun modMultiply(left: U256, right: U256, modulus: U256): U256 =
        modMultiplyCountingFolds(left, right, modulus) {}

    // onFold is inlined; the production call passes an empty lambda, so the
    // count exists only for the test hook below.
    private inline fun modMultiplyCountingFolds(
        left: U256,
        right: U256,
        modulus: U256,
        onFold: () -> Unit,
    ): U256 {
        require(left < modulus)
        val reduction = when {
            modulus === fieldPrime -> fieldReduction
            modulus === groupOrder -> orderReduction
            else -> throw IllegalArgumentException("unsupported modulus")
        }
        return reduction.reduce(multiplyFull(left.limbs, right.limbs), onFold)
    }

    /**
     * Test hook: [left] * [right] mod p (when [field]) or mod n, through the
     * same multiply and reduction as production, with the number of fold
     * rounds the reduction took. 32-byte big-endian operands; requires
     * left below the modulus, as production does.
     */
    internal fun modMultiplyForTesting(left: ByteArray, right: ByteArray, field: Boolean): Pair<ByteArray, Int> {
        var folds = 0
        val product = modMultiplyCountingFolds(
            U256.fromBytes(left),
            U256.fromBytes(right),
            if (field) fieldPrime else groupOrder,
        ) { folds++ }
        return product.toByteArray() to folds
    }

    /** Schoolbook 256 x 256 -> 512-bit product in 16-bit limbs. */
    private fun multiplyFull(left: IntArray, right: IntArray): IntArray {
        // Each column sums at most 16 products below 2^32, so a Long never overflows.
        val columns = LongArray(2 * LIMB_COUNT)
        for (i in 0 until LIMB_COUNT) {
            val a = left[i].toLong()
            if (a == 0L) continue
            for (j in 0 until LIMB_COUNT) {
                columns[i + j] += a * right[j].toLong()
            }
        }
        return carry(columns)
    }

    /** Propagates carries so every limb is below 2^16; adds limbs as needed. */
    private fun carry(columns: LongArray): IntArray {
        val result = IntArray(columns.size + 3)
        var carry = 0L
        for (index in result.indices) {
            val value = (if (index < columns.size) columns[index] else 0L) + carry
            result[index] = (value and LIMB_MASK.toLong()).toInt()
            carry = value ushr LIMB_BITS
        }
        check(carry == 0L)
        return result
    }

    private class PseudoMersenneReduction(private val modulus: U256) {
        /** c = 2^256 - modulus, least significant limb first, trailing zeros dropped. */
        private val c: IntArray = run {
            val limbs = IntArray(LIMB_COUNT)
            var borrow = 0
            for (index in 0 until LIMB_COUNT) {
                var difference = -modulus.limbs[index] - borrow
                if (difference < 0) {
                    difference += LIMB_BASE
                    borrow = 1
                } else {
                    borrow = 0
                }
                limbs[index] = difference
            }
            limbs.copyOf(limbs.indexOfLast { it != 0 } + 1)
        }

        inline fun reduce(product: IntArray, onFold: () -> Unit): U256 {
            var value = product
            var top = value.indexOfLast { it != 0 }
            while (top >= LIMB_COUNT) {
                // A fold replaces hi * 2^256 + lo with hi * c + lo. It does not
                // always shorten the value (for n, (n - 1)(n - c) goes 512, 385,
                // 257, 257, 129 bits), but the rounds are bounded. The product
                // is below m * 2^256, so after round 1 hi <= c and after round
                // 2 the value is below 2^256 + c^2.
                // p (c = 2^32 + 977, c^2 < 2^67): round 2 leaves hi <= 1 and
                //   lo < c^2, and round 3 gives lo + c < 2^256: at most 3 rounds.
                // n (c < 2^129, c^2 < 1.62 * 2^256): round 2 leaves hi <= 2,
                //   round 3 gives a value below 2^256 + 2c (hi <= 1, lo < 2c),
                //   and round 4 gives lo + c < 3c < 2^256: at most 4 rounds.
                // Secp256k1ModMultiplyTest reaches both bounds with
                // (m - 1)(m - c) and asserts no deeper round occurs.
                val folded = LongArray(maxOf(LIMB_COUNT, top + 1 - LIMB_COUNT + c.size) + 1)
                for (index in 0 until LIMB_COUNT) folded[index] = value[index].toLong()
                for (index in LIMB_COUNT..top) {
                    val high = value[index].toLong()
                    if (high == 0L) continue
                    for (j in c.indices) folded[index - LIMB_COUNT + j] += high * c[j].toLong()
                }
                value = carry(folded)
                top = value.indexOfLast { it != 0 }
                onFold()
            }
            var result = U256.ofLimbs(value.copyOf(LIMB_COUNT))
            // Now result < 2^256 < 2 * modulus, so one subtraction is enough;
            // the loop keeps the bound explicit.
            while (result >= modulus) result -= modulus
            return result
        }
    }

    private fun fieldDouble(value: U256): U256 = fieldAdd(value, value)

    private fun fieldAdd(left: U256, right: U256): U256 = left.modAdd(right, fieldPrime)

    private fun fieldSubtract(left: U256, right: U256): U256 = left.modSubtract(right, fieldPrime)

    private data class Point(
        val x: U256,
        val y: U256,
        val z: U256,
        val infinity: Boolean,
    ) {
        companion object {
            val INFINITY = Point(U256.ZERO, U256.ZERO, U256.ZERO, infinity = true)
        }
    }

    private class U256 private constructor(val limbs: IntArray) : Comparable<U256> {
        override fun compareTo(other: U256): Int {
            for (index in limbs.lastIndex downTo 0) {
                if (limbs[index] != other.limbs[index]) return limbs[index] - other.limbs[index]
            }
            return 0
        }

        operator fun minus(other: U256): U256 {
            require(this >= other)
            val result = IntArray(LIMB_COUNT)
            subtractLimbs(result, limbs, other.limbs)
            return U256(result)
        }

        fun modAdd(other: U256, modulus: U256): U256 {
            require(this < modulus && other < modulus)
            val result = U256(IntArray(LIMB_COUNT))
            val carry = addLimbs(result.limbs, limbs, other.limbs)
            // The full sum is below 2 * modulus. When it carries, the
            // subtraction wraps in the same 256 bits and cancels the carry.
            if (carry != 0 || result >= modulus) {
                subtractLimbs(result.limbs, result.limbs, modulus.limbs)
            }
            return result
        }

        fun modSubtract(other: U256, modulus: U256): U256 {
            require(this < modulus && other < modulus)
            val result = IntArray(LIMB_COUNT)
            if (subtractLimbs(result, limbs, other.limbs) != 0) {
                // Add the modulus to the wrapped difference and drop the carry.
                addLimbs(result, result, modulus.limbs)
            }
            return U256(result)
        }

        fun bitAt(index: Int): Boolean =
            ((limbs[index / LIMB_BITS] ushr (index % LIMB_BITS)) and 1) != 0

        // The 4-bit digits fit within the 16-bit limbs.
        fun windowDigit(window: Int): Int {
            val bit = window * WINDOW_BITS
            return (limbs[bit / LIMB_BITS] ushr (bit % LIMB_BITS)) and (WINDOW_SIZE - 1)
        }

        fun isZero(): Boolean = limbs.all { it == 0 }

        fun isOdd(): Boolean = (limbs[0] and 1) != 0

        override fun equals(other: Any?): Boolean =
            other is U256 && limbs.contentEquals(other.limbs)

        override fun hashCode(): Int = limbs.contentHashCode()

        companion object {
            val ZERO = U256(IntArray(LIMB_COUNT))

            // The result may alias an input. Each limb is read before it is written.
            private fun addLimbs(result: IntArray, left: IntArray, right: IntArray): Int {
                var carry = 0
                for (index in 0 until LIMB_COUNT) {
                    val sum = left[index] + right[index] + carry
                    result[index] = sum and LIMB_MASK
                    carry = sum ushr LIMB_BITS
                }
                return carry
            }

            private fun subtractLimbs(result: IntArray, left: IntArray, right: IntArray): Int {
                var borrow = 0
                for (index in 0 until LIMB_COUNT) {
                    val difference = left[index] - right[index] + borrow
                    result[index] = difference and LIMB_MASK
                    borrow = difference shr LIMB_BITS
                }
                return borrow
            }

            fun ofLimbs(limbs: IntArray): U256 {
                require(limbs.size == LIMB_COUNT && limbs.all { it in 0 until LIMB_BASE })
                return U256(limbs)
            }
            val ONE = fromLong(1)

            fun fromLong(value: Long): U256 {
                require(value >= 0)
                val result = IntArray(LIMB_COUNT)
                var remaining = value
                var index = 0
                while (remaining != 0L) {
                    result[index++] = (remaining and LIMB_MASK.toLong()).toInt()
                    remaining = remaining ushr LIMB_BITS
                }
                return U256(result)
            }

            fun fromBytes(bytes: ByteArray): U256 {
                require(bytes.size == 32)
                val result = IntArray(LIMB_COUNT)
                for (index in bytes.indices) {
                    val limb = (bytes.size - 1 - index) / 2
                    val unsigned = bytes[index].toInt() and 0xff
                    if ((index and 1) == 0) {
                        result[limb] = unsigned shl 8
                    } else {
                        result[limb] = result[limb] or unsigned
                    }
                }
                return U256(result)
            }
        }

        fun toByteArray(): ByteArray {
            val result = ByteArray(32)
            for (index in result.indices) {
                val limb = (result.size - 1 - index) / 2
                result[index] = if ((index and 1) == 0) {
                    (limbs[limb] ushr 8).toByte()
                } else {
                    limbs[limb].toByte()
                }
            }
            return result
        }
    }

    private fun hex(value: String): U256 {
        require(value.length == 64)
        return U256.fromBytes(ByteArray(32) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        })
    }

    private const val LIMB_COUNT: Int = 16
    private const val LIMB_BITS: Int = 16
    private const val LIMB_BASE: Int = 1 shl LIMB_BITS
    private const val LIMB_MASK: Int = LIMB_BASE - 1
    private const val WINDOW_BITS = 4
    private const val WINDOW_SIZE = 1 shl WINDOW_BITS
    private const val WINDOW_COUNT = LIMB_COUNT * LIMB_BITS / WINDOW_BITS
}
