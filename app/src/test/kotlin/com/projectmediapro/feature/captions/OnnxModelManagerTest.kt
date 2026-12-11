package com.projectmediapro.feature.captions

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertFalse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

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
    fun mergeCtcTokensToWords_stripsSenseVoiceMetadataTagsAndSkipsNegativeTimestamps() {
        val tokens = listOf("<|en|><|NEUTRAL|>", "<|Speech|>\u2581Hello", "\u2581world<|woitn|>", "\u2581ghost")
        val timestamps = floatArrayOf(0.05f, 0.40f, 1.10f, -0.50f)

        val words = ReflectiveSherpaBackend.mergeCtcTokensToWords(
            tokens = tokens,
            timestamps = timestamps,
            audioDurationSec = 2.0,
        )

        assertEquals(listOf("Hello", "world"), words.map { it.text })
        assertEquals(0.40, words[0].startSec, 0.01)
        assertEquals(1.10, words[1].startSec, 0.01)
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
            File(omniNested, "model.int8.onnx").writeText("onnx")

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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.US, it) }

    @Test
    fun allVariants_useHttpsPinnedGitHubReleaseUrlsAndValidSha256() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        for (variant in OnnxModelVariant.entries) {
            assertTrue(
                "${variant.id} must use HTTPS k2-fsa release URL",
                variant.downloadUrl.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/"),
            )
            assertTrue(
                "${variant.id} must pin a 64-hex lowercase SHA-256",
                hex64.matches(variant.expectedSha256),
            )
            assertTrue(variant.maxAllowedBytes > variant.expectedArchiveBytes)
        }
    }

    private class FakePayloadConnection(
        url: URL,
        private val payload: ByteArray,
        private val declaredLength: Long = payload.size.toLong(),
    ) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = 200
        override fun getContentLengthLong(): Long = declaredLength
        override fun getInputStream(): InputStream = ByteArrayInputStream(payload)
    }

    private fun buildTarBz2(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        BZip2CompressorOutputStream(out).use { bzOut ->
            TarArchiveOutputStream(bzOut).use { tarOut ->
                for ((name, bytes) in entries) {
                    val entry = TarArchiveEntry(name)
                    entry.size = bytes.size.toLong()
                    tarOut.putArchiveEntry(entry)
                    tarOut.write(bytes)
                    tarOut.closeArchiveEntry()
                }
                tarOut.finish()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun downloadModel_zipformerSkipsUnusedLargeFilesAndInstallsInt8Only() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_zip_skip_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/tokens.txt" to "a 1\n".toByteArray(),
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/model.int8.onnx" to "int8-weights".toByteArray(),
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/model.onnx" to "fp32-unused".toByteArray(),
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/HL.fst" to "fst-unused".toByteArray(),
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/words.txt" to "words-unused".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.ZIPFORMER_EN)
            val state = manager.state.value
            assertTrue("Expected Installed state, got $state", state is OnnxModelState.Installed)
            assertTrue((state as OnnxModelState.Installed).pinnedShaVerified)
            val zipDir = manager.resolveModelPaths().zipformerDir
            assertNotNull(zipDir)
            assertTrue(File(zipDir, "tokens.txt").isFile)
            assertTrue(File(zipDir, "model.int8.onnx").isFile)
            assertFalse("Unused FP32 model.onnx must be skipped", File(zipDir, "model.onnx").exists())
            assertFalse("Unused HL.fst must be skipped", File(zipDir, "HL.fst").exists())
            assertFalse("Unused words.txt must be skipped", File(zipDir, "words.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_zipformerRejectsArchiveMissingOnnxModelFile() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_zip_missing_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-zipformer-ctc-en-2023-10-02/tokens.txt" to "a 1\n".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.ZIPFORMER_EN)
            assertTrue("Expected Error state, got ${manager.state.value}", manager.state.value is OnnxModelState.Error)
            assertFalse(manager.isInstalled(OnnxModelVariant.ZIPFORMER_EN))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsDeclaredContentLengthAboveMaxAllowedBytes() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_zip_cap_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr ->
                    FakePayloadConnection(
                        url = URL(urlStr),
                        payload = ByteArray(0),
                        declaredLength = OnnxModelVariant.ZIPFORMER_EN.maxAllowedBytes + 1L,
                    )
                },
            )
            manager.downloadModel(OnnxModelVariant.ZIPFORMER_EN)
            assertTrue("Expected Error state, got ${manager.state.value}", manager.state.value is OnnxModelState.Error)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_parakeetInstallsWhenAllThreeTransducerFilesPresent() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_parakeet_ok_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/tokens.txt" to "\u2581hello 1\n".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/encoder.int8.onnx" to "enc".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/decoder.int8.onnx" to "dec".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/joiner.int8.onnx" to "joi".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.PARAKEET_TDT_V2_EN)
            val state = manager.state.value
            assertTrue("Expected Installed state, got $state", state is OnnxModelState.Installed)
            assertTrue((state as OnnxModelState.Installed).pinnedShaVerified)
            assertTrue(manager.isInstalled(OnnxModelVariant.PARAKEET_TDT_V2_EN))
            val parakeetDir = manager.resolveModelPaths().parakeetEnDir
            assertNotNull(parakeetDir)
            assertTrue(File(parakeetDir, "encoder.int8.onnx").isFile)
            assertTrue(File(parakeetDir, "decoder.int8.onnx").isFile)
            assertTrue(File(parakeetDir, "joiner.int8.onnx").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_parakeetRejectsArchiveMissingJoinerFile() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_parakeet_missing_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/tokens.txt" to "\u2581hello 1\n".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/encoder.int8.onnx" to "enc".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/decoder.int8.onnx" to "dec".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.PARAKEET_TDT_V2_EN)
            assertTrue("Expected Error state, got ${manager.state.value}", manager.state.value is OnnxModelState.Error)
            assertFalse(manager.isInstalled(OnnxModelVariant.PARAKEET_TDT_V2_EN))
            assertNull(manager.resolveModelPaths().parakeetEnDir)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsMissingExpectedSha256BeforeConnecting() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_no_sha_${System.nanoTime()}").apply { mkdirs() }
        var connected = false
        try {
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr ->
                    connected = true
                    FakePayloadConnection(URL(urlStr), "vad".toByteArray())
                },
                expectedSha256Provider = { null },
            )
            manager.downloadModel(OnnxModelVariant.SILERO_VAD)
            assertFalse("Must not open network connection when pinned SHA-256 is missing", connected)
            assertTrue("Expected Error state, got ${manager.state.value}", manager.state.value is OnnxModelState.Error)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsSha256MismatchAndPreservesExistingModel() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_bad_sha_${System.nanoTime()}").apply { mkdirs() }
        try {
            val existingDir = File(root, OnnxModelVariant.SILERO_VAD.id).apply { mkdirs() }
            val existingModel = File(existingDir, "silero_vad.onnx").apply { writeText("known-good") }

            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), "tampered-payload".toByteArray()) },
                expectedSha256Provider = { "a".repeat(64) },
            )
            manager.downloadModel(OnnxModelVariant.SILERO_VAD)
            val state = manager.state.value
            assertTrue("Expected Error state, got $state", state is OnnxModelState.Error)
            assertTrue((state as OnnxModelState.Error).detail.contains("SHA-256"))
            assertEquals("known-good", existingModel.readText())
            val stagingLeftovers = root.listFiles()?.filter { it.name.contains(".staging.") }.orEmpty()
            assertTrue("Staging dir must be cleaned up", stagingLeftovers.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
