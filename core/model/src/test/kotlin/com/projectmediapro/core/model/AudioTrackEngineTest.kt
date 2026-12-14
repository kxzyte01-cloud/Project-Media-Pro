package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTrackEngineTest {
    private fun emptyProject(): Project = Project(id = "p", title = "Test")
    private fun audioClip(id: String, start: Long, duration: Long): Clip = Clip(id = id, mediaUri = "audio.mp3", startTimeMs = start, durationMs = duration, trimStartMs = 0L, trimEndMs = duration, sourceDurationMs = duration)

    @Test fun positionedAudioKeepsGapsAndIsNeverRepackedToZero() {
        val project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("a1", 30_000L, 5_000L), "track-a")
        val withSecond = AudioTrackEngine.addPositionedClip(project, audioClip("a2", 15_000L, 4_000L), "track-a")
        val clips = withSecond.audioClips()
        assertEquals(2, clips.size)
        assertEquals(15_000L, clips[0].startTimeMs)
        assertEquals(30_000L, clips[1].startTimeMs)
    }
    @Test fun multipleLanesCreateSeparateTracks() {
        var project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("music", 0L, 5_000L), "t-music", AudioLane.MUSIC)
        project = AudioTrackEngine.addPositionedClip(project, audioClip("vo", 10_000L, 3_000L), "t-vo", AudioLane.VOICEOVER)
        project = AudioTrackEngine.addPositionedClip(project, audioClip("sfx", 10_500L, 500L), "t-sfx", AudioLane.SFX)
        val audioTracks = project.tracksOf(TrackType.AUDIO)
        assertEquals(3, audioTracks.size)
        assertEquals(3, project.audioClips().size)
        assertTrue(audioTracks.map { it.audioLane }.containsAll(listOf(AudioLane.MUSIC, AudioLane.VOICEOVER, AudioLane.SFX)))
    }
    @Test fun splitPlacesRightHalfAtSplitPosition() {
        var project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("a1", 0L, 10_000L), "track-a")
        project = AudioTrackEngine.splitAt(project, "a1", 4_000L, "a1b")
        val clips = project.audioClips()
        assertEquals(2, clips.size)
        assertEquals(0L, clips[0].startTimeMs)
        assertEquals(4_000L, clips[1].startTimeMs)
        assertEquals(6_000L, clips[1].durationMs)
        assertEquals(4_000L, clips[1].trimStartMs)
    }
    @Test fun splitRejectsTooSmallHalves() {
        val project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("a1", 0L, 10_000L), "track-a")
        assertNotEquals(2, AudioTrackEngine.splitAt(project, "a1", 50L, "a1b").audioClips().size)
    }
    @Test fun moveClipChangesStartTimeOnly() {
        var project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("a1", 0L, 5_000L), "track-a")
        project = AudioTrackEngine.moveClip(project, "a1", 45_000L)
        assertEquals(45_000L, project.audioClips().single().startTimeMs)
        assertEquals(5_000L, project.audioClips().single().durationMs)
    }
    @Test fun extractFromVideoClipPlacesAudioAtExactTimelineStart() {
        var project = VideoTrackEngine.appendClip(emptyProject(), Clip(id = "v1", mediaUri = "v.mp4", startTimeMs = 0L, durationMs = 20_000L, trimStartMs = 0L, trimEndMs = 20_000L, sourceDurationMs = 20_000L, isVideo = true), "t-v")
        project = VideoTrackEngine.splitAtPlayhead(project, 8_000L, "v2", targetClipId = "v1")
        val secondClip = project.videoClips()[1]
        val extracted = AudioTrackEngine.extractFromVideoClip(project, secondClip.id, "a-ext", "a.wav", 12_000L, "t-ax")
        assertEquals(secondClip.startTimeMs, extracted.audioClips().single().startTimeMs)
        assertEquals(0f, extracted.videoClips()[1].volume, 0.001f)
    }
    @Test fun applyMixToAllCoversEveryAudioLane() {
        var project = AudioTrackEngine.addPositionedClip(emptyProject(), audioClip("m", 0L, 5_000L), "t1", AudioLane.MUSIC)
        project = AudioTrackEngine.addPositionedClip(project, audioClip("v", 2_000L, 5_000L), "t2", AudioLane.VOICEOVER)
        project = AudioTrackEngine.applyMixToAll(project, volume = 1.0f, audioBoost = 2.0f)
        for (clip in project.audioClips()) {
            assertEquals(1.0f, clip.volume, 0.0001f)
            assertEquals(2.0f, clip.audioBoost, 0.0001f)
        }
    }

    @Test fun extractFromVideoClipPreservesSpeedRampAndScaledDuration() {
        val rampedVideo = Clip(
            id = "v-ramp",
            mediaUri = "v.mp4",
            startTimeMs = 0L,
            durationMs = SpeedRampEvaluator.scaledDurationMs(10_000L, 1.0f, SpeedRampPreset.MONTAGE),
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            sourceDurationMs = 10_000L,
            speedRamp = SpeedRampPreset.MONTAGE,
            isVideo = true,
        )
        val project = VideoTrackEngine.appendClip(emptyProject(), rampedVideo, "t-v")
        val extracted = AudioTrackEngine.extractFromVideoClip(project, "v-ramp", "a-ramp", "a.m4a", 10_000L, "t-ax")
        val audio = extracted.audioClips().single()
        assertEquals(SpeedRampPreset.MONTAGE, audio.speedRamp)
        assertEquals(rampedVideo.durationMs, audio.durationMs)
    }
}
