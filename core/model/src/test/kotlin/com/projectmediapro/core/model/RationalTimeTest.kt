package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RationalTimeTest {

    @Test
    fun normalized_reducesByGcdAndNormalizesSign() {
        val r = RationalTime.of(-6, -12)
        assertEquals(1L, r.numerator)
        assertEquals(2L, r.denominator)

        val neg = RationalTime.of(3, -9)
        assertEquals(-1L, neg.numerator)
        assertEquals(3L, neg.denominator)
    }

    @Test
    fun ntsc2997_frameConversionRoundTripsWithoutDrift() {
        // 3000 frames at 30000/1001 fps = exactly 100.1 seconds = 100_100 ms
        val time = RationalTime.fromFrames(3000L, fpsNumerator = 30_000L, fpsDenominator = 1_001L)
        assertEquals(100_100L, time.toMilliseconds())
        assertEquals(100_100_000L, time.toMicroseconds())
        assertEquals(3000L, time.toFrameIndex(fpsNumerator = 30_000L, fpsDenominator = 1_001L))
    }

    @Test
    fun arithmetic_preservesExactFractions() {
        val a = RationalTime.of(1, 3)
        val b = RationalTime.of(1, 6)
        assertEquals(RationalTime.of(1, 2), a + b)
        assertEquals(RationalTime.of(1, 6), a - b)
        assertEquals(RationalTime.of(1, 18), a * b)
        assertEquals(RationalTime.of(2, 1), a / b)
        assertTrue(a > b)
    }

    @Test
    fun speedRampEvaluator_roundTripsUsingExactRationalTiming() {
        val sourceSpanMs = 8_000L
        val scaledMs = SpeedRampEvaluator.scaledDurationMs(
            sourceSpanMs = sourceSpanMs,
            baseSpeed = 1f,
            preset = SpeedRampPreset.HERO,
        )
        assertTrue(scaledMs > 0L)
        val midTimeline = scaledMs / 2L
        val srcOffset = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = midTimeline,
            sourceSpanMs = sourceSpanMs,
            baseSpeed = 1f,
            preset = SpeedRampPreset.HERO,
        )
        val backToTimeline = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
            sourceOffsetMs = srcOffset,
            sourceSpanMs = sourceSpanMs,
            baseSpeed = 1f,
            preset = SpeedRampPreset.HERO,
        )
        assertTrue(kotlin.math.abs(backToTimeline - midTimeline) <= 2L)
    }
}
