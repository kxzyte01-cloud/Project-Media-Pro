package com.projectmediapro.app.playback.effects

import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.core.model.ClipTransitionTransform
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.RainGlassPreset
import com.projectmediapro.core.model.VideoFilterPreset
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.app.playback.PingPongSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test


class EffectParamsTest {


    @Test
    fun `color grade sanitization clamps every slider`() {
        val p = ColorGradeParams(
            brightness = 5f, contrast = -5f, saturation = Float.NaN,
            warmth = Float.POSITIVE_INFINITY, motionBlurIntensity = 2f,
            motionBlurAngleDegrees = -90f, fadeScrimAlpha = 3f,
        ).sanitized()
        assertEquals(1f, p.brightness)
        assertEquals(-1f, p.contrast)
        assertEquals(0f, p.saturation)
        assertEquals(0f, p.warmth)
        assertEquals(1f, p.motionBlurIntensity)
        assertEquals(270f, p.motionBlurAngleDegrees)
        assertEquals(1f, p.fadeScrimAlpha)
        assertTrue(ColorGradeParams().isIdentity)
        assertTrue(!ColorGradeParams(look = StudioLook.NOIR).isIdentity)
        assertTrue(ColorGradeParams(look = StudioLook.NOIR, lookIntensity = 0f).isIdentity)
        assertTrue(!ColorGradeParams(highlights = 0.4f).isIdentity)
        assertTrue(!ColorGradeParams(shadows = -0.4f).isIdentity)
        assertTrue(!ColorGradeParams(tint = 0.2f).isIdentity)
        assertTrue(!ColorGradeParams(vignette = 0.3f).isIdentity)
        assertTrue(!ColorGradeParams(sharpen = 0.3f).isIdentity)
        val proClamped = ColorGradeParams(
            lookIntensity = Float.NaN,
            highlights = 5f,
            shadows = -5f,
            tint = Float.POSITIVE_INFINITY,
            vignette = 3f,
            sharpen = -2f,
        ).sanitized()
        assertEquals(1f, proClamped.lookIntensity, 0.0001f)
        assertEquals(1f, proClamped.highlights, 0.0001f)
        assertEquals(-1f, proClamped.shadows, 0.0001f)
        assertEquals(0f, proClamped.tint, 0.0001f)
        assertEquals(1f, proClamped.vignette, 0.0001f)
        assertEquals(0f, proClamped.sharpen, 0.0001f)
    }

    @Test
    fun `clip visual effects pro color fields sanitize idempotently and map to grade params`() {
        val zeroLook = ClipVisualEffects(
            filter = VideoFilterPreset.CINEMA,
            lookIntensity = 0f,
        )
        val first = zeroLook.sanitized()
        val second = first.sanitized()
        assertEquals(VideoFilterPreset.NONE, first.filter)
        assertEquals(1f, first.lookIntensity, 0.0001f)
        assertEquals(first, second)
        assertTrue(first.isIdentity)

        val graded = ClipVisualEffects(
            filter = VideoFilterPreset.CINEMA,
            lookIntensity = 0.65f,
            highlights = -0.4f,
            shadows = 0.35f,
            tint = 0.25f,
            vignette = 0.5f,
            sharpen = 0.4f,
        )
        val mapped = EditorPlaybackMapper.toColorGradeParams(graded)
        assertEquals(StudioLook.CINEMA, mapped.look)
        assertEquals(0.65f, mapped.lookIntensity, 0.0001f)
        assertEquals(-0.4f, mapped.highlights, 0.0001f)
        assertEquals(0.35f, mapped.shadows, 0.0001f)
        assertEquals(0.5f, mapped.tint, 0.0001f)
        assertEquals(0.5f, mapped.vignette, 0.0001f)
        assertEquals(0.4f, mapped.sharpen, 0.0001f)
        assertTrue(!ColorGradeParams(transitionRadialBlur = 0.5f).isIdentity)
        assertTrue(!ColorGradeParams(transitionLumaBurn = 0.5f).isIdentity)
        assertTrue(!ColorGradeParams(transitionMirrorEdges = true).isIdentity)
        val clamped = ColorGradeParams(
            transitionRadialBlur = 4f,
            transitionLumaBurn = Float.NaN,
        ).sanitized()
        assertEquals(1f, clamped.transitionRadialBlur)
        assertEquals(0f, clamped.transitionLumaBurn)
    }

    @Test
    fun `withTransition merges blur safely without NaN poisoning and preserves identity`() {
        val base = ColorGradeParams(look = StudioLook.CINEMA, motionBlurIntensity = 0.25f, motionBlurAngleDegrees = 45f)
        assertEquals(base, base.withTransition(ClipTransitionTransform.IDENTITY))

        val nanBase = ColorGradeParams(motionBlurIntensity = Float.NaN, motionBlurAngleDegrees = Float.NaN)
        val whip = ClipTransitionTransform(
            scale = 1.1f,
            translationXFraction = -0.35f,
            blurIntensity = 0.9f,
            blurAngleDegrees = 0f,
            mirrorEdges = true,
        )
        val mergedFromNan = nanBase.withTransition(whip)
        assertEquals(0.9f, mergedFromNan.motionBlurIntensity, 0.001f)
        assertEquals(0f, mergedFromNan.motionBlurAngleDegrees, 0.001f)
        assertTrue(mergedFromNan.transitionMirrorEdges)

        val blended = base.withTransition(
            ClipTransitionTransform(blurIntensity = 0.25f, blurAngleDegrees = 90f),
        )
        assertEquals(0.25f, blended.motionBlurIntensity, 0.001f)
        assertEquals(67.5f, blended.motionBlurAngleDegrees, 0.5f)
    }


    @Test
    fun `noir look is fully desaturated and every look has valid gains`() {
        assertEquals(0f, ColorGradeParams(look = StudioLook.NOIR).lookSaturation())
        for (look in StudioLook.entries) {
            val p = ColorGradeParams(look = look)
            assertEquals(3, p.lookLift().size)
            assertEquals(3, p.lookGain().size)
            assertTrue(p.lookGain().all { it in 0.5f..1.5f })
            assertTrue(p.lookLift().all { it in 0f..0.1f })
        }
    }


    @Test
    fun `rain presets are clean-named, physically distinct, monotonic and sanitized`() {
        val mist = RainGlassParams.fromPreset(RainGlassPreset.SOFT_MIST)
        val midnight = RainGlassParams.fromPreset(RainGlassPreset.MIDNIGHT_RAIN)
        val storm = RainGlassParams.fromPreset(RainGlassPreset.HEAVY_STORM)
        val clear = RainGlassParams.fromPreset(RainGlassPreset.CLEAR_DROPS)
        assertTrue(storm.density > mist.density)
        assertTrue(storm.fallSpeed > mist.fallSpeed)
        assertEquals(0f, clear.fogBlur)
        assertTrue(RainGlassPreset.entries.all { RainGlassParams.fromPreset(it).enabled })
        assertTrue(storm.windSlant() > midnight.windSlant())
        assertTrue(storm.streakBoost() > mist.streakBoost())
        assertTrue(mist.microBoost() > clear.microBoost())
        assertEquals(1f, clear.fogTint()[0], 0.001f)
        assertEquals(1f, clear.fogTint()[1], 0.001f)
        assertEquals(1f, clear.fogTint()[2], 0.001f)
        for (preset in RainGlassPreset.entries) {
            val p = RainGlassParams.fromPreset(preset)
            assertEquals(preset, p.preset)
            assertEquals(3, p.fogTint().size)
            assertTrue(p.fogTint().all { it in 0.7f..1.2f })
        }
        val wild = RainGlassParams(
            density = 9f, dropSize = 99f, fallSpeed = -2f,
            refraction = Float.NaN, fogBlur = 4f, gloss = -1f,
        ).sanitized()
        assertEquals(1f, wild.density)
        assertEquals(2f, wild.dropSize)
        assertEquals(0f, wild.fallSpeed)
        assertEquals(0f, wild.refraction)
        assertEquals(1f, wild.fogBlur)
        assertEquals(0f, wild.gloss)
        assertEquals(RainLayerOrder.BEHIND_LYRICS, wild.layerOrder)
        val boosted = RainGlassParams(refraction = 1.4f, gloss = 1.35f).sanitized()
        assertEquals(1.4f, boosted.refraction, 0.001f)
        assertEquals(1.35f, boosted.gloss, 0.001f)
        val overMax = RainGlassParams(refraction = 9f, gloss = 9f).sanitized()
        assertEquals(1.5f, overMax.refraction, 0.001f)
        assertEquals(1.5f, overMax.gloss, 0.001f)
    }


    @Test
    fun `rain timebase is deterministic, scrub-safe and wrapped`() {
        val a = RainGlassTimeline.shaderTimeSeconds(12_345_678L)
        val b = RainGlassTimeline.shaderTimeSeconds(12_345_678L)
        assertEquals(a, b, 0f)
        assertEquals(12.345678f, a, 0.001f)
        val wrapped = RainGlassTimeline.shaderTimeSeconds(3_600_000_000L + 5_000_000L)
        assertEquals(5f, wrapped, 0.001f)
        val negative = RainGlassTimeline.shaderTimeSeconds(-1_000_000L)
        assertTrue(negative >= 0f)
    }


    @Test
    fun `chroma key sanitization and preset colors`() {
        val p = ChromaKeyParams(
            enabled = true, similarity = 0f, smoothness = 9f, spillSuppression = Float.NaN,
        ).sanitized()
        assertEquals(0.01f, p.similarity)
        assertEquals(0.5f, p.smoothness)
        assertEquals(0f, p.spillSuppression)
        val green = ChromaKeyParams(keyColorArgb = ChromaKeyParams.STUDIO_GREEN).keyRgb()
        assertEquals(0f, green[0]); assertEquals(1f, green[1]); assertEquals(0f, green[2])
        val blue = ChromaKeyParams(keyColorArgb = ChromaKeyParams.BROADCAST_BLUE).keyRgb()
        assertEquals(1f, blue[2])
        assertNotEquals(ChromaKeyParams.STUDIO_GREEN, ChromaKeyParams.BROADCAST_BLUE)
    }


    @Test
    fun `beat fx snapshot sanitizes to unit range`() {
        val fx = BeatFxSnapshot(2f, -1f, Float.NaN).sanitized()
        assertEquals(1f, fx.flashAlpha)
        assertEquals(0f, fx.glitchAmount)
        assertEquals(0f, fx.reactiveGlow)
    }


    @Test
    fun `ping-pong selector alternates and never redraws the in-flight buffer`() {
        val selector = PingPongSelector()
        val drawn = ArrayList<Int>()
        for (i in 0 until 6) {
            val index = selector.beginDraw()
            assertNotEquals(selector.frontIndex, index)
            drawn.add(index)
            selector.commitSubmitted()
            assertEquals(index, selector.frontIndex)
        }
        assertEquals(listOf(0, 1, 0, 1, 0, 1), drawn)
    }

    @Test
    fun `optical flow math computes bounded subframes monotonic timestamps and clip gating`() {
        val interval60 = OpticalFlowMath.targetFrameIntervalUs(60)
        assertEquals(16_666L, interval60)
        // Native 60fps or minor jitter stays 1 (no synthetic frame)
        assertEquals(1, OpticalFlowMath.computeSubframeCount(16_667L, interval60))
        assertEquals(1, OpticalFlowMath.computeSubframeCount(24_000L, interval60))
        // 0.5x slow-mo of 30fps (66.7ms delta) at 60fps target -> 4 total steps (3 synthetic + 1 real)
        assertEquals(4, OpticalFlowMath.computeSubframeCount(66_667L, interval60))
        // Extreme 0.1x slow-mo is capped at MAX_SUBFRAMES_CAP (4) for 4 GB RAM / GPU budget
        assertEquals(OpticalFlowMath.MAX_SUBFRAMES_CAP, OpticalFlowMath.computeSubframeCount(300_000L, interval60))
        // Discontinuities (> 500ms), zero, or negative deltas skip interpolation
        assertEquals(1, OpticalFlowMath.computeSubframeCount(600_000L, interval60))
        assertEquals(1, OpticalFlowMath.computeSubframeCount(0L, interval60))
        assertEquals(1, OpticalFlowMath.computeSubframeCount(-5_000L, interval60))

        // Monotonic integer microsecond timestamps
        val prev = 1_000_000L
        val curr = 1_066_667L
        val pts1 = OpticalFlowMath.interpolatedPtsUs(prev, curr, 1, 4)
        val pts2 = OpticalFlowMath.interpolatedPtsUs(prev, curr, 2, 4)
        val pts3 = OpticalFlowMath.interpolatedPtsUs(prev, curr, 3, 4)
        val pts4 = OpticalFlowMath.interpolatedPtsUs(prev, curr, 4, 4)
        assertTrue(prev < pts1 && pts1 < pts2 && pts2 < pts3 && pts3 < pts4)
        assertEquals(curr, pts4)
        assertEquals(0.25f, OpticalFlowMath.interpolationAlpha(1, 4), 0.0001f)
        assertEquals(1f, OpticalFlowMath.interpolationAlpha(4, 4), 0.0001f)

        // Activation gating
        assertTrue(OpticalFlowMath.shouldEnableForClip(true, false, 0.5f, SpeedRampPreset.NONE))
        assertTrue(OpticalFlowMath.shouldEnableForClip(true, false, 1.0f, SpeedRampPreset.HERO))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(false, false, 0.5f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, true, 0.5f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, 1.0f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, 2.0f, SpeedRampPreset.NONE))
        // Boundary & non-finite speed guards
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, 0.99f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, 0f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, -0.5f, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, Float.NaN, SpeedRampPreset.NONE))
        assertTrue(!OpticalFlowMath.shouldEnableForClip(true, false, Float.NEGATIVE_INFINITY, SpeedRampPreset.NONE))
        // Clamped targetFps / maxSubframes / signed Long overflow / 4K working-dimension downscale
        assertEquals(1_000_000L / 24L, OpticalFlowMath.targetFrameIntervalUs(0))
        assertEquals(1_000_000L / 120L, OpticalFlowMath.targetFrameIntervalUs(240))
        assertEquals(1, OpticalFlowMath.computeSubframeCount(66_667L, interval60, maxSubframes = 0))
        assertEquals(Long.MAX_VALUE, OpticalFlowMath.interpolatedPtsUs(-10L, Long.MAX_VALUE, 1, 4))
        assertEquals(1920 to 1080, OpticalFlowMath.computeWorkingDimensions(3840, 2160, 1920))
        assertEquals(720 to 1280, OpticalFlowMath.computeWorkingDimensions(1080, 1920, 1280))
    }
}
