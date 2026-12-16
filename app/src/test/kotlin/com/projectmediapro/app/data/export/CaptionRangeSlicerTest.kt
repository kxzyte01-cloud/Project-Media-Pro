package com.projectmediapro.app.data.export

import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionLine
import com.projectmediapro.feature.captions.CaptionWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptionRangeSlicerTest {

    @Test
    fun slice_shiftsLinesAndWordsAndAppliesGlobalOffset() {
        val doc = CaptionDocument(
            projectId = "p1",
            globalOffsetUs = 500_000L,
            rawWords = listOf(
                CaptionWord("w1", "Hello", 500_000L, 1_500_000L), // abs 1.0s..2.0s
                CaptionWord("w2", "World", 1_500_000L, 2_500_000L), // abs 2.0s..3.0s
            ),
            lines = listOf(
                CaptionLine(
                    text = "Hello World",
                    startTimeUs = 500_000L, // abs 1.0s
                    endTimeUs = 2_500_000L, // abs 3.0s
                    words = listOf(
                        CaptionWord("w1", "Hello", 500_000L, 1_500_000L),
                        CaptionWord("w2", "World", 1_500_000L, 2_500_000L),
                    ),
                ),
                CaptionLine(
                    text = "DropMe KeepMe",
                    startTimeUs = 3_000_000L, // abs 3.5s
                    endTimeUs = 4_500_000L, // abs 5.0s
                    words = listOf(
                        CaptionWord("w3", "DropMe", 3_000_000L, 3_200_000L), // abs 3.5s..3.7s (inside)
                        CaptionWord("w4", "KeepMe", 4_000_000L, 4_500_000L), // abs 4.5s..5.0s (outside)
                    ),
                ),
                CaptionLine(
                    text = "Later",
                    startTimeUs = 6_000_000L, // abs 6.5s (outside 1.5s..4.0s)
                    endTimeUs = 7_000_000L,
                ),
            ),
        )

        val sliced = requireNotNull(CaptionRangeSlicer.slice(doc, rangeStartMs = 1_500L, rangeEndMs = 4_000L))
        assertEquals(0L, sliced.globalOffsetUs)
        assertEquals(2, sliced.lines.size)

        val firstLine = sliced.lines[0]
        assertEquals("Hello World", firstLine.text)
        assertEquals(0L, firstLine.startTimeUs)
        assertEquals(1_500_000L, firstLine.endTimeUs)
        assertEquals(2, firstLine.words.size)
        assertEquals(0L, firstLine.words[0].startUs)
        assertEquals(500_000L, firstLine.words[0].endUs)
        assertEquals(500_000L, firstLine.words[1].startUs)
        assertEquals(1_500_000L, firstLine.words[1].endUs)

        val secondLine = sliced.lines[1]
        assertEquals("DropMe", secondLine.text)
        assertEquals(1, secondLine.words.size)
        assertEquals(2_000_000L, secondLine.startTimeUs)
        assertEquals(2_500_000L, secondLine.endTimeUs)

        assertEquals(2, sliced.rawWords.size)
        assertEquals(0L, sliced.rawWords[0].startUs)

        assertNull(CaptionRangeSlicer.slice(null, 0L, 1_000L))
    }
}
