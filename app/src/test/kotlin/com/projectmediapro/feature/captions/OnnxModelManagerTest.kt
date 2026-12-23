package com.projectmediapro.feature.captions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
        val allowedPrefixes = listOf(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/",
            "https://storage.googleapis.com/ailia-models/",
        )
        for (variant in OnnxModelVariant.entries) {
            assertTrue(
                "${variant.id} must use an allowlisted HTTPS model release URL",
                allowedPrefixes.any { variant.downloadUrl.startsWith(it) },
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
    fun downloadModel_omnilingualRejectsArchiveMissingOnnxModelFile() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_omni_missing_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8/tokens.txt" to "a 1\n".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.OMNILINGUAL_300M)
            assertTrue("Expected Error state, got ${manager.state.value}", manager.state.value is OnnxModelState.Error)
            assertFalse(manager.isInstalled(OnnxModelVariant.OMNILINGUAL_300M))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsDeclaredContentLengthAboveMaxAllowedBytes() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_omni_cap_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr ->
                    FakePayloadConnection(
                        url = URL(urlStr),
                        payload = ByteArray(0),
                        declaredLength = OnnxModelVariant.OMNILINGUAL_300M.maxAllowedBytes + 1L,
                    )
                },
            )
            manager.downloadModel(OnnxModelVariant.OMNILINGUAL_300M)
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

    @Test
    fun deleteModelAwait_signalsSherpaNativeLockAbortAndWaitsForActiveInference() {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_lock_${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = OnnxModelManager(modelsDirectory = root)
            val vadDir = manager.variantDir(OnnxModelVariant.SILERO_VAD).apply { mkdirs() }
            File(vadDir, "silero_vad.onnx").writeText("vad")

            val enteredInference = CountDownLatch(1)
            val inferenceExited = AtomicBoolean(false)
            val sawAbortInInference = AtomicBoolean(false)
            val deleteSawInferenceStillRunning = AtomicBoolean(false)

            val inferenceThread = Thread {
                SherpaNativeLock.withInferenceLock {
                    enteredInference.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (!SherpaNativeLock.isAbortRequested() && System.nanoTime() < deadline) {
                        Thread.sleep(5)
                    }
                    sawAbortInInference.set(SherpaNativeLock.isAbortRequested())
                    Thread.sleep(25)
                    inferenceExited.set(true)
                }
            }
            inferenceThread.start()
            assertTrue("Inference thread must acquire read lock", enteredInference.await(3, TimeUnit.SECONDS))

            runBlocking {
                manager.deleteModelAwait(OnnxModelVariant.SILERO_VAD)
                if (!inferenceExited.get()) {
                    deleteSawInferenceStillRunning.set(true)
                }
            }
            inferenceThread.join(3_000L)

            assertTrue("Inference must observe SherpaNativeLock.isAbortRequested()", sawAbortInInference.get())
            assertTrue("Inference thread must have exited before delete completed", inferenceExited.get())
            assertFalse("deleteModelAwait must not finish while inference holds read lock", deleteSawInferenceStillRunning.get())
            assertFalse("pendingMutations must return to 0 after delete", SherpaNativeLock.isAbortRequested())
            assertNull(manager.resolveModelPaths().sileroVadFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsExcessiveHttpsRedirects() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_redir_cap_${System.nanoTime()}").apply { mkdirs() }
        val hops = AtomicInteger(0)
        try {
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr ->
                    val nextHop = hops.incrementAndGet()
                    FakeRedirectConnection(
                        URL(urlStr),
                        "https://github.com/k2-fsa/sherpa-onnx/releases/download/hop-$nextHop/silero_vad.onnx",
                    )
                },
            )
            manager.downloadModel(OnnxModelVariant.SILERO_VAD)
            val state = manager.state.value
            assertTrue("Expected Error state on redirect loop, got $state", state is OnnxModelState.Error)
            assertEquals("Redirect loop must stop after MAX_REDIRECTS + 1 hops", 6, hops.get())
            assertNull(manager.resolveModelPaths().sileroVadFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_rejectsTarSlipPathTraversalEntry() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_tarslip_${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = buildTarBz2(
                mapOf(
                    "../escaped_tarslip.txt" to "malicious".toByteArray(),
                    "sherpa-onnx-omnilingual/tokens.txt" to "a 1\n".toByteArray(),
                    "sherpa-onnx-omnilingual/model.int8.onnx" to "onnx".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                expectedSha256Provider = { sha256Hex(archive) },
            )
            manager.downloadModel(OnnxModelVariant.OMNILINGUAL_300M)
            val state = manager.state.value
            assertTrue("Expected Error state on tar-slip entry, got $state", state is OnnxModelState.Error)
            assertEquals("Model download blocked by security check.", (state as OnnxModelState.Error).detail)
            assertFalse("Tar-slip file must never be written outside staging dir", File(root, "escaped_tarslip.txt").exists())
            assertFalse(manager.isInstalled(OnnxModelVariant.OMNILINGUAL_300M))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadModel_senseVoiceValidatesOnnxPresenceAndResolvesSenseVoiceDir() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_sv_${System.nanoTime()}").apply { mkdirs() }
        try {
            val incompleteArchive = buildTarBz2(
                mapOf("sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17/tokens.txt" to "a 1\n".toByteArray()),
            )
            val incompleteMgr = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), incompleteArchive) },
                expectedSha256Provider = { sha256Hex(incompleteArchive) },
            )
            incompleteMgr.downloadModel(OnnxModelVariant.SENSE_VOICE_SMALL_INT8)
            assertTrue(incompleteMgr.state.value is OnnxModelState.Error)
            assertFalse(incompleteMgr.isInstalled(OnnxModelVariant.SENSE_VOICE_SMALL_INT8))
            assertNull(incompleteMgr.resolveModelPaths().senseVoiceDir)

            val validArchive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17/tokens.txt" to "a 1\n".toByteArray(),
                    "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17/model.int8.onnx" to "onnx-bytes".toByteArray(),
                ),
            )
            val validMgr = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), validArchive) },
                expectedSha256Provider = { sha256Hex(validArchive) },
            )
            validMgr.downloadModel(OnnxModelVariant.SENSE_VOICE_SMALL_INT8)
            assertTrue(validMgr.state.value is OnnxModelState.Installed)
            assertTrue(validMgr.isInstalled(OnnxModelVariant.SENSE_VOICE_SMALL_INT8))
            assertNotNull(validMgr.resolveModelPaths().senseVoiceDir)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeCtcTokensToWords_splitsSenseVoiceCjkCharactersAndAttachesClosingPunctuationOnly() {
        val tokens = listOf("<|zh|>", "<|NEUTRAL|>", "<|Speech|>", "<|withitn|>", "你", "好", "，", "「", "世", "界", "」")
        val timestamps = floatArrayOf(0.00f, 0.02f, 0.04f, 0.06f, 0.20f, 0.45f, 0.65f, 0.85f, 0.90f, 1.15f, 1.35f)

        val words = ReflectiveSherpaBackend.mergeCtcTokensToWords(
            tokens = tokens,
            timestamps = timestamps,
            audioDurationSec = 2.0,
        )

        assertEquals(listOf("你", "好，", "「", "世", "界」"), words.map { it.text })
        assertEquals(0.20, words[0].startSec, 0.01)
        assertEquals(0.45, words[1].startSec, 0.01)
        assertEquals(0.90, words[3].startSec, 0.01)
        assertEquals(1.15, words[4].startSec, 0.01)

        assertEquals("en", ReflectiveSherpaBackend.mapSenseVoiceLanguage("en-US"))
        assertEquals("ja", ReflectiveSherpaBackend.mapSenseVoiceLanguage("ja_JP"))
        assertEquals("yue", ReflectiveSherpaBackend.mapSenseVoiceLanguage("yue"))
        assertEquals("", ReflectiveSherpaBackend.mapSenseVoiceLanguage("cjk"))
        assertEquals("", ReflectiveSherpaBackend.mapSenseVoiceLanguage("auto"))
    }

    @Test
    fun countingInputStream_tracksReadAndSkipWithMonotonicThrottledPercent() {
        val payload = ByteArray(1000) { (it % 251).toByte() }
        val reported = mutableListOf<Int>()
        OnnxModelManager.CountingInputStream(
            delegate = ByteArrayInputStream(payload),
            totalBytes = payload.size.toLong(),
            onPercentChanged = { reported.add(it) },
        ).use { stream ->
            assertFalse("CountingInputStream must disable mark/reset to keep byte counts accurate", stream.markSupported())
            assertTrue(stream.read() >= 0) // 1 byte -> 0%
            assertEquals(199L, stream.skip(199L)) // 200 bytes -> 20%
            val buf = ByteArray(400)
            assertEquals(400, stream.read(buf, 0, 400)) // 600 bytes -> 60%
            assertEquals(400, stream.read(buf)) // 1000 bytes -> 99% (clamped)
            assertEquals(-1, stream.read()) // EOF must not advance count
            assertEquals(1000L, stream.bytesRead)
        }
        assertEquals(listOf(0, 20, 60, 99), reported)
    }

    @Test
    fun downloadModel_parakeetTarBz2ReportsIncrementalExtractingProgress() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "onnx_extract_prog_${System.nanoTime()}").apply { mkdirs() }
        try {
            // Seeded incompressible payload (~32 KB) guarantees multiple 8 KB BufferedInputStream reads during bzip2 extraction.
            val encoderBytes = ByteArray(32_768).also { java.util.Random(42L).nextBytes(it) }
            val archive = buildTarBz2(
                mapOf(
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/tokens.txt" to "\u2581hello 1\n".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/encoder.int8.onnx" to encoderBytes,
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/decoder.int8.onnx" to "dec".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/joiner.int8.onnx" to "joi".toByteArray(),
                ),
            )
            val manager = OnnxModelManager(
                modelsDirectory = root,
                connectionFactory = { urlStr -> FakePayloadConnection(URL(urlStr), archive) },
                ioDispatcher = Dispatchers.Unconfined,
                expectedSha256Provider = { sha256Hex(archive) },
            )
            val extractingPercents = mutableListOf<Int>()
            val collectorJob = launch(Dispatchers.Unconfined) {
                manager.state.collect { st ->
                    if (st is OnnxModelState.Downloading && st.stageLabel == "Extracting") {
                        extractingPercents.add(st.percent)
                    }
                }
            }
            try {
                manager.downloadModel(OnnxModelVariant.PARAKEET_TDT_V2_EN)
            } finally {
                collectorJob.cancel()
            }
            assertTrue(manager.state.value is OnnxModelState.Installed)
            assertTrue(manager.isInstalled(OnnxModelVariant.PARAKEET_TDT_V2_EN))
            assertTrue(
                "Expected Extracting stage to emit 0%, intermediate 1..98%, and advance monotonically, got $extractingPercents",
                extractingPercents.size >= 3 &&
                    extractingPercents.first() == 0 &&
                    extractingPercents.any { it in 1..98 } &&
                    extractingPercents.last() > 0,
            )
            for (i in 1 until extractingPercents.size) {
                assertTrue(
                    "Extracting progress must be monotonic: $extractingPercents",
                    extractingPercents[i] >= extractingPercents[i - 1],
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
