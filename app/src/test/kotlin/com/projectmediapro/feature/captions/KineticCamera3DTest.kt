package com.projectmediapro.feature.captions

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticCamera3DTest {

    @Test
    fun `camera rig is deterministic on repeated seek to identical timestamp`() {
        val a = CameraRigMath.sample(
            positionMs = 4_250L,
            wordStartMs = 4_200L,
            wordDurationMs = 420f,
            wordIndex = 2,
            lineSeed = 4_000L,
            beatGlow = 0.7f,
            playbackSpeed = 1.0f,
            pacingMode = LyricsPacingMode.FAST,
            unitPx = 3f,
            focusX = 0.35f,
            focusY = -0.25f,
        )
        val b = CameraRigMath.sample(
            positionMs = 4_250L,
            wordStartMs = 4_200L,
            wordDurationMs = 420f,
            wordIndex = 2,
            lineSeed = 4_000L,
            beatGlow = 0.7f,
            playbackSpeed = 1.0f,
            pacingMode = LyricsPacingMode.FAST,
            unitPx = 3f,
            focusX = 0.35f,
            focusY = -0.25f,
        )
        assertEquals(a, b)
    }

    @Test
    fun `fast pacing delivers stronger whip-pan, Dutch roll, and shutter blur than melodic`() {
        val fast = CameraRigMath.sample(
            positionMs = 1_002L,
            wordStartMs = 1_000L,
            wordDurationMs = 300f,
            wordIndex = 0,
            lineSeed = 1_000L,
            beatGlow = 0.85f,
            playbackSpeed = 1f,
            pacingMode = LyricsPacingMode.FAST,
            unitPx = 3f,
        )
        val melodic = CameraRigMath.sample(
            positionMs = 1_002L,
            wordStartMs = 1_000L,
            wordDurationMs = 300f,
            wordIndex = 0,
            lineSeed = 1_000L,
            beatGlow = 0.85f,
            playbackSpeed = 1f,
            pacingMode = LyricsPacingMode.MELODIC,
            unitPx = 3f,
        )
        assertTrue("FAST roll (${fast.rollZ}) should exceed MELODIC (${melodic.rollZ})", abs(fast.rollZ) > abs(melodic.rollZ))
        assertTrue("FAST blur (${fast.blurStrength}) should exceed MELODIC (${melodic.blurStrength})", fast.blurStrength > melodic.blurStrength)
        assertTrue("FAST panX (${fast.panX}) should exceed MELODIC (${melodic.panX})", abs(fast.panX) > abs(melodic.panX))
    }

    @Test
    fun `focus tracking steers yaw toward positive vs negative screen focus`() {
        val left = CameraRigMath.sample(
            positionMs = 2_400L,
            wordStartMs = 2_000L,
            wordDurationMs = 600f,
            wordIndex = 1,
            lineSeed = 2_000L,
            beatGlow = 0f,
            playbackSpeed = 1f,
            pacingMode = LyricsPacingMode.SPEECH,
            unitPx = 3f,
            focusX = -0.8f,
        )
        val right = CameraRigMath.sample(
            positionMs = 2_400L,
            wordStartMs = 2_000L,
            wordDurationMs = 600f,
            wordIndex = 1,
            lineSeed = 2_000L,
            beatGlow = 0f,
            playbackSpeed = 1f,
            pacingMode = LyricsPacingMode.SPEECH,
            unitPx = 3f,
            focusX = 0.8f,
        )
        assertTrue("Right focus yaw (${right.yawY}) must exceed left focus yaw (${left.yawY})", right.yawY > left.yawY)
    }

    @Test
    fun `extreme, zero, and NaN inputs stay finite and clamped inside safe 3D bounds`() {
        val pose = CameraRigMath.sample(
            positionMs = -500L,
            wordStartMs = 0L,
            wordDurationMs = Float.NaN,
            wordIndex = 99,
            lineSeed = Long.MAX_VALUE,
            beatGlow = Float.POSITIVE_INFINITY,
            playbackSpeed = Float.NaN,
            pacingMode = LyricsPacingMode.FAST,
            unitPx = Float.NaN,
            intensity = 99f,
            focusX = Float.NaN,
            focusY = Float.NEGATIVE_INFINITY,
        )
        assertTrue(pose.panX.isFinite())
        assertTrue(pose.panY.isFinite())
        assertTrue(pose.dollyZ.isFinite())
        assertTrue(pose.pitchX in -24f..24f)
        assertTrue(pose.yawY in -24f..24f)
        assertTrue(pose.rollZ in -24f..24f)
        assertTrue(pose.blurDx.isFinite())
        assertTrue(pose.blurDy.isFinite())
        assertTrue(pose.blurStrength in 0f..1f)

        for (mode in LyricsPacingMode.entries) {
            val nanBeat = CameraRigMath.sample(
                positionMs = 1_050L,
                wordStartMs = 1_000L,
                wordDurationMs = 300f,
                wordIndex = 1,
                lineSeed = 1_000L,
                beatGlow = Float.NaN,
                playbackSpeed = Float.NaN,
                pacingMode = mode,
                unitPx = 3f,
            )
            assertTrue("panX NaN for $mode", nanBeat.panX.isFinite())
            assertTrue("panY NaN for $mode", nanBeat.panY.isFinite())
            assertTrue("dollyZ NaN for $mode", nanBeat.dollyZ.isFinite())
            assertTrue("blurDx NaN for $mode", nanBeat.blurDx.isFinite())
            assertTrue("blurDy NaN for $mode", nanBeat.blurDy.isFinite())
            assertTrue("blurStrength NaN for $mode", nanBeat.blurStrength in 0f..1f)
        }

        // Pre-roll before wordStartMs must not freeze at peak whip-pan blur
        val preRoll = CameraRigMath.sample(
            positionMs = 950L,
            wordStartMs = 1_000L,
            wordDurationMs = 300f,
            wordIndex = 0,
            lineSeed = 900L,
            beatGlow = 0f,
            playbackSpeed = 1f,
            pacingMode = LyricsPacingMode.FAST,
            unitPx = 3f,
        )
        assertEquals(0f, preRoll.blurStrength, 0.0001f)
    }
}
