package com.projectmediapro.feature.captions

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionLyricPhaseAndColorTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun motionLyricSpecSchemaV1DefaultsLoopToNoneAndRoundTrips() {
        val legacyJson = """{"schemaVersion":1,"id":"legacy-pack","name":"Legacy Pack"}"""
        val legacy = MotionLyricSpecCodec.parse(legacyJson)
        assertEquals(MotionLoopSpec.MODE_NONE, legacy.loop.mode)
        assertEquals(MotionLoopSpec.SCOPE_ACTIVE, legacy.loop.scope)

        val threePhase = MotionLyricSpec(
            id = "three-phase-pack",
            name = "Three Phase Pack",
            reveal = MotionRevealSpec(mode = "SLIDE_UP", easing = "SPRING", springStiffness = 220f),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_HEARTBEAT,
                speedHz = 1.25f,
                intensity = 1.15f,
                scope = MotionLoopSpec.SCOPE_ALL,
                beatBoost = 0.4f,
            ),
            exit = MotionExitSpec(mode = MotionLyricPhaseMath.EXIT_ZOOM_BURST),
        )
        val roundTripped = MotionLyricSpecCodec.parse(MotionLyricSpecCodec.serialize(threePhase))
        assertEquals(threePhase.loop, roundTripped.loop)
        assertEquals(threePhase.exit.mode, roundTripped.exit.mode)
        assertEquals(threePhase.reveal.mode, roundTripped.reveal.mode)
    }

    @Test
    fun captionStyleBackwardsCompatibilityAndColorOverridesRoundTrip() {
        val legacyStyleJson = """{"templateId":"MIDNIGHT_RIDE","fontSizeScale":1.1}"""
        val legacyStyle = json.decodeFromString(CaptionStyle.serializer(), legacyStyleJson)
        assertNull(legacyStyle.motionPackColors)
        assertNull(legacyStyle.motionPackPhasePresetId)

        val emptyOverrides = MotionPackColorOverrides()
        assertFalse(emptyOverrides.hasAnyOverride)

        val overrides = MotionPackColorOverrides(
            activeColorArgb = 0xFFFFF6E5L,
            accentColorArgb = 0xFF38BDF8L,
            upcomingColorArgb = 0xFF9FB3C8L,
            strokeColorArgb = 0xFF050A14L,
        )
        assertTrue(overrides.hasAnyOverride)

        val styled = CaptionStyle(
            customMotionPackPath = "/data/packs/demo/motion.json",
            motionPackColors = overrides,
            motionPackPhasePresetId = "heartbeat_pop",
        )
        val encoded = json.encodeToString(CaptionStyle.serializer(), styled)
        val decoded = json.decodeFromString(CaptionStyle.serializer(), encoded)
        assertEquals(overrides, decoded.motionPackColors)
        assertEquals("heartbeat_pop", decoded.motionPackPhasePresetId)
    }

    @Test
    fun sampleLoopNoneZeroWeightAndNonFiniteReturnIdentity() {
        val sample = MotionLyricPhaseMath.PhaseSample(
            dxU = 5f,
            dyU = -3f,
            scaleX = 1.2f,
            scaleY = 0.8f,
            rotationDeg = 9f,
            alphaMul = 0.5f,
            glowLift = 0.4f,
        )
        MotionLyricPhaseMath.sampleLoop(
            normalizedMode = MotionLoopSpec.MODE_NONE,
            effSec = 1.5f,
            wordIndex = 0,
            wordSeed = 42L,
            speedHz = 1.2f,
            intensity = 1f,
            beat = 0.5f,
            beatBoost = 0.25f,
            weight = 1f,
            out = sample,
        )
        assertIdentityLoop(sample)

        MotionLyricPhaseMath.sampleLoop(
            normalizedMode = MotionLoopSpec.MODE_FLOAT,
            effSec = Float.NaN,
            wordIndex = 0,
            wordSeed = 42L,
            speedHz = Float.POSITIVE_INFINITY,
            intensity = 1f,
            beat = Float.NaN,
            beatBoost = Float.NaN,
            weight = 1f,
            out = sample,
        )
        assertIdentityLoop(sample)

        MotionLyricPhaseMath.sampleLoop(
            normalizedMode = MotionLoopSpec.MODE_PULSE,
            effSec = 0.25f,
            wordIndex = 0,
            wordSeed = 42L,
            speedHz = 1f,
            intensity = 1f,
            beat = 0f,
            beatBoost = 0f,
            weight = 0f,
            out = sample,
        )
        assertIdentityLoop(sample)
    }

    @Test
    fun sampleLoopAllActiveModesAreFiniteDeterministicAndNonTrivial() {
        val modes = listOf(
            MotionLoopSpec.MODE_FLOAT,
            MotionLoopSpec.MODE_PULSE,
            MotionLoopSpec.MODE_HEARTBEAT,
            MotionLoopSpec.MODE_SWAY,
            MotionLoopSpec.MODE_BOUNCE,
            MotionLoopSpec.MODE_GLOW_BREATHE,
            MotionLoopSpec.MODE_SHIMMER,
            MotionLoopSpec.MODE_JITTER,
        )
        val a = MotionLyricPhaseMath.PhaseSample()
        val b = MotionLyricPhaseMath.PhaseSample()

        for (mode in modes) {
            assertTrue("Expected active loop mode: $mode", MotionLyricPhaseMath.isActiveLoopMode(mode))
            MotionLyricPhaseMath.sampleLoop(mode, 0.18f, 1, 1337L, 1.0f, 1.0f, 0.4f, 0.3f, 1.0f, a)
            MotionLyricPhaseMath.sampleLoop(mode, 0.18f, 1, 1337L, 1.0f, 1.0f, 0.4f, 0.3f, 1.0f, b)

            assertEquals("$mode must be scrub-deterministic", a.dxU, b.dxU, 0f)
            assertEquals("$mode must be scrub-deterministic", a.dyU, b.dyU, 0f)
            assertEquals("$mode must be scrub-deterministic", a.scaleX, b.scaleX, 0f)
            assertEquals("$mode must be scrub-deterministic", a.scaleY, b.scaleY, 0f)
            assertEquals("$mode must be scrub-deterministic", a.rotationDeg, b.rotationDeg, 0f)
            assertEquals("$mode must be scrub-deterministic", a.alphaMul, b.alphaMul, 0f)
            assertEquals("$mode must be scrub-deterministic", a.glowLift, b.glowLift, 0f)

            assertTrue("$mode outputs must be finite", a.dxU.isFinite() && a.dyU.isFinite() && a.scaleX.isFinite() && a.scaleY.isFinite())
            assertTrue("$mode alpha must stay in (0, 1]", a.alphaMul in 0.1f..1f)

            val moved = a.dxU != 0f || a.dyU != 0f || a.scaleX != 1f || a.scaleY != 1f ||
                a.rotationDeg != 0f || a.alphaMul != 1f || a.glowLift != 0f
            assertTrue("$mode should produce observable motion", moved)
        }
    }

    @Test
    fun heartbeatLoopPeaksAtLubOverRest() {
        val lub = MotionLyricPhaseMath.PhaseSample()
        val rest = MotionLyricPhaseMath.PhaseSample()
        MotionLyricPhaseMath.sampleLoop(MotionLoopSpec.MODE_HEARTBEAT, 0.18f, 0, 1L, 1.0f, 1.0f, 0f, 0f, 1.0f, lub)
        MotionLyricPhaseMath.sampleLoop(MotionLoopSpec.MODE_HEARTBEAT, 0.75f, 0, 1L, 1.0f, 1.0f, 0f, 0f, 1.0f, rest)
        assertTrue("Lub beat scale must exceed rest scale", lub.scaleX > rest.scaleX + 0.05f)
        assertTrue("Lub beat glow must exceed rest glow", lub.glowLift > rest.glowLift + 0.1f)
    }

    @Test
    fun sampleExitDirectionsBoundariesAndSafety() {
        val sample = MotionLyricPhaseMath.ExitSample()

        // Zero progress and non-finite inputs -> identity
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_SLIDE_UP, 0f, 0, 1L, 1080f, 1920f, 0.22f, sample)
        assertEquals(0f, sample.dyPx, 0f)
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_ZOOM_OUT, Float.NaN, 0, 1L, 0f, 1920f, 0.22f, sample)
        assertEquals(1f, sample.scaleX, 0f)

        // Pan left vs pan right mirror each other
        val left = MotionLyricPhaseMath.ExitSample()
        val right = MotionLyricPhaseMath.ExitSample()
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_CAMERA_PAN_LEFT, 0.5f, 0, 1L, 1000f, 1000f, 0.20f, left)
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_CAMERA_PAN_RIGHT, 0.5f, 0, 1L, 1000f, 1000f, 0.20f, right)
        assertTrue(left.dxPx < -50f)
        assertEquals(-left.dxPx, right.dxPx, 0.01f)

        // Slide up moves negative Y, slide down moves positive Y
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_SLIDE_UP, 0.8f, 0, 1L, 1000f, 1000f, 0.22f, sample)
        assertTrue("SLIDE_UP must move upward (negative Y)", sample.dyPx < -20f)
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_SLIDE_DOWN, 0.8f, 0, 1L, 1000f, 1000f, 0.22f, sample)
        assertTrue("SLIDE_DOWN must move downward (positive Y)", sample.dyPx > 20f)

        // Zoom out shrinks; zoom burst expands
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_ZOOM_OUT, 1f, 0, 1L, 1000f, 1000f, 0.22f, sample)
        assertTrue("ZOOM_OUT must shrink below 1.0", sample.scaleX < 0.7f)
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_ZOOM_BURST, 1f, 0, 1L, 1000f, 1000f, 0.22f, sample)
        assertTrue("ZOOM_BURST must expand above 1.2", sample.scaleX > 1.2f)

        // Scatter up moves upward with deterministic finite rotation
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_SCATTER_UP, 0.9f, 2, 99L, 1000f, 1000f, 0.22f, sample)
        assertTrue("SCATTER_UP must lift upward", sample.dyPx < -20f)
        assertTrue(sample.rotationDeg.isFinite())

        // Drop spring anticipates upward early, then drops downward late
        val early = MotionLyricPhaseMath.ExitSample()
        val late = MotionLyricPhaseMath.ExitSample()
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_DROP_SPRING, 0.11f, 0, 1L, 1000f, 1000f, 0.22f, early)
        MotionLyricPhaseMath.sampleExit(MotionLyricPhaseMath.EXIT_DROP_SPRING, 0.90f, 0, 1L, 1000f, 1000f, 0.22f, late)
        assertTrue("DROP_SPRING should anticipate upward early", early.dyPx < 0f)
        assertTrue("DROP_SPRING should drop downward late", late.dyPx > 50f)
    }

    @Test
    fun phasePresetsHaveUniqueIdsAndPreserveNonPhasePackProperties() {
        val ids = MotionLyricPhasePresets.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(MotionLyricPhasePresets.all.size >= 8)

        val basePack = MotionLyricSpec(
            id = "custom-vinyl",
            name = "Custom Vinyl",
            fontFamily = "MONO",
            bundledFont = "fonts/custom.ttf",
            palette = MotionPaletteSpec(activeHex = "#AABBCC", accentHex = "#112233"),
            path = MotionPathSpec(mode = MotionLyricPathMath.MODE_ARC_UP, curvature = 0.6f),
            fx = MotionFxSpec(strokeWidthU = 2.0f, strokeColorHex = "#000000"),
            primitives = listOf(MotionPrimitiveSpec(type = "SCRIM", alpha = 0.4f)),
        )

        assertEquals(basePack, MotionLyricPhasePresets.applyPresetToSpec(basePack, null))
        assertEquals(basePack, MotionLyricPhasePresets.applyPresetToSpec(basePack, "nonexistent_id"))

        for (preset in MotionLyricPhasePresets.all) {
            assertNotNull(MotionLyricPhasePresets.resolve(preset.id))
            assertTrue(MotionLyricPhaseMath.isActiveLoopMode(preset.loop.mode))
            assertTrue(preset.summary.isNotBlank())

            val applied = MotionLyricPhasePresets.applyPresetToSpec(basePack, preset.id)
            assertEquals(basePack.id, applied.id)
            assertEquals(basePack.fontFamily, applied.fontFamily)
            assertEquals(basePack.bundledFont, applied.bundledFont)
            assertEquals(basePack.palette, applied.palette)
            assertEquals(basePack.path, applied.path)
            assertEquals(basePack.fx, applied.fx)
            assertEquals(basePack.primitives, applied.primitives)
            assertEquals(preset.reveal, applied.reveal)
            assertEquals(preset.loop, applied.loop)
            assertEquals(preset.exitMode, applied.exit.mode)
            assertNotEquals(MotionLoopSpec.MODE_NONE, applied.loop.mode)
        }
    }

    private fun assertIdentityLoop(s: MotionLyricPhaseMath.PhaseSample) {
        assertEquals(0f, s.dxU, 0f)
        assertEquals(0f, s.dyU, 0f)
        assertEquals(1f, s.scaleX, 0f)
        assertEquals(1f, s.scaleY, 0f)
        assertEquals(0f, s.rotationDeg, 0f)
        assertEquals(1f, s.alphaMul, 0f)
        assertEquals(0f, s.glowLift, 0f)
    }
}
