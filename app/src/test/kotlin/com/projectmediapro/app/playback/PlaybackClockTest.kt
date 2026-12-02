package com.projectmediapro.app.playback


import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test


class PlaybackClockTest {


    private fun segment(
        id: String,
        path: String = "/media/$id.mp4",
        trimStart: Long = 0L,
        trimEnd: Long = 4_000L,
        speed: Float = 1f,
        ramp: SpeedRampPreset = SpeedRampPreset.NONE,
        still: Boolean = false,
        stillDuration: Long = 2_000L,
    ) = PlaybackVideoSegment(
        clipId = id,
        path = path,
        trimStartMs = trimStart,
        trimEndMs = trimEnd,
        sourceDurationMs = trimEnd,
        isStillImage = still,
        stillDurationMs = stillDuration,
        playbackSpeed = speed,
        speedRamp = ramp,
        audio = AudioDspConfig(),
        grade = ColorGradeParams(),
        rain = RainGlassParams(),
    )


    @Test
    fun `sequential mapping round trips at 1x`() {
        val clock = PlaybackClock(listOf(segment("a"), segment("b"), segment("c")))
        assertEquals(12_000L, clock.totalTimelineMs)
        for (t in longArrayOf(0L, 1_500L, 4_000L, 7_999L, 11_999L)) {
            val target = requireNotNull(clock.timelineToSource(t))
            val back = clock.playerToTimeline(target.playerIndex, target.sourcePositionMs)
            assertEquals(t, back)
        }
    }


    @Test
    fun `2x speed halves timeline duration and maps source correctly`() {
        val clock = PlaybackClock(listOf(segment("a", speed = 2f)))
        assertEquals(2_000L, clock.totalTimelineMs)
        val target = requireNotNull(clock.timelineToSource(1_000L))
        assertEquals(2_000L, target.sourcePositionMs)
        assertEquals(1_000L, clock.playerToTimeline(0, 2_000L))
    }


    @Test
    fun `speed change never alters structural key`() {
        val slow = segment("a", speed = 1f)
        val fast = slow.copy(playbackSpeed = 3f)
        assertEquals(slow.structuralKey(), fast.structuralKey())
        assertTrue(slow.timelineDurationMs != fast.timelineDurationMs)
    }


    @Test
    fun `still image segment uses still duration and identity source mapping`() {
        val clock = PlaybackClock(listOf(segment("img", still = true, stillDuration = 3_000L)))
        assertEquals(3_000L, clock.totalTimelineMs)
        val target = requireNotNull(clock.timelineToSource(1_234L))
        assertEquals(1_234L, target.sourcePositionMs)
    }


    @Test
    fun `missing media keeps timeline extent and clamps seeks to playable neighbor`() {
        val clock = PlaybackClock(
            listOf(segment("a"), segment("gone", path = ""), segment("c")),
        )
        assertEquals(12_000L, clock.totalTimelineMs)
        assertEquals(2, clock.playableCount)
        val target = requireNotNull(clock.timelineToSource(5_000L))
        assertEquals(1, target.playerIndex)
        assertEquals("c", target.entry.segment.clipId)
    }


    @Test
    fun `empty and all-missing clocks yield no seek target`() {
        assertNull(PlaybackClock(emptyList()).timelineToSource(0L))
        assertNull(PlaybackClock(listOf(segment("x", path = ""))).timelineToSource(0L))
    }


    @Test
    fun `ramp mapping stays consistent with core evaluator`() {
        val ramp = SpeedRampPreset.entries.first { it != SpeedRampPreset.NONE }
        val seg = segment("r", speed = 1f, ramp = ramp)
        val clock = PlaybackClock(listOf(seg))
        val mid = clock.totalTimelineMs / 2L
        val target = requireNotNull(clock.timelineToSource(mid))
        val expectedSource = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = mid,
            sourceSpanMs = seg.sourceSpanMs,
            baseSpeed = 1f,
            preset = ramp,
        )
        assertEquals(expectedSource, target.sourcePositionMs)
        val back = clock.playerToTimeline(0, expectedSource)
        assertTrue(kotlin.math.abs(back - mid) <= 2L)
    }


    @Test
    fun `active segment lookup covers boundaries`() {
        val clock = PlaybackClock(listOf(segment("a"), segment("b")))
        assertEquals("a", requireNotNull(clock.activeAt(0L)).segment.clipId)
        assertEquals("a", requireNotNull(clock.activeAt(3_999L)).segment.clipId)
        assertEquals("b", requireNotNull(clock.activeAt(4_000L)).segment.clipId)
        assertNotNull(clock.activeAt(999_999L))
    }


    @Test
    fun `frame step math is sane`() {
        assertEquals(33L, PlaybackClock.frameStepMs(30f, 1))
        assertEquals(-33L, PlaybackClock.frameStepMs(30f, -1))
        assertEquals(17L, PlaybackClock.frameStepMs(60f, 1))
        assertEquals(33L, PlaybackClock.frameStepMs(Float.NaN, 1))
    }
}
