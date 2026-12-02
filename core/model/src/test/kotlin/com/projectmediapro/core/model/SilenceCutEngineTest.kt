package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceCutEngineTest {
    @Test fun detectorFindsPaddedSilenceSpan() {
        val sampleRate = 16_000
        val samples = ShortArray(sampleRate * 6)
        for (i in 0 until sampleRate) samples[i] = 8_000
        for (i in (sampleRate * 3) until (sampleRate * 4)) samples[i] = 8_000
        val silences = SilenceDetector.detectSilences(samples, sampleRate)
        assertEquals(1, silences.size)
        assertTrue(silences[0].startMs >= 1_000L + SilenceDetectionConfig.DEFAULT_PADDING_MS - 50L)
        assertTrue(silences[0].endMs <= 3_000L - SilenceDetectionConfig.DEFAULT_PADDING_MS + 50L)
    }
    @Test fun speechIntervalsSubtractSelectedSilences() {
        val intervals = SilenceDetector.computeSpeechIntervals(10_000L, listOf(SilenceSegment("s", 3_000L, 6_000L, selected = true)))
        assertEquals(2, intervals.size)
        assertEquals(0L..3_000L, intervals[0])
        assertEquals(6_000L..10_000L, intervals[1])
    }
    @Test fun removeSilencesSplitsClipIntoSpeechSegments() {
        var project = VideoTrackEngine.appendClip(Project(id = "p", title = "T"), Clip(id = "v1", mediaUri = "a.mp4", startTimeMs = 0L, durationMs = 10_000L, trimStartMs = 0L, trimEndMs = 10_000L, sourceDurationMs = 10_000L, isVideo = true), "t-v")
        var counter = 0
        val clips = SilenceCutEngine.removeSilencesFromVideoClip(project, "v1", listOf(SilenceSegment("s", 3_000L, 6_000L, selected = true))) { "seg-${counter++}" }.videoClips()
        assertEquals(2, clips.size)
        assertEquals(3_000L, clips[0].trimEndMs)
        assertEquals(6_000L, clips[1].trimStartMs)
    }
    @Test fun remapPackedTimeRestoresOriginalOffsets() {
        val mappings = listOf(SpeechChunkMapping(0L, 3_000L, 0L), SpeechChunkMapping(3_000L, 7_000L, 6_000L))
        assertEquals(1_500L, SilenceDetector.remapPackedTimeMs(1_500L, mappings))
        assertEquals(7_500L, SilenceDetector.remapPackedTimeMs(4_500L, mappings))
    }
}
