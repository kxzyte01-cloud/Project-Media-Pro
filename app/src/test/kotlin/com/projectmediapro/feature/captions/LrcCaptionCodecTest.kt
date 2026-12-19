package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcCaptionCodecTest {

    @Test
    fun parsesStandardLrcWithInstrumentalBreakMarkers() {
        val lrc = """
            [id: mmg71szo]
            [ar: Billy Joel]
            [ti: Piano Man]
            [length: 05:39]

            [00:31.01]It's nine o'clock on a Saturday
            [00:36.08]The regular crowd shuffles in
            [00:43.47]Making love to his tonic and gin
            [00:46.89]
            [00:57.67]He says, "Son, can you play me a memory?
        """.trimIndent()

        assertTrue(LrcCaptionCodec.looksLikeLrc(lrc))
        val doc = LrcCaptionCodec.decode("p1", lrc)
        assertEquals(4, doc.lines.size)
        assertEquals(31_010_000L, doc.lines[0].startTimeUs)
        assertEquals(36_080_000L, doc.lines[0].endTimeUs)
        // Line 2 ends cleanly at the empty [00:46.89] instrumental break marker, not 00:57.67
        assertEquals(43_470_000L, doc.lines[2].startTimeUs)
        assertEquals(46_890_000L, doc.lines[2].endTimeUs)
        assertEquals(57_670_000L, doc.lines[3].startTimeUs)
        assertTrue(doc.rawWords.isNotEmpty())
    }

    @Test
    fun parsesEnhancedWordTimedLrcAndRejectsSrt() {
        val enhanced = "[00:10.00]<00:10.00>Sing <00:10.50>us <00:11.00>a <00:11.40>song"
        val doc = LrcCaptionCodec.decode("p1", enhanced)
        assertEquals(1, doc.lines.size)
        assertEquals(4, doc.lines[0].words.size)
        assertEquals(10_000_000L, doc.lines[0].words[0].startUs)
        assertEquals(10_500_000L, doc.lines[0].words[1].startUs)

        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        assertFalse(LrcCaptionCodec.looksLikeLrc(srt))
    }

    @Test
    fun ignoresInvalidSecondsAndClampsExtremeOffset() {
        val lrc = "[offset:9999999999999999]\n[00:99.00]Invalid seconds line\n[01:05.50]Valid line"
        val doc = LrcCaptionCodec.decode("p1", lrc)
        assertEquals(1, doc.lines.size)
        assertEquals("Valid line", doc.lines[0].text)
        assertTrue(doc.lines[0].startTimeUs >= 0L)
    }
}
