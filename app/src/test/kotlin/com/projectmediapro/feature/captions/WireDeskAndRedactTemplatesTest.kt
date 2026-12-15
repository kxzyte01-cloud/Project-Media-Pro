package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WireDeskAndRedactTemplatesTest {

    // ---- WireDeskMath ----

    @Test
    fun timecodeFormatsZeroNormalNegativeAndWrap() {
        assertEquals("00:00.0", WireDeskMath.formatTimecode(0L))
        assertEquals("00:00.0", WireDeskMath.formatTimecode(-5_000L))
        assertEquals("01:23.4", WireDeskMath.formatTimecode(83_450L))
        assertEquals("59:59.9", WireDeskMath.formatTimecode(3_599_999L))
        // Wraps minutes cleanly past 99 to preserve fixed 7-char tabular layout
        assertEquals("00:00.0", WireDeskMath.formatTimecode(6_000_000L))
    }

    @Test
    fun slugWritesZeroAllocatedHeaderAndClampsBounds() {
        val buf = CharArray(24)
        val len = WireDeskMath.writeSlug(2, 6, buf)
        assertEquals("DISPATCH · 02/06", String(buf, 0, len))

        val lenClamp = WireDeskMath.writeSlug(140, -3, buf)
        assertEquals("DISPATCH · 99/00", String(buf, 0, lenClamp))
    }

    @Test
    fun wordWipeHasPausedSeekFloorPacingScaleAndCompletesMonotonically() {
        assertEquals(0f, WireDeskMath.wordWipeProgress(999_999L, 1_000_000L, 1_500_000L, 1f), 0.0001f)
        val atStart = WireDeskMath.wordWipeProgress(1_000_000L, 1_000_000L, 1_500_000L, 1f)
        assertTrue("paused seek at start must be visible", atStart >= 0.34f)
        val midFast = WireDeskMath.wordWipeProgress(1_050_000L, 1_000_000L, 1_500_000L, 1f, LyricsPacingMode.FAST)
        val midMelodic = WireDeskMath.wordWipeProgress(1_050_000L, 1_000_000L, 1_500_000L, 1f, LyricsPacingMode.MELODIC)
        assertTrue("FAST pacing wipes faster than MELODIC", midFast > midMelodic)
        val end = WireDeskMath.wordWipeProgress(1_250_000L, 1_000_000L, 1_500_000L, 1f)
        assertEquals(1f, end, 0.0001f)
    }

    @Test
    fun lineEnvelopeHandlesPausedSeekZeroLengthAndInvalidInputs() {
        assertEquals(0f, WireDeskMath.lineEnvelope(-1f, 500f), 0.0001f)
        assertEquals(0f, WireDeskMath.lineEnvelope(Float.NaN, 500f), 0.0001f)
        assertEquals(0f, WireDeskMath.lineEnvelope(100f, Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.28f, WireDeskMath.lineEnvelope(0f, 0f), 0.001f)
        assertEquals(0.28f, WireDeskMath.lineEnvelope(0f, 1_000f), 0.001f)
        assertEquals(1f, WireDeskMath.lineEnvelope(500f, 500f), 0.001f)
    }

    @Test
    fun windowBoundsAndRangePageLongLinesCleanly() {
        assertEquals(IntRange.EMPTY, WireDeskMath.windowRange(0, 0, 8))
        assertEquals(0..7, WireDeskMath.windowRange(12, 3, 8))
        assertEquals(8..11, WireDeskMath.windowRange(12, 9, 8))
        assertEquals(8..11, WireDeskMath.windowRange(12, 99, 8))
        assertEquals(8, WireDeskMath.windowStart(12, 9, 8))
        assertEquals(12, WireDeskMath.windowEndExclusive(12, 8, 8))
    }

    @Test
    fun pickContrastInkSelectsReadableForegroundForBrightAndDarkAccents() {
        assertEquals(0xFF0A0D12.toInt(), WireDeskMath.pickContrastInk(0xFFFACC15.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), WireDeskMath.pickContrastInk(0xFF1E293B.toInt()))
    }

    // ---- RedactRevealMath ----

    @Test
    fun unredactProgressStaysZeroBeforeWordAndRespectsPacing() {
        assertEquals(0f, RedactRevealMath.unredactProgress(499_999L, 500_000L, 1f), 0.0001f)
        val atStart = RedactRevealMath.unredactProgress(500_000L, 500_000L, 1f)
        assertTrue("paused seek at word start should crack bar open", atStart >= 0.17f)
        val midFast = RedactRevealMath.unredactProgress(540_000L, 500_000L, 1f, LyricsPacingMode.FAST)
        val midMelodic = RedactRevealMath.unredactProgress(540_000L, 500_000L, 1f, LyricsPacingMode.MELODIC)
        assertTrue(midFast > midMelodic)
        val done = RedactRevealMath.unredactProgress(720_000L, 500_000L, 1f)
        assertEquals(1f, done, 0.0001f)
    }

    @Test
    fun trailingFlashPeaksMidWipeAndZeroesAtEndpoints() {
        assertEquals(0f, RedactRevealMath.trailingFlashAlpha(0f), 0.0001f)
        assertEquals(0f, RedactRevealMath.trailingFlashAlpha(1f), 0.0001f)
        assertEquals(0f, RedactRevealMath.trailingFlashAlpha(Float.NaN), 0.0001f)
        assertTrue(RedactRevealMath.trailingFlashAlpha(0.35f) > 0.6f)
    }

    @Test
    fun medianDurationAndStressedWordDetectionWorkDeterministically() {
        val words = listOf(
            CaptionWord("0", "this", 0L, 200_000L),
            CaptionWord("1", "was", 200_000L, 420_000L),
            CaptionWord("2", "NEVER", 420_000L, 640_000L),
            CaptionWord("3", "leaked!", 640_000L, 1_100_000L),
        )
        val scratch = LongArray(16)
        val median = RedactRevealMath.medianWordDurationMs(words, scratch)
        assertEquals(220f, median, 0.01f)
        assertFalse(RedactRevealMath.isStressedWord(words[0], median))
        assertTrue(RedactRevealMath.isStressedWord(words[2], median))
        assertTrue(RedactRevealMath.isStressedWord(words[3], median))
    }
}
