package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterAndPulseTemplatesTest {

    // ---- ChapterIndexMath ----

    @Test
    fun beatIndexFormatsTwoDigitPairsAndClampsOutOfRange() {
        assertEquals("02/08", ChapterIndexMath.formatBeatIndex(2, 8))
        assertEquals("00/00", ChapterIndexMath.formatBeatIndex(-4, -1))
        assertEquals("99/99", ChapterIndexMath.formatBeatIndex(120, 250))
    }

    @Test
    fun keyContentWordFlagsNumbersCurrencyAndLongTokens() {
        assertFalse(ChapterIndexMath.isKeyContentWord(""))
        assertFalse(ChapterIndexMath.isKeyContentWord("and"))
        assertFalse(ChapterIndexMath.isKeyContentWord("focus"))
        assertTrue(ChapterIndexMath.isKeyContentWord("2026"))
        assertTrue(ChapterIndexMath.isKeyContentWord("45%"))
        assertTrue(ChapterIndexMath.isKeyContentWord("$4.2B"))
        assertTrue(ChapterIndexMath.isKeyContentWord("₹999"))
        assertTrue(ChapterIndexMath.isKeyContentWord("editorial"))
    }

    @Test
    fun underlineSlideProgressRespectsPacingAndBounds() {
        assertEquals(0f, ChapterIndexMath.underlineSlideProgress(900_000L, 1_000_000L, 1f), 0.0001f)
        val midFast = ChapterIndexMath.underlineSlideProgress(1_050_000L, 1_000_000L, 1f, LyricsPacingMode.FAST)
        val midMelodic = ChapterIndexMath.underlineSlideProgress(1_050_000L, 1_000_000L, 1f, LyricsPacingMode.MELODIC)
        assertTrue("FAST pacing should slide underline faster than MELODIC", midFast > midMelodic)
        assertEquals(1f, ChapterIndexMath.underlineSlideProgress(1_300_000L, 1_000_000L, 1f), 0.0001f)
    }

    @Test
    fun lerpHandlesNonFiniteInputsSafely() {
        assertEquals(0f, ChapterIndexMath.lerp(Float.NaN, 10f, 0.5f), 0.0001f)
        assertEquals(5f, ChapterIndexMath.lerp(0f, 10f, 0.5f), 0.0001f)
        assertEquals(0f, ChapterIndexMath.lerp(0f, 10f, Float.NaN), 0.0001f)
    }

    // ---- PulseWaveMath ----

    @Test
    fun barHeightPeaksNearFocusAndStaysWithinBounds() {
        val barCount = 19
        val atCenter = PulseWaveMath.barHeightFraction(9, barCount, 0.5f, 1_200L, 0.8f)
        val atEdge = PulseWaveMath.barHeightFraction(0, barCount, 0.5f, 1_200L, 0.8f)
        assertTrue("focused center bar ($atCenter) should exceed outer edge bar ($atEdge)", atCenter > atEdge)
        assertTrue(atCenter in 0.14f..1.0f)
        assertTrue(atEdge in 0.14f..1.0f)

        val safeNan = PulseWaveMath.barHeightFraction(9, barCount, Float.NaN, -500L, Float.POSITIVE_INFINITY)
        assertTrue(safeNan in 0.14f..1.0f)
    }

    @Test
    fun activeWordLiftHandlesBeforeStartAndBeatBoost() {
        assertEquals(0f, PulseWaveMath.activeWordLift(999_000L, 1_000_000L, 0.5f, 1f), 0.0001f)
        val noBeat = PulseWaveMath.activeWordLift(1_150_000L, 1_000_000L, 0f, 1f)
        val highBeat = PulseWaveMath.activeWordLift(1_150_000L, 1_000_000L, 1f, 1f)
        assertTrue(highBeat > noBeat)
        assertEquals(1f, highBeat, 0.0001f)
    }

    @Test
    fun wave4DPresetsAndPacingResolveCorrectly() {
        val chapter = CaptionPresets.styleForId("chapter_index_card")
        val pulse = CaptionPresets.styleForId("pulse_wave_lyric")
        assertEquals(CaptionTemplateId.CHAPTER_INDEX_CARD, chapter?.templateId)
        assertEquals(CaptionTemplateId.PULSE_WAVE_LYRIC, pulse?.templateId)
        assertEquals(LyricsPresetRegistry.SPEECH_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.CHAPTER_INDEX_CARD).id)
        assertEquals(LyricsPresetRegistry.MUSIC_SLOW_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.PULSE_WAVE_LYRIC).id)
    }

    @Test
    fun waveformBarHeightIsContinuousAcrossSixtySecondBoundary() {
        for (mode in LyricsPacingMode.values()) {
            for (bar in 0 until 19) {
                val before = PulseWaveMath.barHeightFraction(bar, 19, 0.5f, 59_999L, 0.4f, mode)
                val after = PulseWaveMath.barHeightFraction(bar, 19, 0.5f, 60_000L, 0.4f, mode)
                assertTrue(
                    "Discontinuity on $mode bar $bar: $before -> $after",
                    kotlin.math.abs(after - before) < 0.02f
                )
            }
        }
    }
}
