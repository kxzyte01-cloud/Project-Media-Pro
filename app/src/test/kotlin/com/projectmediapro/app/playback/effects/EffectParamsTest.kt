package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.RainGlassPreset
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
}
