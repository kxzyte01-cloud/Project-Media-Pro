package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceCutEngineTest {
    @Test fun detectorFindsPaddedSilenceSpan() {
        val sampleRate = 16_000
        val samples = ShortArray(sampleRate * 4)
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

    @Test fun protectSpeechIntervals_carvesOutProtectedCaptionWithSpeechGuard() {
        val silences = listOf(SilenceSegment("s1", 2_000L, 6_000L, selected = true))
        val protected = listOf(3_500L..4_200L)
        val guarded = SilenceDetector.protectSpeechIntervals(silences, protected, speechGuardMs = 80L)
        assertEquals(2, guarded.size)
        assertEquals(2_000L, guarded[0].startMs)
        assertEquals(3_420L, guarded[0].endMs)
        assertEquals(4_280L, guarded[1].startMs)
        assertEquals(6_000L, guarded[1].endMs)
    }

    @Test fun removeSilencesFromVideoClip_respectsProtectedSpeechRanges() {
        val project = VideoTrackEngine.appendClip(
            Project(id = "p", title = "T"),
            Clip(
                id = "v1",
                mediaUri = "a.mp4",
                startTimeMs = 0L,
                durationMs = 10_000L,
                trimStartMs = 0L,
                trimEndMs = 10_000L,
                sourceDurationMs = 10_000L,
                isVideo = true,
            ),
            "t-v",
        )
        var counter = 0
        val unchanged = SilenceCutEngine.removeSilencesFromVideoClip(
            project = project,
            clipId = "v1",
            silences = listOf(SilenceSegment("s", 3_000L, 6_000L, selected = true)),
            protectedSpeechRangesMs = listOf(2_900L..6_100L),
        ) { "seg-${counter++}" }
        assertEquals(1, unchanged.videoClips().size)
    }

    @Test fun protectSpeechIntervals_ignoresNegativeRangesAndDeduplicatesFragmentIds() {
        val silences = listOf(
            SilenceSegment("s1", 2_000L, 6_000L, selected = true),
            SilenceSegment("s1_p1", 7_000L, 8_000L, selected = false),
        )
        // Negative range must not overflow to Long.MAX_VALUE and wipe out silences
        val guarded = SilenceDetector.protectSpeechIntervals(
            silences = silences,
            protectedRangesMs = listOf(-500L..-100L, 3_500L..4_200L),
            speechGuardMs = 80L,
        )
        assertEquals(3, guarded.size)
        assertEquals(3, guarded.map { it.id }.toSet().size)
    }
}
