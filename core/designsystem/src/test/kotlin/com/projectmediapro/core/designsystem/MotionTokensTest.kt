package com.projectmediapro.core.designsystem

import com.projectmediapro.core.designsystem.theme.MediaProMotionDistance
import com.projectmediapro.core.designsystem.theme.MediaProMotionDuration
import com.projectmediapro.core.designsystem.theme.MediaProMotionEasing
import com.projectmediapro.core.designsystem.theme.MediaProMotionMath
import com.projectmediapro.core.designsystem.theme.MediaProMotionScale
import com.projectmediapro.core.designsystem.theme.MediaProMotionSpecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTokensTest {

    @Test
    fun openCloseAsymmetry_exitIsFasterThanEnter() {
        val ratio = MediaProMotionDuration.QuickMs.toFloat() / MediaProMotionDuration.BaseMs.toFloat()
        assertTrue("Exit duration must be strictly shorter than enter", MediaProMotionDuration.QuickMs < MediaProMotionDuration.BaseMs)
        assertTrue("Exit/enter ratio should stay in 0.55..0.75 (was $ratio)", ratio in 0.55f..0.75f)
        assertTrue(
            "Screen exit must be faster than screen enter",
            MediaProMotionDuration.ScreenExitMs < MediaProMotionDuration.ScreenMs,
        )
    }

    @Test
    fun smoothOutEasing_isBoundedAndDecelerates() {
        assertEquals(0f, MediaProMotionEasing.SmoothOut.transform(0f), 1e-4f)
        assertEquals(1f, MediaProMotionEasing.SmoothOut.transform(1f), 1e-4f)
        val mid = MediaProMotionEasing.SmoothOut.transform(0.5f)
        assertTrue("Ease-out curve should pass midpoint > 0.5 (was $mid)", mid > 0.5f)
        assertTrue("Ease-out curve should remain <= 1.0 (was $mid)", mid <= 1.0f)
    }

    @Test
    fun scalesAndDistances_stayRestrained() {
        assertTrue(MediaProMotionScale.ModalInitial in 0.90f..0.99f)
        assertTrue(MediaProMotionScale.ModalExit > MediaProMotionScale.ModalInitial)
        assertTrue(MediaProMotionScale.IconInitial in 0.80f..0.95f)
        assertTrue(MediaProMotionScale.IconExit > MediaProMotionScale.IconInitial)
        assertTrue(MediaProMotionDistance.SubtleDp.value in 4f..12f)
        assertTrue(MediaProMotionDistance.PanelDp.value in 12f..24f)
        assertTrue(MediaProMotionSpecs.SpringDampingRatio in 0.60f..0.90f)
    }

    @Test
    fun shakeOffsetFraction_oscillatesAndSettlesCleanly() {
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(0f), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(1f), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(-0.5f), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(1.5f), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(Float.NaN), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(0f, MediaProMotionMath.shakeOffsetFraction(Float.NEGATIVE_INFINITY), 1e-5f)

        val samples = (1..99).map { MediaProMotionMath.shakeOffsetFraction(it / 100f) }
        assertTrue("Shake must swing positive", samples.any { it > 0.4f })
        assertTrue("Shake must swing negative", samples.any { it < -0.4f })
        assertTrue("Shake must stay within [-1, 1]", samples.all { it in -1f..1f })
        assertTrue(
            "Shake amplitude must decay near the end",
            kotlin.math.abs(MediaProMotionMath.shakeOffsetFraction(0.95f)) <
                kotlin.math.abs(MediaProMotionMath.shakeOffsetFraction(0.08f)),
        )
    }
}
