package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedRampEvaluatorTest {
    @Test fun nonePresetScalesByBaseSpeed() {
        assertEquals(5_000L, SpeedRampEvaluator.scaledDurationMs(10_000L, 2.0f, SpeedRampPreset.NONE))
        assertEquals(20_000L, SpeedRampEvaluator.scaledDurationMs(10_000L, 0.5f, SpeedRampPreset.NONE))
    }
    @Test fun rampDurationMatchesForwardAndInverseMappings() {
        val preset = SpeedRampPreset.MONTAGE
        val sourceSpanMs = 8_000L
        val totalTimelineMs = SpeedRampEvaluator.scaledDurationMs(sourceSpanMs, 1.0f, preset)
        assertTrue(totalTimelineMs > 0L)
        assertEquals(sourceSpanMs, SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(totalTimelineMs, sourceSpanMs, 1.0f, preset))
        assertEquals(totalTimelineMs, SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(sourceSpanMs, sourceSpanMs, 1.0f, preset))
    }
    @Test fun inverseMappingIsMonotonic() {
        val preset = SpeedRampPreset.HERO
        val sourceSpanMs = 6_000L
        val total = SpeedRampEvaluator.scaledDurationMs(sourceSpanMs, 1.0f, preset)
        var previousSource = -1L
        var cur = 0L
        while (cur <= total) {
            val source = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(cur, sourceSpanMs, 1.0f, preset)
            assertTrue("source offset must be monotonic", source >= previousSource)
            previousSource = source
            cur += 250L
        }
    }
    @Test fun speedAtClampsToSupportedRange() {
        val speed = SpeedRampEvaluator.speedAt(SpeedRampPreset.MONTAGE, 3_500_000L, 8_000_000L)
        assertTrue(speed in Clip.MIN_PLAYBACK_SPEED..Clip.MAX_PLAYBACK_SPEED)
    }
    @Test fun nextChangeTimeUsAdvancesWithinCurve() {
        assertEquals(1_000_000L, SpeedRampEvaluator.nextChangeTimeUs(SpeedRampPreset.BULLET, 0L, 8_000_000L))
        assertEquals(-1L, SpeedRampEvaluator.nextChangeTimeUs(SpeedRampPreset.BULLET, 7_999_999L, 8_000_000L))
        assertEquals(-1L, SpeedRampEvaluator.nextChangeTimeUs(SpeedRampPreset.NONE, 0L, 8_000_000L))
    }
}
