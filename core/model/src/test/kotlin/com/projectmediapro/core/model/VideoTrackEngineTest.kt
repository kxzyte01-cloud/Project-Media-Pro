package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTrackEngineTest {
    private fun projectWithTwoClips(): Project {
        var project = Project(id = "p", title = "T")
        project = VideoTrackEngine.appendClip(project, Clip(id = "v1", mediaUri = "a.mp4", startTimeMs = 0L, durationMs = 10_000L, trimStartMs = 0L, trimEndMs = 10_000L, sourceDurationMs = 10_000L, isVideo = true), "t-v")
        return VideoTrackEngine.appendClip(project, Clip(id = "v2", mediaUri = "b.mp4", startTimeMs = 0L, durationMs = 6_000L, trimStartMs = 0L, trimEndMs = 6_000L, sourceDurationMs = 6_000L, isVideo = true), "t-v")
    }
    @Test fun videoLaneIsRepackedBackToBack() {
        val project = projectWithTwoClips()
        assertEquals(0L, project.videoClips()[0].startTimeMs)
        assertEquals(10_000L, project.videoClips()[1].startTimeMs)
        assertEquals(16_000L, project.durationMs)
    }
    @Test fun splitAtPlayheadCreatesTwoTrimmedHalves() {
        val split = VideoTrackEngine.splitAtPlayhead(projectWithTwoClips(), 13_000L, "v2b", targetClipId = "v2")
        assertEquals(3, split.videoClips().size)
        assertEquals(0L, split.videoClips()[1].trimStartMs)
        assertEquals(3_000L, split.videoClips()[1].trimEndMs)
        assertEquals(3_000L, split.videoClips()[2].trimStartMs)
        assertEquals(6_000L, split.videoClips()[2].trimEndMs)
    }
    @Test fun trimLeftAndRightToPlayhead() {
        val project = projectWithTwoClips()
        assertEquals(4_000L, VideoTrackEngine.trimLeftToPlayhead(project, 4_000L, targetClipId = "v1").videoClips()[0].trimStartMs)
        val trimmedRight = VideoTrackEngine.trimRightToPlayhead(project, 4_000L, targetClipId = "v1")
        assertEquals(4_000L, trimmedRight.videoClips()[0].trimEndMs)
        assertEquals(4_000L, trimmedRight.videoClips()[0].durationMs)
    }
    @Test fun splitRespectsMinimumClipDuration() {
        assertEquals(2, VideoTrackEngine.splitAtPlayhead(projectWithTwoClips(), 200L, "nope", targetClipId = "v1").videoClips().size)
    }
    @Test fun freezeFrameInsertsStillImageAfterSource() {
        val frozen = VideoTrackEngine.insertFreezeFrame(projectWithTwoClips(), "v1", "freeze1", "frame.jpg", 3_000L)
        assertEquals(3, frozen.videoClips().size)
        assertEquals(true, frozen.videoClips()[1].isStillImage)
        assertEquals(3_000L, frozen.videoClips()[1].durationMs)
    }
    @Test fun copyFromAndTillPlayheadSlices() {
        val project = projectWithTwoClips()
        val from = VideoTrackEngine.copyClipFromPlayhead(project, "v1", 4_000L, "v1copy")
        assertEquals(4_000L, from.videoClips()[1].trimStartMs)
        assertEquals(10_000L, from.videoClips()[1].trimEndMs)
        val till = VideoTrackEngine.copyClipTillPlayhead(project, "v1", 4_000L, "v1copy")
        assertEquals(0L, till.videoClips()[1].trimStartMs)
        assertEquals(4_000L, till.videoClips()[1].trimEndMs)
    }
    @Test fun applyVisualEffectsToAllSanitizesPerClip() {
        val applied = VideoTrackEngine.applyVisualEffectsToAll(projectWithTwoClips(), ClipVisualEffects(filter = VideoFilterPreset.CINEMA, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 9_000L))
        for (clip in applied.videoClips()) {
            val fx = requireNotNull(clip.visualEffects)
            assertEquals(VideoFilterPreset.CINEMA, fx.filter)
            assertEquals(3_000L, fx.fadeInMs)
        }
    }
    @Test fun removeClipRepositionsRemainingClips() {
        val removed = VideoTrackEngine.removeClip(projectWithTwoClips(), "v1")
        assertEquals(1, removed.videoClips().size)
        assertEquals(0L, removed.videoClips()[0].startTimeMs)
    }
    @Test fun cubicBezierKeyframeEasingAcceleratesEarly() {
        val frame = OverlayKeyframe(
            timeFraction = 1f,
            easing = KeyframeEasing.CUBIC_BEZIER,
            bezierX1 = 0.16f,
            bezierY1 = 1f,
            bezierX2 = 0.3f,
            bezierY2 = 1f,
        )
        assertTrue(KeyframeInterpolator.applyEasing(0.25f, frame) > 0.6f)
    }
    @Test fun splitClipZerosInnerAudioFadesAndClampsOuterFades() {
        var project = Project(id = "p-fade", title = "Fades")
        project = VideoTrackEngine.appendClip(
            project,
            Clip(
                id = "v1",
                mediaUri = "a.mp4",
                startTimeMs = 0L,
                durationMs = 10_000L,
                trimStartMs = 0L,
                trimEndMs = 10_000L,
                sourceDurationMs = 10_000L,
                audioFadeInMs = 3_000L,
                audioFadeOutMs = 3_000L,
                isVideo = true,
            ),
            "t-v",
        )
        val split = VideoTrackEngine.splitClip(project, "v1", offsetMs = 1_000L, newClipId = "v1b")
        val first = split.videoClips()[0]
        val second = split.videoClips()[1]
        assertEquals(500L, first.audioFadeInMs)
        assertEquals(0L, first.audioFadeOutMs)
        assertEquals(0L, second.audioFadeInMs)
        assertEquals(3_000L, second.audioFadeOutMs)
    }

    @Test fun copyPlayheadSliceRejectsOutOfBoundsAndTooShortSlices() {
        val project = projectWithTwoClips()
        assertEquals(project, VideoTrackEngine.copyClipFromPlayhead(project, "v1", 0L, "v1copy"))
        assertEquals(project, VideoTrackEngine.copyClipFromPlayhead(project, "v1", 10_000L, "v1copy"))
        assertEquals(project, VideoTrackEngine.copyClipFromPlayhead(project, "v1", -500L, "v1copy"))
        assertEquals(project, VideoTrackEngine.copyClipTillPlayhead(project, "v1", 100L, "v1copy"))
        assertEquals(project, VideoTrackEngine.copyClipFromPlayhead(project, "v1", 9_900L, "v1copy"))
    }
}
