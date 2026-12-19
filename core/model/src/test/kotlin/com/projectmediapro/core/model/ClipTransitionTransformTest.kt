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
    fun `glsl optical transitions emit bounded swirl ripple pixelate and prism channels`() {
        val swirlIn = ClipVisualEffects(
            transitionIn = ClipTransition.SWIRL_TWIST,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 150L, clipDurationMs = 3_000L)
        assertTrue(swirlIn.swirlStrength > 0.5f)
        assertTrue(swirlIn.mirrorEdges)
        assertFalse(swirlIn.isIdentity)

        val swirlOut = ClipVisualEffects(
            transitionOut = ClipTransition.SWIRL_TWIST,
            fadeOutMs = 600L,
        ).transitionTransformAt(positionInClipMs = 2_850L, clipDurationMs = 3_000L)
        assertTrue(swirlOut.swirlStrength < -0.5f)

        val ripple = ClipVisualEffects(
            transitionIn = ClipTransition.RIPPLE_WAVE,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 300L, clipDurationMs = 3_000L)
        assertEquals(0.5f, ripple.rippleStrength, 0.01f)
        assertTrue(ripple.mirrorEdges)
        assertFalse(ripple.isIdentity)

        val mosaic = ClipVisualEffects(
            transitionIn = ClipTransition.PIXEL_MOSAIC,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 300L, clipDurationMs = 3_000L)
        assertEquals(0.5f, mosaic.pixelateStrength, 0.01f)
        assertFalse(mosaic.mirrorEdges)
        assertFalse(mosaic.isIdentity)

        val prism = ClipVisualEffects(
            transitionIn = ClipTransition.PRISM_SPLIT,
            fadeInMs = 600L,
        ).transitionTransformAt(positionInClipMs = 300L, clipDurationMs = 3_000L)
        assertEquals(0.5f, prism.prismSplit, 0.01f)
        assertTrue(prism.scrimIsWhite)
        assertTrue(prism.mirrorEdges)
        assertFalse(prism.isIdentity)
    }

    @Test
    fun `transform isIdentity checks all GPU transition channels`() {
        assertTrue(ClipTransitionTransform.IDENTITY.isIdentity)
        assertFalse(ClipTransitionTransform(blurIntensity = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(radialBlur = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(lumaBurn = 0.2f).isIdentity)
        assertFalse(ClipTransitionTransform(mirrorEdges = true).isIdentity)
        assertFalse(ClipTransitionTransform(swirlStrength = -0.25f).isIdentity)
        assertFalse(ClipTransitionTransform(rippleStrength = 0.25f).isIdentity)
        assertFalse(ClipTransitionTransform(pixelateStrength = 0.25f).isIdentity)
        assertFalse(ClipTransitionTransform(prismSplit = 0.25f).isIdentity)
    }

    @Test
    fun `combine merges new glsl transition channels safely with clamping and NaN guards`() {
        val a = ClipTransitionTransform(
            swirlStrength = 0.7f,
            rippleStrength = 0.3f,
            pixelateStrength = Float.NaN,
            prismSplit = 0.4f,
        )
        val b = ClipTransitionTransform(
            swirlStrength = 0.6f,
            rippleStrength = 0.8f,
            pixelateStrength = 0.65f,
            prismSplit = Float.POSITIVE_INFINITY,
        )
        val merged = a.combine(b)
        assertEquals(1f, merged.swirlStrength, 0.001f)
        assertEquals(0.8f, merged.rippleStrength, 0.001f)
        assertEquals(0.65f, merged.pixelateStrength, 0.001f)
        assertEquals(0.4f, merged.prismSplit, 0.001f)
    }

    @Test
    fun `gl-transitions modes emit exact mode ids bounded progress and clean endpoints`() {
        val expectedModes = listOf(
            ClipTransition.RADIAL_WIPE to ClipTransitionTransform.GL_MODE_RADIAL_WIPE,
            ClipTransition.CIRCLE_IRIS to ClipTransitionTransform.GL_MODE_CIRCLE_IRIS,
            ClipTransition.DIAMOND_GRID to ClipTransitionTransform.GL_MODE_DIAMOND_GRID,
            ClipTransition.DOORWAY_SPLIT to ClipTransitionTransform.GL_MODE_DOORWAY_SPLIT,
            ClipTransition.BARREL_WARP to ClipTransitionTransform.GL_MODE_BARREL_WARP,
            ClipTransition.GLITCH_SLICES to ClipTransitionTransform.GL_MODE_GLITCH_SLICES,
            ClipTransition.KALEIDO_SPIN to ClipTransitionTransform.GL_MODE_KALEIDO_SPIN,
            ClipTransition.HEX_DISSOLVE to ClipTransitionTransform.GL_MODE_HEX_DISSOLVE,
        )
        for ((transition, expectedMode) in expectedModes) {
            val fx = ClipVisualEffects(transitionIn = transition, fadeInMs = 600L)
            val atStart = fx.transitionTransformAt(positionInClipMs = 0L, clipDurationMs = 3_000L)
            assertEquals("start mode for $transition", expectedMode, atStart.glTransitionMode)
            assertEquals("start progress for $transition", 1f, atStart.glTransitionProgress, 0.001f)
            assertFalse("start non-identity for $transition", atStart.isIdentity)

            val atMid = fx.transitionTransformAt(positionInClipMs = 300L, clipDurationMs = 3_000L)
            assertEquals("mid mode for $transition", expectedMode, atMid.glTransitionMode)
            assertEquals("mid progress for $transition", 0.5f, atMid.glTransitionProgress, 0.01f)
            assertFalse("mid non-identity for $transition", atMid.isIdentity)

            val settled = fx.transitionTransformAt(positionInClipMs = 1_500L, clipDurationMs = 3_000L)
            assertTrue("settled identity for $transition", settled.isIdentity)
        }
        assertTrue(ClipVisualEffects(transitionIn = ClipTransition.RADIAL_WIPE, fadeInMs = 600L).hasGradeTransitions)
        assertTrue(ClipTransitionTransform(glTransitionMode = 0, glTransitionProgress = 0.5f).isIdentity)
        assertTrue(ClipTransitionTransform(glTransitionMode = ClipTransitionTransform.GL_MODE_CIRCLE_IRIS, glTransitionProgress = 0f).isIdentity)
        assertFalse(ClipTransitionTransform(glTransitionMode = ClipTransitionTransform.GL_MODE_HEX_DISSOLVE, glTransitionProgress = 0.25f).isIdentity)
    }

    @Test
    fun `combine preserves active glTransitionMode and guards NaN progress`() {
        val radial = ClipTransitionTransform(
            glTransitionMode = ClipTransitionTransform.GL_MODE_RADIAL_WIPE,
            glTransitionProgress = 0.4f,
        )
        val animScale = ClipTransitionTransform(scale = 1.15f)
        val mergedWithAnim = radial.combine(animScale)
        assertEquals(ClipTransitionTransform.GL_MODE_RADIAL_WIPE, mergedWithAnim.glTransitionMode)
        assertEquals(0.4f, mergedWithAnim.glTransitionProgress, 0.001f)
        assertEquals(1.15f, mergedWithAnim.scale, 0.001f)

        val nanOther = ClipTransitionTransform(
            glTransitionMode = ClipTransitionTransform.GL_MODE_HEX_DISSOLVE,
            glTransitionProgress = Float.NaN,
        )
        val mergedWithNan = radial.combine(nanOther)
        assertEquals(ClipTransitionTransform.GL_MODE_RADIAL_WIPE, mergedWithNan.glTransitionMode)
        assertEquals(0.4f, mergedWithNan.glTransitionProgress, 0.001f)
    }
}
