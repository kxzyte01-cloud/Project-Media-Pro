package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MorphShapeTest {

    @Test
    fun `sanitized clamps out-of-range and NaN fields safely`() {
        val dirty = MorphShapeConfig(
            staticProgress = Float.NaN,
            cycleDurationMs = 50L,
            spinDegreesPerSec = Float.POSITIVE_INFINITY,
            fillColorArgb = 0x00112233L,
            gradientEndColorArgb = 0x00445566L,
            strokeColorArgb = 0L,
            strokeWidthFraction = 0.9f,
            labelText = "  SUPER LONG BADGE TEXT THAT EXCEEDS LIMIT  \nLINE2",
        ).sanitized()

        assertEquals(MorphShapeConfig.DEFAULT_STATIC_PROGRESS, dirty.staticProgress, 0.0001f)
        assertEquals(MorphShapeConfig.MIN_CYCLE_DURATION_MS, dirty.cycleDurationMs)
        assertEquals(0f, dirty.spinDegreesPerSec, 0.0001f)
        assertEquals(0xFF112233L, dirty.fillColorArgb)
        assertEquals(0xFF445566L, dirty.gradientEndColorArgb)
        assertEquals(MorphShapeConfig.DEFAULT_STROKE_COLOR_ARGB, dirty.strokeColorArgb)
        assertEquals(MorphShapeConfig.MAX_STROKE_WIDTH_FRACTION, dirty.strokeWidthFraction, 0.0001f)
        assertTrue(dirty.labelText.length <= MorphShapeConfig.MAX_LABEL_LENGTH)
        assertFalse(dirty.labelText.contains('\n'))
    }

    @Test
    fun `evaluator handles STATIC ONCE and PING_PONG motion modes deterministically`() {
        val staticCfg = MorphShapeConfig(
            motionMode = MorphMotionMode.STATIC,
            easing = MorphEasing.LINEAR,
            staticProgress = 0.35f,
        )
        assertEquals(0.35f, MorphShapeEvaluator.evaluate(staticCfg, 0L, 3_000L).progress, 0.001f)
        assertEquals(0.35f, MorphShapeEvaluator.evaluate(staticCfg, 2_500L, 3_000L).progress, 0.001f)

        val onceCfg = MorphShapeConfig(
            motionMode = MorphMotionMode.ONCE,
            easing = MorphEasing.LINEAR,
            cycleDurationMs = 2_000L,
        )
        assertEquals(0f, MorphShapeEvaluator.evaluate(onceCfg, 0L, 4_000L).progress, 0.001f)
        assertEquals(0.5f, MorphShapeEvaluator.evaluate(onceCfg, 1_000L, 4_000L).progress, 0.001f)
        assertEquals(1f, MorphShapeEvaluator.evaluate(onceCfg, 3_000L, 4_000L).progress, 0.001f)

        val pingPongCfg = MorphShapeConfig(
            motionMode = MorphMotionMode.PING_PONG,
            easing = MorphEasing.LINEAR,
            cycleDurationMs = 1_000L,
        )
        assertEquals(0f, MorphShapeEvaluator.evaluate(pingPongCfg, 0L, 5_000L).progress, 0.001f)
        assertEquals(0.5f, MorphShapeEvaluator.evaluate(pingPongCfg, 500L, 5_000L).progress, 0.001f)
        assertEquals(1f, MorphShapeEvaluator.evaluate(pingPongCfg, 1_000L, 5_000L).progress, 0.001f)
        assertEquals(0.5f, MorphShapeEvaluator.evaluate(pingPongCfg, 1_500L, 5_000L).progress, 0.001f)
        assertEquals(0f, MorphShapeEvaluator.evaluate(pingPongCfg, 2_000L, 5_000L).progress, 0.001f)
    }

    @Test
    fun `all easings stay strictly within zero to one bounds across full sweep`() {
        for (easing in MorphEasing.entries) {
            assertEquals(0f, MorphShapeEvaluator.applyEasing(0f, easing), 0.001f)
            assertEquals(1f, MorphShapeEvaluator.applyEasing(1f, easing), 0.001f)
            for (step in 0..100) {
                val t = step / 100f
                val out = MorphShapeEvaluator.applyEasing(t, easing)
                assertTrue("Easing $easing produced out-of-bounds value $out at t=$t", out in 0f..1f)
            }
        }
    }

    @Test
    fun `spin degrees per second wraps cleanly and respects negative elapsed`() {
        val cfg = MorphShapeConfig(spinDegreesPerSec = 90f)
        val atZero = MorphShapeEvaluator.evaluate(cfg, -500L, 4_000L)
        assertEquals(0f, atZero.rotationDegrees, 0.001f)
        val atTwoSec = MorphShapeEvaluator.evaluate(cfg, 2_000L, 4_000L)
        assertEquals(180f, atTwoSec.rotationDegrees, 0.01f)
        val atFiveSec = MorphShapeEvaluator.evaluate(cfg, 5_000L, 6_000L)
        assertEquals(90f, atFiveSec.rotationDegrees, 0.01f)
    }

    @Test
    fun `OverlayTrackEngine adds and updates morph shape clips with schema v1 JSON round-trip`() {
        val videoClip = Clip(id = "v1", mediaUri = "video.mp4", startTimeMs = 0L, durationMs = 6_000L)
        val baseProject = Project(
            id = "p-morph",
            title = "Morph Test",
            durationMs = 6_000L,
            tracks = listOf(Track(id = "t-video", type = TrackType.VIDEO, clips = listOf(videoClip))),
        )
        val initialCfg = MorphShapePresets.ALL.first().config
        val added = OverlayTrackEngine.addMorphShapeClip(
            project = baseProject,
            clipId = "shape-1",
            config = initialCfg,
            newTrackId = "t-overlay",
            startTimeMs = 1_000L,
        )

        val clip = added.overlayClips().single()
        assertTrue(clip.isMorphShape)
        assertEquals("", clip.mediaUri)
        assertEquals(1_000L, clip.startTimeMs)
        assertEquals(initialCfg.sanitized(), clip.morphShape)

        val updatedCfg = initialCfg.copy(
            startShape = MorphShapePreset.HEART,
            endShape = MorphShapePreset.STAR_5,
            gradientEndColorArgb = null,
            labelText = "WOW",
        )
        val updated = OverlayTrackEngine.updateMorphShape(added, "shape-1", updatedCfg)
        val updatedClip = updated.overlayClips().single()
        assertEquals("WOW", updatedClip.displayName)
        assertNull(updatedClip.morphShape?.gradientEndColorArgb)

        // Verify schemaVersion = 1 JSON round-trip
        val json = ProjectSerializer.serialize(updated)
        val decoded = ProjectSerializer.deserialize(json)
        assertEquals(Project.CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        val decodedClip = decoded.overlayClips().single()
        assertNotNull(decodedClip.morphShape)
        assertEquals(MorphShapePreset.HEART, decodedClip.morphShape?.startShape)
        assertEquals(MorphShapePreset.STAR_5, decodedClip.morphShape?.endShape)
        assertEquals("WOW", decodedClip.morphShape?.labelText)
    }

    @Test
    fun `updateMorphShape ignores non-morph image overlay clips`() {
        val imgClip = Clip(id = "ov-img", mediaUri = "stickers/logo.png", startTimeMs = 0L, durationMs = 3_000L)
        val project = Project(
            id = "p-guard",
            title = "Guard Test",
            durationMs = 3_000L,
            tracks = listOf(Track(id = "t-ov", type = TrackType.OVERLAY, clips = listOf(imgClip))),
        )
        val result = OverlayTrackEngine.updateMorphShape(project, "ov-img", MorphShapeConfig())
        assertEquals(project, result)
        assertNull(result.overlayClips().single().morphShape)
    }

    @Test
    fun `templates preserve morph shape clips natively across save and apply`() {
        val videoClip = Clip(id = "v1", mediaUri = "video.mp4", startTimeMs = 0L, durationMs = 5_000L)
        val base = Project(
            id = "p-tpl",
            title = "Template Morph",
            durationMs = 5_000L,
            tracks = listOf(Track(id = "t-v", type = TrackType.VIDEO, clips = listOf(videoClip))),
        )
        val shapeCfg = MorphShapePresets.ALL[2].config
        val withShape = OverlayTrackEngine.addMorphShapeClip(
            project = base,
            clipId = "s1",
            config = shapeCfg,
            newTrackId = "t-o",
            startTimeMs = 500L,
            displayName = "Heart Badge",
        )
        var nextId = 1
        val template = ProjectToTemplateConverter.fromProject(
            baseTemplate = Template(id = "tpl-1", name = "Heart Pack"),
            project = withShape,
            description = "Includes morph badge",
            replaceableClipIds = setOf("v1"),
            lockedMediaPathsByClipId = emptyMap(),
            idProvider = { "id-${nextId++}" },
        )
        val shapeSlot = template.overlaySlots().single()
        assertFalse(shapeSlot.isReplaceable)
        assertEquals(shapeCfg.sanitized(), shapeSlot.morphShape)

        val videoSlotId = template.mainVideoSlots().single().id
        val applied = TemplateApplier.buildProjectFromTemplate(
            baseProject = Project(id = "p-new", title = "Applied"),
            template = template,
            resolvedMediaBySlotId = mapOf(videoSlotId to ResolvedTemplateMedia("new.mp4", 5_000L, isVideo = true)),
            idProvider = { "new-${nextId++}" },
        )
        val appliedShape = applied.overlayClips().single()
        assertTrue(appliedShape.isMorphShape)
        assertEquals(shapeCfg.sanitized(), appliedShape.morphShape)
        assertEquals(500L, appliedShape.startTimeMs)
    }
}
