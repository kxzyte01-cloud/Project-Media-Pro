package com.projectmediapro.app.playback.dsp

import com.projectmediapro.feature.captions.OnnxModelVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class NeuralVoiceDenoiserTest {

    /**
     * Deterministic fake 16 kHz streaming denoiser mimicking GTCRN's 256-sample hop cadence:
     * attenuates incoming signal by [gain] once a full 256-sample hop is buffered.
     */
    private class FakeHopDenoiserBackend(
        private val gain: Float = 0.25f,
        private val hopSize: Int = 256,
        private val abortAfterCalls: Int = Int.MAX_VALUE,
    ) : NeuralVoiceDenoiserBackend {
        override val targetSampleRate: Int = 16_000
        private val pending = ArrayList<Float>()
        var runCalls = 0
        var resetCalls = 0
        var closed = false

        override fun run(samples: FloatArray, sampleRate: Int): FloatArray? {
            if (closed || runCalls >= abortAfterCalls) return null
            runCalls++
            assertEquals(targetSampleRate, sampleRate)
            for (s in samples) pending.add(s)
            val hops = pending.size / hopSize
            if (hops <= 0) return FloatArray(0)
            val emitCount = hops * hopSize
            val out = FloatArray(emitCount) { idx -> pending[idx] * gain }
            pending.subList(0, emitCount).clear()
            return out
        }

        override fun reset() {
            resetCalls++
            pending.clear()
        }

        override fun close() {
            closed = true
            pending.clear()
        }
    }

    @Test
    fun gtcrnVariant_hasValidHttpsAndPinnedSha256Metadata() {
        val v = OnnxModelVariant.GTCRN_VOICE_DENOISE
        assertTrue(v.downloadUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/"))
        assertFalse(v.isTarBz2)
        assertTrue(v.expectedArchiveBytes in 100_000L..v.maxAllowedBytes)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(v.expectedSha256))
        assertEquals("gtcrn_simple.onnx", v.requiredMarkerFile)
    }

    @Test
    fun stereo48kStreaming_blendsDryWetAndReducesNoiseFloor() {
        val fakeFile = File.createTempFile("gtcrn_test", ".onnx").apply {
            writeBytes(ByteArray(32) { 1 })
            deleteOnExit()
        }
        val createdBackends = mutableListOf<FakeHopDenoiserBackend>()
        val denoiser = NeuralVoiceDenoiser(
            sampleRate = 48_000,
            channelCount = 2,
            modelFile = fakeFile,
            backendFactory = {
                FakeHopDenoiserBackend(gain = 0.2f).also { createdBackends.add(it) }
            },
        )
        assertTrue(denoiser.isReady)
        assertEquals(2, createdBackends.size)

        // Strength = 0 leaves audio untouched.
        val zeroStrengthPcm = FloatArray(256 * 2) { idx -> sin(2.0 * PI * 440.0 * idx / 48_000.0).toFloat() * 0.5f }
        val expectedUnchanged = zeroStrengthPcm.copyOf()
        assertTrue(denoiser.processInterleaved(zeroStrengthPcm, 256, 0f))
        for (i in zeroStrengthPcm.indices) {
            assertEquals(expectedUnchanged[i], zeroStrengthPcm[i], 1e-6f)
        }

        // Feed 4 chunks of 1024 stereo frames @ 48 kHz with strength = 1.0.
        var lastRms = 1f
        for (chunk in 0 until 4) {
            val frames = 1024
            val pcm = FloatArray(frames * 2) { idx ->
                val f = idx / 2
                (sin(2.0 * PI * 300.0 * (chunk * frames + f) / 48_000.0) * 0.6).toFloat()
            }
            assertTrue(denoiser.processInterleaved(pcm, frames, 1f))
            assertTrue("All output samples must be finite", pcm.all { it.isFinite() })
            if (chunk == 3) {
                var sumSq = 0.0
                for (v in pcm) sumSq += v * v
                lastRms = sqrt(sumSq / pcm.size).toFloat()
            }
        }
        // Input sine RMS is ~0.424; with 0.2x attenuation steady-state RMS should drop well below 0.20.
        assertTrue("Expected neural denoised RMS < 0.20, got $lastRms", lastRms < 0.20f)

        denoiser.reset()
        assertTrue(createdBackends.all { it.resetCalls == 1 })
        denoiser.close()
        assertFalse(denoiser.isReady)
        assertTrue(createdBackends.all { it.closed })
        // Idempotent second close
        denoiser.close()
    }

    @Test
    fun adversarialNonFiniteInputsAndAbortFallback_neverCrashOrProduceNaN() {
        val fakeFile = File.createTempFile("gtcrn_abort", ".onnx").apply {
            writeBytes(ByteArray(16) { 2 })
            deleteOnExit()
        }
        val denoiser = NeuralVoiceDenoiser(
            sampleRate = 44_100,
            channelCount = 1,
            modelFile = fakeFile,
            backendFactory = { FakeHopDenoiserBackend(gain = 0.5f, abortAfterCalls = 1) },
        )
        val badPcm = FloatArray(512) { idx ->
            when (idx % 4) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> Float.NEGATIVE_INFINITY
                else -> 0.4f
            }
        }
        assertTrue(denoiser.processInterleaved(badPcm, 512, 0.8f))
        assertTrue("Sanitized output must have no NaN/Inf", badPcm.all { it.isFinite() && abs(it) <= 4f })

        // Second call hits abortAfterCalls=1 and returns false so AudioDspChain falls back cleanly.
        val nextPcm = FloatArray(512) { 0.3f }
        assertFalse(denoiser.processInterleaved(nextPcm, 512, 0.8f))
        denoiser.close()
    }

    @Test
    fun audioDspChain_fallsBackToSpectralWhenRegistryEmpty() {
        NeuralVoiceDenoiserRegistry.setModelFile(null)
        assertFalse(NeuralVoiceDenoiserRegistry.isAvailable())
        val chain = AudioDspChain(
            sampleRate = 48_000,
            channelCount = 1,
            initialConfig = AudioDspConfig(voiceDenoiseStrength = 0.7f),
        )
        val frames = 512
        val inBuf = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            inBuf.putShort((sin(2.0 * PI * 440.0 * i / 48_000.0) * 8000.0).toInt().toShort())
        }
        inBuf.flip()
        chain.processBuffer(inBuf, outBuf, frames, 0L, 48.0)
        outBuf.flip()
        assertEquals(frames * 2, outBuf.remaining())
        chain.release()
    }

    @Test
    fun stereoPartialChannelAbort_leavesPcmBufferCompletelyUntouched() {
        val fakeFile = File.createTempFile("gtcrn_partial", ".onnx").apply {
            writeBytes(ByteArray(16) { 3 })
            deleteOnExit()
        }
        var createdIdx = 0
        val denoiser = NeuralVoiceDenoiser(
            sampleRate = 48_000,
            channelCount = 2,
            modelFile = fakeFile,
            backendFactory = {
                val idx = createdIdx++
                // Channel 0 succeeds; channel 1 aborts immediately on first call.
                FakeHopDenoiserBackend(gain = 0.2f, abortAfterCalls = if (idx == 0) Int.MAX_VALUE else 0)
            },
        )
        val pcm = FloatArray(512 * 2) { idx -> if (idx % 2 == 0) 0.5f else -0.4f }
        val original = pcm.copyOf()
        assertFalse(denoiser.processInterleaved(pcm, 512, 1f))
        for (i in pcm.indices) {
            assertEquals("Channel $i must remain untouched on partial abort", original[i], pcm[i], 1e-6f)
        }
        denoiser.close()
    }
}
