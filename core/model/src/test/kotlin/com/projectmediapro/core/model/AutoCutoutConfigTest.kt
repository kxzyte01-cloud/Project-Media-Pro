package com.projectmediapro.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCutoutConfigTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun defaultConfigIsIdentity() {
        val cfg = AutoCutoutConfig()
        assertFalse(cfg.enabled)
        assertTrue(cfg.isIdentity)
        assertFalse(ClipVisualEffects(autoCutout = cfg).hasAutoCutout)
        assertTrue(ClipVisualEffects(autoCutout = cfg).isIdentity)
    }

    @Test
    fun sanitizedClampsOutOfRangeAndNonFiniteValues() {
        val dirty = AutoCutoutConfig(
            enabled = true,
            edgeFeather = Float.NaN,
            edgeChoke = Float.POSITIVE_INFINITY,
            inverted = true,
        ).sanitized()

        assertTrue(dirty.enabled)
        assertEquals(AutoCutoutConfig.DEFAULT_EDGE_FEATHER, dirty.edgeFeather, 1e-5f)
        assertEquals(0f, dirty.edgeChoke, 1e-5f)
        assertTrue(dirty.inverted)

        val clamped = AutoCutoutConfig(
            enabled = true,
            edgeFeather = 9.9f,
            edgeChoke = -9.9f,
        ).sanitized()
        assertEquals(AutoCutoutConfig.MAX_EDGE_FEATHER, clamped.edgeFeather, 1e-5f)
        assertEquals(AutoCutoutConfig.MIN_EDGE_CHOKE, clamped.edgeChoke, 1e-5f)
    }

    @Test
    fun clipVisualEffectsSanitizeDropsDisabledAutoCutout() {
        val fx = ClipVisualEffects(autoCutout = AutoCutoutConfig(enabled = false, edgeFeather = 0.2f))
        val clean = fx.sanitized()
        assertNull(clean.autoCutout)
        assertTrue(clean.isIdentity)

        val activeFx = ClipVisualEffects(autoCutout = AutoCutoutConfig(enabled = true, edgeFeather = 0.15f))
        assertTrue(activeFx.hasAutoCutout)
        assertFalse(activeFx.isIdentity)
        assertEquals(0.15f, requireNotNull(activeFx.sanitized().autoCutout).edgeFeather, 1e-5f)
    }

    @Test
    fun schemaV1JsonBackwardCompatibilityAndRoundTrip() {
        // Legacy JSON without autoCutout field decodes cleanly to null.
        val legacyJson = """{"filter":"CINEMA","brightness":0.1}"""
        val decodedLegacy = json.decodeFromString<ClipVisualEffects>(legacyJson)
        assertNull(decodedLegacy.autoCutout)
        assertFalse(decodedLegacy.hasAutoCutout)

        // Round-trip preserves all AutoCutoutConfig fields.
        val original = ClipVisualEffects(
            autoCutout = AutoCutoutConfig(
                enabled = true,
                edgeFeather = 0.18f,
                edgeChoke = -0.12f,
                inverted = true,
            ),
        )
        val encoded = json.encodeToString(original)
        val roundTripped = json.decodeFromString<ClipVisualEffects>(encoded)
        assertEquals(original, roundTripped)
    }
}
