package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipTransitionTransformTest {

    @Test
    fun `whip and slide transitions emit directional blur and mirrored edges`() {
        val whipLeft = ClipVisualEffects(
            transitionIn = ClipTransition.WHIP_LEFT,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 100L, clipDurationMs = 3_000L)
        assertTrue(whipLeft.blurIntensity > 0.5f)
        assertEquals(0f, whipLeft.blurAngleDegrees, 0.001f)
        assertTrue(whipLeft.mirrorEdges)
        assertTrue(whipLeft.translationXFraction < 0f)
        assertFalse(whipLeft.isIdentity)

        val whipRight = ClipVisualEffects(
            transitionIn = ClipTransition.WHIP_RIGHT,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 100L, clipDurationMs = 3_000L)
        assertTrue(whipRight.blurIntensity > 0.5f)
        assertEquals(0f, whipRight.blurAngleDegrees, 0.001f)
        assertTrue(whipRight.mirrorEdges)
        assertTrue(whipRight.translationXFraction > 0f)

        val slideUp = ClipVisualEffects(
            transitionIn = ClipTransition.SLIDE_UP,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 100L, clipDurationMs = 3_000L)
        assertTrue(slideUp.blurIntensity > 0.5f)
        assertEquals(90f, slideUp.blurAngleDegrees, 0.001f)
        assertTrue(slideUp.mirrorEdges)
        assertTrue(slideUp.translationYFraction < 0f)
    }

    @Test
    fun `transitionOut reverses whip and slide direction and stays identity at outStart`() {
        val whipOut = ClipVisualEffects(
            transitionOut = ClipTransition.WHIP_LEFT,
            fadeOutMs = 600L,
        )
        assertTrue(whipOut.transitionTransformAt(positionInClipMs = 2_400L, clipDurationMs = 3_000L).isIdentity)
        val midOut = whipOut.transitionTransformAt(positionInClipMs = 2_800L, clipDurationMs = 3_000L)
        assertTrue(midOut.translationXFraction > 0f)
        assertTrue(midOut.blurIntensity > 0.5f)
        assertTrue(midOut.mirrorEdges)

        val slideOut = ClipVisualEffects(
            transitionOut = ClipTransition.SLIDE_UP,
            fadeOutMs = 600L,
        ).transitionTransformAt(positionInClipMs = 2_800L, clipDurationMs = 3_000L)
        assertTrue(slideOut.translationYFraction > 0f)
        assertEquals(90f, slideOut.blurAngleDegrees, 0.001f)
    }

    @Test
    fun `zoom transitions emit radial blur and zoom out enables mirrored edges`() {
        val zoomIn = ClipVisualEffects(
            transitionIn = ClipTransition.ZOOM_IN,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 100L, clipDurationMs = 3_000L)
        assertTrue(zoomIn.scale > 1.1f)
        assertTrue(zoomIn.radialBlur > 0.4f)
        assertFalse(zoomIn.mirrorEdges)
        assertFalse(zoomIn.isIdentity)

        val zoomOut = ClipVisualEffects(
            transitionIn = ClipTransition.ZOOM_OUT,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 100L, clipDurationMs = 3_000L)
        assertTrue(zoomOut.scale < 0.95f)
        assertTrue(zoomOut.radialBlur > 0.4f)
        assertTrue(zoomOut.mirrorEdges)
        assertFalse(zoomOut.isIdentity)
    }

    @Test
    fun `luma burn emits highlight-first burn strength and white peak scrim`() {
        val mid = ClipVisualEffects(
            transitionIn = ClipTransition.LUMA_BURN,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 300L, clipDurationMs = 3_000L)
        assertEquals(0.5f, mid.lumaBurn, 0.01f)
        assertTrue(mid.scrimIsWhite)
        assertTrue(mid.scrimAlpha in 0.01f..0.25f)
        assertFalse(mid.isIdentity)

        val settled = ClipVisualEffects(
            transitionIn = ClipTransition.LUMA_BURN,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 1_500L, clipDurationMs = 3_000L)
        assertTrue(settled.isIdentity)
    }

    @Test
    fun `fade morph cut and non-positive durations behave safely`() {
        val fadeBlack = ClipVisualEffects(
            transitionIn = ClipTransition.FADE_BLACK,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 0L, clipDurationMs = 3_000L)
        assertEquals(1f, fadeBlack.scrimAlpha, 0.001f)
        assertFalse(fadeBlack.scrimIsWhite)

        val fadeWhite = ClipVisualEffects(
            transitionIn = ClipTransition.FADE_WHITE,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 0L, clipDurationMs = 3_000L)
        assertEquals(1f, fadeWhite.scrimAlpha, 0.001f)
        assertTrue(fadeWhite.scrimIsWhite)

        val morph = ClipVisualEffects(
            transitionIn = ClipTransition.MORPH_CUT,
            fadeInMs = 180L,
        ).transitionTransformAt(positionInClipMs = 50L, clipDurationMs = 3_000L)
        assertTrue(morph.isIdentity)

        val zeroDur = ClipVisualEffects(
            transitionIn = ClipTransition.LUMA_BURN,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 0L, clipDurationMs = 0L)
        assertTrue(zeroDur.isIdentity)
    }

    @Test
    fun `transform isIdentity checks all GPU transition channels`() {
        assertTrue(ClipTransitionTransform.IDENTITY.isIdentity)
        assertFalse(ClipTransitionTransform(blurIntensity = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(radialBlur = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(lumaBurn = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(mirrorEdges = true).isIdentity)
    }
}
