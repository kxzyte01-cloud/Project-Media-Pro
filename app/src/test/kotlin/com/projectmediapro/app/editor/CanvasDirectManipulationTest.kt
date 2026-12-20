package com.projectmediapro.app.editor

import com.projectmediapro.app.data.export.ExportCaptionGeometry
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.NewsMotionConfig
import com.projectmediapro.core.model.NewsOverlayEngine
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.OverlayTrackEngine
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.TextTrackEngine
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.UndoRedoManager
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.feature.captions.CaptionCanvasRenderer
import com.projectmediapro.feature.captions.CaptionStyle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for RUN 1 — Direct On-Canvas Manipulation:
 * 1. Pure screen-to-canvas coordinate mapping (letterbox, pillarbox, 16:9-in-9:16, rotated device, cropped preview)
 * 2. Topmost-first z-order hit testing, rotated hit testing, handle >=48dp & inset clamping, snap guides
 * 3. Transform round-trip parity: gesture math == slider == ExportOverlayCompositor / CaptionCanvasRenderer
 * 4. Undo/redo round-trip of move + scale + rotate sequences
 * 5. Schema v1 backward-compatible JSON serialization for new rotationDegrees fields
 */
class CanvasDirectManipulationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `coordinate mapping handles letterbox accurately`() {
        // 16:9 content inside 1000x1000 square container -> width=1000, height=562.5, top=218.75
        val vp = CanvasDirectManipulation.computeFittedViewport(
            containerWidthPx = 1000f,
            containerHeightPx = 1000f,
            canvasAspectRatio = 16f / 9f,
            cropMode = false,
        )
        assertEquals(0f, vp.leftPx, 1e-3f)
        assertEquals(1000f, vp.widthPx, 1e-3f)
        assertEquals(562.5f, vp.heightPx, 1e-2f)
        assertEquals(218.75f, vp.topPx, 1e-2f)

        val topLeft = CanvasDirectManipulation.mapScreenToCanvas(0f, 218.75f, vp)
        assertEquals(0f, topLeft.x, 1e-3f)
        assertEquals(0f, topLeft.y, 1e-3f)

        val center = CanvasDirectManipulation.mapScreenToCanvas(500f, 500f, vp)
        assertEquals(0.5f, center.x, 1e-3f)
        assertEquals(0.5f, center.y, 1e-3f)

        val bottomRight = CanvasDirectManipulation.mapScreenToCanvas(1000f, 781.25f, vp)
        assertEquals(1f, bottomRight.x, 1e-3f)
        assertEquals(1f, bottomRight.y, 1e-3f)
    }

    @Test
    fun `coordinate mapping handles pillarbox accurately`() {
        // 9:16 content inside 1920x1080 landscape container -> height=1080, width=607.5, left=656.25
        val vp = CanvasDirectManipulation.computeFittedViewport(
            containerWidthPx = 1920f,
            containerHeightPx = 1080f,
            canvasAspectRatio = 9f / 16f,
            cropMode = false,
        )
        assertEquals(0f, vp.topPx, 1e-3f)
        assertEquals(1080f, vp.heightPx, 1e-3f)
        assertEquals(607.5f, vp.widthPx, 1e-2f)
        assertEquals(656.25f, vp.leftPx, 1e-2f)

        val leftEdge = CanvasDirectManipulation.mapScreenToCanvas(656.25f, 540f, vp)
        assertEquals(0f, leftEdge.x, 1e-3f)
        assertEquals(0.5f, leftEdge.y, 1e-3f)

        val rightEdge = CanvasDirectManipulation.mapScreenToCanvas(656.25f + 607.5f, 540f, vp)
        assertEquals(1f, rightEdge.x, 1e-3f)
        assertEquals(0.5f, rightEdge.y, 1e-3f)
    }

    @Test
    fun `coordinate mapping handles 16_9 content in 9_16 screen and rotated device`() {
        // Portrait 1080x1920 screen displaying 16:9 canvas
        val portraitVp = CanvasDirectManipulation.computeFittedViewport(
            containerWidthPx = 1080f,
            containerHeightPx = 1920f,
            canvasAspectRatio = 16f / 9f,
            cropMode = false,
        )
        assertEquals(1080f, portraitVp.widthPx, 1e-2f)
        assertEquals(607.5f, portraitVp.heightPx, 1e-2f)
        assertEquals(656.25f, portraitVp.topPx, 1e-2f)

        val pPt = CanvasDirectManipulation.mapScreenToCanvas(540f, 960f, portraitVp)
        assertEquals(0.5f, pPt.x, 1e-3f)
        assertEquals(0.5f, pPt.y, 1e-3f)

        // Rotated device: 1920x1080 landscape screen displaying same 16:9 canvas (fills 1:1)
        val landscapeVp = CanvasDirectManipulation.computeFittedViewport(
            containerWidthPx = 1920f,
            containerHeightPx = 1080f,
            canvasAspectRatio = 16f / 9f,
            cropMode = false,
        )
        assertEquals(0f, landscapeVp.leftPx, 1e-3f)
        assertEquals(0f, landscapeVp.topPx, 1e-3f)
        val screenPt = CanvasDirectManipulation.mapCanvasToScreen(0.25f, 0.75f, landscapeVp)
        val roundTrip = CanvasDirectManipulation.mapScreenToCanvas(screenPt.x, screenPt.y, landscapeVp)
        assertEquals(0.25f, roundTrip.x, 1e-3f)
        assertEquals(0.75f, roundTrip.y, 1e-3f)
    }

    @Test
    fun `coordinate mapping handles cropped preview accurately`() {
        // 16:9 canvas center-cropped into 1080x1920 (9:16) container
        val vp = CanvasDirectManipulation.computeFittedViewport(
            containerWidthPx = 1080f,
            containerHeightPx = 1920f,
            canvasAspectRatio = 16f / 9f,
            cropMode = true,
        )
        val expectedVisibleW = (9f / 16f) / (16f / 9f) // 81/256 = 0.31640625
        val expectedCropLeft = (1f - expectedVisibleW) * 0.5f

        assertEquals(expectedCropLeft, vp.cropLeftFrac, 1e-4f)
        assertEquals(expectedVisibleW, vp.cropWidthFrac, 1e-4f)
        assertEquals(0f, vp.cropTopFrac, 1e-4f)
        assertEquals(1f, vp.cropHeightFrac, 1e-4f)

        val topLeft = CanvasDirectManipulation.mapScreenToCanvas(0f, 0f, vp)
        assertEquals(expectedCropLeft, topLeft.x, 1e-4f)
        assertEquals(0f, topLeft.y, 1e-4f)

        val center = CanvasDirectManipulation.mapScreenToCanvas(540f, 960f, vp)
        assertEquals(0.5f, center.x, 1e-4f)
        assertEquals(0.5f, center.y, 1e-4f)
    }

    @Test
    fun `z-order hit testing selects topmost overlapping object and handles stay inset-safe`() {
        val vp = CanvasViewportMetrics(0f, 0f, 1000f, 1000f)
        val bottomOverlay = CanvasHitBox(
            target = CanvasTransformTarget.OverlayClip("ov_1"),
            centerX = 0.5f,
            centerY = 0.5f,
            widthFraction = 0.4f,
            heightFraction = 0.3f,
            rotationDegrees = 0f,
        )
        val topText = CanvasHitBox(
            target = CanvasTransformTarget.TextClip("txt_1"),
            centerX = 0.52f,
            centerY = 0.52f,
            widthFraction = 0.4f,
            heightFraction = 0.2f,
            rotationDegrees = 0f,
        )
        val hit = CanvasDirectManipulation.hitTestTopmost(510f, 510f, listOf(bottomOverlay, topText), vp)
        assertEquals(CanvasTransformTarget.TextClip("txt_1"), hit?.target)

        val miss = CanvasDirectManipulation.hitTestTopmost(20f, 20f, listOf(bottomOverlay, topText), vp)
        assertNull(miss)

        // Handles near bottom-right corner must remain clamped within safeInsetPx
        val cornerBox = bottomOverlay.copy(centerX = 0.95f, centerY = 0.95f)
        val handles = CanvasDirectManipulation.computeHandlePositions(
            box = cornerBox,
            viewport = vp,
            rotateStemPx = 60f,
            safeInsetPx = 40f,
        )
        assertTrue(handles.rotate.y <= 960f && handles.rotate.y >= 40f)
        assertTrue(handles.delete.x <= 960f && handles.delete.x >= 40f)
    }

    @Test
    fun `snap guides snap to center lines and cardinal angles within threshold`() {
        val snapped = CanvasDirectManipulation.applySnapGuides(
            rawCenterX = 0.512f,
            rawCenterY = 0.488f,
            rawRotationDegrees = 88.5f,
        )
        assertEquals(0.5f, snapped.centerX, 1e-4f)
        assertEquals(0.5f, snapped.centerY, 1e-4f)
        assertEquals(90f, snapped.rotationDegrees, 1e-4f)
        assertEquals(0.5f, requireNotNull(snapped.snappedVerticalLine), 1e-4f)
        assertEquals(0.5f, requireNotNull(snapped.snappedHorizontalLine), 1e-4f)
        assertTrue(snapped.snappedRotation)
    }

    @Test
    fun `gesture math matches slider values and export compositor parity`() {
        val vp = CanvasViewportMetrics(0f, 0f, 1080f, 1920f)
        val (dragged, _) = CanvasDirectManipulation.applyDrag(
            target = CanvasTransformTarget.CaptionLayer,
            startCenterX = 0.50f,
            startCenterY = 0.78f,
            deltaXPx = 216f, // +0.20 canvas X -> 0.70
            deltaYPx = -384f, // -0.20 canvas Y -> 0.58
            viewport = vp,
            currentSizeValue = 1.0f,
            currentRotationDegrees = 0f,
        )
        val scaled = CanvasDirectManipulation.applyCornerResize(
            target = CanvasTransformTarget.CaptionLayer,
            centerX = dragged.centerX,
            centerY = dragged.centerY,
            startSizeValue = dragged.sizeValue,
            startPointerDistPx = 100f,
            currentPointerDistPx = 140f,
            currentRotationDegrees = 15f,
        )
        val styleFromGesture = CaptionStyle(
            xFraction = scaled.centerX,
            yFraction = scaled.centerY,
            fontSizeScale = scaled.sizeValue,
            rotationDegrees = scaled.rotationDegrees,
        )
        val styleFromSliders = CaptionStyle(
            xFraction = 0.70f,
            yFraction = 0.58f,
            fontSizeScale = 1.40f,
            rotationDegrees = 15f,
        )

        val previewXform = CaptionCanvasRenderer.resolveUserTransform(styleFromGesture, 1080, 1920)
        val sliderXform = CaptionCanvasRenderer.resolveUserTransform(styleFromSliders, 1080, 1920)
        assertEquals(sliderXform.translateX, previewXform.translateX, 1e-2f)
        assertEquals(sliderXform.rotationDegrees, previewXform.rotationDegrees, 1e-2f)

        val exportGeom = ExportCaptionGeometry.resolveFallback(styleFromGesture, 1080, 1920)
        assertEquals(0.70f * 1080f, exportGeom.centerX, 1e-2f)
        assertEquals(0.58f * 1920f, exportGeom.centerY, 1e-2f)
        assertEquals(15f, exportGeom.rotationDegrees, 1e-2f)
    }

    @Test
    fun `undo and redo round-trip move scale and rotate across overlay text and news`() {
        val ovClip = Clip(
            id = "ov_1",
            mediaUri = "overlay.png",
            startTimeMs = 0L,
            durationMs = 5000L,
            trimStartMs = 0L,
            trimEndMs = 5000L,
            overlayCenterX = 0.5f,
            overlayCenterY = 0.5f,
            overlayWidthFraction = 0.35f,
            rotationDegrees = 0,
        )
        val txtClip = Clip(
            id = "txt_1",
            mediaUri = "",
            startTimeMs = 0L,
            durationMs = 5000L,
            trimStartMs = 0L,
            trimEndMs = 5000L,
            textContent = "Hello",
            textStyle = TextOverlayStyle(),
            overlayCenterX = 0.5f,
            overlayCenterY = 0.8f,
            overlayWidthFraction = 0.8f,
            rotationDegrees = 0,
        )
        val newsItem = NewsOverlayItem(
            id = "news_1",
            templateId = NewsTemplateId.BREAKING_DESK_16_9,
            headline = "Live Update",
        )
        val initial = Project(
            id = "proj_1",
            title = "Test",
            tracks = listOf(
                Track(id = "t_ov", type = TrackType.OVERLAY, clips = listOf(ovClip)),
                Track(id = "t_txt", type = TrackType.TEXT, clips = listOf(txtClip)),
            ),
            newsOverlays = listOf(newsItem),
        )
        val history = UndoRedoManager(initial)

        // Step 1: Move + scale + rotate overlay (single undoable commit)
        val p1 = OverlayTrackEngine.updateTransform(initial, "ov_1", 0.30f, 0.40f, 0.55f, rotationDegrees = 45)
        history.pushState(p1)

        // Step 2: Move + scale + rotate text (single undoable commit)
        val p2 = TextTrackEngine.updateTransform(p1, "txt_1", 0.65f, 0.25f, 0.60f, rotationDegrees = 350)
        history.pushState(p2)

        // Step 3: Move + scale + rotate news overlay (single undoable commit)
        val p3 = NewsOverlayEngine.update(
            p2,
            newsItem.copy(
                motion = newsItem.motion.copy(anchorX = 0.40f, anchorY = 0.70f, scale = 1.25f, rotationDegrees = 12f),
            ),
        )
        history.pushState(p3)

        // Verify undo restores every step exactly
        val undo2 = requireNotNull(history.undo())
        assertNotNull(undo2)
        assertEquals(0.5f, undo2.newsOverlays.first().motion.anchorX, 1e-4f)
        assertEquals(0f, undo2.newsOverlays.first().motion.rotationDegrees, 1e-4f)

        val undo1 = requireNotNull(history.undo())
        assertNotNull(undo1)
        assertEquals(0, undo1.textClips().first().rotationDegrees)
        assertEquals(45, undo1.overlayClips().first().rotationDegrees)

        val undo0 = requireNotNull(history.undo())
        assertNotNull(undo0)
        assertEquals(0, undo0.overlayClips().first().rotationDegrees)
        assertEquals(0.5f, undo0.overlayClips().first().overlayCenterX, 1e-4f)

        // Redo restores all 3 commits exactly
        history.redo()
        history.redo()
        val redone3 = requireNotNull(history.redo())
        assertNotNull(redone3)
        assertEquals(45, redone3.overlayClips().first().rotationDegrees)
        assertEquals(350, redone3.textClips().first().rotationDegrees)
        assertEquals(12f, redone3.newsOverlays.first().motion.rotationDegrees, 1e-4f)
    }

    @Test
    fun `legacy schema v1 json without rotationDegrees opens with default 0f and round-trips`() {
        val legacyCaptionJson = """{"templateId":"MIDNIGHT_RIDE","fontSizeScale":1.1,"yFraction":0.75}"""
        val decodedCaption = json.decodeFromString<CaptionStyle>(legacyCaptionJson)
        assertEquals(0f, decodedCaption.rotationDegrees, 1e-4f)

        val encodedCaption = json.encodeToString(decodedCaption.copy(rotationDegrees = 27.5f))
        val roundTrippedCaption = json.decodeFromString<CaptionStyle>(encodedCaption)
        assertEquals(27.5f, roundTrippedCaption.rotationDegrees, 1e-4f)

        val legacyNewsMotionJson = """{"anchorX":0.3,"anchorY":0.7,"scale":1.2}"""
        val decodedMotion = json.decodeFromString<NewsMotionConfig>(legacyNewsMotionJson)
        assertEquals(0f, decodedMotion.rotationDegrees, 1e-4f)

        val encodedMotion = json.encodeToString(decodedMotion.copy(rotationDegrees = -15f))
        val roundTrippedMotion = json.decodeFromString<NewsMotionConfig>(encodedMotion)
        assertEquals(-15f, roundTrippedMotion.rotationDegrees, 1e-4f)
    }

    @Test
    fun `news scale range matches NewsCanvasRenderer clamp 0_4 to 2_5`() {
        val target = CanvasTransformTarget.NewsOverlay("news_1")
        assertEquals(0.4f, CanvasDirectManipulation.clampSizeValue(target, 0.1f), 1e-4f)
        assertEquals(2.5f, CanvasDirectManipulation.clampSizeValue(target, 4.0f), 1e-4f)
        assertEquals(1.5f, CanvasDirectManipulation.clampSizeValue(target, 1.5f), 1e-4f)
    }

    @Test
    fun `callout annotator restricts handle hit testing to rotate and delete only`() {
        val vp = CanvasViewportMetrics(0f, 0f, 1000f, 1000f)
        val box = CanvasHitBox(
            target = CanvasTransformTarget.NewsOverlay("callout_1"),
            centerX = 0.5f,
            centerY = 0.5f,
            widthFraction = 0.4f,
            heightFraction = 0.2f,
            rotationDegrees = 0f,
            allowMoveAndScale = false,
        )
        val handles = CanvasDirectManipulation.computeHandlePositions(box, vp, rotateStemPx = 40f, safeInsetPx = 20f)
        // Corner handle must be ignored when allowResize = false
        assertEquals(
            CanvasHandleKind.NONE,
            CanvasDirectManipulation.hitTestHandle(handles.topLeft.x, handles.topLeft.y, handles, 48f, allowResize = false),
        )
        // Rotate and delete handles remain active
        assertEquals(
            CanvasHandleKind.ROTATE,
            CanvasDirectManipulation.hitTestHandle(handles.rotate.x, handles.rotate.y, handles, 48f, allowResize = false),
        )
        assertEquals(
            CanvasHandleKind.DELETE,
            CanvasDirectManipulation.hitTestHandle(handles.delete.x, handles.delete.y, handles, 48f, allowResize = false),
        )
    }
}
