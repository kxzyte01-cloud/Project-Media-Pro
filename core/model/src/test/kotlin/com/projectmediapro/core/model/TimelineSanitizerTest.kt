package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineSanitizerTest {
    @Test fun speedClampsToNewRange() {
        assertEquals(0.1f, TimelineSanitizer.sanitizeSpeed(0.01f), 0.0001f)
        assertEquals(8.0f, TimelineSanitizer.sanitizeSpeed(12f), 0.0001f)
        assertEquals(1.0f, TimelineSanitizer.sanitizeSpeed(Float.NaN), 0.0001f)
        assertEquals(1.0f, TimelineSanitizer.sanitizeSpeed(-2f), 0.0001f)
    }
    @Test fun boostClampsToFourTimes() {
        assertEquals(4.0f, TimelineSanitizer.sanitizeAudioBoost(9f), 0.0001f)
        assertEquals(1.0f, TimelineSanitizer.sanitizeAudioBoost(0.2f), 0.0001f)
        assertEquals(1.0f, TimelineSanitizer.sanitizeAudioBoost(Float.NaN), 0.0001f)
    }
    @Test fun rotationNormalizesToQuarterTurns() {
        assertEquals(90, TimelineSanitizer.normalizeRotationDegrees(80))
        assertEquals(270, TimelineSanitizer.normalizeRotationDegrees(-91))
        assertEquals(0, TimelineSanitizer.normalizeRotationDegrees(360))
    }
    @Test fun repositionSequentialPacksClipsBackToBackWhileAudioPreservesGaps() {
        val clips = listOf(
            Clip(id = "a", mediaUri = "m", startTimeMs = 4_000L, durationMs = 2_000L),
            Clip(id = "b", mediaUri = "m", startTimeMs = 9_000L, durationMs = 1_000L),
        )
        val repacked = TimelineSanitizer.repositionSequential(clips)
        assertEquals(0L, repacked[0].startTimeMs)
        assertEquals(2_000L, repacked[1].startTimeMs)

        var audioProject = Project(id = "p-audio-gap", title = "Audio Gap")
        audioProject = AudioTrackEngine.addPositionedClip(audioProject, clips[0], "t-audio")
        audioProject = AudioTrackEngine.addPositionedClip(audioProject, clips[1], "t-audio")
        val audioClips = audioProject.audioClips()
        assertEquals(4_000L, audioClips[0].startTimeMs)
        assertEquals(9_000L, audioClips[1].startTimeMs)
    }
    @Test fun audioFadeClampedToHalfClipDuration() {
        assertEquals(2_500L, TimelineSanitizer.sanitizeAudioFadeMs(9_000L, 5_000L))
        assertEquals(0L, TimelineSanitizer.sanitizeAudioFadeMs(-10L, 5_000L))
    }
}
