package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipInAnimation
import com.projectmediapro.core.model.ClipLoopAnimation
import com.projectmediapro.core.model.ClipOutAnimation
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.NewsPackagePreset
import com.projectmediapro.core.model.VideoFilterPreset
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorUiPolishTest {

    @Test
    fun dockedVsModalDialogMappingMatchesValueChangingPolicy() {
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.ClipEffects("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.ClipAnimation("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.Speed("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.ClipMask("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.ChromaKey("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.OverlayPosition("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.TextPosition("c1"), hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.NewsStudio, hasCaptions = false))
        assertTrue(EditorDialogPresentation.isDocked(EditorDialog.Captions, hasCaptions = true))

        assertFalse(EditorDialogPresentation.isDocked(EditorDialog.Captions, hasCaptions = false))
        assertFalse(EditorDialogPresentation.isDocked(EditorDialog.ExportQuality, hasCaptions = true))
        assertFalse(EditorDialogPresentation.isDocked(EditorDialog.Voiceover, hasCaptions = true))
        assertFalse(EditorDialogPresentation.isDocked(null, hasCaptions = true))
    }

    @Test
    fun clipEffectsTabsCoverAllFourCategoriesInOrder() {
        assertEquals(
            listOf("Filters", "Adjust", "Effects", "Transitions"),
            ClipEffectsTab.entries.map { it.label },
        )
    }

    @Test
    fun precisionSliderMathDistinguishesZeroAndClampsNumericEntry() {
        assertTrue(PrecisionSliderMath.isAtDefault(0f, 0f))
        assertTrue(PrecisionSliderMath.isAtDefault(0.0005f, 0f))
        assertFalse(PrecisionSliderMath.isAtDefault(0.25f, 0f))

        assertEquals(0.25f, requireNotNull(PrecisionSliderMath.parseAndClamp("50%", -0.5f..0.5f, 200f)), 0.0001f)
        assertEquals(0.5f, requireNotNull(PrecisionSliderMath.parseAndClamp("999", -0.5f..0.5f, 200f)), 0.0001f)
        assertEquals(-0.5f, requireNotNull(PrecisionSliderMath.parseAndClamp("-999", -0.5f..0.5f, 200f)), 0.0001f)
        assertNull(PrecisionSliderMath.parseAndClamp("abc", 0f..1f, 100f))
    }

    @Test
    fun clipEffectsEventRetainsTabValuesAndSupportsLivePreviewFlag() {
        val fx = ClipVisualEffects(
            filter = VideoFilterPreset.CINEMA,
            brightness = 0.2f,
            contrast = -0.1f,
            filmGrain = 0.35f,
            transitionIn = ClipTransition.FADE_BLACK,
            fadeInMs = 500L,
        ).sanitized()
        val liveEvent = EditorEvent.ApplyClipEffects(fx, keepDialogOpen = true)
        val commitEvent = EditorEvent.ApplyClipEffects(fx)

        assertTrue(liveEvent.keepDialogOpen)
        assertFalse(commitEvent.keepDialogOpen)
        assertEquals(VideoFilterPreset.CINEMA, liveEvent.effects.filter)
        assertEquals(0.2f, liveEvent.effects.brightness, 0.0001f)
        assertEquals(ClipTransition.FADE_BLACK, liveEvent.effects.transitionIn)
    }

    @Test
    fun thumbnailCatalogProducesUniqueCacheKeysAcrossAllFiveCategories() {
        val filterSpecs = VideoFilterPreset.entries.map { EditorThumbnailCatalog.forFilter(it) }
        val transSpecs = ClipTransition.entries.map { EditorThumbnailCatalog.forTransition(it, it.name) }
        val animSpecs = ClipInAnimation.entries.map { EditorThumbnailCatalog.forInAnimation(it, it.name) } +
            ClipOutAnimation.entries.map { EditorThumbnailCatalog.forOutAnimation(it, it.name) } +
            ClipLoopAnimation.entries.map { EditorThumbnailCatalog.forLoopAnimation(it, it.name) }
        val captionSpecs = CaptionTemplateId.entries.map { EditorThumbnailCatalog.forCaptionTemplate(it, it.name) }
        val newsSpecs = NewsPackagePreset.entries.map { EditorThumbnailCatalog.forNewsPackage(it) }

        val allSpecs = filterSpecs + transSpecs + animSpecs + captionSpecs + newsSpecs
        val keys = allSpecs.map { it.cacheKey }

        assertEquals(keys.size, keys.toSet().size)
        assertTrue(allSpecs.all { it.title.isNotBlank() })
        assertTrue(filterSpecs.all { it.kind == ThumbnailKind.FILTER_LUT })
        assertTrue(transSpecs.all { it.kind == ThumbnailKind.TRANSITION })
        assertTrue(animSpecs.all { it.kind == ThumbnailKind.ANIMATION })
        assertTrue(captionSpecs.all { it.kind == ThumbnailKind.CAPTION_STYLE })
        assertTrue(newsSpecs.all { it.kind == ThumbnailKind.NEWS_PACKAGE })
    }

    @Test
    fun contextualToolbarPolicyPreservesRun1ActionsAndMoreToggle() {
        val videoIds = EditorToolbarPolicy.primaryActionIds(ToolbarSelectionKind.VIDEO)
        assertTrue(videoIds.containsAll(listOf("split", "speed", "animate", "mask", "effects", "more", "delete")))
        assertTrue(EditorToolbarPolicy.hasMoreMenu(ToolbarSelectionKind.VIDEO))

        val textIds = EditorToolbarPolicy.primaryActionIds(ToolbarSelectionKind.TEXT)
        assertTrue(textIds.containsAll(listOf("clear_sel", "edit_text", "txt_pos", "animate", "txt_dup", "txt_reset", "more", "delete")))

        val overlayIds = EditorToolbarPolicy.primaryActionIds(ToolbarSelectionKind.OVERLAY)
        assertTrue(overlayIds.containsAll(listOf("clear_sel", "ov_pos", "animate", "mask", "ov_dup", "ov_reset", "more", "delete")))

        assertEquals(
            listOf("clear_sel", "edit_captions", "reset_xform", "delete_captions"),
            EditorToolbarPolicy.primaryActionIds(ToolbarSelectionKind.CAPTIONS),
        )
        assertEquals(
            listOf("clear_sel", "edit_news", "reset_xform", "delete_news"),
            EditorToolbarPolicy.primaryActionIds(ToolbarSelectionKind.NEWS),
        )
    }

    @Test
    fun beatSyncActionGuardExplainsDisabledReasons() {
        assertNotNull(BeatSyncActionGuard.disabledReason(beatCount = 4, hasVideo = true, isBusy = true))
        assertNotNull(BeatSyncActionGuard.disabledReason(beatCount = 4, hasVideo = false, isBusy = false))
        assertNotNull(BeatSyncActionGuard.disabledReason(beatCount = 0, hasVideo = true, isBusy = false))
        assertNull(BeatSyncActionGuard.disabledReason(beatCount = 3, hasVideo = true, isBusy = false))
    }

    @Test
    fun rotationSliderMathRoundTripsOverlayTextAndCaptionRotationFields() {
        val normalizedPos = RotationSliderMath.normalizeOverlayTextDegrees(45.4f)
        val normalizedNeg = RotationSliderMath.normalizeOverlayTextDegrees(-30f)
        val normalizedWrap = RotationSliderMath.normalizeOverlayTextDegrees(360f)
        assertEquals(45, normalizedPos)
        assertEquals(330, normalizedNeg)
        assertEquals(0, normalizedWrap)

        val clip = Clip(id = "txt1", mediaUri = "", startTimeMs = 0L, durationMs = 3_000L, rotationDegrees = normalizedPos)
        assertEquals(45, clip.rotationDegrees)

        val capDeg = RotationSliderMath.normalizeCaptionDegrees(-27.5f)
        val capClamped = RotationSliderMath.normalizeCaptionDegrees(240f)
        assertEquals(-27.5f, capDeg, 0.001f)
        assertEquals(180f, capClamped, 0.001f)
        val style = CaptionStyle(rotationDegrees = capDeg)
        assertEquals(-27.5f, style.rotationDegrees, 0.001f)
    }

    @Test
    fun timelineEdgeTrimMathClampsVideoAndTimedClipEdgesSafely() {
        val videoClip = Clip(
            id = "v1",
            mediaUri = "file://v1.mp4",
            startTimeMs = 0L,
            durationMs = 5_000L,
            sourceDurationMs = 10_000L,
            trimStartMs = 1_000L,
            trimEndMs = 6_000L,
            playbackSpeed = 1f,
        )
        val (leftStart, leftEnd) = TimelineEdgeTrimMath.computeVideoTrim(videoClip, TimelineTrimEdge.LEFT, 1_500L)
        assertEquals(2_500L, leftStart)
        assertEquals(6_000L, leftEnd)

        val (rightStart, rightEnd) = TimelineEdgeTrimMath.computeVideoTrim(videoClip, TimelineTrimEdge.RIGHT, 8_000L)
        assertEquals(1_000L, rightStart)
        assertEquals(10_000L, rightEnd)

        val (timedLeftStart, timedLeftDur) = TimelineEdgeTrimMath.computeTimedTrim(
            startTimeMs = 2_000L,
            durationMs = 3_000L,
            maxEndMs = 10_000L,
            edge = TimelineTrimEdge.LEFT,
            deltaTimelineMs = 500L,
        )
        assertEquals(2_500L, timedLeftStart)
        assertEquals(2_500L, timedLeftDur)

        val (timedRightStart, timedRightDur) = TimelineEdgeTrimMath.computeTimedTrim(
            startTimeMs = 2_000L,
            durationMs = 3_000L,
            maxEndMs = 6_000L,
            edge = TimelineTrimEdge.RIGHT,
            deltaTimelineMs = 5_000L,
        )
        assertEquals(2_000L, timedRightStart)
        assertEquals(4_000L, timedRightDur)
    }
}
