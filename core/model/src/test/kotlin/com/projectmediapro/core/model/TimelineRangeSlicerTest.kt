package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineRangeSlicerTest {

    @Test
    fun sanitizeRanges_clampsAndFiltersTooShortRanges() {
        val raw = listOf(
            ExportTimelineRange("r1", "  Intro  ", -500L, 2_000L),
            ExportTimelineRange("r2", "TooShort", 2_000L, 2_100L),
            ExportTimelineRange("r3", "", 8_000L, 12_000L),
            ExportTimelineRange("r4", "Inverted", 5_000L, 4_000L),
        )
        val clean = TimelineRangeSlicer.sanitizeRanges(raw, totalDurationMs = 10_000L)
        assertEquals(2, clean.size)
        assertEquals(0L, clean[0].startMs)
        assertEquals(2_000L, clean[0].endMs)
        assertEquals("Intro", clean[0].label)
        assertEquals("Clip", clean[1].label)
        assertEquals(8_000L, clean[1].startMs)
        assertEquals(10_000L, clean[1].endMs)
    }

    @Test
    fun sliceProject_trimsSequentialVideoAndPositionedTracksAndBeatsAndNews() {
        val video1 = Clip(
            id = "v1",
            mediaUri = "p/v1.mp4",
            startTimeMs = 0L,
            durationMs = 4_000L,
            trimStartMs = 0L,
            trimEndMs = 4_000L,
            visualEffects = ClipVisualEffects(
                transitionIn = ClipTransition.FADE_BLACK,
                fadeInMs = 500L,
                transitionOut = ClipTransition.LUMA_BURN,
                fadeOutMs = 500L,
            ),
        )
        val video2 = Clip(
            id = "v2",
            mediaUri = "p/v2.mp4",
            startTimeMs = 4_000L,
            durationMs = 4_000L,
            trimStartMs = 1_000L,
            trimEndMs = 5_000L,
        )
        val music = Clip(
            id = "a1",
            mediaUri = "p/a1.m4a",
            startTimeMs = 1_000L,
            durationMs = 5_000L,
            trimStartMs = 0L,
            trimEndMs = 5_000L,
        )
        val text = Clip(
            id = "t1",
            mediaUri = "",
            startTimeMs = 2_500L,
            durationMs = 3_000L,
            textContent = "Highlight",
            isStillImage = true,
        )
        val newsInside = NewsOverlayItem(
            id = "n1",
            templateId = NewsTemplateId.BREAKING_DESK_16_9,
            headline = "Breaking",
            startTimeMs = 3_000L,
            durationMs = 4_000L,
        )
        val project = Project(
            id = "p1",
            title = "Stream",
            durationMs = 8_000L,
            tracks = listOf(
                Track("tv", TrackType.VIDEO, listOf(video1, video2)),
                Track("ta", TrackType.AUDIO, listOf(music)),
                Track("tt", TrackType.TEXT, listOf(text)),
            ),
            beatMarkers = listOf(
                BeatMarker("b1", 1_500L),
                BeatMarker("b2", 3_500L),
                BeatMarker("b3", 7_000L),
            ),
            newsOverlays = listOf(newsInside),
        )

        val sliced = TimelineRangeSlicer.sliceProject(project, startMs = 2_000L, endMs = 6_000L)
        assertEquals(4_000L, sliced.durationMs)

        val slicedVideos = sliced.videoClips()
        assertEquals(2, slicedVideos.size)
        // v1: [0..4000) clipped to [2000..4000) -> trim 2000..4000, transitionIn cleared, transitionOut kept
        assertEquals(2_000L, slicedVideos[0].trimStartMs)
        assertEquals(4_000L, slicedVideos[0].trimEndMs)
        assertEquals(ClipTransition.NONE, slicedVideos[0].visualEffects?.transitionIn)
        assertEquals(ClipTransition.LUMA_BURN, slicedVideos[0].visualEffects?.transitionOut)
        // v2: [4000..8000) clipped to [4000..6000) -> trim 1000..3000
        assertEquals(1_000L, slicedVideos[1].trimStartMs)
        assertEquals(3_000L, slicedVideos[1].trimEndMs)

        val slicedAudio = sliced.audioClips().single()
        assertEquals(0L, slicedAudio.startTimeMs)
        assertEquals(1_000L, slicedAudio.trimStartMs)
        assertEquals(5_000L, slicedAudio.trimEndMs)

        val slicedText = sliced.textClips().single()
        assertEquals(500L, slicedText.startTimeMs)
        assertEquals(3_000L, slicedText.durationMs)

        assertEquals(listOf(1_500L), sliced.beatMarkers.map { it.timeMs })
        val slicedNews = sliced.newsOverlays.single()
        assertEquals(1_000L, slicedNews.startTimeMs)
        assertEquals(3_000L, slicedNews.durationMs)
    }
}
