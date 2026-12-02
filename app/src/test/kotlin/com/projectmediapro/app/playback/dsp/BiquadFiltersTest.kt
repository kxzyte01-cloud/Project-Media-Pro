package com.projectmediapro.app.playback.dsp


import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test


class BiquadFiltersTest {


    private fun steadyStateGain(filter: Biquad, input: (Int) -> Float, samples: Int = 4_000): Float {
        var last = 0f
        var peakIn = 0f
        var peakOut = 0f
        for (i in 0 until samples) {
            val x = input(i)
            last = filter.process(x, 0)
            if (i > samples / 2) {
                peakIn = maxOf(peakIn, abs(x))
                peakOut = maxOf(peakOut, abs(last))
            }
        }
        return if (peakIn <= 0f) 0f else peakOut / peakIn
    }


    @Test
    fun `low pass passes DC unchanged`() {
        val lp = Biquad(Biquad.lowPass(48_000, 1_000f, 0.707f), 1)
        val gain = steadyStateGain(lp, { 0.5f })
        assertEquals(1f, gain, 0.02f)
    }


    @Test
    fun `high pass blocks DC`() {
        val hp = Biquad(Biquad.highPass(48_000, 100f, 0.707f), 1)
        val gain = steadyStateGain(hp, { 0.5f })
        assertTrue("HP DC gain was $gain", gain < 0.02f)
    }


    @Test
    fun `fourth order butterworth cascade attenuates about 24 dB at double cutoff`() {
        val fs = 48_000
        val fc = 1_000f
        val stages = Biquad.BUTTERWORTH_Q4.map { q -> Biquad(Biquad.lowPass(fs, fc, q), 1) }
        val freq = fc * 2f
        var peak = 0f
        val n = 8_000
        for (i in 0 until n) {
            var x = sin(2.0 * PI * freq * i / fs).toFloat()
            for (stage in stages) x = stage.process(x, 0)
            if (i > n / 2) peak = maxOf(peak, abs(x))
        }
        val db = 20f * log10(peak.coerceAtLeast(1e-6f))
        assertTrue("cascade @2fc was $db dB", db < -20f && db > -29f)
    }


    @Test
    fun `low shelf boosts DC by its gain`() {
        val shelf = Biquad(Biquad.lowShelf(48_000, 200f, 6f), 1)
        val gain = steadyStateGain(shelf, { 0.25f })
        val expected = Math.pow(10.0, 6.0 / 20.0).toFloat()
        assertEquals(expected, gain, expected * 0.1f)
    }


    @Test
    fun `retune keeps state and stays stable`() {
        val b = Biquad(Biquad.lowPass(48_000, 18_000f, 0.707f), 1)
        for (i in 0 until 500) b.process(sin(i * 0.1f) * 0.5f, 0)
        b.retune(Biquad.lowPass(48_000, 500f, 0.707f))
        var maxOut = 0f
        for (i in 0 until 4_000) {
            val y = b.process(sin(i * 0.1f) * 0.5f, 0)
            assertTrue("unstable after retune: $y", y.isFinite() && abs(y) < 4f)
            maxOut = maxOf(maxOut, abs(y))
        }
        assertTrue(maxOut > 0f)
    }


    @Test
    fun `per-channel state is independent`() {
        val b = Biquad(Biquad.lowPass(48_000, 1_000f, 0.707f), 2)
        for (i in 0 until 2_000) {
            b.process(0.5f, 0)
            b.process(0f, 1)
        }
        val ch0 = b.process(0.5f, 0)
        val ch1 = b.process(0f, 1)
        assertTrue(ch0 > 0.4f)
        assertTrue(abs(ch1) < 0.001f)
    }
}
