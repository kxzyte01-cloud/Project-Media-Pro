package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import java.math.BigInteger
import kotlin.math.roundToLong

internal fun BigInteger.toLongExactCompat(): Long {
    if (bitLength() > 63) {
        throw ArithmeticException("BigInteger out of long range")
    }
    return toLong()
}

/**
 * Exact integral rational timestamp (`numerator / denominator` seconds) to eliminate
 * cumulative floating-point drift across frame rates (24, 25, 29.97 = 30000/1001, 30, 59.94, 60 fps),
 * multi-segment speed ramps, and timeline/keyframe boundaries.
 */
@Serializable
data class RationalTime(
    val numerator: Long,
    val denominator: Long = 1L,
) : Comparable<RationalTime> {

    init {
        require(denominator != 0L) { "RationalTime denominator must not be zero" }
    }

    /**
     * Returns this rational in lowest terms with a positive denominator.
     * Throws [ArithmeticException] if reducing `Long.MIN_VALUE / -1L` overflows signed 64-bit [Long].
     */
    fun normalized(): RationalTime {
        if (numerator == 0L) return ZERO
        var num = BigInteger.valueOf(numerator)
        var den = BigInteger.valueOf(denominator)
        if (den.signum() < 0) {
            num = num.negate()
            den = den.negate()
        }
        val gcd = num.abs().gcd(den)
        return RationalTime(
            numerator = num.divide(gcd).toLongExactCompat(),
            denominator = den.divide(gcd).toLongExactCompat(),
        )
    }

    operator fun plus(other: RationalTime): RationalTime {
        val aNum = BigInteger.valueOf(numerator)
        val aDen = BigInteger.valueOf(denominator)
        val bNum = BigInteger.valueOf(other.numerator)
        val bDen = BigInteger.valueOf(other.denominator)
        return fromBigIntegers(aNum.multiply(bDen).add(bNum.multiply(aDen)), aDen.multiply(bDen))
    }

    operator fun minus(other: RationalTime): RationalTime {
        val aNum = BigInteger.valueOf(numerator)
        val aDen = BigInteger.valueOf(denominator)
        val bNum = BigInteger.valueOf(other.numerator)
        val bDen = BigInteger.valueOf(other.denominator)
        return fromBigIntegers(aNum.multiply(bDen).subtract(bNum.multiply(aDen)), aDen.multiply(bDen))
    }

    operator fun times(other: RationalTime): RationalTime {
        val aNum = BigInteger.valueOf(numerator)
        val aDen = BigInteger.valueOf(denominator)
        val bNum = BigInteger.valueOf(other.numerator)
        val bDen = BigInteger.valueOf(other.denominator)
        return fromBigIntegers(aNum.multiply(bNum), aDen.multiply(bDen))
    }

    operator fun div(other: RationalTime): RationalTime {
        require(other.numerator != 0L) { "Cannot divide RationalTime by zero" }
        val aNum = BigInteger.valueOf(numerator)
        val aDen = BigInteger.valueOf(denominator)
        val bNum = BigInteger.valueOf(other.numerator)
        val bDen = BigInteger.valueOf(other.denominator)
        return fromBigIntegers(aNum.multiply(bDen), aDen.multiply(bNum))
    }

    override operator fun compareTo(other: RationalTime): Int {
        val left = BigInteger.valueOf(numerator).multiply(BigInteger.valueOf(other.denominator))
        val right = BigInteger.valueOf(other.numerator).multiply(BigInteger.valueOf(denominator))
        val signFlip = (if (denominator < 0L) -1 else 1) * (if (other.denominator < 0L) -1 else 1)
        return left.compareTo(right) * signFlip
    }

    fun coerceIn(min: RationalTime, max: RationalTime): RationalTime {
        require(min <= max) { "Cannot coerce to empty RationalTime range ($min > $max)" }
        return when {
            this < min -> min
            this > max -> max
            else -> this
        }
    }

    fun toMilliseconds(): Long = toScaledRounded(1_000L)

    fun toMicroseconds(): Long = toScaledRounded(1_000_000L)

    fun toFractionOf(total: RationalTime): Float {
        if (total.numerator == 0L) return 0f
        var num = BigInteger.valueOf(numerator).multiply(BigInteger.valueOf(total.denominator))
        var den = BigInteger.valueOf(denominator).multiply(BigInteger.valueOf(total.numerator))
        if (den.signum() < 0) {
            num = num.negate()
            den = den.negate()
        }
        val gcd = num.abs().gcd(den)
        val rNum = num.divide(gcd)
        val rDen = den.divide(gcd)
        return (rNum.toDouble() / rDen.toDouble()).toFloat()
    }

    fun toFrameIndex(fpsNumerator: Long, fpsDenominator: Long = 1L): Long {
        require(fpsNumerator > 0L && fpsDenominator > 0L) { "FPS must be positive" }
        var num = BigInteger.valueOf(numerator).multiply(BigInteger.valueOf(fpsNumerator))
        var den = BigInteger.valueOf(denominator).multiply(BigInteger.valueOf(fpsDenominator))
        if (den.signum() < 0) {
            num = num.negate()
            den = den.negate()
        }
        if (num.signum() <= 0) return 0L
        return num.divide(den).toLongExactCompat()
    }

    fun snapToFrame(fpsNumerator: Long, fpsDenominator: Long = 1L): RationalTime {
        val index = toFrameIndex(fpsNumerator, fpsDenominator)
        return fromFrames(index, fpsNumerator, fpsDenominator)
    }

    private fun toScaledRounded(scale: Long): Long {
        if (numerator == 0L) return 0L
        var num = BigInteger.valueOf(numerator).multiply(BigInteger.valueOf(scale))
        var den = BigInteger.valueOf(denominator)
        if (den.signum() < 0) {
            num = num.negate()
            den = den.negate()
        }
        val half = den.shiftRight(1)
        val rounded = if (num.signum() >= 0) {
            num.add(half).divide(den)
        } else {
            num.subtract(half).divide(den)
        }
        return rounded.toLongExactCompat()
    }

    companion object {
        val ZERO = RationalTime(0L, 1L)
        val ONE = RationalTime(1L, 1L)

        fun of(numerator: Long, denominator: Long = 1L): RationalTime =
            RationalTime(numerator, denominator).normalized()

        fun fromMilliseconds(ms: Long): RationalTime = of(ms, 1_000L)

        fun fromMicroseconds(us: Long): RationalTime = of(us, 1_000_000L)

        fun fromFrames(frameIndex: Long, fpsNumerator: Long, fpsDenominator: Long = 1L): RationalTime {
            require(fpsNumerator > 0L && fpsDenominator > 0L) { "FPS must be positive" }
            return of(frameIndex, 1L) * of(fpsDenominator, fpsNumerator)
        }

        fun fromSpeed(speed: Float): RationalTime {
            val safe = if (speed.isNaN() || speed.isInfinite() || speed <= 0f) 1.0 else speed.toDouble()
            val scaled = (safe * 10_000.0).roundToLong().coerceAtLeast(1L)
            return of(scaled, 10_000L)
        }

        private fun fromBigIntegers(rawNum: BigInteger, rawDen: BigInteger): RationalTime {
            require(rawDen.signum() != 0) { "RationalTime denominator must not be zero" }
            if (rawNum.signum() == 0) return ZERO
            var num = rawNum
            var den = rawDen
            if (den.signum() < 0) {
                num = num.negate()
                den = den.negate()
            }
            val gcd = num.abs().gcd(den)
            val rNum = num.divide(gcd)
            val rDen = den.divide(gcd)
            return RationalTime(rNum.toLongExactCompat(), rDen.toLongExactCompat())
        }
    }
}
