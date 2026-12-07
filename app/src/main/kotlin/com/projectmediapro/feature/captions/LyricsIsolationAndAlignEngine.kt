package com.projectmediapro.feature.captions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext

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
    val sileroVadFile: File? = null,
    val englishMfaDir: File? = null,
    val omnilingualDir: File? = null,
    val senseVoiceDir: File? = null,
    val zipformerDir: File? = null,
)

data class LyricsEngineResult(
    val document: CaptionDocument,
    val usedVocalSeparation: Boolean,
    val usedSileroVad: Boolean,
    val alignmentMethod: String,
    val maskedSoloRatio: Float,
)

/**
 * Chunk 2 Core Lyrics Engine (sherpa-onnx):
 * Orchestrates stereo decode -> Spleeter 2-stems FP16 vocal isolation -> Silero-VAD in-place
 * zero-muting (preserving exact timestamps across instrumental solos) -> English MFA Forced
 * Alignment OR Omnilingual ASR 300M CTC (1,600+ languages) + 1D monotone word-anchor sync.
 * All stages are cancelable via CancellationException.
 */
class LyricsIsolationAndAlignEngine(
    private val stereoExtractor: StereoPcmAudioExtractor = MediaCodecStereoPcmAudioExtractor(),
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
        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.EXTRACTING_AUDIO, 5, "Decoding stereo audio"))
        coroutineContext.ensureActive()
        val stereo = runInterruptible(Dispatchers.IO) {
            stereoExtractor.extractStereo44k(mediaFile, trimStartMs, trimEndMs)
        }
        return processStereoBuffer(
            projectId = projectId,
            stereo = stereo,
            existingStyle = existingStyle,
            config = config,
            modelPaths = modelPaths,
            onProgress = onProgress,
        )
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

        // Stage 1: Spleeter 2-stems FP16 vocal isolation (Lyrics modes only)
        var workingStereo = stereo
        var usedVocalSeparation = false
        val spleeterDir = modelPaths.spleeterDir
        if (config.mode != LyricsPipelineMode.CAPTIONS_SPEECH && spleeterDir != null && spleeterDir.isDirectory) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ISOLATING_VOCALS, 20, "Isolating vocals (Spleeter FP16)"))
            coroutineContext.ensureActive()
            val separated = sherpaBackend.separateVocals(stereo, spleeterDir)
            if (separated != null && !separated.isEmpty) {
                workingStereo = separated
                usedVocalSeparation = true
            }
        }

        // Stage 2: Downmix to 16 kHz mono + Silero-VAD in-place solo zero-muting
        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.MASKING_SOLOS, 40, "Masking instrumental solos"))
        coroutineContext.ensureActive()
        val mono16k = StereoPcmResampler.downmixToMono16k(
            left = workingStereo.left,
            right = workingStereo.right,
            sourceSampleRateHz = workingStereo.sampleRateHz,
        )

        val vadFile = modelPaths.sileroVadFile
        val sileroSegments = if (vadFile != null && vadFile.isFile) {
            sherpaBackend.detectVoicedSegments(mono16k, vadFile)
        } else {
            null
        }
        val usedSileroVad = sileroSegments != null
        val voicedSegments = sileroSegments
            ?: SoloMaskingAndAlignmentMath.detectVoicedSegmentsFallback(mono16k)

        val maskResult = SoloMaskingAndAlignmentMath.applyVoicedRegionsInPlace(
            monoSamples = mono16k,
            voicedSegments = voicedSegments,
        )
        coroutineContext.ensureActive()

        // Stage 3: Alignment or Auto Transcription (+ optional Pass-2 MFA word snap)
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
                config = config,
                modelPaths = modelPaths,
                onProgress = onProgress,
            )
        }

        // Stage 4: Finalize CaptionDocument with LyricsPacingEngine (resolves nullable pacingPresetId safely)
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
        val preferEnglishMfa = mfaDir != null && mfaDir.isDirectory && isLikelyEnglish(normalized.cleanedText, config.languageHint)
        if (preferEnglishMfa) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 65, "Aligning English phonemes (MFA)"))
            coroutineContext.ensureActive()
            val mfaSpans = sherpaBackend.forceAlignEnglish(mono16k, normalized.cleanedText, mfaDir)
            if (!mfaSpans.isNullOrEmpty()) {
                return SoloMaskingAndAlignmentMath.toCaptionWords(mfaSpans) to "english_mfa_forced_alignment"
            }
        }

        // Multilingual path (1,600+ languages including Hindi/Bengali/Hinglish): CTC tokens + 1D anchor alignment
        val (asrDir, asrKind) = selectBestAsrModel(modelPaths)
        if (asrDir != null && asrKind != null) {
            onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, 60, "Extracting multilingual acoustic anchors"))
            coroutineContext.ensureActive()
            val acousticTokens = sherpaBackend.transcribeOffline(mono16k, asrDir, asrKind)
            if (!acousticTokens.isNullOrEmpty()) {
                onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 80, "Locking pasted lyrics to vocal timing"))
                coroutineContext.ensureActive()
                val aligned = SoloMaskingAndAlignmentMath.alignPastedLyricsToTimedTokens(
                    pastedWords = normalized.tokens,
                    acousticTokens = acousticTokens,
                    audioDurationUs = audioDurationUs,
                )
                return aligned to "pasted_ctc_anchor_${asrKind.name.lowercase(Locale.ROOT)}"
            }
        }

        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 80, "Distributing lyrics across vocal regions"))
        val fallbackWords = SoloMaskingAndAlignmentMath.distributeWordsAcrossVoicedSegments(
            pastedWords = normalized.tokens,
            voicedSegments = voicedSegments,
            audioDurationUs = audioDurationUs,
        )
        return fallbackWords to "voiced_segment_distribution"
    }

    private suspend fun runAutoLyrics(
        mono16k: FloatArray,
        config: LyricsEngineConfig,
        modelPaths: SherpaModelPaths,
        onProgress: ((LyricsEngineProgress) -> Unit)?,
    ): Pair<List<CaptionWord>, String> {
        val (asrDir, asrKind) = selectBestAsrModel(modelPaths)
        if (asrDir == null || asrKind == null) {
            return emptyList<CaptionWord>() to "no_asr_model_installed"
        }

        onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.TRANSCRIBING, 60, "Transcribing isolated vocals"))
        coroutineContext.ensureActive()
        val rawTokens = sherpaBackend.transcribeOffline(mono16k, asrDir, asrKind).orEmpty()
        if (rawTokens.isEmpty()) {
            return emptyList<CaptionWord>() to "asr_empty_${asrKind.name.lowercase(Locale.ROOT)}"
        }

        // Optional Pass-2 MFA word-snap for English auto-transcribed lyrics (0 MB extra download)
        val mfaDir = modelPaths.englishMfaDir
        if (config.enablePass2MfaSnap && mfaDir != null && mfaDir.isDirectory) {
            val joinedText = rawTokens.joinToString(" ") { it.text.trim() }.trim()
            val normalized = LyricTextNormalizer.normalizeForAlignment(joinedText)
            if (normalized.tokens.isNotEmpty() && isLikelyEnglish(normalized.cleanedText, config.languageHint)) {
                onProgress?.invoke(LyricsEngineProgress(LyricsEngineStage.ALIGNING_WORDS, 82, "Pass 2: snapping words with MFA"))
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

    private fun selectBestAsrModel(paths: SherpaModelPaths): Pair<File?, SherpaAsrModelKind?> {
        val omni = paths.omnilingualDir
        if (omni != null && omni.isDirectory) return omni to SherpaAsrModelKind.OMNILINGUAL_CTC
        val sense = paths.senseVoiceDir
        if (sense != null && sense.isDirectory) return sense to SherpaAsrModelKind.SENSE_VOICE
        val zip = paths.zipformerDir
        if (zip != null && zip.isDirectory) return zip to SherpaAsrModelKind.ZIPFORMER_CTC
        return null to null
    }

    private fun isLikelyEnglish(cleanedText: String, languageHint: String): Boolean {
        val hint = languageHint.trim().lowercase(Locale.ROOT)
        if (hint == "en" || hint.startsWith("en-") || hint.startsWith("en_")) return true
        if (hint.isNotEmpty() && hint != "auto") return false
        var letters = 0
        var asciiLetters = 0
        for (ch in cleanedText) {
            if (ch.isLetter()) {
                letters++
                if (ch in 'A'..'Z' || ch in 'a'..'z') asciiLetters++
            }
        }
        return letters > 0 && asciiLetters * 10 >= letters * 9
    }
}
