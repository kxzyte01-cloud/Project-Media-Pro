package com.projectmediapro.feature.captions

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class OnnxModelManagerTest {

    private class FakeRedirectConnection(
        url: URL,
        private val location: String,
    ) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = 302
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Location", ignoreCase = true)) location else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
    }

    @Test
    fun mergeCtcTokensToWords_mergesSentencePieceSubwordsAndClampsDuration() {
        val tokens = listOf("\u2581Mid", "night", "\u2581high", "way ", "<blank>", "lights")
        val timestamps = floatArrayOf(0.50f, 0.72f, 1.10f, 1.35f, 1.60f, 2.95f)

        val words = ReflectiveSherpaBackend.mergeCtcTokensToWords(
            tokens = tokens,
            timestamps = timestamps,
            audioDurationSec = 3.0,
        )

        assertEquals(listOf("Midnight", "highway", "lights"), words.map { it.text })
        assertEquals(0.50, words[0].startSec, 0.01)
        assertEquals(1.10, words[1].startSec, 0.01)
        assertEquals(2.95, words[2].startSec, 0.01)
        assertTrue("End timestamp must not wildly overshoot audioDurationSec", words[2].endSec <= 3.07)
    }

    @Test
    fun resolveModelPaths_detectsDirectAndNestedExtractedModels() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_mgr_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = OnnxModelManager(modelsDirectory = root)
            val vadDir = manager.variantDir(OnnxModelVariant.SILERO_VAD).apply { mkdirs() }
            File(vadDir, "silero_vad.onnx").writeText("vad")

            val omniNested = File(manager.variantDir(OnnxModelVariant.OMNILINGUAL_300M), "sherpa-onnx-omnilingual").apply { mkdirs() }
            File(omniNested, "tokens.txt").writeText("a 1\n")

            manager.refreshState()
            val paths = manager.resolveModelPaths()
            assertNotNull(paths.sileroVadFile)
            assertNotNull(paths.omnilingualDir)
            assertNull(paths.englishMfaDir)
            assertTrue(OnnxModelVariant.SILERO_VAD in manager.installedVariants.value)
            assertTrue(OnnxModelVariant.OMNILINGUAL_300M in manager.installedVariants.value)

            manager.deleteModelAwait(OnnxModelVariant.SILERO_VAD)
            assertNull(manager.resolveModelPaths().sileroVadFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsHttpsToHttpRedirectDowngrade() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_http_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr ->
                    FakeRedirectConnection(URL(urlStr), "http:/" + "/insecure.example.com/model.onnx")
                },
            )
            manager.downloadModel(OnnxModelVariant.SILERO_VAD)
            val state = manager.state.value
            assertTrue("Expected Error state on HTTP downgrade, got $state", state is OnnxModelState.Error)
            assertNull(manager.resolveModelPaths().sileroVadFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun buildDecodeWindows_splitsLongAudioInto12sChunksAndMergesShortGaps() {
        val sr = 16_000
        // 1. Short gap (0.5s) within 12s cap merges into a single window
        val merged = ReflectiveSherpaBackend.buildDecodeWindows(
            totalSamples = sr * 15,
            voicedSegments = listOf(
                VoicedSampleSegment(0, sr * 4),
                VoicedSampleSegment(sr * 4 + sr / 2, sr * 9),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(0, merged[0].startSample)
        assertEquals(sr * 9, merged[0].endSample)

        // 2. Long 45s voiced span splits into non-overlapping <= 12s windows
        val windows = ReflectiveSherpaBackend.buildDecodeWindows(
            totalSamples = sr * 50,
            voicedSegments = listOf(
                VoicedSampleSegment(0, sr * 14),
                VoicedSampleSegment(sr * 10, sr * 45), // overlapping input must not duplicate audio
            ),
        )
        assertTrue("Expected at least 4 chunks for 45s voiced audio, got ${windows.size}", windows.size >= 4)
        for (i in windows.indices) {
            val w = windows[i]
            assertTrue(
                "Chunk exceeded 12s cap: ${w.endSample - w.startSample}",
                w.endSample - w.startSample <= ReflectiveSherpaBackend.MAX_ASR_CHUNK_SAMPLES,
            )
            if (i > 0) {
                assertTrue("Windows must not overlap", w.startSample >= windows[i - 1].endSample)
            }
        }
    }

    @Test
    fun allVariants_useHttpsPinnedGitHubReleaseUrls() {
        for (variant in OnnxModelVariant.entries) {
            assertTrue(
                "${variant.id} must use HTTPS k2-fsa release URL",
                variant.downloadUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/"),
            )
            assertTrue(variant.maxAllowedBytes > variant.expectedArchiveBytes)
        }
    }
}
