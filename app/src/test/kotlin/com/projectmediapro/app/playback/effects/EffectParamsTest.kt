package com.projectmediapro.app.playback.effects

import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.core.model.ClipTransitionTransform
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.RainBlurType
import com.projectmediapro.core.model.RainGlassPreset
import com.projectmediapro.core.model.VideoFilterPreset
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
        assertTrue(!ColorGradeParams(filmGrain = 0.3f).isIdentity)
        assertTrue(!ColorGradeParams(halation = 0.3f).isIdentity)
        assertTrue(!ColorGradeParams(halftone = 0.3f).isIdentity)
        assertTrue(!ColorGradeParams(flowWarp = 0.3f).isIdentity)
        assertTrue(!ColorGradeParams(flowAura = 0.3f).isIdentity)
        val proClamped = ColorGradeParams(
            lookIntensity = Float.NaN,
            highlights = 5f,
            shadows = -5f,
            tint = Float.POSITIVE_INFINITY,
            vignette = 3f,
            sharpen = -2f,
            filmGrain = 2.5f,
            halation = Float.NaN,
            halftone = -1f,
            flowWarp = 3.5f,
            flowAura = Float.NaN,
        ).sanitized()
        assertEquals(1f, proClamped.lookIntensity, 0.0001f)
        assertEquals(1f, proClamped.highlights, 0.0001f)
        assertEquals(-1f, proClamped.shadows, 0.0001f)
        assertEquals(0f, proClamped.tint, 0.0001f)
        assertEquals(1f, proClamped.vignette, 0.0001f)
        assertEquals(0f, proClamped.sharpen, 0.0001f)
        assertEquals(1f, proClamped.filmGrain, 0.0001f)
        assertEquals(0f, proClamped.halation, 0.0001f)
        assertEquals(0f, proClamped.halftone, 0.0001f)
        assertEquals(1f, proClamped.flowWarp, 0.0001f)
        assertEquals(0f, proClamped.flowAura, 0.0001f)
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
            filmGrain = 0.35f,
            halation = 0.45f,
            halftone = 0.25f,
            flowWarp = 0.40f,
            flowAura = 0.55f,
        )
        val mapped = EditorPlaybackMapper.toColorGradeParams(graded)
        assertEquals(StudioLook.CINEMA, mapped.look)
        assertEquals(0.65f, mapped.lookIntensity, 0.0001f)
        assertEquals(-0.4f, mapped.highlights, 0.0001f)
        assertEquals(0.35f, mapped.shadows, 0.0001f)
        assertEquals(0.5f, mapped.tint, 0.0001f)
        assertEquals(0.5f, mapped.vignette, 0.0001f)
        assertEquals(0.4f, mapped.sharpen, 0.0001f)
        assertEquals(0.35f, mapped.filmGrain, 0.0001f)
        assertEquals(0.45f, mapped.halation, 0.0001f)
        assertEquals(0.25f, mapped.halftone, 0.0001f)
        assertEquals(0.40f, mapped.flowWarp, 0.0001f)
        assertEquals(0.55f, mapped.flowAura, 0.0001f)
        assertTrue(!ColorGradeParams(transitionRadialBlur = 0.5f).isIdentity)
        assertTrue(!ColorGradeParams(transitionLumaBurn = 0.5f).isIdentity)
        assertTrue(!ColorGradeParams(transitionMirrorEdges = true).isIdentity)
        assertTrue(!ColorGradeParams(transitionSwirl = -0.4f).isIdentity)
        assertTrue(!ColorGradeParams(transitionRipple = 0.4f).isIdentity)
        assertTrue(!ColorGradeParams(transitionPixelate = 0.4f).isIdentity)
        assertTrue(!ColorGradeParams(transitionPrismSplit = 0.4f).isIdentity)
        val clamped = ColorGradeParams(
            transitionRadialBlur = 4f,
            transitionLumaBurn = Float.NaN,
            transitionSwirl = -5f,
            transitionRipple = Float.POSITIVE_INFINITY,
            transitionPixelate = 3f,
            transitionPrismSplit = Float.NaN,
        ).sanitized()
        assertEquals(1f, clamped.transitionRadialBlur)
        assertEquals(0f, clamped.transitionLumaBurn)
        assertEquals(-1f, clamped.transitionSwirl)
        assertEquals(0f, clamped.transitionRipple)
        assertEquals(1f, clamped.transitionPixelate)
        assertEquals(0f, clamped.transitionPrismSplit)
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

        val glslForwarded = base.withTransition(
            ClipTransitionTransform(
                swirlStrength = -0.6f,
                rippleStrength = 0.45f,
                pixelateStrength = 0.55f,
                prismSplit = 0.75f,
            ),
        )
        assertEquals(-0.6f, glslForwarded.transitionSwirl, 0.001f)
        assertEquals(0.45f, glslForwarded.transitionRipple, 0.001f)
        assertEquals(0.55f, glslForwarded.transitionPixelate, 0.001f)
        assertEquals(0.75f, glslForwarded.transitionPrismSplit, 0.001f)

        val glModeForwarded = base.withTransition(
            ClipTransitionTransform(
                glTransitionMode = ClipTransitionTransform.GL_MODE_HEX_DISSOLVE,
                glTransitionProgress = 0.65f,
            ),
        )
        assertEquals(ClipTransitionTransform.GL_MODE_HEX_DISSOLVE, glModeForwarded.transitionGlMode)
        assertEquals(0.65f, glModeForwarded.transitionGlProgress, 0.001f)
        assertTrue(!ColorGradeParams(transitionGlMode = ClipTransitionTransform.GL_MODE_CIRCLE_IRIS, transitionGlProgress = 0.4f).isIdentity)
        assertTrue(ColorGradeParams(transitionGlMode = ClipTransitionTransform.GL_MODE_CIRCLE_IRIS, transitionGlProgress = 0f).isIdentity)
        val badGl = ColorGradeParams(transitionGlMode = 99, transitionGlProgress = Float.NaN).sanitized()
        assertEquals(ClipTransitionTransform.GL_MODE_NONE, badGl.transitionGlMode)
        assertEquals(0f, badGl.transitionGlProgress, 0.001f)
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
        assertEquals(2f, wild.fogBlur)
        assertEquals(0f, wild.gloss)
        assertEquals(RainBlurType.GLASS, wild.blurType)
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
    fun `glow params sanitize scattering threshold high-range intensity and rgb tint`() {
        val wild = GlowParams(
            enabled = true,
            scattering = 99f,
            threshold = -0.5f,
            intensity = 250f,
            glowColorArgb = 0xFF38BDF8.toInt(),
        ).sanitized()
        assertEquals(15f, wild.scattering, 0.001f)
        assertEquals(0f, wild.threshold, 0.001f)
        assertEquals(100f, wild.intensity, 0.001f)
        assertTrue(wild.isActive)
        val rgb = wild.colorRgb()
        assertEquals(0x38 / 255f, rgb[0], 0.01f)
        assertEquals(0xBD / 255f, rgb[1], 0.01f)
        assertEquals(0xF8 / 255f, rgb[2], 0.01f)

        val nanGlow = GlowParams(
            enabled = true,
            scattering = Float.NaN,
            threshold = Float.POSITIVE_INFINITY,
            intensity = Float.NaN,
        ).sanitized()
        assertEquals(7f, nanGlow.scattering, 0.001f)
        assertEquals(0f, nanGlow.threshold, 0.001f)
        assertEquals(0f, nanGlow.intensity, 0.001f)
        assertTrue(!nanGlow.isActive)

        val highThresh = GlowParams(enabled = true, threshold = 1.0f, intensity = 5.0f).sanitized()
        assertTrue(!highThresh.isActive)

        assertEquals(1920 to 1080, MorphCutMath.computeWorkingDimensions(3840, 2160, 1920))
        assertEquals(720 to 1280, MorphCutMath.computeWorkingDimensions(1080, 1920, 1280))
    }

    @Test
    fun `natron matte choke feather selective hue crt retro and slit scan sanitize cleanly`() {
        val ckWild = ChromaKeyParams(
            enabled = true,
            edgeChoke = -5f,
            edgeFeather = 9f,
        ).sanitized()
        assertEquals(-1f, ckWild.edgeChoke, 0.001f)
        assertEquals(1f, ckWild.edgeFeather, 0.001f)

        val ckNan = ChromaKeyParams(
            enabled = true,
            edgeChoke = Float.NaN,
            edgeFeather = Float.POSITIVE_INFINITY,
        ).sanitized()
        assertEquals(0f, ckNan.edgeChoke, 0.001f)
        assertEquals(0f, ckNan.edgeFeather, 0.001f)

        val gradeWild = ColorGradeParams(
            selectiveHueStrength = 4f,
            selectiveHueTarget = -30f,
            crtRetro = 2.5f,
            slitScan = -1f,
        ).sanitized()
        assertEquals(1f, gradeWild.selectiveHueStrength, 0.001f)
        assertEquals(330f, gradeWild.selectiveHueTarget, 0.001f)
        assertEquals(1f, gradeWild.crtRetro, 0.001f)
        assertEquals(0f, gradeWild.slitScan, 0.001f)
        assertTrue(!gradeWild.isIdentity)

        val gradeNan = ColorGradeParams(
            selectiveHueStrength = Float.NaN,
            selectiveHueTarget = Float.NaN,
            crtRetro = Float.NEGATIVE_INFINITY,
            slitScan = Float.NaN,
        ).sanitized()
        assertTrue(gradeNan.isIdentity)
        assertEquals(0f, gradeNan.selectiveHueStrength, 0.001f)
        assertEquals(0f, gradeNan.selectiveHueTarget, 0.001f)
        assertEquals(0f, gradeNan.crtRetro, 0.001f)
        assertEquals(0f, gradeNan.slitScan, 0.001f)

        val negHue = com.projectmediapro.core.model.ClipVisualEffects(
            selectiveHueStrength = -0.5f,
            selectiveHueTarget = 400f,
            crtRetro = 1.8f,
            slitScan = -0.2f,
        ).sanitized()
        assertEquals(0f, negHue.selectiveHueStrength, 0.001f)
        assertEquals(40f, negHue.selectiveHueTarget, 0.001f)
        assertEquals(1f, negHue.crtRetro, 0.001f)
        assertEquals(0f, negHue.slitScan, 0.001f)
    }
}
