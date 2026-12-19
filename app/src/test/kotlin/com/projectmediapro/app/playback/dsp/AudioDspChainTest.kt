package com.projectmediapro.app.playback.dsp


import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.projectmediapro.core.model.SpeedRampPreset
import org.junit.Test


class AudioDspChainTest {


    private fun buf(frames: Int, channels: Int, fill: (Int) -> Float): ByteBuffer {
        val b = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames * channels) {
            b.putShort((fill(i) * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        b.flip()
        return b
    }


    private fun runChain(
        config: AudioDspConfig,
        frames: Int,
        startTimeMs: Long = 0L,
        sampleRate: Int = 48_000,
        input: (Int) -> Float,
    ): FloatArray {
        val chain = AudioDspChain(sampleRate, 1, config)
        val inB = buf(frames, 1, input)
        val outB = ByteBuffer.allocate(frames * 2).order(ByteOrder.nativeOrder())
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            val t = startTimeMs + (f.toLong() * 1_000L) / sampleRate
            chain.processFrame(inB, outB, t)
        }
        outB.flip()
        for (f in 0 until frames) out[f] = outB.short.toFloat() / 32768f
        return out
    }


    @Test
    fun `speed ramp effectivePitchAtMs tracks curve over clip duration`() {
        val cfg = AudioDspConfig(
            playbackSpeed = 1f,
            preservePitch = false,
            speedRamp = SpeedRampPreset.HERO,
            clipDurationMs = 10_000L,
        )
        val pitchStart = cfg.effectivePitchAtMs(0L)
        val pitchMid = cfg.effectivePitchAtMs(5_000L)
        val pitchEnd = cfg.effectivePitchAtMs(10_000L)
        assertTrue("Expected ramp pitch to vary between start ($pitchStart) and mid ($pitchMid)", abs(pitchStart - pitchMid) > 1.0f)
        assertTrue("Expected ramp pitch to vary between mid ($pitchMid) and end ($pitchEnd)", abs(pitchMid - pitchEnd) > 1.0f)
    }

    @Test
    fun `passthrough config is bit-exact`() {
        val input = { i: Int -> (sin(i * 0.05) * 0.4).toFloat() }
        val out = runChain(AudioDspConfig(), 2_000, input = input)
        for (i in out.indices) {
            assertEquals(input(i).toFloat(), out[i], 1f / 32768f + 1e-4f)
        }
    }


    @Test
    fun `soft knee limiter bounds 4x boost and keeps small signals linear`() {
        assertTrue(abs(SoftKneeLimiter.process(0.9f * 4f)) <= 1f)
        assertTrue(abs(SoftKneeLimiter.process(-0.95f * 4f)) <= 1f)
        assertEquals(0.04f, SoftKneeLimiter.process(0.01f * 4f), 1e-5f)
        assertEquals(0.5f, SoftKneeLimiter.process(0.5f), 1e-6f)
        val loud = runChain(AudioDspConfig(boost = 4f), 4_000) { i -> (sin(i * 0.02) * 0.9).toFloat() }
        assertTrue(loud.all { abs(it) <= 1f })
        assertTrue(loud.maxOf { abs(it) } > 0.7f)
    }


    @Test
    fun `mute outputs silence`() {
        val out = runChain(AudioDspConfig(muted = true), 1_000) { 0.5f }
        assertTrue(out.all { it == 0f })
    }


    @Test
    fun `noise gate closes on silence and opens on signal`() {
        val quiet = runChain(AudioDspConfig(noiseGateEnabled = true), 24_000) { 0.0005f }
        val tailQuiet = quiet.copyOfRange(12_000, 24_000)
        assertTrue(tailQuiet.maxOf { abs(it) } < 0.001f)
        val loud = runChain(AudioDspConfig(noiseGateEnabled = true), 24_000) { (sin(it * 0.05) * 0.5).toFloat() }
        val tailLoud = loud.copyOfRange(12_000, 24_000)
        assertTrue(tailLoud.maxOf { abs(it) } > 0.3f)
    }


    @Test
    fun `muffled sweep attenuates highs inside window and stays dry outside`() {
        val sweep = DspMuffledSweep(DspSweepMode.CUSTOM, 1_000L, 3_000L, cutoffHz = 400f)
        val config = AudioDspConfig(clipDurationMs = 5_000L, sweep = sweep)
        val highTone = { i: Int -> (sin(2.0 * PI * 5_000.0 * i / 48_000.0) * 0.5).toFloat() }
        val inside = runChain(config, 4_800, startTimeMs = 1_800L, input = highTone)
        val outside = runChain(config, 4_800, startTimeMs = 4_200L, input = highTone)
        val insidePeak = inside.copyOfRange(2_400, 4_800).maxOf { abs(it) }
        val outsidePeak = outside.copyOfRange(2_400, 4_800).maxOf { abs(it) }
        assertTrue("inside=$insidePeak outside=$outsidePeak", insidePeak < outsidePeak * 0.25f)
        assertTrue(outsidePeak > 0.4f)
    }


    @Test
    fun `sweep crossfade is click-free (bounded sample deltas)`() {
        val sweep = DspMuffledSweep(DspSweepMode.CUSTOM, 500L, 2_000L, cutoffHz = 500f)
        val config = AudioDspConfig(clipDurationMs = 3_000L, sweep = sweep)
        val out = runChain(config, 48_000) { i -> (sin(i * 0.02) * 0.5).toFloat() }
        var maxDelta = 0f
        for (i in 1 until out.size) maxDelta = maxOf(maxDelta, abs(out[i] - out[i - 1]))
        assertTrue("max delta $maxDelta", maxDelta < 0.1f)
    }


    @Test
    fun `fade in starts silent and fade out ends silent`() {
        val config = AudioDspConfig(fadeInMs = 500L, fadeOutMs = 500L, clipDurationMs = 2_000L)
        val out = runChain(config, 96_000) { 0.5f }
        assertTrue(abs(out[0]) < 0.001f)
        assertTrue(abs(out[48_000]) > 0.49f)
        assertTrue(abs(out.last()) < 0.01f)
    }


    @Test
    fun `duck gain tracks target smoothly without zipper steps`() {
        val chain = AudioDspChain(48_000, 1, AudioDspConfig(duckTargetGain = 1f))
        val inB = buf(48_000, 1) { 0.5f }
        val outB = ByteBuffer.allocate(96_000).order(ByteOrder.nativeOrder())
        val gains = FloatArray(48_000)
        chain.updateGains(AudioDspConfig(duckTargetGain = 0.2f))
        for (f in 0 until 48_000) {
            chain.processFrame(inB, outB, f.toLong() * 1_000L / 48_000L)
        }
        outB.flip()
        for (f in 0 until 48_000) gains[f] = outB.short.toFloat() / 32768f / 0.5f
        assertTrue(gains.first() > 0.95f)
        assertTrue(gains.last() in 0.15f..0.25f)
        var monotonic = true
        for (i in 1 until gains.size) if (gains[i] > gains[i - 1] + 1e-3f) monotonic = false
        assertTrue(monotonic)
    }


    @Test
    fun `structural matcher separates gain edits from filter edits`() {
        val base = AudioDspConfig(eqPreset = DspEqPreset.VOCAL_CLARITY)
        val chain = AudioDspChain(48_000, 2, base)
        assertTrue(chain.matches(48_000, 2, base.copy(volume = 0.3f, boost = 2f)))
        assertTrue(!chain.matches(48_000, 2, base.copy(eqPreset = DspEqPreset.BASS_BOOST)))
        assertTrue(!chain.matches(44_100, 2, base))
    }


    @Test
    fun `sweep windows sanitize per mode`() {
        val custom = DspMuffledSweep(DspSweepMode.CUSTOM, 9_000L, 2_000L, 900f)
        val (s, e) = custom.windowFor(5_000L)
        assertTrue(s in 0L..5_000L && e in s..5_000L)
        assertEquals(0L to 5_000L, DspMuffledSweep(DspSweepMode.FULL).windowFor(5_000L))
        assertTrue(!DspMuffledSweep(DspSweepMode.OFF).isActive)
    }


    @Test
    fun `processBlock matches frame path`() {
        val config = AudioDspConfig(boost = 2f, fadeInMs = 100L, clipDurationMs = 1_000L)
        val input = ShortArray(4_800) { i -> (sin(i * 0.05) * 12_000).toInt().toShort() }
        val output = ShortArray(4_800)
        AudioDspChain(48_000, 1, config).processBlock(input, output, 4_800, 0L)

        val inBuf = ByteBuffer.allocate(4_800 * 2).order(ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocate(4_800 * 2).order(ByteOrder.nativeOrder())
        for (sample in input) inBuf.putShort(sample)
        inBuf.flip()
        val frameChain = AudioDspChain(48_000, 1, config)
        for (f in 0 until 4_800) {
            frameChain.processFrame(inBuf, outBuf, (f.toLong() * 1_000L) / 48_000L)
        }
        outBuf.flip()
        val frameOut = ShortArray(4_800) { outBuf.short }

        assertTrue(output.any { abs(it.toInt()) > 1_000 })
        assertArrayEquals(frameOut, output)
    }
}
