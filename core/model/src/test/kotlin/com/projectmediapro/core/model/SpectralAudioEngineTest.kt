package com.projectmediapro.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectralAudioEngineTest {

    @Test
    fun fftInPlace_roundTripsArbitrarySignalAccurately() {
        val n = 512
        val original = FloatArray(n) { i ->
            (0.6 * sin(2.0 * PI * 7.0 * i / n) + 0.3 * sin(2.0 * PI * 29.0 * i / n)).toFloat()
        }
        val re = original.copyOf()
        val im = FloatArray(n)

        SpectralAudioEngine.fftInPlace(re, im, inverse = false)
        SpectralAudioEngine.fftInPlace(re, im, inverse = true)

        var maxErr = 0f
        for (i in 0 until n) {
            val err = abs(re[i] - original[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("FFT/IFFT max error should be < 1e-4, was $maxErr", maxErr < 1e-4f)
    }

    @Test
    fun trackBeats_detects120BpmClickTrackAccurately() {
        val sr = 16_000
        val durationSec = 6
        val pcm = ShortArray(sr * durationSec)
        // Generate crisp 120 BPM clicks (every 500 ms = 8000 samples)
        val beatSamples = sr / 2
        for (beatIdx in 0 until durationSec * 2) {
            val start = beatIdx * beatSamples
            for (k in 0 until 600) {
                val idx = start + k
                if (idx < pcm.size) {
                    val env = exp(-k.toDouble() / 90.0)
                    val tone = sin(2.0 * PI * 180.0 * k / sr) + 0.6 * sin(2.0 * PI * 1400.0 * k / sr)
                    pcm[idx] = (env * tone * 14_000.0).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
        }

        val result = SpectralAudioEngine.trackBeats(pcm, sampleRateHz = sr, minSpacingMs = 280L)
        assertTrue("Expected BPM near 120 (got ${result.bpm})", result.bpm in 112f..128f)
        assertTrue("Expected at least 8 beats (got ${result.beatTimesMs.size})", result.beatTimesMs.size >= 8)
        assertEquals(result.beatTimesMs.size, result.beatStrengths.size)
        for (i in 1 until result.beatTimesMs.size) {
            assertTrue(result.beatTimesMs[i] - result.beatTimesMs[i - 1] >= 280L)
        }
    }

    @Test
    fun trackBeats_rejectsConstantSteadyToneAndSilence() {
        val sr = 16_000
        // 4 seconds of pure steady 440 Hz tone (non-bin-centered -> tests noise floor)
        val steadyTone = ShortArray(sr * 4) { i ->
            (sin(2.0 * PI * 440.0 * i / sr) * 16_000.0).toInt().toShort()
        }
        val toneResult = SpectralAudioEngine.trackBeats(steadyTone, sampleRateHz = sr)
        assertTrue("Steady tone must yield 0 beats (got ${toneResult.beatTimesMs.size})", toneResult.beatTimesMs.isEmpty())

        val silence = ShortArray(sr * 3)
        assertTrue(SpectralAudioEngine.trackBeats(silence, sr).beatTimesMs.isEmpty())
    }

    @Test
    fun separateHarmonicInPlace_preservesHarmonicToneAndSuppressesImpulseClick() {
        val sr = 16_000
        // Non-multiple-of-256 length (16,000 samples = 1.0 s) to verify centered STFT tail preservation
        val n = sr
        val signal = FloatArray(n) { i ->
            (0.35 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }
        val impulseCenter = n / 2
        for (k in -8..8) {
            signal[impulseCenter + k] += if (k % 2 == 0) 0.55f else -0.55f
        }

        val beforeHarmonicRms = rms(signal, 2_000, 6_000)
        val beforeTailRms = rms(signal, n - 200, n)
        val beforePeakAtClick = abs(signal[impulseCenter])

        SpectralAudioEngine.separateHarmonicInPlace(signal, sampleRateHz = sr)

        val afterHarmonicRms = rms(signal, 2_000, 6_000)
        val afterTailRms = rms(signal, n - 200, n)
        val afterPeakAtClick = abs(signal[impulseCenter])

        assertTrue(signal.all { it.isFinite() })
        assertTrue(
            "Harmonic 440 Hz energy should be largely preserved ($afterHarmonicRms vs $beforeHarmonicRms)",
            afterHarmonicRms > beforeHarmonicRms * 0.65f,
        )
        assertTrue(
            "Centered STFT must preserve trailing samples without hard-zero truncation ($afterTailRms vs $beforeTailRms)",
            afterTailRms > beforeTailRms * 0.55f,
        )
        assertTrue(
            "Percussive impulse peak should be attenuated ($afterPeakAtClick vs $beforePeakAtClick)",
            afterPeakAtClick < beforePeakAtClick * 0.75f,
        )
    }

    @Test
    fun edgeCases_emptyNanExtremeValuesAndAdaptiveThreshold() {
        assertEquals(0, SpectralAudioEngine.computeOnsetStrength(ShortArray(0)).size)
        assertEquals(0, SpectralAudioEngine.computeOnsetStrength(ShortArray(100), sampleRateHz = 50).size)
        assertTrue(SpectralAudioEngine.trackBeats(ShortArray(0)).beatTimesMs.isEmpty())
        assertTrue(SpectralAudioEngine.trackBeats(ShortArray(4096) { Short.MIN_VALUE }, minSpacingMs = 0L).beatTimesMs.isEmpty())

        // NaN, Infinity, and huge finite floats (1e25f) must never produce NaN after HPSS
        val dirty = FloatArray(4096) { i ->
            when (i) {
                10 -> Float.NaN
                20 -> Float.POSITIVE_INFINITY
                30 -> 1e25f
                else -> 0.1f * sin(2.0 * PI * 300.0 * i / 16_000.0).toFloat()
            }
        }
        SpectralAudioEngine.separateHarmonicInPlace(dirty, 16_000)
        assertTrue("HPSS output must be 100% finite even on extreme inputs", dirty.all { it.isFinite() })

        // Adaptive threshold: loud track -> higher threshold than quiet track, both clamped in [-55, -18]
        val loud = ShortArray(16_000) { i -> (sin(2.0 * PI * 440.0 * i / 16_000.0) * 28_000.0).toInt().toShort() }
        val quiet = ShortArray(16_000) { i -> (sin(2.0 * PI * 440.0 * i / 16_000.0) * 1_200.0).toInt().toShort() }
        val loudDb = SpectralAudioEngine.computeAdaptiveThresholdDb(loud)
        val quietDb = SpectralAudioEngine.computeAdaptiveThresholdDb(quiet)
        assertTrue("Loud threshold ($loudDb) should exceed quiet threshold ($quietDb)", loudDb > quietDb)
        assertTrue(loudDb in -55f..-18f)
        assertTrue(quietDb in -55f..-18f)
        assertEquals(-38f, SpectralAudioEngine.computeAdaptiveThresholdDb(ShortArray(0)), 0.01f)
    }

    @Test
    fun trackBeats_halfTimeAndDownbeatsReduceDensityAndPreserveBpm() {
        val sr = 16_000
        val durationSec = 8
        val pcm = ShortArray(sr * durationSec)
        val beatSamples = sr / 2 // 120 BPM (500 ms per beat)
        for (beatIdx in 0 until durationSec * 2) {
            val start = beatIdx * beatSamples
            val accent = if (beatIdx % 4 == 0) 1.0 else 0.55
            for (k in 0 until 650) {
                val idx = start + k
                if (idx < pcm.size) {
                    val env = exp(-k.toDouble() / 95.0)
                    val tone = sin(2.0 * PI * 90.0 * k / sr) + 0.5 * sin(2.0 * PI * 2_600.0 * k / sr)
                    pcm[idx] = (env * tone * 15_000.0 * accent).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
        }

        val all = SpectralAudioEngine.trackBeats(
            pcm,
            sampleRateHz = sr,
            mode = BeatDetectionMode.ALL_BEATS,
            percussiveFocus = true,
        )
        val half = SpectralAudioEngine.trackBeats(
            pcm,
            sampleRateHz = sr,
            mode = BeatDetectionMode.HALF_TIME,
            percussiveFocus = true,
        )
        val down = SpectralAudioEngine.trackBeats(
            pcm,
            sampleRateHz = sr,
            mode = BeatDetectionMode.STRONG_DOWNBEATS,
            percussiveFocus = true,
        )

        assertTrue("Expected ALL_BEATS >= 10, got ${all.beatTimesMs.size}", all.beatTimesMs.size >= 10)
        assertTrue("Expected HALF_TIME (${half.beatTimesMs.size}) < ALL_BEATS (${all.beatTimesMs.size})", half.beatTimesMs.size < all.beatTimesMs.size)
        assertTrue("Expected DOWNBEATS (${down.beatTimesMs.size}) < ALL_BEATS (${all.beatTimesMs.size})", down.beatTimesMs.size < all.beatTimesMs.size)
        assertTrue("Expected HALF_TIME BPM near 120, got ${half.bpm}", half.bpm in 112f..128f)
        assertTrue("Expected DOWNBEATS BPM near 120, got ${down.bpm}", down.bpm in 112f..128f)
    }

    @Test
    fun trackBeats_bassDropsAndSensitivityHandleMixedAndSilentSignals() {
        val sr = 16_000
        val durationSec = 6
        val pcm = ShortArray(sr * durationSec)
        val beatSamples = sr / 2 // 120 BPM low-end kicks + steady vocal-band carrier
        for (i in pcm.indices) {
            pcm[i] = (sin(2.0 * PI * 850.0 * i / sr) * 2_200.0).toInt().toShort()
        }
        for (beatIdx in 0 until durationSec * 2) {
            val start = beatIdx * beatSamples
            for (k in 0 until 800) {
                val idx = start + k
                if (idx < pcm.size) {
                    val env = exp(-k.toDouble() / 130.0)
                    val kick = sin(2.0 * PI * 75.0 * k / sr) * 18_000.0 * env
                    pcm[idx] = (pcm[idx].toDouble() + kick).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
        }

        val drops = SpectralAudioEngine.trackBeats(
            pcm,
            sampleRateHz = sr,
            mode = BeatDetectionMode.BASS_DROPS,
            sensitivity = BeatSensitivity.BALANCED,
            percussiveFocus = true,
        )
        assertTrue("Expected bass drops >= 4, got ${drops.beatTimesMs.size}", drops.beatTimesMs.size >= 4)
        for (i in 1 until drops.beatTimesMs.size) {
            assertTrue("Bass drops spacing >= 420ms", drops.beatTimesMs[i] - drops.beatTimesMs[i - 1] >= 420L)
        }

        val silence = ShortArray(sr * 3)
        for (mode in BeatDetectionMode.entries) {
            for (sens in BeatSensitivity.entries) {
                val res = SpectralAudioEngine.trackBeats(
                    silence,
                    sampleRateHz = sr,
                    mode = mode,
                    sensitivity = sens,
                    percussiveFocus = true,
                )
                assertTrue("Silence must yield 0 beats for $mode/$sens", res.beatTimesMs.isEmpty())
            }
        }
    }

    private fun rms(buf: FloatArray, start: Int, end: Int): Float {
        var sumSq = 0.0
        for (i in start until end) {
            val v = buf[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (end - start).toDouble()).toFloat()
    }
}
