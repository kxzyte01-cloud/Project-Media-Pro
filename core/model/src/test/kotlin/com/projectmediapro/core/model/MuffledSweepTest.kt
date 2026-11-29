package com.projectmediapro.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuffledSweepTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sanitizedClampsBoundsAndInvertedRanges() {
        val raw = MuffledSweepConfig(
            mode = MuffledSweepMode.MIDDLE,
            startMs = 6_000L,
            endMs = 2_000L,
            cutoffHz = 50,
            transitionMs = 10_000L,
        )
        val clean = raw.sanitized(clipDurationMs = 5_000L)
        assertEquals(5_000L, clean.startMs)
        assertEquals(5_000L, clean.endMs)
        assertEquals(MuffledSweepConfig.MIN_CUTOFF_HZ, clean.cutoffHz)
        assertEquals(MuffledSweepConfig.MAX_TRANSITION_MS, clean.transitionMs)
    }

    @Test
    fun introEnvelopeHoldsFullMuffleThenCosineSweepsOpen() {
        val cfg = MuffledSweepConfig(
            mode = MuffledSweepMode.INTRO,
            endMs = 3_000L,
            cutoffHz = 450,
            transitionMs = 800L,
        )
        assertEquals(1.0, MuffledSweepEnvelope.amountAt(0L, cfg), 1e-6)
        assertEquals(1.0, MuffledSweepEnvelope.amountAt(3_000L, cfg), 1e-6)
        assertEquals(0.5, MuffledSweepEnvelope.amountAt(3_400L, cfg), 1e-6)
        assertEquals(0.0, MuffledSweepEnvelope.amountAt(3_800L, cfg), 1e-6)
        assertEquals(0.0, MuffledSweepEnvelope.amountAt(6_000L, cfg), 1e-6)
    }

    @Test
    fun middleEnvelopeRampsInHoldsAndRampsOutSmoothly() {
        val cfg = MuffledSweepConfig(
            mode = MuffledSweepMode.MIDDLE,
            startMs = 2_000L,
            endMs = 4_000L,
            cutoffHz = 400,
            transitionMs = 1_000L,
        )
        assertEquals(0.0, MuffledSweepEnvelope.amountAt(500L, cfg), 1e-6)
        assertEquals(0.0, MuffledSweepEnvelope.amountAt(1_000L, cfg), 1e-6)
        assertEquals(0.5, MuffledSweepEnvelope.amountAt(1_500L, cfg), 1e-6)
        assertEquals(1.0, MuffledSweepEnvelope.amountAt(2_000L, cfg), 1e-6)
        assertEquals(1.0, MuffledSweepEnvelope.amountAt(3_000L, cfg), 1e-6)
        assertEquals(1.0, MuffledSweepEnvelope.amountAt(4_000L, cfg), 1e-6)
        assertEquals(0.5, MuffledSweepEnvelope.amountAt(4_500L, cfg), 1e-6)
        assertEquals(0.0, MuffledSweepEnvelope.amountAt(5_000L, cfg), 1e-6)
    }

    @Test
    fun cutoffHzSweepsLogarithmicallyBetweenMuffledAndOpen() {
        val muffled = MuffledSweepEnvelope.cutoffHzAt(1.0, 450, 48_000)
        val mid = MuffledSweepEnvelope.cutoffHzAt(0.5, 450, 48_000)
        val open = MuffledSweepEnvelope.cutoffHzAt(0.0, 450, 48_000)
        assertEquals(450.0, muffled, 0.1)
        assertEquals(18_000.0, open, 0.1)
        assertTrue("Expected log midpoint near 2846 Hz, got $mid", mid in 2_700.0..3_000.0)
    }

    @Test
    fun audioEnhanceConfigRoundTripsMuffledSweepAndDecodesLegacySchemaV1() {
        val cfg = AudioEnhanceConfig(
            muffledSweep = MuffledSweepConfig(
                mode = MuffledSweepMode.INTRO,
                endMs = 2_500L,
                cutoffHz = 500,
                transitionMs = 800L,
            ),
        )
        assertFalse(cfg.isIdentity)
        val decoded = json.decodeFromString<AudioEnhanceConfig>(json.encodeToString(cfg))
        assertEquals(cfg, decoded)

        val legacy = json.decodeFromString<AudioEnhanceConfig>("""{"eqPreset":"BASS_BOOST"}""")
        assertEquals(AudioEqPreset.BASS_BOOST, legacy.eqPreset)
        assertNull(legacy.muffledSweep)
    }
}
