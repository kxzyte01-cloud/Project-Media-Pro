package com.projectmediapro.app.playback.dsp


import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt


/** Normalized RBJ cookbook coefficients (a0 == 1). */
data class BiquadCoeffs(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
)


/**
 * Direct-Form-I biquad with per-channel state. [retune] swaps coefficients WITHOUT clearing
 * state, so sweeping a filter cutoff never clicks or pops.
 */
class Biquad(coeffs: BiquadCoeffs, channelCount: Int) {
    private var c = coeffs
    private val x1 = FloatArray(channelCount)
    private val x2 = FloatArray(channelCount)
    private val y1 = FloatArray(channelCount)
    private val y2 = FloatArray(channelCount)


    fun retune(coeffs: BiquadCoeffs) {
        c = coeffs
    }


    fun process(sample: Float, channel: Int): Float {
        val out = c.b0 * sample + c.b1 * x1[channel] + c.b2 * x2[channel] -
            c.a1 * y1[channel] - c.a2 * y2[channel]
        x2[channel] = x1[channel]
        x1[channel] = sample
        y2[channel] = y1[channel]
        y1[channel] = out
        return out
    }


    fun reset() {
        x1.fill(0f); x2.fill(0f); y1.fill(0f); y2.fill(0f)
    }


    companion object {
        private fun safeFc(sampleRate: Int, cutoffHz: Float): Double {
            val safeSr = sampleRate.coerceAtLeast(1)
            val maxFc = (safeSr / 2.0 * 0.98).coerceAtLeast(10.0)
            val fc = if (cutoffHz.isFinite()) cutoffHz.toDouble() else 1_000.0
            return fc.coerceIn(10.0, maxFc)
        }


        fun lowPass(sampleRate: Int, cutoffHz: Float, q: Float): BiquadCoeffs {
            val w0 = 2.0 * PI * safeFc(sampleRate, cutoffHz) / sampleRate.coerceAtLeast(1)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.05f))
            val cosW = cos(w0)
            val a0 = 1.0 + alpha
            return BiquadCoeffs(
                b0 = (((1.0 - cosW) / 2.0) / a0).toFloat(),
                b1 = ((1.0 - cosW) / a0).toFloat(),
                b2 = (((1.0 - cosW) / 2.0) / a0).toFloat(),
                a1 = ((-2.0 * cosW) / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }


        fun highPass(sampleRate: Int, cutoffHz: Float, q: Float): BiquadCoeffs {
            val w0 = 2.0 * PI * safeFc(sampleRate, cutoffHz) / sampleRate.coerceAtLeast(1)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.05f))
            val cosW = cos(w0)
            val a0 = 1.0 + alpha
            return BiquadCoeffs(
                b0 = (((1.0 + cosW) / 2.0) / a0).toFloat(),
                b1 = (-(1.0 + cosW) / a0).toFloat(),
                b2 = (((1.0 + cosW) / 2.0) / a0).toFloat(),
                a1 = ((-2.0 * cosW) / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }


        fun lowShelf(sampleRate: Int, cutoffHz: Float, gainDb: Float): BiquadCoeffs {
            val a = 10.0.pow((if (gainDb.isFinite()) gainDb else 0f).coerceIn(-48f, 48f) / 40.0)
            val w0 = 2.0 * PI * safeFc(sampleRate, cutoffHz) / sampleRate.coerceAtLeast(1)
            val cosW = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / 1.0 - 1.0) + 2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha
            return BiquadCoeffs(
                b0 = (a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha) / a0).toFloat(),
                b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW) / a0).toFloat(),
                b2 = (a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0).toFloat(),
                a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW) / a0).toFloat(),
                a2 = (((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha) / a0).toFloat(),
            )
        }


        fun highShelf(sampleRate: Int, cutoffHz: Float, gainDb: Float): BiquadCoeffs {
            val a = 10.0.pow((if (gainDb.isFinite()) gainDb else 0f).coerceIn(-48f, 48f) / 40.0)
            val w0 = 2.0 * PI * safeFc(sampleRate, cutoffHz) / sampleRate.coerceAtLeast(1)
            val cosW = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / 1.0 - 1.0) + 2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
            return BiquadCoeffs(
                b0 = (a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha) / a0).toFloat(),
                b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW) / a0).toFloat(),
                b2 = (a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha) / a0).toFloat(),
                a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW) / a0).toFloat(),
                a2 = (((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0).toFloat(),
            )
        }


        fun peaking(sampleRate: Int, cutoffHz: Float, gainDb: Float, q: Float): BiquadCoeffs {
            val a = 10.0.pow((if (gainDb.isFinite()) gainDb else 0f).coerceIn(-48f, 48f) / 40.0)
            val w0 = 2.0 * PI * safeFc(sampleRate, cutoffHz) / sampleRate.coerceAtLeast(1)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.05f))
            val cosW = cos(w0)
            val a0 = 1.0 + alpha / a
            return BiquadCoeffs(
                b0 = ((1.0 + alpha * a) / a0).toFloat(),
                b1 = ((-2.0 * cosW) / a0).toFloat(),
                b2 = ((1.0 - alpha * a) / a0).toFloat(),
                a1 = ((-2.0 * cosW) / a0).toFloat(),
                a2 = ((1.0 - alpha / a) / a0).toFloat(),
            )
        }


        /** 4th-order Butterworth Q pair — cascading these yields a true 24 dB/oct low-pass. */
        val BUTTERWORTH_Q4: FloatArray = floatArrayOf(0.54119610f, 1.30656296f)
    }
}
