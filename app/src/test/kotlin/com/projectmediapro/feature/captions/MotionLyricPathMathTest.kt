package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionLyricPathMathTest {

    @Test
    fun noneModeAndZeroCurvatureReturnExactZero() {
        val sample = MotionLyricPathMath.PathSample(xOffset = 9f, yOffset = -4f, tangentDeg = 12f)
        MotionLyricPathMath.sample(
            normalizedMode = MotionLyricPathMath.MODE_NONE,
            uNorm = 0.5f,
            lineWidthPx = 600f,
            curvature = 0.8f,
            waveCycles = 1.5f,
            phaseSpeed = 0.5f,
            effSec = 2f,
            followTangent = true,
            out = sample,
        )
        assertEquals(0f, sample.xOffset, 0f)
        assertEquals(0f, sample.yOffset, 0f)
        assertEquals(0f, sample.tangentDeg, 0f)
        assertFalse(MotionLyricPathMath.isActiveMode("NONE"))
        assertFalse(MotionLyricPathMath.isActiveMode("UNKNOWN"))
    }

    @Test
    fun arcUpLiftsCenterSymmetricallyAndMirrorsArcDown() {
        val left = MotionLyricPathMath.PathSample()
        val center = MotionLyricPathMath.PathSample()
        val right = MotionLyricPathMath.PathSample()
        val downCenter = MotionLyricPathMath.PathSample()

        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_ARC_UP, 0f, 500f, 0.6f, 1f, 0f, 0f, true, left)
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_ARC_UP, 0.5f, 500f, 0.6f, 1f, 0f, 0f, true, center)
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_ARC_UP, 1f, 500f, 0.6f, 1f, 0f, 0f, true, right)
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_ARC_DOWN, 0.5f, 500f, 0.6f, 1f, 0f, 0f, true, downCenter)

        assertEquals(0f, left.yOffset, 0.001f)
        assertEquals(0f, right.yOffset, 0.001f)
        assertTrue("ARC_UP center must lift upward (negative Y)", center.yOffset < -50f)
        assertEquals(0f, center.tangentDeg, 0.001f)
        assertTrue("ARC_UP left half tilts upward (negative deg in Canvas)", left.tangentDeg < 0f)
        assertTrue("ARC_UP right half tilts downward (positive deg in Canvas)", right.tangentDeg > 0f)
        assertEquals(-left.tangentDeg, right.tangentDeg, 0.001f)
        assertEquals(-center.yOffset, downCenter.yOffset, 0.001f)
    }

    @Test
    fun waveRespectsPhaseAndFollowTangentFlag() {
        val s0 = MotionLyricPathMath.PathSample()
        val s1 = MotionLyricPathMath.PathSample()
        val flatTilt = MotionLyricPathMath.PathSample()

        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_WAVE, 0.25f, 600f, 0.5f, 1f, 0.5f, 0f, true, s0)
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_WAVE, 0.25f, 600f, 0.5f, 1f, 0.5f, 1f, true, s1)
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_WAVE, 0.1f, 600f, 0.5f, 1f, 0f, 0f, false, flatTilt)

        assertTrue("WAVE at u=0.25, t=0 should peak upward", s0.yOffset < -20f)
        assertEquals(-s0.yOffset, s1.yOffset, 0.01f)
        assertEquals(0f, flatTilt.tangentDeg, 0f)
    }

    @Test
    fun sCurveIsMonotonicInXAndBoundedInTangent() {
        val sample = MotionLyricPathMath.PathSample()
        var prevX = -1f
        for (i in 0..10) {
            val u = i / 10f
            MotionLyricPathMath.sample(MotionLyricPathMath.MODE_S_CURVE, u, 800f, 0.8f, 1f, 0f, 0f, true, sample)
            val absX = u * 800f + sample.xOffset
            assertTrue("S_CURVE x must be strictly increasing", absX > prevX)
            assertTrue("S_CURVE tangent must stay within [-60, 60]", sample.tangentDeg in -60f..60f)
            assertTrue("S_CURVE outputs must be finite", sample.xOffset.isFinite() && sample.yOffset.isFinite())
            prevX = absX
        }
    }

    @Test
    fun handlesNonFiniteAndZeroWidthInputsSafely() {
        val sample = MotionLyricPathMath.PathSample()
        MotionLyricPathMath.sample(MotionLyricPathMath.MODE_ARC_UP, Float.NaN, 0f, Float.POSITIVE_INFINITY, Float.NaN, Float.NaN, Float.NaN, true, sample)
        assertEquals(0f, sample.xOffset, 0f)
        assertEquals(0f, sample.yOffset, 0f)
        assertEquals(0f, sample.tangentDeg, 0f)
    }

    @Test
    fun specCodecRoundTripsPathAndDefaultsMissingPathToNone() {
        val legacyJson = """{"id":"legacy-pack","name":"Legacy"}"""
        val legacy = MotionLyricSpecCodec.parse(legacyJson)
        assertEquals("NONE", legacy.path.mode)

        val curved = MotionLyricSpec(
            id = "vinyl-arc",
            name = "Vinyl Arc",
            path = MotionPathSpec(
                mode = "ARC_UP",
                curvature = 0.65f,
                waveCycles = 1.5f,
                phaseSpeed = 0.25f,
                followTangent = true,
            ),
        )
        val roundTripped = MotionLyricSpecCodec.parse(MotionLyricSpecCodec.serialize(curved))
        assertEquals(curved.path, roundTripped.path)
    }
}
