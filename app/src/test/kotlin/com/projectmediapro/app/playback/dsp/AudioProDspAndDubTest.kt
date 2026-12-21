package com.projectmediapro.app.playback.dsp

import com.projectmediapro.app.data.media.MonoPcm16
import com.projectmediapro.app.data.media.OfflineVoiceDubMath
import com.projectmediapro.core.model.AudioEnhanceConfig
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class AudioProDspAndDubTest {

    private fun sineShort(frames: Int, sampleRate: Int, freqHz: Float, amp: Float): ShortArray =
        ShortArray(frames) { i ->
            val v = sin(2.0 * PI * freqHz * i / sampleRate) * amp
            (v * 32767.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

    private fun rms(samples: ShortArray, startIdx: Int = 0): Double {
        if (samples.isEmpty() || startIdx >= samples.size) return 0.0
        var sum = 0.0
        val count = samples.size - startIdx
        for (i in startIdx until samples.size) {
            val v = samples[i].toDouble() / 32768.0
            sum += v * v
        }
        return sqrt(sum / count)
    }

    @Test
    fun audioEnhanceConfig_defaultsAreIdentityAndSanitizedClampsExtremes() {
        val defaultCfg = AudioEnhanceConfig()
        assertTrue(defaultCfg.isIdentity)
        assertFalse(defaultCfg.hasActiveGraphicEq)
        assertEquals(0f, defaultCfg.safeCompressorStrength, 1e-6f)
        assertEquals(1f, defaultCfg.safeStereoWidth, 1e-6f)

        val dirty = AudioEnhanceConfig(
            eqBandsDb = listOf(Float.NaN, 25f, -30f),
            compressorStrength = 2.5f,
            loudnessNormalizeEnabled = true,
            stereoWidth = 5f,
        )
        val clean = dirty.sanitized()
        assertFalse(clean.isIdentity)
        assertEquals(AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT, clean.eqBandsDb.size)
        assertEquals(0f, clean.eqBandsDb[0], 1e-6f)
        assertEquals(12f, clean.eqBandsDb[1], 1e-6f)
        assertEquals(-12f, clean.eqBandsDb[2], 1e-6f)
        assertEquals(1f, clean.compressorStrength, 1e-6f)
        assertEquals(2f, clean.stereoWidth, 1e-6f)
    }

    @Test
    fun graphicEq_boosts1kHzBandRelativeToFlat() {
        val sr = 48_000
        val frames = 4_800
        val input = sineShort(frames, sr, freqHz = 1_000f, amp = 0.20f)

        val flatOut = ShortArray(frames)
        AudioDspChain(sr, 1, AudioDspConfig()).processBlock(input, flatOut, frames, 0L)

        val bands = MutableList(AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT) { 0f }
        bands[5] = 9f // 1 kHz band
        val eqOut = ShortArray(frames)
        AudioDspChain(sr, 1, AudioDspConfig(eqBandsDb = bands)).processBlock(input, eqOut, frames, 0L)

        val flatRms = rms(flatOut, startIdx = 1_200)
        val eqRms = rms(eqOut, startIdx = 1_200)
        assertTrue("Expected 1 kHz EQ boost ($eqRms) > flat ($flatRms)", eqRms > flatRms * 1.5)
    }

    @Test
    fun compressor_reducesLoudSignalPeakLevel() {
        val sr = 48_000
        val frames = 9_600
        val loud = sineShort(frames, sr, freqHz = 440f, amp = 0.75f)
        val dryOut = ShortArray(frames)
        val compOut = ShortArray(frames)

        AudioDspChain(sr, 1, AudioDspConfig()).processBlock(loud, dryOut, frames, 0L)
        AudioDspChain(sr, 1, AudioDspConfig(compressorStrength = 0.85f)).processBlock(loud, compOut, frames, 0L)

        val dryRms = rms(dryOut, startIdx = 2_400)
        val compRms = rms(compOut, startIdx = 2_400)
        assertTrue("Expected compressed RMS ($compRms) < dry RMS ($dryRms)", compRms < dryRms)
    }

    @Test
    fun loudnessNormalizer_boostsQuietDialogueAndLeavesSilenceQuiet() {
        val sr = 48_000
        val frames = 24_000 // 500 ms
        val quietSpeech = sineShort(frames, sr, freqHz = 300f, amp = 0.04f)
        val normOut = ShortArray(frames)
        AudioDspChain(sr, 1, AudioDspConfig(loudnessNormalizeEnabled = true))
            .processBlock(quietSpeech, normOut, frames, 0L)

        val inRms = rms(quietSpeech, startIdx = 12_000)
        val outRms = rms(normOut, startIdx = 12_000)
        assertTrue("Expected normalizer to lift quiet RMS ($outRms > $inRms)", outRms > inRms * 1.4)

        val silence = ShortArray(frames) { 0 }
        val silenceOut = ShortArray(frames)
        AudioDspChain(sr, 1, AudioDspConfig(loudnessNormalizeEnabled = true))
            .processBlock(silence, silenceOut, frames, 0L)
        assertEquals(0.0, rms(silenceOut), 1e-6)
    }

    @Test
    fun stereoWidener_collapsesToMonoAtZeroAndWidensAboveOne() {
        val sr = 48_000
        val frames = 256
        val stereoIn = ShortArray(frames * 2)
        for (i in 0 until frames) {
            stereoIn[i * 2] = (0.4f * 32767f).toInt().toShort()
            stereoIn[i * 2 + 1] = (0.1f * 32767f).toInt().toShort()
        }

        val monoOut = ShortArray(frames * 2)
        AudioDspChain(sr, 2, AudioDspConfig(stereoWidth = 0f))
            .processBlock(stereoIn, monoOut, frames, 0L)
        assertTrue(abs(monoOut[100] - monoOut[101]) <= 2)

        val wideOut = ShortArray(frames * 2)
        AudioDspChain(sr, 2, AudioDspConfig(stereoWidth = 1.8f))
            .processBlock(stereoIn, wideOut, frames, 0L)
        val inDiff = abs(stereoIn[100] - stereoIn[101])
        val wideDiff = abs(wideOut[100] - wideOut[101])
        assertTrue("Expected widened L-R delta ($wideDiff) > input delta ($inDiff)", wideDiff > inDiff)
    }

    @Test
    fun offlineVoiceDubMath_wavRoundTripResampleAndAlignedMix() {
        val sr = OfflineVoiceDubMath.TARGET_SAMPLE_RATE
        val tone = sineShort(frames = 2_400, sampleRate = sr, freqHz = 500f, amp = 0.5f)
        val tmp = File.createTempFile("dub_test_", ".wav")
        try {
            OfflineVoiceDubMath.writeMonoWav16(tmp, tone, sr)
            val decoded = OfflineVoiceDubMath.readMonoPcm16(tmp)
                ?: throw AssertionError("Expected decoded WAV buffer")
            assertEquals(sr, decoded.sampleRate)
            assertEquals(tone.size, decoded.samples.size)
            assertEquals(tone[100], decoded.samples[100])

            val resampled = OfflineVoiceDubMath.resampleMono(
                MonoPcm16(sampleRate = 12_000, samples = ShortArray(120) { 1_000 }),
                targetRate = 24_000,
            )
            assertEquals(240, resampled.size)

            val mixed = OfflineVoiceDubMath.mixAlignedSegments(
                placedSegments = listOf(0L to tone, 500L to tone),
                sampleRate = sr,
            )
            // 500 ms offset = 12,000 samples + 2,400 samples = 14,400 total
            assertEquals(14_400, mixed.size)
            // Gap between 2,400 and 12,000 should be silent
            assertEquals(0.toShort(), mixed[6_000])
            // Second segment at 12,000 should carry energy
            assertTrue(rms(mixed, startIdx = 12_000) > 0.1)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun audioEnhanceConfig_deserializesLegacySchemaV1JsonWithoutProDspFields() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val decoded = json.decodeFromString<AudioEnhanceConfig>(
            "{\"eqPreset\":\"VOCAL_CLARITY\",\"noiseGateEnabled\":true}",
        )
        assertTrue(decoded.noiseGateEnabled)
        assertTrue(decoded.eqBandsDb.isEmpty())
        assertEquals(0f, decoded.compressorStrength, 1e-6f)
        assertFalse(decoded.loudnessNormalizeEnabled)
        assertEquals(1f, decoded.stereoWidth, 1e-6f)
    }
}
