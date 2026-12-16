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

    @Test fun removeSilencesWithMorphCutAppliesSeamlessTransitionOnlyToInternalSeams() {
        val originalFx = ClipVisualEffects(
            transitionIn = ClipTransition.FADE_BLACK,
            fadeInMs = 300L,
            transitionOut = ClipTransition.FADE_WHITE,
            fadeOutMs = 250L,
        )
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
                visualEffects = originalFx,
            ),
            "t-v",
        )
        var counter = 0
        val clips = SilenceCutEngine.removeSilencesFromVideoClip(
            project = project,
            clipId = "v1",
            silences = listOf(
                SilenceSegment("s1", 2_000L, 3_500L, selected = true),
                SilenceSegment("s2", 6_000L, 7_500L, selected = true),
            ),
            seamTransition = ClipTransition.MORPH_CUT,
            seamTransitionMs = 200L,
        ) { "seg-${counter++}" }.videoClips()

        assertEquals(3, clips.size)
        // First clip keeps outer fade-in and clears internal fade-out
        assertEquals(ClipTransition.FADE_BLACK, clips[0].visualEffects?.transitionIn)
        assertEquals(ClipTransition.NONE, clips[0].visualEffects?.transitionOut)
        // Middle clip receives MORPH_CUT incoming seam and no outgoing transition
        assertEquals(ClipTransition.MORPH_CUT, clips[1].visualEffects?.transitionIn)
        assertEquals(200L, clips[1].visualEffects?.fadeInMs)
        assertEquals(ClipTransition.NONE, clips[1].visualEffects?.transitionOut)
        // Last clip receives MORPH_CUT incoming seam and preserves outer fade-out
        assertEquals(ClipTransition.MORPH_CUT, clips[2].visualEffects?.transitionIn)
        assertEquals(200L, clips[2].visualEffects?.fadeInMs)
        assertEquals(ClipTransition.FADE_WHITE, clips[2].visualEffects?.transitionOut)
    }

    @Test fun removeSilencesWithMorphCutWorksWhenSourceClipHasNullVisualEffectsAndClampsShortSegments() {
        val project = VideoTrackEngine.appendClip(
            Project(id = "p", title = "T"),
            Clip(
                id = "v1",
                mediaUri = "a.mp4",
                startTimeMs = 0L,
                durationMs = 2_000L,
                trimStartMs = 0L,
                trimEndMs = 2_000L,
                sourceDurationMs = 2_000L,
                isVideo = true,
                visualEffects = null,
            ),
            "t-v",
        )
        var counter = 0
        // Leaves a 500ms second segment (MIN_CLIP_DURATION_MS); 350ms morph request must clamp to 250ms (duration / 2)
        val clips = SilenceCutEngine.removeSilencesFromVideoClip(
            project = project,
            clipId = "v1",
            silences = listOf(SilenceSegment("s1", 1_000L, 1_500L, selected = true)),
            seamTransition = ClipTransition.MORPH_CUT,
            seamTransitionMs = 350L,
        ) { "seg-${counter++}" }.videoClips()

        assertEquals(2, clips.size)
        assertEquals(null, clips[0].visualEffects)
        assertEquals(ClipTransition.MORPH_CUT, clips[1].visualEffects?.transitionIn)
        assertEquals(250L, clips[1].visualEffects?.fadeInMs)
    }

    @Test fun adaptiveThresholdAdaptsToNoisyRoomFloorAndHandlesEdgeInputs() {
        val sampleRate = 16_000
        // Empty and pure silence return default threshold safely
        assertEquals(SilenceDetectionConfig.DEFAULT_THRESHOLD_DB, SilenceDetector.estimateAdaptiveThresholdDb(ShortArray(0), sampleRate), 0.01f)
        assertEquals(SilenceDetectionConfig.DEFAULT_THRESHOLD_DB, SilenceDetector.estimateAdaptiveThresholdDb(ShortArray(sampleRate), sampleRate), 0.01f)

        // Simulate noisy room (-28 dB fan hum ~ 1_300 amplitude) with loud speech (~ 16_000 amplitude)
        val noisySamples = ShortArray(sampleRate * 4) { i ->
            val sec = i / sampleRate
            val amp = if (sec == 1 || sec == 3) 16_000 else 1_300
            if (i % 2 == 0) amp.toShort() else (-amp).toShort()
        }
        val adaptiveDb = SilenceDetector.estimateAdaptiveThresholdDb(noisySamples, sampleRate)
        // Must sit cleanly above the -28 dB fan floor so the room hum is detected as silence!
        assertTrue("adaptiveDb ($adaptiveDb) should rise above -28 dB room noise", adaptiveDb > -27f)
        assertTrue(adaptiveDb <= SilenceDetectionConfig.MAX_THRESHOLD_DB)
    }

    @Test fun silencesFromVoicedIntervalsBuildsPaddedLeadingInternalAndTrailingGaps() {
        val voiced = listOf(
            3_500L..5_000L, // intentionally unsorted
            1_000L..2_000L,
            1_950L..2_100L, // overlapping/adjacent with previous speech -> merges to 1_000..2_100
        )
        val silences = SilenceDetector.silencesFromVoicedIntervals(
            totalDurationMs = 7_000L,
            voicedRangesMs = voiced,
            minSilenceMs = 600L,
            paddingMs = 80L,
        )
        assertEquals(3, silences.size)
        // Leading gap: 0..920 (no padding at 0, 80ms pad before speech onset)
        assertEquals(0L, silences[0].startMs)
        assertEquals(920L, silences[0].endMs)
        // Internal gap: 2_180..3_420 (80ms pad on both sides)
        assertEquals(2_180L, silences[1].startMs)
        assertEquals(3_420L, silences[1].endMs)
        // Trailing gap: 5_080..7_000 (80ms pad after speech tail, no pad at clip end)
        assertEquals(5_080L, silences[2].startMs)
        assertEquals(7_000L, silences[2].endMs)
    }
}
