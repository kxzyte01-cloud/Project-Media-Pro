package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDspMathTest {

    @Test
    fun muffledSweepSanitizesWindowsAndModes() {
        val intro = MuffledSweepConfig(mode = MuffledSweepMode.INTRO, endMs = 1_000L, transitionMs = 800L).sanitized(5_000L)
        assertTrue(intro.isActive)
        assertEquals(1_000L, intro.endMs)

        val inverted = MuffledSweepConfig(mode = MuffledSweepMode.CUSTOM, startMs = 4_000L, endMs = 1_500L).sanitized(3_000L)
        assertTrue(inverted.isActive)
        assertTrue("startMs (${inverted.startMs}) must be <= endMs (${inverted.endMs})", inverted.startMs <= inverted.endMs)
        assertTrue("endMs (${inverted.endMs}) must not exceed clip duration", inverted.endMs <= 3_000L)

        val off = MuffledSweepConfig(mode = MuffledSweepMode.OFF).sanitized(5_000L)
        assertFalse(off.isActive)
    }

    @Test
    fun chromaKeyMathComputesBt601DistancesAndSmoothstepAlpha() {
        val (greenCb, greenCr) = ChromaKeyMath.rgbToCbCr(0f, 1f, 0f)
        val (redCb, redCr) = ChromaKeyMath.rgbToCbCr(1f, 0f, 0f)
        val (grayCb, grayCr) = ChromaKeyMath.rgbToCbCr(0.5f, 0.5f, 0.5f)

        // Pure BT.601 green/red/gray anchors
        assertEquals(0.168736f, greenCb, 0.001f)
        assertEquals(0.081312f, greenCr, 0.001f)
        assertEquals(0.5f, grayCb, 0.001f)
        assertEquals(0.5f, grayCr, 0.001f)

        // Non-trivial distance between distinct colors is symmetric and large for red vs green
        val greenToRed = ChromaKeyMath.chromaDistance(greenCb, greenCr, redCb, redCr)
        val redToGreen = ChromaKeyMath.chromaDistance(redCb, redCr, greenCb, greenCr)
        assertEquals(greenToRed, redToGreen, 0.0001f)
        assertTrue("Expected green-to-red chroma distance > 0.9, got $greenToRed", greenToRed > 0.9f)

        // Key alpha ramp: 0 inside similarity, 0.5 at midpoint, 1 outside similarity + smoothness
        val similarity = 0.28f
        val smoothness = 0.12f
        assertEquals(0f, ChromaKeyMath.keyAlpha(0.10f, similarity, smoothness), 0.0001f)
        assertEquals(0f, ChromaKeyMath.keyAlpha(similarity, similarity, smoothness), 0.0001f)
        assertEquals(0.5f, ChromaKeyMath.keyAlpha(similarity + smoothness * 0.5f, similarity, smoothness), 0.0001f)
        assertEquals(1f, ChromaKeyMath.keyAlpha(similarity + smoothness, similarity, smoothness), 0.0001f)
        assertEquals(1f, ChromaKeyMath.keyAlpha(greenToRed, similarity, smoothness), 0.0001f)
    }
}
