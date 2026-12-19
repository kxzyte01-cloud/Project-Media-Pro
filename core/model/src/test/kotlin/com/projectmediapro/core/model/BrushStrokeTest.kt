package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushStrokeTest {

    @Test
    fun `sanitized clamps NaN Inf and enforces stroke and point limits`() {
        val rawPoints = List(600) { i ->
            BrushStrokePoint(
                x = if (i == 0) Float.NaN else i / 600f,
                y = if (i == 1) Float.POSITIVE_INFINITY else 0.5f,
                timeSec = if (i == 2) -5f else i * 0.01f,
                pressure = if (i == 3) 9f else 0.5f,
            )
        }
        val rawStrokes = List(40) {
            BrushStrokePath(
                points = rawPoints,
                style = BrushStyle.NEON_GLOW,
                sizeFraction = Float.NaN,
                opacity = 5f,
                smoothing = -2f,
            )
        }
        val clean = BrushStrokeConfig(
            strokes = rawStrokes,
            drawMode = BrushDrawMode.DRAW_ON,
            drawDurationFraction = Float.NaN,
        ).sanitized()

        assertEquals(BrushStrokeConfig.MAX_STROKES, clean.strokes.size)
        assertEquals(BrushStrokePath.MAX_POINTS_PER_STROKE, clean.strokes[0].points.size)
        assertEquals(0.5f, clean.strokes[0].points[0].x, 1e-4f)
        assertEquals(0.5f, clean.strokes[0].points[1].y, 1e-4f)
        assertEquals(0f, clean.strokes[0].points[2].timeSec, 1e-4f)
        assertEquals(1f, clean.strokes[0].points[3].pressure, 1e-4f)
        assertEquals(0.024f, clean.strokes[0].sizeFraction, 1e-4f)
        assertEquals(1f, clean.strokes[0].opacity, 1e-4f)
        assertEquals(0f, clean.strokes[0].smoothing, 1e-4f)
        assertEquals(0.75f, clean.drawDurationFraction, 1e-4f)
    }

    @Test
    fun `evaluator computes static draw-on and loop progress cleanly`() {
        val stroke = BrushStrokePath(points = listOf(BrushStrokePoint(0.1f, 0.2f), BrushStrokePoint(0.9f, 0.8f)))
        val staticCfg = BrushStrokeConfig(strokes = listOf(stroke), drawMode = BrushDrawMode.STATIC)
        assertEquals(1f, BrushStrokeEvaluator.drawProgress(staticCfg, 0L, 4_000L), 1e-4f)

        val drawOnCfg = BrushStrokeConfig(strokes = listOf(stroke), drawMode = BrushDrawMode.DRAW_ON, drawDurationFraction = 0.5f)
        assertEquals(0f, BrushStrokeEvaluator.drawProgress(drawOnCfg, 0L, 4_000L), 1e-4f)
        assertEquals(0.5f, BrushStrokeEvaluator.drawProgress(drawOnCfg, 1_000L, 4_000L), 1e-4f)
        assertEquals(1f, BrushStrokeEvaluator.drawProgress(drawOnCfg, 2_500L, 4_000L), 1e-4f)

        val loopCfg = BrushStrokeConfig(strokes = listOf(stroke), drawMode = BrushDrawMode.DRAW_ON_LOOP, drawDurationFraction = 0.5f)
        assertEquals(0.25f, BrushStrokeEvaluator.drawProgress(loopCfg, 2_500L, 4_000L), 1e-4f)
    }

    @Test
    fun `overlay track engine add update json round-trip and template conversion preserve brush strokes`() {
        val base = Project(
            id = "p1",
            title = "Demo",
            durationMs = 5_000L,
            tracks = listOf(
                Track(
                    id = "v1",
                    type = TrackType.VIDEO,
                    clips = listOf(Clip(id = "c1", mediaUri = "v.mp4", startTimeMs = 0L, durationMs = 5_000L, isVideo = true)),
                ),
            ),
        )
        val initialCfg = BrushStrokeConfig(
            strokes = listOf(
                BrushStrokePath(
                    points = listOf(BrushStrokePoint(0.2f, 0.3f, 0f, 0.6f), BrushStrokePoint(0.8f, 0.7f, 0.2f, 0.7f)),
                    style = BrushStyle.CALLIGRAPHY,
                    colorArgb = 0xFF38BDF8L,
                ),
            ),
            drawMode = BrushDrawMode.DRAW_ON,
        )
        val added = OverlayTrackEngine.addBrushStrokeClip(
            project = base,
            clipId = "ink_1",
            config = initialCfg,
            newTrackId = "ov_track",
            startTimeMs = 500L,
        )
        val inkClip = requireNotNull(added.overlayClips().firstOrNull { it.id == "ink_1" })
        assertTrue(inkClip.isBrushStroke)
        assertEquals(1.0f, inkClip.overlayWidthFraction, 1e-4f)

        val updatedCfg = initialCfg.copy(drawMode = BrushDrawMode.STATIC)
        val updated = OverlayTrackEngine.updateBrushStroke(added, "ink_1", updatedCfg)
        assertEquals(BrushDrawMode.STATIC, updated.overlayClips().first { it.id == "ink_1" }.brushStroke?.drawMode)

        // Schema v1 JSON round-trip
        val json = ProjectSerializer.serialize(updated)
        val restored = ProjectSerializer.deserialize(json)
        val restoredInk = restored.overlayClips().firstOrNull { it.id == "ink_1" }
        assertNotNull(restoredInk?.brushStroke)
        assertEquals(BrushStyle.CALLIGRAPHY, restoredInk?.brushStroke?.strokes?.first()?.style)

        // Template save + apply round-trip
        var nextId = 1
        val template = ProjectToTemplateConverter.fromProject(
            baseTemplate = Template(id = "tpl_1", name = "Ink Template"),
            project = restored,
            description = "Includes brush ink overlay",
            replaceableClipIds = setOf("c1"),
            lockedMediaPathsByClipId = emptyMap(),
            idProvider = { "id-${nextId++}" },
        )
        val inkSlot = requireNotNull(template.slots.firstOrNull { it.brushStroke != null })
        assertFalse(inkSlot.isReplaceable)
        assertNull(inkSlot.filledMediaUri)

        val videoSlotId = template.mainVideoSlots().single().id
        val rebuilt = TemplateApplier.buildProjectFromTemplate(
            baseProject = Project(id = "p2", title = "Rebuilt"),
            template = template,
            resolvedMediaBySlotId = mapOf(videoSlotId to ResolvedTemplateMedia("new.mp4", 5_000L, isVideo = true)),
            idProvider = { "new-${nextId++}" },
        )
        assertTrue(rebuilt.overlayClips().any { it.isBrushStroke })
    }
}
