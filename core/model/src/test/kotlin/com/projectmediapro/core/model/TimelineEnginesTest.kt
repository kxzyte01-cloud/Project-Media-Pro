package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineEnginesTest {

    private fun emptyProject(): Project = Project(
        id = "p1",
        title = "Studio Test",
        tracks = listOf(Track(id = "tv", type = TrackType.VIDEO)),
    )

    @Test
    fun positionedAudio_preservesStartTimesAcrossMultipleLanes() {
        var project = emptyProject()
        project = AudioTrackEngine.addMusicClip(project, "m1", "p1/m1.mp3", 10_000L, "ta1", startTimeMs = 2_000L)
        project = AudioTrackEngine.addPositionedClip(
            project = project,
            clip = Clip(id = "vo1", mediaUri = "p1/vo1.m4a", startTimeMs = 15_000L, durationMs = 4_000L, trimEndMs = 4_000L, sourceDurationMs = 4_000L),
            newTrackId = "ta2",
            lane = AudioLane.VOICEOVER,
        )
        assertEquals(2, project.tracksOf(TrackType.AUDIO).size)
        assertEquals(19_000L, project.durationMs)
        assertEquals(2_000L, project.audioClips()[0].startTimeMs)
        assertEquals(15_000L, project.audioClips()[1].startTimeMs)
    }

    @Test
    fun videoSplitAndTrimAtPlayhead_maintainsSequentialPacking() {
        var project = emptyProject()
        val clip = Clip(id = "v1", mediaUri = "p1/v1.mp4", startTimeMs = 0L, durationMs = 10_000L, trimStartMs = 0L, trimEndMs = 10_000L, sourceDurationMs = 10_000L)
        project = VideoTrackEngine.appendClip(project, clip, "tv")
        project = VideoTrackEngine.splitAtPlayhead(project, 4_000L, "v2")
        assertEquals(2, project.videoClips().size)
        assertEquals(0L, project.videoClips()[0].startTimeMs)
        assertEquals(4_000L, project.videoClips()[0].durationMs)
        assertEquals(4_000L, project.videoClips()[1].startTimeMs)
        assertEquals(6_000L, project.videoClips()[1].durationMs)
    }

    @Test
    fun beatSyncSnapCuts_alignsCutWithinMagneticWindow() {
        var project = emptyProject()
        val clip = Clip(id = "v1", mediaUri = "p1/v1.mp4", startTimeMs = 0L, durationMs = 5_000L, trimStartMs = 0L, trimEndMs = 5_000L, sourceDurationMs = 8_000L)
        project = VideoTrackEngine.appendClip(project, clip, "tv")
        project = BeatSyncEngine.addMarker(project, BeatMarker(id = "b1", timeMs = 4_900L, effect = BeatEffectKind.ZOOM_PUNCH))
        val snapped = BeatSyncEngine.snapCutsToBeats(project, magneticWindowMs = 180L)
        assertEquals(4_900L, snapped.videoClips().single().durationMs)
    }

    @Test
    fun lyricMetaphorAnalyzer_detectsGravityAndRainOffline() {
        val gravity = LyricMetaphorAnalyzer.analyzeLine("the floor is collapsing down")
        assertEquals(LyricMotif.GRAVITY_FALL, gravity.motif)
        assertTrue(gravity.confidence > 0f)
        val rain = LyricMetaphorAnalyzer.analyzeLine("tears in the midnight rain")
        assertEquals(LyricMotif.WATER_RAIN, rain.motif)
    }

    @Test
    fun projectSerializer_roundTripsRainGlassAndExportCodec() {
        val clip = Clip(
            id = "v1",
            mediaUri = "p1/v1.mp4",
            startTimeMs = 0L,
            durationMs = 5_000L,
            visualEffects = ClipVisualEffects(
                filter = VideoFilterPreset.MOODY,
                rainGlass = RainGlassConfig.forPreset(RainGlassPreset.MIDNIGHT_RAIN),
                motionBlur = MotionBlurConfig(intensity = 0.4f),
            ),
        )
        val project = Project(
            id = "p1",
            title = "Rain Test",
            tracks = listOf(Track("tv", TrackType.VIDEO, listOf(clip))),
            canvasBackground = CanvasBackground.BLURRED_FILL,
            exportCodec = ExportCodec.HEVC,
        )
        val restored = ProjectSerializer.deserialize(ProjectSerializer.serialize(project))
        assertEquals(ExportCodec.HEVC, restored.exportCodec)
        assertEquals(CanvasBackground.BLURRED_FILL, restored.canvasBackground)
        assertNotNull(restored.videoClips().single().visualEffects?.rainGlass)
        assertTrue(restored.videoClips().single().visualEffects?.hasRainGlass == true)
    }

    @Test
    fun starterTemplates_haveCleanStudioNames() {
        val names = StarterTemplates.all().map { it.name.lowercase() }
        assertEquals(10, names.size)
        assertFalse(names.any { "pov" in it || "bike" in it })
    }
}
