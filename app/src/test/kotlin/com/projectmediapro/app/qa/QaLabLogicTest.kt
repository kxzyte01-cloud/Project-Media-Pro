package com.projectmediapro.app.qa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QaLabLogicTest {

    @Test
    fun writeToneWav_writesValidRiffHeaderAndExpectedByteCount() {
        val tempFile = File(System.getProperty("java.io.tmpdir"), "qa_wav_${System.nanoTime()}.wav")
        try {
            QaSyntheticMediaGenerator.writeToneWav(
                outFile = tempFile,
                durationMs = 1_000L,
                sampleRateHz = 16_000,
            )
            assertTrue(tempFile.isFile)
            // 44-byte WAV header + 16,000 samples * 2 bytes/sample = 32,044 bytes
            assertEquals(32_044L, tempFile.length())
            val bytes = tempFile.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun formatMarkdown_summarizesProbeCountsVisualVerdictsAndCrashBlackBox() {
        val probes = listOf(
            QaProbeResult("p1", "1. Storage", QaProbeStatus.PASS, 12L, "OK"),
            QaProbeResult("p2", "2. AI Models", QaProbeStatus.WARN, 45L, "No model yet"),
            QaProbeResult("p3", "3. Playback", QaProbeStatus.FAIL, 130L, "Playhead jumped"),
        )
        val checks = listOf(
            QaVisualCheckItem("playhead", "Playback & Playhead", QaVisualVerdict.PASS),
            QaVisualCheckItem("captions_lyrics", "Captions & Lyrics", QaVisualVerdict.BUG),
            QaVisualCheckItem("export_output", "Export Output", QaVisualVerdict.UNCHECKED),
        )
        val report = QaLabReportFormatter.formatMarkdown(
            appVersionName = "1.0.0",
            deviceSummary = "realme C53 · API 34",
            probes = probes,
            visualChecks = checks,
            userNotes = "Lyrics slightly late on chorus",
            lastCrash = "IllegalStateException: test crash",
        )
        assertTrue(report.contains("1 PASS | 1 WARN | 1 FAIL"))
        assertTrue(report.contains("- [FAIL] 3. Playback (130 ms): Playhead jumped"))
        assertTrue(report.contains("- [BUG] Captions & Lyrics"))
        assertTrue(!report.contains("Export Output"))
        assertTrue(report.contains("Lyrics slightly late on chorus"))
        assertTrue(report.contains("IllegalStateException: test crash"))
    }

    @Test
    fun visualCheckDefaults_containsAllSixCoreSignOffItems() {
        val items = QaVisualCheckDefaults.initialItems()
        assertEquals(6, items.size)
        assertEquals(6, items.map { it.id }.distinct().size)
        assertTrue(items.all { it.verdict == QaVisualVerdict.UNCHECKED })
    }

    @Test
    fun visualVerdictNext_cyclesCleanly() {
        assertEquals(QaVisualVerdict.PASS, QaVisualVerdict.UNCHECKED.next())
        assertEquals(QaVisualVerdict.BUG, QaVisualVerdict.PASS.next())
        assertEquals(QaVisualVerdict.UNCHECKED, QaVisualVerdict.BUG.next())
    }

    @Test
    fun crashBlackBox_breadcrumbRingBuffer_capsAtTenEntries() {
        for (i in 1..15) {
            QaCrashBlackBox.recordBreadcrumb("step_$i")
        }
        val snapshot = QaCrashBlackBox.recentBreadcrumbsSnapshot()
        val parts = snapshot.split(" -> ")
        assertEquals(10, parts.size)
        assertEquals("step_6", parts.first())
        assertEquals("step_15", parts.last())
    }
}
