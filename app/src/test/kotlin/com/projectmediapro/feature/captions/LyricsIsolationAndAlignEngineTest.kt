package com.projectmediapro.feature.captions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LyricsIsolationAndAlignEngineTest {

    @Test
    fun applyVoicedRegionsInPlace_zerosInstrumentalSoloAndPreservesSampleIndices() {
        val sampleRate = 16_000
        // 4 seconds total: 0-1s vocals, 1-3s guitar solo, 3-4s vocals
        val samples = FloatArray(sampleRate * 4) { 0.5f }
        val voiced = listOf(
            VoicedSampleSegment(startSample = 0, endSample = sampleRate),
            VoicedSampleSegment(startSample = sampleRate * 3, endSample = sampleRate * 4),
        )

        val result = SoloMaskingAndAlignmentMath.applyVoicedRegionsInPlace(
            monoSamples = samples,
            voicedSegments = voiced,
            sampleRateHz = sampleRate,
            fadeMs = 10,
        )

        assertEquals(sampleRate * 4, result.totalSamples)
        assertEquals(sampleRate * 2, result.voicedSamples)
        assertEquals(0.5f, result.maskedSoloRatio, 0.001f)
        // Instrumental solo (middle of 1-3s) must be strictly zeroed while keeping array length intact
        assertEquals(0f, samples[sampleRate * 2], 0.0001f)
        // Mid-point of second vocal section (3.5s) remains untouched at exact original index
        assertEquals(0.5f, samples[(sampleRate * 3.5).toInt()], 0.0001f)
    }

    @Test
    fun alignPastedLyricsToTimedTokens_locksEnglishAndHindiWithoutInventingWords() {
        val pasted = listOf("Sing", "us", "a", "song", "तुम्हारी", "यादें")
        val ctcTokens = listOf(
            TimedAcousticToken("sing", 1.0, 1.4),
            TimedAcousticToken("us", 1.45, 1.7),
            TimedAcousticToken("wrong_hallucination", 1.75, 1.9),
            TimedAcousticToken("song", 2.0, 2.5),
            TimedAcousticToken("तुम्हारी", 4.0, 4.7),
            TimedAcousticToken("यादें", 4.8, 5.4),
        )

        val aligned = SoloMaskingAndAlignmentMath.alignPastedLyricsToTimedTokens(
            pastedWords = pasted,
            acousticTokens = ctcTokens,
            audioDurationUs = 6_000_000L,
        )

        assertEquals(pasted, aligned.map { it.text })
        assertEquals(1_000_000L, aligned[0].startUs)
        assertEquals(2_000_000L, aligned[3].startUs)
        assertEquals(4_000_000L, aligned[4].startUs)
        for (i in 1 until aligned.size) {
            assertTrue("Timestamps must be strictly monotonic", aligned[i].startUs >= aligned[i - 1].endUs)
        }
    }

    @Test
    fun alignPastedLyricsToTimedTokens_distinguishesHindiMatrasAndHandlesOvershootingAudioDuration() {
        val pasted = listOf("काम", "किम")
        val ctcTokens = listOf(
            TimedAcousticToken("किम", 0.5, 0.8),
            TimedAcousticToken("काम", 1.0, 1.4),
            TimedAcousticToken("किम", 1.6, 2.0),
        )

        // Intentionally pass audioDurationUs = 0L to verify coerceIn never throws IllegalArgumentException
        val aligned = SoloMaskingAndAlignmentMath.alignPastedLyricsToTimedTokens(
            pastedWords = pasted,
            acousticTokens = ctcTokens,
            audioDurationUs = 0L,
        )

        assertEquals(pasted, aligned.map { it.text })
        assertEquals(1_000_000L, aligned[0].startUs)
        assertEquals(1_600_000L, aligned[1].startUs)
    }

    @Test
    fun engine_lyricsAuto_runsTwoPassOmnilingualThenMfaWordSnap() = runBlocking {
        val fakeDir = createTempDirCompat("sherpa_fake_models")
        try {
            val vadFile = File(fakeDir, "silero_vad.onnx").apply { writeText("stub") }
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = stereo
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))

                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ) = listOf(
                    TimedAcousticToken("Midnight", 0.5, 1.2),
                    TimedAcousticToken("highway", 1.3, 2.0),
                )

            }

            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 3) { 0.2f }, FloatArray(44_100 * 3) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p1",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO),
                modelPaths = SherpaModelPaths(
                    spleeterDir = fakeDir,
                    sileroVadFile = vadFile,
                    omnilingualDir = fakeDir,
                ),
            )

            assertTrue(result.usedVocalSeparation)
            assertTrue(result.usedSileroVad)
            assertEquals("asr_omnilingual_ctc", result.alignmentMethod)
            assertEquals(2, result.document.rawWords.size)
            assertEquals(500_000L, result.document.rawWords[0].startUs)
        } finally {
            fakeDir.deleteRecursively()
        }
    }

    @Test
    fun engine_pastedHindiLyrics_routesToOmnilingualCtcAnchorInsteadOfEnglishMfa() = runBlocking {
        val fakeDir = createTempDirCompat("sherpa_hindi_models")
        try {
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = stereo
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) = null
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ) = listOf(
                    TimedAcousticToken("तुम्हारी", 0.8, 1.5),
                    TimedAcousticToken("यादें", 1.6, 2.3),
                )
            }

            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 3) { 0.2f }, FloatArray(44_100 * 3) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p2",
                stereo = stereo,
                config = LyricsEngineConfig(
                    mode = LyricsPipelineMode.LYRICS_PASTED_SYNC,
                    pastedLyrics = "[Chorus]\nतुम्हारी यादें ×2",
                ),
                modelPaths = SherpaModelPaths(
                    omnilingualDir = fakeDir,
                ),
            )

            assertEquals("pasted_ctc_anchor_omnilingual_ctc", result.alignmentMethod)
            assertEquals(listOf("तुम्हारी", "यादें"), result.document.rawWords.map { it.text })
        } finally {
            fakeDir.deleteRecursively()
        }
    }

    @Test(expected = CancellationException::class)
    fun engine_rethrowsCancellationExceptionCleanly() = runBlocking {
        val fakeDir = createTempDirCompat("sherpa_cancel")
        try {
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File): StereoAudioBuffer? {
                    throw CancellationException("User cancelled")
                }

                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) = null
                override suspend fun transcribeOffline(mono16k: FloatArray, modelDir: File, modelKind: SherpaAsrModelKind, voicedSegments: List<VoicedSampleSegment>, onChunkProgress: ((Int) -> Unit)?) = null
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100) { 0.1f }, FloatArray(44_100) { 0.1f }, 44_100)
            engine.processStereoBuffer(
                projectId = "p3",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO),
                modelPaths = SherpaModelPaths(spleeterDir = fakeDir),
            )
            Unit
        } finally {
            fakeDir.deleteRecursively()
        }
    }

    @Test
    fun engine_lyricsAuto_englishHintFallsBackToOmnilingualWhenParakeetMissing() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_lang_pref")
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            var usedKind: SherpaAsrModelKind? = null
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken> {
                    usedKind = modelKind
                    return listOf(TimedAcousticToken("hello", 0.2, 0.8), TimedAcousticToken("world", 0.9, 1.4))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p-en",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "en"),
                modelPaths = SherpaModelPaths(omnilingualDir = omniDir),
            )
            assertEquals(SherpaAsrModelKind.OMNILINGUAL_CTC, usedKind)
            assertEquals(listOf("hello", "world"), result.document.rawWords.map { it.text })
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    @Test
    fun engine_lyricsAuto_englishHintPrefersParakeetOverOmnilingual() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_parakeet_pref")
        val parakeetDir = File(fakeRoot, "parakeet").apply { mkdirs() }
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            var usedKind: SherpaAsrModelKind? = null
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken> {
                    usedKind = modelKind
                    return listOf(TimedAcousticToken("Midnight", 0.2, 0.8), TimedAcousticToken("echoes", 0.9, 1.4))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p-parakeet",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "en"),
                modelPaths = SherpaModelPaths(omnilingualDir = omniDir, parakeetEnDir = parakeetDir),
            )
            assertEquals(SherpaAsrModelKind.PARAKEET_TDT_EN, usedKind)
            assertEquals("asr_parakeet_tdt_en", result.alignmentMethod)
            assertEquals(listOf("Midnight", "echoes"), result.document.rawWords.map { it.text })
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    @Test
    fun engine_lyricsAuto_fallsBackToOmnilingualWhenParakeetReturnsNullOnOom() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_parakeet_fallback")
        val parakeetDir = File(fakeRoot, "parakeet").apply { mkdirs() }
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            val attempted = mutableListOf<SherpaAsrModelKind>()
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken>? {
                    attempted.add(modelKind)
                    return if (modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) {
                        null
                    } else {
                        listOf(TimedAcousticToken("backup", 0.2, 0.7), TimedAcousticToken("lyrics", 0.8, 1.3))
                    }
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p-fallback",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "en"),
                modelPaths = SherpaModelPaths(omnilingualDir = omniDir, parakeetEnDir = parakeetDir),
            )
            assertEquals(listOf(SherpaAsrModelKind.PARAKEET_TDT_EN, SherpaAsrModelKind.OMNILINGUAL_CTC), attempted)
            assertEquals("asr_omnilingual_ctc", result.alignmentMethod)
            assertEquals(listOf("backup", "lyrics"), result.document.rawWords.map { it.text })
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    @Test
    fun filterEnglishHallucinations_stripsCjkAndMixedTokensButKeepsEnglishContractionsAndNumbers() {
        val mixed = listOf(
            TimedAcousticToken("我爱你", 0.1, 0.5),
            TimedAcousticToken("don't", 0.6, 1.0),
            TimedAcousticToken("2025年", 1.0, 1.2),
            TimedAcousticToken("a我", 1.2, 1.4),
            TimedAcousticToken("100", 1.4, 1.6),
            TimedAcousticToken("midnight", 1.7, 2.2),
        )
        val filtered = SoloMaskingAndAlignmentMath.filterEnglishHallucinations(mixed)
        assertEquals(listOf("don't", "100", "midnight"), filtered.map { it.text })
    }

    @Test
    fun engine_pastedHindiLyricsWithEnglishDefaultHint_routesToOmnilingualInsteadOfEnglishMfa() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_pasted_hindi")
        val parakeetDir = File(fakeRoot, "parakeet").apply { mkdirs() }
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            var usedKind: SherpaAsrModelKind? = null
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken> {
                    usedKind = modelKind
                    return listOf(TimedAcousticToken("तुम्हारी", 0.3, 0.9), TimedAcousticToken("यादें", 1.0, 1.5))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p-hi",
                stereo = stereo,
                config = LyricsEngineConfig(
                    mode = LyricsPipelineMode.LYRICS_PASTED_SYNC,
                    pastedLyrics = "तुम्हारी यादें",
                    languageHint = "en",
                ),
                modelPaths = SherpaModelPaths(omnilingualDir = omniDir, parakeetEnDir = parakeetDir),
            )
            assertEquals(SherpaAsrModelKind.OMNILINGUAL_CTC, usedKind)
            assertEquals(listOf("तुम्हारी", "यादें"), result.document.rawWords.map { it.text })
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    @Test
    fun preprocessVocalsForAsr_handlesEmptyNanAndZeroMaskedSolosWithoutClipping() {
        assertEquals(0, SoloMaskingAndAlignmentMath.preprocessVocalsForAsr(FloatArray(0), 16_000).size)
        val input = FloatArray(16_000) { i ->
            when {
                i == 10 -> Float.NaN
                i == 11 -> Float.POSITIVE_INFINITY
                i < 8_000 -> 0f // 50% zero-masked solo
                else -> kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / 16_000.0).toFloat() * 0.12f
            }
        }
        val out = SoloMaskingAndAlignmentMath.preprocessVocalsForAsr(input, 16_000)
        assertEquals(input.size, out.size)
        assertTrue(out.all { it.isFinite() && it in -1f..1f })
        assertTrue("Active vocal peak must not hard-clip to 1.0", out.maxOf { kotlin.math.abs(it) } < 0.95f)
    }


    @Test
    fun padAndMergeSegments_expandsAndClampsWithinTrackBounds() {
        val padded = SoloMaskingAndAlignmentMath.padAndMergeSegments(
            segments = listOf(
                VoicedSampleSegment(1_000, 16_000),
                VoicedSampleSegment(20_000, 31_000),
            ),
            maxSamples = 32_000,
            sampleRateHz = 16_000,
            padMs = 350,
        )
        assertEquals(1, padded.size)
        assertEquals(0, padded[0].startSample)
        assertEquals(32_000, padded[0].endSample)
    }

    @Test
    fun engine_lyricsAuto_fallsBackWhenSileroVadDropsMostOfMusicMix() = runBlocking {
        val fakeDir = createTempDirCompat("sherpa_vad_fallback")
        try {
            val vadFile = File(fakeDir, "silero_vad.onnx").apply { writeText("stub") }
            val parakeetDir = File(fakeDir, "parakeet").apply { mkdirs() }
            var receivedSegments: List<VoicedSampleSegment> = emptyList()
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                // Simulate speech-only Silero VAD returning only 10% of an active 4-second song
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, 1_600))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken> {
                    receivedSegments = voicedSegments
                    return listOf(TimedAcousticToken("no", 0.5, 1.0), TimedAcousticToken("surprises", 1.1, 2.0))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(
                left = FloatArray(44_100 * 4) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 330.0 * i / 44_100.0).toFloat() * 0.25f },
                right = FloatArray(44_100 * 4) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 330.0 * i / 44_100.0).toFloat() * 0.25f },
                sampleRateHz = 44_100,
            )
            val result = engine.processStereoBuffer(
                projectId = "p-vad-guard",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "en"),
                modelPaths = SherpaModelPaths(sileroVadFile = vadFile, parakeetEnDir = parakeetDir),
            )
            assertTrue("Should fall back when Silero VAD drops >65% of active song", !result.usedSileroVad)
            val covered = receivedSegments.sumOf { it.endSample - it.startSample }
            assertTrue("Fallback must preserve >80% of active singing", covered > 16_000 * 3)
        } finally {
            fakeDir.deleteRecursively()
        }
    }

    @Test
    fun buildDecodeWindows_seeksLowestEnergyTroughInsteadOfHardCutting() {
        val sr = 16_000
        val total = sr * 15
        // Full 15s tone with a quiet breath trough at 10.5s-10.7s inside the 12s window's tail
        val samples = FloatArray(total) { i ->
            if (i in (sr * 105 / 10)..(sr * 107 / 10)) 0.001f else 0.4f
        }
        val windows = ReflectiveSherpaBackend.buildDecodeWindows(
            totalSamples = total,
            voicedSegments = listOf(VoicedSampleSegment(0, total)),
            maxChunkSamples = sr * 12,
            samples = samples,
        )
        assertEquals(2, windows.size)
        assertTrue(
            "First window should split inside the 10.5s-10.7s trough, got ${windows[0].endSample}",
            windows[0].endSample in (sr * 104 / 10)..(sr * 108 / 10),
        )
        assertEquals(windows[0].endSample, windows[1].startSample)
        assertEquals(total, windows[1].endSample)
    }

    @Test
    fun chunkedVocalIsolation_preservesContinuousSignalAcrossOverlappedSeams() {
        val sr = 4_000
        val total = sr * 7 // 7 seconds across 2s chunks with 25% overlap
        val left = FloatArray(total) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 220.0 * i / sr).toFloat() * 0.4f }
        val right = FloatArray(total) { i -> kotlin.math.cos(2.0 * kotlin.math.PI * 220.0 * i / sr).toFloat() * 0.4f }
        val progressSteps = mutableListOf<Int>()

        val result = VocalIsolationChunkedProcessor.separateStereoChunked(
            stereo = StereoAudioBuffer(left, right, sr),
            config = VocalIsolationChunkedProcessor.ChunkConfig(
                segmentSeconds = 2f,
                overlapRatio = 0.25f,
                transitionPower = 1.5f,
                edgePadSeconds = 0.25f,
                vocalGainCompensation = 1.0f,
            ),
            onProgress = { progressSteps.add(it) },
            processChunk = { l, r, s -> StereoAudioBuffer(l.copyOf(), r.copyOf(), s) },
        )

        val isolated = requireNotNull(result) { "Chunked separation should succeed" }
        assertEquals(total, isolated.left.size)
        assertEquals(100, progressSteps.last())
        var maxErr = 0f
        for (i in 0 until total) {
            maxErr = kotlin.math.max(maxErr, kotlin.math.abs(isolated.left[i] - left[i]))
            maxErr = kotlin.math.max(maxErr, kotlin.math.abs(isolated.right[i] - right[i]))
        }
        assertTrue("Overlap-add should preserve signal seamlessly (maxErr=$maxErr)", maxErr < 1e-4f)
    }

    @Test
    fun chunkedVocalIsolation_softLimiterClampsPeaksAndNonFinite() {
        assertEquals(0f, VocalIsolationChunkedProcessor.softLimitSample(Float.NaN), 0f)
        assertEquals(0f, VocalIsolationChunkedProcessor.softLimitSample(Float.POSITIVE_INFINITY), 0f)
        val limited = VocalIsolationChunkedProcessor.softLimitSample(1.8f)
        assertTrue("Peak above knee must be softly limited within (0.92, 1.0), got $limited", limited in 0.92f..1.0f)
    }

    @Test
    fun engine_prefersUvrWhenSelectedAndFallsBackToSpleeter() = runBlocking {
        val spleeterDir = createTempDirCompat("spleeter_test")
        val uvrFile = File(spleeterDir, "UVR_MDXNET_9482.onnx").apply { writeBytes(ByteArray(16)) }
        try {
            var uvrCalled = false
            var spleeterCalled = false
            var failUvr = false
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override fun isSourceSeparationSupported() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File): StereoAudioBuffer? {
                    spleeterCalled = true
                    return stereo
                }
                override suspend fun separateVocalsUvr(
                    stereo: StereoAudioBuffer,
                    uvrModelFile: File,
                    enableStudioPass: Boolean,
                    onProgress: ((Int) -> Unit)?,
                ): StereoAudioBuffer? {
                    uvrCalled = true
                    if (failUvr) return null
                    onProgress?.invoke(100)
                    return stereo
                }
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) = null
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ) = listOf(TimedAcousticToken("hello", 0.2, 0.6))
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100) { 0.2f }, FloatArray(44_100) { 0.2f }, 44_100)
            val paths = SherpaModelPaths(
                spleeterDir = spleeterDir,
                uvrModelFile = uvrFile,
                preferUvrVocalIsolation = true,
                parakeetEnDir = spleeterDir,
            )

            // 1. UVR preferred & succeeds -> Spleeter skipped
            val resUvr = engine.processStereoBuffer(
                projectId = "p_uvr",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO),
                modelPaths = paths,
            )
            assertTrue("UVR should be invoked when preferUvrVocalIsolation=true", uvrCalled)
            assertTrue("Spleeter should not run when UVR succeeded", !spleeterCalled)
            assertTrue("Result should mark usedVocalSeparation=true", resUvr.usedVocalSeparation)

            // 2. UVR fails -> cleanly falls back to Spleeter
            uvrCalled = false
            spleeterCalled = false
            failUvr = true
            val resFallback = engine.processStereoBuffer(
                projectId = "p_fallback",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO),
                modelPaths = paths,
            )
            assertTrue("UVR should be attempted first", uvrCalled)
            assertTrue("Spleeter fallback should run when UVR returns null", spleeterCalled)
            assertTrue("Fallback result should still mark usedVocalSeparation=true", resFallback.usedVocalSeparation)
        } finally {
            spleeterDir.deleteRecursively()
        }
    }

    @Test
    fun engine_lyricsAuto_routesSenseVoicePriorityForCjkEnglishAndAuto() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_sensevoice_routing")
        val parakeetDir = File(fakeRoot, "parakeet").apply { mkdirs() }
        val senseVoiceDir = File(fakeRoot, "sensevoice").apply { mkdirs() }
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            val attempted = mutableListOf<SherpaAsrModelKind>()
            var failParakeet = false
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken>? {
                    attempted.add(modelKind)
                    if (failParakeet && modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) return null
                    return listOf(TimedAcousticToken("hello", 0.2, 0.7))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val allPaths = SherpaModelPaths(
                parakeetEnDir = parakeetDir,
                senseVoiceDir = senseVoiceDir,
                omnilingualDir = omniDir,
            )

            // 1. CJK / Japanese hint prefers SenseVoice directly
            val cjkRes = engine.processStereoBuffer(
                projectId = "p-cjk",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "ja-JP"),
                modelPaths = allPaths,
            )
            assertEquals(listOf(SherpaAsrModelKind.SENSE_VOICE), attempted)
            assertEquals("asr_sense_voice", cjkRes.alignmentMethod)

            // 2. English hint falls back from Parakeet to SenseVoice before Omnilingual
            attempted.clear()
            failParakeet = true
            val enFallback = engine.processStereoBuffer(
                projectId = "p-en-sv",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.LYRICS_AUTO, languageHint = "en"),
                modelPaths = allPaths,
            )
            assertEquals(listOf(SherpaAsrModelKind.PARAKEET_TDT_EN, SherpaAsrModelKind.SENSE_VOICE), attempted)
            assertEquals("asr_sense_voice", enFallback.alignmentMethod)

            // 3. Auto hint with only SenseVoice installed uses SenseVoice cleanly
            attempted.clear()
            failParakeet = false
            val autoOnlySv = engine.processStereoBuffer(
                projectId = "p-auto-sv",
                stereo = stereo,
                config = LyricsEngineConfig(mode = LyricsPipelineMode.CAPTIONS_SPEECH, languageHint = "auto"),
                modelPaths = SherpaModelPaths(senseVoiceDir = senseVoiceDir),
            )
            assertEquals(listOf(SherpaAsrModelKind.SENSE_VOICE), attempted)
            assertEquals("asr_sense_voice", autoOnlySv.alignmentMethod)
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    @Test
    fun engine_pastedJapaneseLyricsWithDefaultEnglishHint_routesToSenseVoice() = runBlocking {
        val fakeRoot = createTempDirCompat("sherpa_pasted_jp")
        val parakeetDir = File(fakeRoot, "parakeet").apply { mkdirs() }
        val senseVoiceDir = File(fakeRoot, "sensevoice").apply { mkdirs() }
        val omniDir = File(fakeRoot, "omni").apply { mkdirs() }
        try {
            var usedKind: SherpaAsrModelKind? = null
            val backend = object : SherpaBackend {
                override fun isNativeRuntimeAvailable() = true
                override suspend fun separateVocals(stereo: StereoAudioBuffer, spleeterModelDir: File) = null
                override suspend fun detectVoicedSegments(mono16k: FloatArray, sileroVadFile: File) =
                    listOf(VoicedSampleSegment(0, mono16k.size))
                override suspend fun transcribeOffline(
                    mono16k: FloatArray,
                    modelDir: File,
                    modelKind: SherpaAsrModelKind,
                    voicedSegments: List<VoicedSampleSegment>,
                    onChunkProgress: ((Int) -> Unit)?,
                ): List<TimedAcousticToken> {
                    usedKind = modelKind
                    return listOf(TimedAcousticToken("夜空", 0.2, 0.7), TimedAcousticToken("光る", 0.8, 1.3))
                }
            }
            val engine = LyricsIsolationAndAlignEngine(sherpaBackend = backend)
            val stereo = StereoAudioBuffer(FloatArray(44_100 * 2) { 0.2f }, FloatArray(44_100 * 2) { 0.2f }, 44_100)
            val result = engine.processStereoBuffer(
                projectId = "p-jp",
                stereo = stereo,
                config = LyricsEngineConfig(
                    mode = LyricsPipelineMode.LYRICS_PASTED_SYNC,
                    pastedLyrics = "夜空 に 光る 星",
                    languageHint = "en",
                ),
                modelPaths = SherpaModelPaths(
                    parakeetEnDir = parakeetDir,
                    senseVoiceDir = senseVoiceDir,
                    omnilingualDir = omniDir,
                ),
            )
            assertEquals(SherpaAsrModelKind.SENSE_VOICE, usedKind)
            assertEquals("pasted_ctc_anchor_sense_voice", result.alignmentMethod)
        } finally {
            fakeRoot.deleteRecursively()
        }
    }

    private fun createTempDirCompat(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "${prefix}_${System.nanoTime()}").apply { mkdirs() }
}
