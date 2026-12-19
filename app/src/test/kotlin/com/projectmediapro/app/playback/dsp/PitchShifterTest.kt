package com.projectmediapro.app.playback.dsp

import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.Clip
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class PitchShifterTest {

    @Test
    fun `octave up pitch shift doubles dominant sine frequency cleanly`() {
        val sr = 48_000
        val frames = 12_288 // 256 ms
        val inputFreq = 440.0
        val pcm = FloatArray(frames) { f ->
            (sin(2.0 * PI * inputFreq * f / sr) * 0.5).toFloat()
        }

        NativePitchShifter(sampleRate = sr, channelCount = 1).use { ps ->
            ps.processInterleaved(pcm, frames, semitones = 12f, formantPreserve = false)
        }

        // Measure zero-crossings in the steady-state tail (after 4-hop OLA warm-up)
        val start = 4_096
        var crossings = 0
        var energy = 0.0
        for (i in start + 1 until frames) {
            assertTrue("Sample $i must be finite", pcm[i].isFinite())
            energy += pcm[i] * pcm[i]
            if ((pcm[i - 1] <= 0f && pcm[i] > 0f) || (pcm[i - 1] >= 0f && pcm[i] < 0f)) {
                crossings++
            }
        }
        val durationSec = (frames - start - 1).toDouble() / sr
        val measuredHz = (crossings / 2.0) / durationSec
        val rms = sqrt(energy / (frames - start - 1))

        assertTrue("Expected audible shifted output (rms=$rms)", rms > 0.12)
        assertTrue(
            "Expected ~880 Hz after +12 st shift (measured=${measuredHz.toInt()} Hz)",
            measuredHz in 780.0..980.0,
        )
    }

    @Test
    fun `zero semitones preserves signal and keeps stereo channels independent`() {
        val sr = 48_000
        val frames = 6_144
        val stereo = FloatArray(frames * 2)
        for (f in 0 until frames) {
            stereo[f * 2] = (sin(2.0 * PI * 440.0 * f / sr) * 0.5).toFloat()
            stereo[f * 2 + 1] = 0f
        }
        NativePitchShifter(sampleRate = sr, channelCount = 2).use { ps ->
            ps.processInterleaved(stereo, frames, semitones = 0f, formantPreserve = true)
        }
        var maxRight = 0f
        var leftEnergy = 0.0
        for (f in 2_048 until frames) {
            val l = stereo[f * 2]
            val r = stereo[f * 2 + 1]
            if (abs(r) > maxRight) maxRight = abs(r)
            leftEnergy += l * l
        }
        assertTrue("Right channel must remain silent (no L->R bleed)", maxRight < 1e-5f)
        assertTrue("Left channel tone must pass through intact", sqrt(leftEnergy / (frames - 2_048)) > 0.30)
    }

    @Test
    fun `preservePitch false links speed to tape-style pitch offset and schema v1 json defaults safely`() {
        val fastTapeClip = Clip(
            id = "c1",
            mediaUri = "file:///test.mp4",
            startTimeMs = 0L,
            durationMs = 2_000L,
            playbackSpeed = 2.0f,
            preservePitch = false,
        )
        val dspConfig = EditorPlaybackMapper.toAudioDspConfig(fastTapeClip, 2_000L)
        assertFalse("Tape-style 2x clip must not be passthrough", dspConfig.isPassthrough)
        assertEquals(12f, dspConfig.effectivePitchAtMs(1_000L), 0.05f)

        val preservedClip = fastTapeClip.copy(preservePitch = true)
        val preservedConfig = EditorPlaybackMapper.toAudioDspConfig(preservedClip, 2_000L)
        assertEquals(0f, preservedConfig.effectivePitchAtMs(1_000L), 0.01f)

        val legacyJson = Json { ignoreUnknownKeys = true }
        val decodedEnhance = legacyJson.decodeFromString(AudioEnhanceConfig.serializer(), "{}")
        assertEquals(0f, decodedEnhance.pitchSemitones, 1e-4f)
        assertTrue(decodedEnhance.formantPreserve)
        assertTrue(decodedEnhance.isIdentity)

        val decodedClip = legacyJson.decodeFromString(
            Clip.serializer(),
            """{"id":"c0","mediaUri":"file:///a.mp4","startTimeMs":0,"durationMs":1000}""",
        )
        assertTrue("Legacy clips must default to preservePitch = true", decodedClip.preservePitch)
    }

    @Test
    fun `extreme finite and non-finite inputs never poison shifter and dsp chain lifecycle is idempotent`() {
        val frames = 4_096
        val pcm = FloatArray(frames) { i ->
            when (i) {
                10 -> 1e20f
                11 -> -1e20f
                12 -> Float.NaN
                13 -> Float.POSITIVE_INFINITY
                else -> 0.05f
            }
        }
        NativePitchShifter(sampleRate = 48_000, channelCount = 1).use { ps ->
            ps.processInterleaved(pcm, frames, semitones = 4f, formantPreserve = true)
        }
        for (i in pcm.indices) {
            assertTrue("Sample $i must stay finite after extreme input", pcm[i].isFinite())
        }

        val wild = AudioEnhanceConfig(pitchSemitones = Float.NaN).sanitized()
        assertEquals(0f, wild.pitchSemitones, 1e-4f)
        assertTrue(wild.isIdentity)

        val chain = AudioDspChain(48_000, 1, AudioDspConfig(pitchSemitones = 5f, formantPreserve = true))
        val input = ShortArray(2_048) { ((it % 32) * 200).toShort() }
        val output = ShortArray(2_048)
        chain.processBlock(input, output, 2_048, 0L)
        chain.reset()
        chain.release()
        chain.release() // idempotent
    }

    @Test
    fun `octave down shift with formant preservation halves tone frequency cleanly`() {
        val sr = 48_000
        val frames = 12_288
        val pcm = FloatArray(frames) { f ->
            (sin(2.0 * PI * 880.0 * f / sr) * 0.5).toFloat()
        }
        NativePitchShifter(sampleRate = sr, channelCount = 1).use { ps ->
            ps.processInterleaved(pcm, frames, semitones = -12f, formantPreserve = true)
        }
        val start = 4_096
        var crossings = 0
        var energy = 0.0
        for (i in start + 1 until frames) {
            assertTrue("Sample $i must be finite", pcm[i].isFinite())
            energy += pcm[i] * pcm[i]
            if ((pcm[i - 1] <= 0f && pcm[i] > 0f) || (pcm[i - 1] >= 0f && pcm[i] < 0f)) {
                crossings++
            }
        }
        val durationSec = (frames - start - 1).toDouble() / sr
        val measuredHz = (crossings / 2.0) / durationSec
        val rms = sqrt(energy / (frames - start - 1))
        assertTrue("Expected audible downward-shifted output (rms=$rms)", rms > 0.08)
        assertTrue(
            "Expected ~440 Hz after -12 st shift (measured=${measuredHz.toInt()} Hz)",
            measuredHz in 380.0..500.0,
        )
    }
}
