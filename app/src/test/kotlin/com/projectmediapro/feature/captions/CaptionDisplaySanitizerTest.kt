package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionDisplaySanitizerTest {

    @Test
    fun stripEndingPunctuation_removesAsciiAndCjkTerminalsWhilePreservingContent() {
        assertEquals("Midnight highway", CaptionDisplaySanitizer.stripEndingPunctuation("Midnight highway."))
        assertEquals("Wait what", CaptionDisplaySanitizer.stripEndingPunctuation("Wait what?!"))
        assertEquals("\"Hello world\"", CaptionDisplaySanitizer.stripEndingPunctuation("\"Hello world.\""))
        assertEquals("\u4F60\u597D\u4E16\u754C", CaptionDisplaySanitizer.stripEndingPunctuation("\u4F60\u597D\u4E16\u754C\u3002"))
        // Punctuation-only cues must never collapse to empty text
        assertEquals("...", CaptionDisplaySanitizer.stripEndingPunctuation("..."))
    }

    @Test
    fun stripTimedEndingPunctuation_preservesOriginalWordTimestamps() {
        val words = listOf(
            CaptionWord(id = "w0", text = "Hold", startUs = 1_000_000L, endUs = 1_400_000L),
            CaptionWord(id = "w1", text = "on!", startUs = 1_400_000L, endUs = 1_900_000L),
        )
        val cleaned = CaptionDisplaySanitizer.stripTimedEndingPunctuation(words)
        assertEquals(listOf("Hold", "on"), cleaned.map { it.text })
        assertEquals(1_000_000L, cleaned[0].startUs)
        assertEquals(1_400_000L, cleaned[0].endUs)
        assertEquals(1_400_000L, cleaned[1].startUs)
        assertEquals(1_900_000L, cleaned[1].endUs)
    }

    @Test
    fun stabilizeLineTimings_bridgesMicroBlinkGapsAndRespectsRealPauses() {
        val lines = listOf(
            CaptionLine(text = "First", startTimeUs = 0L, endTimeUs = 1_000_000L),
            // 150ms gap -> bridged to eliminate flicker
            CaptionLine(text = "Second", startTimeUs = 1_150_000L, endTimeUs = 1_250_000L),
            // 900ms pause -> preserved, while Second is floored to 260ms (1_410_000L)
            CaptionLine(text = "Third", startTimeUs = 2_150_000L, endTimeUs = 3_000_000L),
        )
        val stabilized = CaptionDisplaySanitizer.stabilizeLineTimings(lines)
        assertEquals(1_150_000L, stabilized[0].endTimeUs)
        assertEquals(1_410_000L, stabilized[1].endTimeUs)
        assertEquals(2_150_000L, stabilized[2].startTimeUs)
        assertEquals(3_000_000L, stabilized[2].endTimeUs)
    }

    @Test
    fun polishLinesForDisplay_keepsCodeTemplatePunctuationIntact() {
        val line = CaptionLine(text = "return true;", startTimeUs = 0L, endTimeUs = 1_000_000L)
        val codePolished = CaptionDisplaySanitizer.polishLinesForDisplay(
            lines = listOf(line),
            templateId = CaptionTemplateId.CODE_IDE_SPOTLIGHT,
        )
        val kineticPolished = CaptionDisplaySanitizer.polishLinesForDisplay(
            lines = listOf(line),
            templateId = CaptionTemplateId.KINETIC_POP,
        )
        assertEquals("return true;", codePolished[0].text)
        assertEquals("return true", kineticPolished[0].text)
    }

    @Test
    fun stripTimedEndingPunctuation_handlesStandalonePunctuationAndQuoteTokens() {
        val ellipsis = listOf(
            CaptionWord("w0", "Wait", 0L, 400_000L),
            CaptionWord("w1", ".", 400_000L, 500_000L),
            CaptionWord("w2", ".", 500_000L, 600_000L),
            CaptionWord("w3", ".", 600_000L, 700_000L),
        )
        val cleanedEllipsis = CaptionDisplaySanitizer.stripTimedEndingPunctuation(ellipsis)
        assertEquals(listOf("Wait"), cleanedEllipsis.map { it.text })
        assertEquals(0L, cleanedEllipsis[0].startUs)
        assertEquals(400_000L, cleanedEllipsis[0].endUs)

        val quoted = listOf(
            CaptionWord("w0", "\"Hello", 100_000L, 500_000L),
            CaptionWord("w1", "world.", 500_000L, 900_000L),
            CaptionWord("w2", "\"", 900_000L, 950_000L),
        )
        val cleanedQuoted = CaptionDisplaySanitizer.stripTimedEndingPunctuation(quoted)
        assertEquals(listOf("\"Hello", "world", "\""), cleanedQuoted.map { it.text })
        assertEquals(500_000L, cleanedQuoted[1].startUs)
        assertEquals(900_000L, cleanedQuoted[1].endUs)
    }

    @Test
    fun stabilizeLineTimings_saturatesNearLongMaxValueWithoutOverflow() {
        val nearMax = Long.MAX_VALUE - 50_000L
        val lines = listOf(CaptionLine(text = "End", startTimeUs = nearMax, endTimeUs = nearMax))
        val stabilized = CaptionDisplaySanitizer.stabilizeLineTimings(lines)
        assertEquals(nearMax, stabilized[0].startTimeUs)
        assertEquals(Long.MAX_VALUE, stabilized[0].endTimeUs)
    }

    @Test
    fun `midnight ride condensed skewed active pop enforces non-colliding word space floor`() {
        val spec = KineticLyricTemplates.specFor(CaptionTemplateId.MIDNIGHT_RIDE)
        val sizePx = 64f
        val narrowMeasuredSpace = sizePx * 0.16f
        val spaced = CaptionCanvasRenderer.computeWordSpaceWidthPx(
            measuredSpacePx = narrowMeasuredSpace,
            textSizePx = sizePx,
            textSkewX = spec.textSkewX,
            activePop = spec.activePop,
            isCondensed = spec.font == KineticFont.CONDENSED_BOLD,
        )
        assertTrue(
            "MIDNIGHT_RIDE word gap ($spaced) must exceed narrow condensed measured space ($narrowMeasuredSpace)",
            spaced >= sizePx * 0.40f,
        )
        val upright = CaptionCanvasRenderer.computeWordSpaceWidthPx(
            measuredSpacePx = sizePx * 0.35f,
            textSizePx = sizePx,
            textSkewX = 0f,
            activePop = 1.0f,
            isCondensed = false,
        )
        assertEquals(sizePx * 0.35f, upright, 0.001f)
    }
}
