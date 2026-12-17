package com.projectmediapro.feature.captions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.min

enum class LyricsPipelineMode {
    CAPTIONS_SPEECH,
    LYRICS_PASTED_SYNC,
    LYRICS_AUTO,
}

enum class LyricsEngineStage {
    EXTRACTING_AUDIO,
    ISOLATING_VOCALS,
    MASKING_SOLOS,
    TRANSCRIBING,
    ALIGNING_WORDS,
    FINALIZING,
}

data class LyricsEngineProgress(
    val stage: LyricsEngineStage,
    val percent: Int,
    val message: String,
)

data class LyricsEngineConfig(
    val mode: LyricsPipelineMode = LyricsPipelineMode.LYRICS_AUTO,
    val pastedLyrics: String? = null,
    val languageHint: String = "auto",
    val enablePass2MfaSnap: Boolean = true,
)

data class SherpaModelPaths(
    val spleeterDir: File? = null,
    val uvrModelFile: File? = null,
    val preferUvrVocalIsolation: Boolean = false,
    val enableStudioVocalPass: Boolean = false,
    val sileroVadFile: File? = null,
    val englishMfaDir: File? = null,
    val omnilingualDir: File? = null,
    val senseVoiceDir: File? = null,
    val zipformerDir: File? = null,
    val parakeetEnDir: File? = null,
)

data class LyricsEngineResult(
    val document: CaptionDocument,
    val usedVocalSeparation: Boolean,
    val usedSileroVad: Boolean,
    val alignmentMethod: String,
    val maskedSoloRatio: Float,
)

/**
 * Core Lyrics Engine (sherpa-onnx):
 * - Uses direct 16 kHz mono extraction (capped at 8 minutes / ~30.7 MB) whenever stereo vocal
 *   separation is not active, avoiding unnecessary ~105 MB stereo allocations on 4 GB devices.
 * - Runs Silero-VAD (or energy fallback) with in-place zero-muting to preserve exact timestamps
 *   across instrumental solos.
 * - Decodes via <= 12s voiced windows in NVIDIA Parakeet TDT 0.6B v2 (English), Zipformer CTC,
 *   Omnilingual 300M CTC (1,600+ languages), or SenseVoice, with automatic fallback to lighter
 *   installed models on OOM/init failure and optional English MFA forced alignment.
 */
class LyricsIsolationAndAlignEngine(
    private val stereoExtractor: StereoPcmAudioExtractor = MediaCodecStereoPcmAudioExtractor(),
    private val monoExtractor: PcmAudioExtractor = MediaCodecPcmAudioExtractor(),
    private val sherpaBackend: SherpaBackend = ReflectiveSherpaBackend(),
) {
    suspend fun processFile(
        projectId: String,
        mediaFile: File,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        existingStyle: CaptionStyle = CaptionStyle(),
        config: LyricsEngineConfig = LyricsEngineConfig(),
        modelPaths: SherpaModelPaths = SherpaModelPaths(),
        onProgress: ((LyricsEngineProgress) -> Unit)? = null,
    ): LyricsEngineResult {
        val hasVocalSeparatorModel =
            (modelPaths.spleeterDir?.isDirectory == true) ||
            (modelPaths.uvrModelFile?.isFile == true)
        val needsStereoSeparation = config.mode != LyricsPipelineMode.CAPTIONS_SPEECH &&
            hasVocalSeparatorModel &&
            sherpaBackend.isSourceSeparationSupported()

        if (!needsStereoSeparation) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.EXTRACTING_AUDIO, 5, "Decoding 16 kHz mono audio"))
            coroutineContext.ensureActive()
            val mono16k = runInterruptible(Dispatchers.IO) {
                extractMono16kFloat(mediaFile, trimStartMs, trimEndMs)
            }
            if (mono16k.isEmpty()) {
                return LyricsEngineResult(
                    document = CaptionDocument(projectId = projectId, style = existingStyle),
                    usedVocalSeparation = false,
                    usedSileroVad = false,
                    alignmentMethod = "empty_audio",
                    maskedSoloRatio = 0f,
                )
            }
            return processMono16kBuffer(
                projectId = projectId,
                mono16k = mono16k,
                usedVocalSeparation = false,
                existingStyle = existingStyle,
                config = config,
                modelPaths = modelPaths,
                onProgress = onProgress,
            )
        }

        val (mono16k, usedVocalSeparation) = extractAndDownmixStereoFile(
            mediaFile = mediaFile,
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            config = config,
            modelPaths = modelPaths,
            onProgress = onProgress,
        )
        if (mono16k.isEmpty()) {
            return LyricsEngineResult(
                document = CaptionDocument(projectId = projectId, style = existingStyle),
                usedVocalSeparation = false,
                usedSileroVad = false,
                alignmentMethod = "empty_audio",
                maskedSoloRatio = 0f,
            )
        }
        return processMono16kBuffer(
            projectId = projectId,
            mono16k = mono16k,
            usedVocalSeparation = usedVocalSeparation,
            existingStyle = existingStyle,
            config = config,
            modelPaths = modelPaths,
            onProgress = onProgress,
        )
    }

    private suspend fun extractAndDownmixStereoFile(
        mediaFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): Pair<FloatArray, Boolean> {
        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.EXTRACTING_AUDIO, 5, "Decoding stereo audio"))
        coroutineContext.ensureActive()
        var stereo: StereoAudioBuffer? = runInterruptible(Dispatchers.IO) {
            stereoExtractor.extractStereo44k(mediaFile, trimStartMs, trimEndMs)
        }
        if (stereo == null || stereo.isEmpty) return FloatArray(0) to false
        return withContext(Dispatchers.Default) {
            val inputStereo = stereo ?: return@withContext FloatArray(0) to false
            val (workingStereo, usedVocalSeparation) = isolateVocalsIfAvailable(
                stereo = inputStereo,
                config = config,
                modelPaths = modelPaths,
                onProgress = onProgress,
            )
            // Release original full-song stereo buffer before allocating mono16k to cut 4 GB RAM heap peak.
            if (workingStereo !== inputStereo) {
                stereo = null
            }
            val mono16k = StereoPcmResampler.downmixToMono16k(
                left = workingStereo.left,
                right = workingStereo.right,
                sourceSampleRateHz = workingStereo.sampleRateHz,
            )
            stereo = null
            mono16k to usedVocalSeparation
        }
    }

    suspend fun processStereoBuffer(
        projectId: String,
        stereo: StereoAudioBuffer,
        existingStyle: CaptionStyle = CaptionStyle(),
        config: LyricsEngineConfig = LyricsEngineConfig(),
        modelPaths: SherpaModelPaths = SherpaModelPaths(),
        onProgress: ((LyricsEngineProgress) -> Unit)? = null,
    ): LyricsEngineResult = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        if (stereo.isEmpty) {
            return@withContext LyricsEngineResult(
                document = CaptionDocument(projectId = projectId, style = existingStyle),
                usedVocalSeparation = false,
                usedSileroVad = false,
                alignmentMethod = "empty_audio",
                maskedSoloRatio = 0f,
            )
        }

        val (workingStereo, usedVocalSeparation) = isolateVocalsIfAvailable(
            stereo = stereo,
            config = config,
            modelPaths = modelPaths,
            onProgress = onProgress,
        )

        val mono16k = StereoPcmResampler.downmixToMono16k(
            left = workingStereo.left,
            right = workingStereo.right,
            sourceSampleRateHz = workingStereo.sampleRateHz,
        )
        processMono16kBuffer(
            projectId = projectId,
            mono16k = mono16k,
            usedVocalSeparation = usedVocalSeparation,
            existingStyle = existingStyle,
            config = config,
            modelPaths = modelPaths,
            onProgress = onProgress,
        )
    }

    private suspend fun isolateVocalsIfAvailable(
        stereo: StereoAudioBuffer,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): Pair<StereoAudioBuffer, Boolean> {
        if (config.mode == LyricsPipelineMode.CAPTIONS_SPEECH) {
            return stereo to false
        }
        val uvrFile = modelPaths.uvrModelFile?.takeIf { it.isFile }
        val spleeterDir = modelPaths.spleeterDir?.takeIf { it.isDirectory }
        val useUvr = uvrFile != null && (modelPaths.preferUvrVocalIsolation || spleeterDir == null)

        if (useUvr && uvrFile != null) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ISOLATING_VOCALS, 12, "Isolating vocals with UVR MDX-Net (0%)"))
            coroutineContext.ensureActive()
            val separated = sherpaBackend.separateVocalsUvr(stereo, uvrFile, enableStudioPass = modelPaths.enableStudioVocalPass) { pct ->
                val scaled = 12 + (pct.coerceIn(0, 100) * 23) / 100
                onProgress?.invoke(
                    LyricsEngineProgress(
                        LyricsEngineStage.ISOLATING_VOCALS,
                        scaled,
                        "Isolating vocals with UVR MDX-Net ($pct%)",
                    ),
                )
            }
            if (separated != null && !separated.isEmpty) {
                return separated to true
            }
        }

        if (spleeterDir != null) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ISOLATING_VOCALS, 12, "Isolating vocals with Spleeter (0%)"))
            coroutineContext.ensureActive()
            val separated = sherpaBackend.separateVocalsWithProgress(stereo, spleeterDir, enableStudioPass = modelPaths.enableStudioVocalPass) { pct ->
                val scaled = 12 + (pct.coerceIn(0, 100) * 23) / 100
                onProgress?.invoke(
                    LyricsEngineProgress(
                        LyricsEngineStage.ISOLATING_VOCALS,
                        scaled,
                        "Isolating vocals with Spleeter ($pct%)",
                    ),
                )
            }
            if (separated != null && !separated.isEmpty) {
                return separated to true
            }
        }
        if (uvrFile != null || spleeterDir != null) {
            onProgress?.invoke(
                LyricsEngineProgress(
                    LyricsEngineStage.ISOLATING_VOCALS,
                    35,
                    "Vocal isolation unavailable — using original audio",
                ),
            )
        }
        return stereo to false
    }

    private suspend fun processMono16kBuffer(
        projectId: String,
        mono16k: FloatArray,
        usedVocalSeparation: Boolean,
        existingStyle: CaptionStyle,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): LyricsEngineResult = withContext(Dispatchers.Default) {
        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.MASKING_SOLOS, 40, "Masking instrumental solos"))
        coroutineContext.ensureActive()

        val vadFile = modelPaths.sileroVadFile
        val rawSileroSegments = if (vadFile != null && vadFile.isFile) {
            sherpaBackend.detectVoicedSegments(mono16k, vadFile)
        } else {
            null
        }
        val paddedSilero = rawSileroSegments?.takeIf { it.isNotEmpty() }?.let {
            SoloMaskingAndAlignmentMath.padAndMergeSegments(it, mono16k.size, padMs = 350)
        }
        if (!usedVocalSeparation && config.mode != LyricsPipelineMode.CAPTIONS_SPEECH) {
            SoloMaskingAndAlignmentMath.preprocessVocalsForAsrInPlace(mono16k)
        }
        // Speech-trained Silero VAD can drop soft/reverb-heavy singing in unseparated music mixes;
        // if it discards >65% of active song audio, fall back to the softer energy envelope so choruses stay intact.
        val sileroUnderDetectedMusic = paddedSilero != null &&
            !usedVocalSeparation &&
            config.mode != LyricsPipelineMode.CAPTIONS_SPEECH &&
            SoloMaskingAndAlignmentMath.activeAudioCoverageRatio(mono16k, paddedSilero) < 0.35f
        val usedSileroVad = paddedSilero != null && !sileroUnderDetectedMusic
        val voicedSegments = if (usedSileroVad) {
            requireNotNull(paddedSilero)
        } else {
            SoloMaskingAndAlignmentMath.detectVoicedSegmentsFallback(mono16k)
        }

        val maskResult = SoloMaskingAndAlignmentMath.applyVoicedRegionsInPlace(
            monoSamples = mono16k,
            voicedSegments = voicedSegments,
        )
        coroutineContext.ensureActive()

        val audioDurationUs = (mono16k.size.toLong() * 1_000_000L) / StereoPcmResampler.TARGET_MONO_RATE_HZ
        val (words, method) = when (config.mode) {
            LyricsPipelineMode.LYRICS_PASTED_SYNC -> runPastedLyricsSync(
                mono16k = mono16k,
                audioDurationUs = audioDurationUs,
                voicedSegments = maskResult.mergedSegments,
                config = config,
                modelPaths = modelPaths,
                onProgress = onProgress,
            )
            LyricsPipelineMode.LYRICS_AUTO,
            LyricsPipelineMode.CAPTIONS_SPEECH -> runAutoLyrics(
                mono16k = mono16k,
                voicedSegments = maskResult.mergedSegments,
                config = config,
                modelPaths = modelPaths,
                onProgress = onProgress,
            )
        }

        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.FINALIZING, 92, "Building synced lyric lines"))
        coroutineContext.ensureActive()
        val lines = LyricsPacingEngine.buildLines(words = words, style = existingStyle)
        val doc = CaptionDocument(
            projectId = projectId,
            rawWords = words,
            lines = lines,
            style = existingStyle,
        )
        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.FINALIZING, 100, "Done"))

        LyricsEngineResult(
            document = doc,
            usedVocalSeparation = usedVocalSeparation,
            usedSileroVad = usedSileroVad,
            alignmentMethod = method,
            maskedSoloRatio = maskResult.maskedSoloRatio,
        )
    }

    private suspend fun runPastedLyricsSync(
        mono16k: FloatArray,
        audioDurationUs: Long,
        voicedSegments: List<VoicedSampleSegment>,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): Pair<List<CaptionWord>, String> {
        val normalized = LyricTextNormalizer.normalizeForAlignment(config.pastedLyrics.orEmpty())
        if (normalized.tokens.isEmpty()) {
            return emptyList<CaptionWord>() to "empty_lyrics"
        }

        val mfaDir = modelPaths.englishMfaDir
        if (mfaDir != null && mfaDir.isDirectory && isLikelyEnglish(normalized.cleanedText, config.languageHint)) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 55, "Aligning English phonemes (MFA)"))
            coroutineContext.ensureActive()
            val mfaSpans = sherpaBackend.forceAlignEnglish(mono16k, normalized.cleanedText, mfaDir)
            if (!mfaSpans.isNullOrEmpty()) {
                return SoloMaskingAndAlignmentMath.toCaptionWords(mfaSpans) to "english_mfa_forced_alignment"
            }
        }

        val effectivePastedLang = if (isLikelyEnglish(normalized.cleanedText, config.languageHint)) {
            "en"
        } else {
            "auto"
        }
        val candidates = selectAsrModelCandidates(modelPaths, effectivePastedLang)
        for ((asrDir, asrKind) in candidates) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, 60, "Extracting multilingual acoustic anchors"))
            coroutineContext.ensureActive()
            val rawAcoustic = sherpaBackend.transcribeOffline(
                mono16k = mono16k,
                modelDir = asrDir,
                modelKind = asrKind,
                voicedSegments = voicedSegments,
                onChunkProgress = { pct ->
                    val scaled = 60 + ((pct.coerceIn(0, 100) * 20) / 100)
                    onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, scaled, "Analyzing vocal chunks"))
                },
            ) ?: continue
            val acousticTokens = if (asrKind == SherpaAsrModelKind.OMNILINGUAL_CTC &&
                isEnglishHint(effectivePastedLang)
            ) {
                SoloMaskingAndAlignmentMath.filterEnglishHallucinations(rawAcoustic)
            } else {
                rawAcoustic
            }
            if (acousticTokens.isNotEmpty()) {
                onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 85, "Locking pasted lyrics to vocal timing"))
                coroutineContext.ensureActive()
                val aligned = SoloMaskingAndAlignmentMath.alignPastedLyricsToTimedTokens(
                    pastedWords = normalized.tokens,
                    acousticTokens = acousticTokens,
                    audioDurationUs = audioDurationUs,
                )
                return aligned to "pasted_ctc_anchor_${asrKind.name.lowercase(Locale.ROOT)}"
            }
        }

        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 85, "Distributing lyrics across vocal regions"))
        val fallbackWords = SoloMaskingAndAlignmentMath.distributeWordsAcrossVoicedSegments(
            pastedWords = normalized.tokens,
            voicedSegments = voicedSegments,
            audioDurationUs = audioDurationUs,
        )
        return fallbackWords to "voiced_segment_distribution"
    }

    private suspend fun runAutoLyrics(
        mono16k: FloatArray,
        voicedSegments: List<VoicedSampleSegment>,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): Pair<List<CaptionWord>, String> {
        val candidates = selectAsrModelCandidates(modelPaths, config.languageHint)
        if (candidates.isEmpty()) {
            return emptyList<CaptionWord>() to "no_asr_model_installed"
        }

        var usedKind: SherpaAsrModelKind = candidates.first().second
        var rawTokens: List<TimedAcousticToken> = emptyList()
        var sawNonEnglishDrift = false
        for ((asrDir, candidateKind) in candidates) {
            usedKind = candidateKind
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, 60, "Transcribing vocal chunks"))
            coroutineContext.ensureActive()
            val attempt = sherpaBackend.transcribeOffline(
                mono16k = mono16k,
                modelDir = asrDir,
                modelKind = candidateKind,
                voicedSegments = voicedSegments,
                onChunkProgress = { pct ->
                    val scaled = 60 + ((pct.coerceIn(0, 100) * 28) / 100)
                    onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, scaled, "Transcribing vocal chunks ($pct%)"))
                },
            ) ?: continue
            if (attempt.isEmpty()) continue
            val filteredEnglish = candidateKind == SherpaAsrModelKind.OMNILINGUAL_CTC && isEnglishHint(config.languageHint)
            val filtered = if (filteredEnglish) {
                SoloMaskingAndAlignmentMath.filterEnglishHallucinations(attempt)
            } else {
                attempt
            }
            if (filtered.isNotEmpty()) {
                rawTokens = filtered
                break
            } else if (filteredEnglish) {
                sawNonEnglishDrift = true
            }
        }
        val asrKind = usedKind
        if (rawTokens.isEmpty()) {
            val method = if (sawNonEnglishDrift) {
                ALIGNMENT_NON_ENGLISH_DRIFT
            } else {
                "asr_empty_${asrKind.name.lowercase(Locale.ROOT)}"
            }
            return emptyList<CaptionWord>() to method
        }

        val mfaDir = modelPaths.englishMfaDir
        if (config.enablePass2MfaSnap && mfaDir != null && mfaDir.isDirectory) {
            val joinedText = rawTokens.joinToString(" ") { it.text.trim() }.trim()
            val normalized = LyricTextNormalizer.normalizeForAlignment(joinedText)
            if (normalized.tokens.isNotEmpty() && isLikelyEnglish(normalized.cleanedText, config.languageHint)) {
                onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 90, "Pass 2: snapping words with MFA"))
                coroutineContext.ensureActive()
                val snapped = sherpaBackend.forceAlignEnglish(mono16k, normalized.cleanedText, mfaDir)
                if (!snapped.isNullOrEmpty()) {
                    return SoloMaskingAndAlignmentMath.toCaptionWords(snapped) to
                        "two_pass_${asrKind.name.lowercase(Locale.ROOT)}_plus_mfa"
                }
            }
        }

        return SoloMaskingAndAlignmentMath.toCaptionWords(rawTokens) to "asr_${asrKind.name.lowercase(Locale.ROOT)}"
    }

    private fun extractMono16kFloat(
        mediaFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
    ): FloatArray {
        val safeStartMs = trimStartMs.coerceAtLeast(0L)
        val maxEndMs = safeStartMs + MAX_LYRICS_MONO_MS
        val effectiveEndMs = if (trimEndMs > safeStartMs) min(trimEndMs, maxEndMs) else maxEndMs
        val pcmShort = monoExtractor.extractMono16k(mediaFile, safeStartMs, effectiveEndMs)
        if (pcmShort.isEmpty()) return FloatArray(0)
        val cappedLen = min(pcmShort.size, MAX_LYRICS_MONO_SAMPLES)
        return FloatArray(cappedLen) { i -> (pcmShort[i] / 32768f).coerceIn(-1f, 1f) }
    }

    private fun selectAsrModelCandidates(
        paths: SherpaModelPaths,
        languageHint: String = "auto",
    ): List<Pair<File, SherpaAsrModelKind>> {
        val ordered = if (isEnglishHint(languageHint)) {
            listOf(
                paths.parakeetEnDir to SherpaAsrModelKind.PARAKEET_TDT_EN,
                paths.zipformerDir to SherpaAsrModelKind.ZIPFORMER_CTC,
                paths.omnilingualDir to SherpaAsrModelKind.OMNILINGUAL_CTC,
                paths.senseVoiceDir to SherpaAsrModelKind.SENSE_VOICE,
            )
        } else {
            listOf(
                paths.omnilingualDir to SherpaAsrModelKind.OMNILINGUAL_CTC,
                paths.senseVoiceDir to SherpaAsrModelKind.SENSE_VOICE,
                paths.parakeetEnDir to SherpaAsrModelKind.PARAKEET_TDT_EN,
                paths.zipformerDir to SherpaAsrModelKind.ZIPFORMER_CTC,
            )
        }
        return ordered.mapNotNull { (dir, kind) ->
            if (dir != null && dir.isDirectory) dir to kind else null
        }
    }

    private fun isEnglishHint(languageHint: String): Boolean {
        val hint = languageHint.trim().lowercase(Locale.ROOT)
        return hint == "en" || hint.startsWith("en-") || hint.startsWith("en_")
    }

    private fun isLikelyEnglish(cleanedText: String, languageHint: String): Boolean {
        var letters = 0
        var asciiLetters = 0
        for (ch in cleanedText) {
            if (ch.isLetter()) {
                letters++
                if (ch in 'A'..'Z' || ch in 'a'..'z') asciiLetters++
            }
        }
        if (letters > 0) {
            if (asciiLetters * 10 < letters * 8) return false
            val hint = languageHint.trim().lowercase(Locale.ROOT)
            if (hint.isNotEmpty() && hint != "auto" && !isEnglishHint(hint)) return false
            return true
        }
        return isEnglishHint(languageHint)
    }

    companion object {
        const val ALIGNMENT_NON_ENGLISH_DRIFT = "asr_filtered_non_english_omnilingual_ctc"
        // Cap 16 kHz mono lyrics buffer at 8 minutes (~30.7 MB float32) to protect 4 GB RAM devices.
        private const val MAX_LYRICS_MONO_MS = 8L * 60L * 1000L
        private const val MAX_LYRICS_MONO_SAMPLES = 16_000 * 60 * 8
    }
}
