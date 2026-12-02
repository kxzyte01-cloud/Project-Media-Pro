package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDspMathTest {
    @Test fun muffledSweepAndChromaKeyMathWork() {
        val config = MuffledSweepConfig(mode = MuffledSweepMode.INTRO, endMs = 1_000L, transitionMs = 800L).sanitized(5_000L)
        assertTrue(config.isActive)
        assertEquals(1_000L, config.endMs)
        val (cb, cr) = ChromaKeyMath.rgbToCbCr(0f, 1f, 0f)
        assertEquals(0f, ChromaKeyMath.chromaDistance(cb, cr, cb, cr), 0.0001f)
        assertEquals(0f, ChromaKeyMath.keyAlpha(0f, 0.28f, 0.12f), 0.0001f)
    }
}
