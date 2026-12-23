package com.projectmediapro.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthBlurConfigTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun defaultsAndIdentity_behaveAsExpected() {
        val defaultCfg = DepthBlurConfig()
        assertFalse(defaultCfg.enabled)
        assertTrue(defaultCfg.isIdentity)
        assertTrue(DepthBlurConfig.DISABLED.isIdentity)

        val enabledZeroBoth = DepthBlurConfig(enabled = true, blurStrength = 0f, parallaxStrength = 0f)
        assertTrue(enabledZeroBoth.isIdentity)

        val blurOnly = DepthBlurConfig(enabled = true, blurStrength = 0.5f, parallaxStrength = 0f)
        assertFalse(blurOnly.isIdentity)

        val parallaxOnly = DepthBlurConfig(enabled = true, blurStrength = 0f, parallaxStrength = 0.4f)
        assertFalse(parallaxOnly.isIdentity)
    }

    @Test
    fun sanitized_clampsNonFiniteAndOutOfRangeValues() {
        val dirty = DepthBlurConfig(
            enabled = true,
            blurStrength = Float.NaN,
            focalDepth = 2.5f,
            focusRange = Float.POSITIVE_INFINITY,
            parallaxStrength = -0.3f,
            parallaxSpeed = 9.0f,
            invertFocus = true,
        ).sanitized()

        assertTrue(dirty.enabled)
        assertEquals(DepthBlurConfig.DEFAULT_BLUR_STRENGTH, dirty.blurStrength, 1e-5f)
        assertEquals(1f, dirty.focalDepth, 1e-5f)
        assertEquals(DepthBlurConfig.DEFAULT_FOCUS_RANGE, dirty.focusRange, 1e-5f)
        assertEquals(0f, dirty.parallaxStrength, 1e-5f)
        assertEquals(DepthBlurConfig.MAX_PARALLAX_SPEED, dirty.parallaxSpeed, 1e-5f)
        assertTrue(dirty.invertFocus)
    }

    @Test
    fun presets_areActiveAndSanitized() {
        val presets = listOf(
            DepthBlurConfig.PORTRAIT,
            DepthBlurConfig.MACRO,
            DepthBlurConfig.PARALLAX_2_5D,
            DepthBlurConfig.DREAMY_PARALLAX,
        )
        for (preset in presets) {
            assertFalse("Preset should not be identity", preset.isIdentity)
            assertEquals(preset, preset.sanitized())
        }
    }

    @Test
    fun clipVisualEffects_tracksDepthBlurAndPreservesSchemaV1JsonCompatibility() {
        val withDepth = ClipVisualEffects(depthBlur = DepthBlurConfig.PARALLAX_2_5D)
        assertTrue(withDepth.hasDepthBlur)
        assertFalse(withDepth.isIdentity)

        val encoded = json.encodeToString(withDepth)
        val decoded = json.decodeFromString<ClipVisualEffects>(encoded)
        assertEquals(withDepth.sanitized(), decoded.sanitized())

        // Legacy schema-v1 JSON without depthBlur field must decode cleanly with depthBlur == null
        val legacyJson = """{"filter":"CINEMA","brightness":0.1}"""
        val legacyDecoded = json.decodeFromString<ClipVisualEffects>(legacyJson)
        assertNull(legacyDecoded.depthBlur)
        assertFalse(legacyDecoded.hasDepthBlur)

        val disabledStripped = ClipVisualEffects(
            depthBlur = DepthBlurConfig(enabled = false, blurStrength = 0.8f),
        ).sanitized()
        assertNull(disabledStripped.depthBlur)
        assertFalse(disabledStripped.hasDepthBlur)
        assertTrue(disabledStripped.isIdentity)
    }
}
