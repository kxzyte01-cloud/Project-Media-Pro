package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaOnnxSpikeHarnessTest {

    @Test
    fun parseProcStatusKb_extractsVmRssAndVmHwm() {
        val sample = """
            Name:   com.projectmediapro
            VmPeak:  1420000 kB
            VmHWM:    312456 kB
            VmRSS:    248192 kB
            Threads:        24
        """.trimIndent()

        val (rssKb, hwmKb) = SherpaOnnxSpikeHarness.parseProcStatusKb(sample)
        assertEquals(248_192L, rssKb)
        assertEquals(312_456L, hwmKb)
    }

    @Test
    fun parseProcStatusKb_handlesEmptyOrMissingFields() {
        val (rssKb, hwmKb) = SherpaOnnxSpikeHarness.parseProcStatusKb("Name: test\n")
        assertEquals(0L, rssKb)
        assertEquals(0L, hwmKb)
    }

    @Test
    fun computeRtf_handlesNormalAndZeroDuration() {
        assertEquals(0.25, SherpaOnnxSpikeHarness.computeRtf(15_000L, 60.0), 0.0001)
        assertEquals(0.0, SherpaOnnxSpikeHarness.computeRtf(15_000L, 0.0), 0.0001)
        assertEquals(0.0, SherpaOnnxSpikeHarness.computeRtf(0L, 60.0), 0.0001)
    }

    @Test
    fun lyricTextNormalizer_stripsSectionHeadersTimestampsAndRepeats() {
        val raw = """
            [Verse 1]
            [00:14.20] Sing us a song, you’re the piano man!
            [Chorus]
            <00:25.10> 'Sing' us a song - tonight ×2 (x3)
        """.trimIndent()

        val result = LyricTextNormalizer.normalizeForAlignment(raw)
        assertEquals(2, result.strippedHeadersCount)
        assertEquals("Sing us a song you're the piano man Sing us a song tonight", result.cleanedText)
        assertEquals(13, result.tokens.size)
    }

    @Test
    fun lyricTextNormalizer_preservesIndicCombiningMarks() {
        val hindi = "[Chorus] तुम्हारी यादें ×2"
        val result = LyricTextNormalizer.normalizeForAlignment(hindi)
        assertEquals(1, result.strippedHeadersCount)
        assertEquals("तुम्हारी यादें", result.cleanedText)
        assertEquals(listOf("तुम्हारी", "यादें"), result.tokens)
    }

    @Test
    fun sherpaModelCatalog_containsAllSevenPinnedModelsWithHttpsUrls() {
        assertEquals(7, SherpaModelCatalog.all.size)
        for (model in SherpaModelCatalog.all) {
            assertTrue(
                "Model ${model.id} must use pinned k2-fsa/sherpa-onnx HTTPS release URL",
                model.downloadUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/"),
            )
            assertTrue("Model ${model.id} must have positive size", model.approxSizeMb > 0.0)
        }
    }
}
