package com.projectmediapro.app.playback.dsp

import com.projectmediapro.core.model.AudioEnhanceConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class VoiceDenoiserTest {

    @Test
    fun `steady broadband noise is attenuated while preserving zero-NaN stability`() {
        val sr = 48_000
        val frames = 4_800 // 100 ms
        val rng = Random(42)
        val raw = FloatArray(frames) { (rng.nextFloat() * 2f - 1f) * 0.08f }
        val denoised = raw.copyOf()

        NativeVoiceDenoiser(sampleRate = sr, channelCount = 1).use { dn ->
            dn.processInterleaved(denoised, frames, strength = 0.90f)
        }

        // Measure tail half (after initial noise-floor convergence + 2-hop OLA latency)
        val start = 2_400
        var rawEnergy = 0.0
        var outEnergy = 0.0
        for (i in start until frames) {
            assertTrue("output must be finite", denoised[i].isFinite())
            rawEnergy += raw[i] * raw[i]
            outEnergy += denoised[i] * denoised[i]
        }
        val rawRms = sqrt(rawEnergy / (frames - start))
        val outRms = sqrt(outEnergy / (frames - start))
        assertTrue("Expected significant broadband noise attenuation ($outRms vs $rawRms)", outRms < rawRms * 0.45)
    }

    @Test
    fun `zero strength reconstructs signal cleanly and stereo channels stay independent`() {
        val sr = 48_000
        val frames = 3_072
        val stereo = FloatArray(frames * 2)
        for (f in 0 until frames) {
            // Left: 440 Hz tone; Right: silence
            stereo[f * 2] = (sin(2.0 * PI * 440.0 * f / sr) * 0.5).toFloat()
            stereo[f * 2 + 1] = 0f
        }
        NativeVoiceDenoiser(sampleRate = sr, channelCount = 2).use { dn ->
            dn.processInterleaved(stereo, frames, strength = 0f)
        }
        var maxRight = 0f
        var leftEnergy = 0.0
        for (f in 1_024 until frames) {
            val l = stereo[f * 2]
            val r = stereo[f * 2 + 1]
            if (kotlin.math.abs(r) > maxRight) maxRight = kotlin.math.abs(r)
            leftEnergy += l * l
        }
        assertTrue("Right channel must remain silent (no L->R bleed)", maxRight < 1e-5f)
        assertTrue("Left channel tone must pass through intact", sqrt(leftEnergy / (frames - 1_024)) > 0.30)
    }

    @Test
    fun `audio enhance sanitization and dsp chain lifecycle work cleanly`() {
        val wild = AudioEnhanceConfig(voiceDenoiseStrength = Float.NaN).sanitized()
        assertEquals(0f, wild.voiceDenoiseStrength, 1e-4f)
        assertTrue(wild.isIdentity)

        val active = AudioEnhanceConfig(voiceDenoiseStrength = 2.5f).sanitized()
        assertEquals(1f, active.voiceDenoiseStrength, 1e-4f)
        assertFalse(active.isIdentity)

        val dspCfg = AudioDspConfig(voiceDenoiseStrength = 0.7f)
        assertFalse(dspCfg.isPassthrough)

        val chain = AudioDspChain(48_000, 1, dspCfg)
        val input = ShortArray(1_024) { ((it % 32) * 200).toShort() }
        val output = ShortArray(1_024)
        chain.processBlock(input, output, 1_024, 0L)
        chain.reset()
        chain.release()
        chain.release() // idempotent
    }

    @Test
    fun `extreme finite and non-finite inputs never poison denoiser state and schema v1 json defaults safely`() {
        val frames = 2_048
        val pcm = FloatArray(frames) { i ->
            when (i) {
                10 -> 1e20f
                11 -> -1e20f
                12 -> Float.NaN
                13 -> Float.POSITIVE_INFINITY
                else -> 0.05f
            }
        }
        NativeVoiceDenoiser(sampleRate = 48_000, channelCount = 1).use { dn ->
            dn.processInterleaved(pcm, frames, strength = 0.8f)
        }
        for (i in pcm.indices) {
            assertTrue("Sample $i must stay finite after extreme input", pcm[i].isFinite())
        }

        val legacyJson = Json { ignoreUnknownKeys = true }
        val decoded = legacyJson.decodeFromString(AudioEnhanceConfig.serializer(), "{}")
        assertEquals(0f, decoded.voiceDenoiseStrength, 1e-4f)
        assertTrue(decoded.isIdentity)
    }
}
