package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionCurvesTest {
    @Test fun curvesAreBoundedAndNonLinear() {
        assertEquals(0f, MotionCurves.cubicBezier(0f, 0.16f, 1f, 0.3f, 1f), 0.0001f)
        assertEquals(1f, MotionCurves.cubicBezier(1f, 0.16f, 1f, 0.3f, 1f), 0.0001f)
        assertTrue(MotionCurves.lyricPopIn(0.25f) > 0.6f)
        assertEquals(1f, MotionCurves.spring(1f), 0.0001f)
        assertTrue((1..99).map { MotionCurves.spring(it / 100f) }.any { it > 1.001f })
        assertTrue(MotionCurves.easeOutBack(0.6f) > 1f)
        assertEquals(0.5f, MotionCurves.smoothstep(0.5f), 0.0001f)
    }
}
