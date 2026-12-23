package com.projectmediapro.app.editor

import android.os.Build
import com.projectmediapro.app.data.export.CaptionRangeSlicer
import com.projectmediapro.app.data.export.ExportResolutionPlanner
import com.projectmediapro.app.data.export.ExportSaver
import com.projectmediapro.app.data.export.isNoSpaceError
import com.projectmediapro.app.data.export.VideoExportException
import com.projectmediapro.app.data.export.VideoExporter
import com.projectmediapro.app.data.export.buildExportFileName
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.export.ExportForegroundController
import com.projectmediapro.app.export.NoOpExportForegroundController
import com.projectmediapro.core.model.BeatDetectionMode
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatSensitivity
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.BeatSyncEngine
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.SpectralAudioEngine
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.ExportTimelineRange
import com.projectmediapro.core.model.TimelineRangeSlicer
import com.projectmediapro.core.model.hasVideoContent
import com.projectmediapro.core.model.timelineDurationMs
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionPresets
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.LrcCaptionCodec
import com.projectmediapro.feature.captions.LyricsEngineConfig
import com.projectmediapro.feature.captions.LyricsEngineStage
import com.projectmediapro.feature.captions.LyricsIsolationAndAlignEngine
import com.projectmediapro.feature.captions.LyricsPacingEngine
import com.projectmediapro.feature.captions.LyricsPipelineMode
import com.projectmediapro.feature.captions.OnnxModelManager
import com.projectmediapro.feature.captions.SherpaModelPaths
import com.projectmediapro.feature.captions.PcmAudioExtractor
import com.projectmediapro.feature.captions.SrtCaptionCodec
import com.projectmediapro.feature.captions.TranscriptionEngine
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Handles offline caption generation/editing/SRT import and offline audio-onset beat detection.
 */
class EditorCaptionsAndBeatsCoordinator(
    private val store: EditorProjectStore,
    private val mediaStorage: ProjectMediaStorage,
    private val pcmAudioExtractor: PcmAudioExtractor,
    private val transcriptionEngine: TranscriptionEngine,
    private val onnxModelManager: OnnxModelManager? = null,
    private val lyricsEngine: LyricsIsolationAndAlignEngine? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) {
    private val activeCaptionRunId = AtomicLong(0L)

    fun cancelActiveCaptions() {
        activeCaptionRunId.incrementAndGet()
        store.updateLoaded {
            it.copy(
                isTranscribingCaptions = false,
                captionProgressStage = CaptionProgressStage.IDLE,
                captionProgressPercent = 0,
                captionProgressDetail = null,
            )
        }
    }

    suspend fun generateCaptions(
        providedScript: String?,
        mode: LyricsPipelineMode = LyricsPipelineMode.CAPTIONS_SPEECH,
        languageHint: String = "auto",
    ) {
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        val audioSource = loaded.project.audioClips().firstOrNull()
            ?: loaded.project.videoClips().firstOrNull { !it.isStillImage }
            ?: run {
                store.updateLoaded { it.copy(error = EditorError.CAPTIONS_FAILED) }
                return
            }
        val mediaFile = mediaStorage.resolve(audioSource.mediaUri) ?: run {
            store.updateLoaded { it.copy(error = EditorError.CAPTIONS_FAILED) }
            return
        }
        var claimed = false
        store.updateLoaded { current ->
            if (current.isBusy) {
                claimed = false
                current
            } else {
                claimed = true
                current.copy(
                    activeDialog = null,
                    isTranscribingCaptions = true,
                    captionProgressStage = CaptionProgressStage.EXTRACTING_AUDIO,
                    captionProgressPercent = 0,
                    captionProgressDetail = null,
                    error = null,
                )
            }
        }
        if (!claimed) return
        val runId = activeCaptionRunId.incrementAndGet()
        try {
            var alignmentMethod = ""
            val generated = withContext(ioDispatcher) {
                val activeLyricsEngine = lyricsEngine
                val modelPaths = onnxModelManager?.resolveModelPaths() ?: SherpaModelPaths()
                val hasInstalledAsr = modelPaths.parakeetEnDir != null ||
                    modelPaths.senseVoiceDir != null ||
                    modelPaths.omnilingualDir != null
                val useLyricsPipeline = activeLyricsEngine != null &&
                    (mode != LyricsPipelineMode.CAPTIONS_SPEECH || (providedScript.isNullOrBlank() && hasInstalledAsr))
                val rawDoc = if (useLyricsPipeline && activeLyricsEngine != null) {
                    val effectiveMode = when {
                        mode == LyricsPipelineMode.CAPTIONS_SPEECH -> LyricsPipelineMode.CAPTIONS_SPEECH
                        !providedScript.isNullOrBlank() -> LyricsPipelineMode.LYRICS_PASTED_SYNC
                        else -> LyricsPipelineMode.LYRICS_AUTO
                    }
                    val result = activeLyricsEngine.processFile(
                        projectId = loaded.project.id,
                        mediaFile = mediaFile,
                        trimStartMs = TimelineSanitizer.effectiveTrimStartMs(audioSource),
                        trimEndMs = TimelineSanitizer.effectiveTrimEndMs(audioSource),
                        existingStyle = loaded.captionDocument?.style ?: CaptionStyle(),
                        config = LyricsEngineConfig(
                            mode = effectiveMode,
                            pastedLyrics = providedScript,
                            languageHint = languageHint,
                        ),
                        modelPaths = modelPaths,
                        onProgress = { prog ->
                            val stage = when (prog.stage) {
                                LyricsEngineStage.EXTRACTING_AUDIO -> CaptionProgressStage.EXTRACTING_AUDIO
                                else -> CaptionProgressStage.TRANSCRIBING
                            }
                            store.updateLoaded { state ->
                                if (state.isTranscribingCaptions && activeCaptionRunId.get() == runId) {
                                    state.copy(
                                        captionProgressStage = stage,
                                        captionProgressPercent = prog.percent.coerceIn(0, 100),
                                        captionProgressDetail = prog.message,
                                    )
                                } else {
                                    state
                                }
                            }
                        },
                    )
                    alignmentMethod = result.alignmentMethod
                    result.document
                } else {
                    val pcm = pcmAudioExtractor.extractMono16k(
                        mediaFile = mediaFile,
                        trimStartMs = TimelineSanitizer.effectiveTrimStartMs(audioSource),
                        trimEndMs = TimelineSanitizer.effectiveTrimEndMs(audioSource),
                    )
                    currentCoroutineContext().ensureActive()
                    store.updateLoaded { state ->
                        if (state.isTranscribingCaptions && activeCaptionRunId.get() == runId) {
                            state.copy(captionProgressStage = CaptionProgressStage.TRANSCRIBING)
                        } else {
                            state
                        }
                    }
                    transcriptionEngine.transcribe(
                        projectId = loaded.project.id,
                        pcm16k = pcm,
                        existingStyle = loaded.captionDocument?.style ?: CaptionStyle(),
                        providedScript = providedScript,
                        onProgress = { pct ->
                            store.updateLoaded { state ->
                                if (state.isTranscribingCaptions && activeCaptionRunId.get() == runId) {
                                    state.copy(captionProgressPercent = pct.coerceIn(0, 100))
                                } else {
                                    state
                                }
                            }
                        },
                    )
                }
                val shiftUs = audioSource.startTimeMs.coerceAtLeast(0L) * 1_000L
                val speed = TimelineSanitizer.effectiveSpeed(audioSource).coerceAtLeast(0.1f)
                val hasRamp = audioSource.speedRamp != SpeedRampPreset.NONE
                val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(audioSource).coerceAtLeast(1L)
                if ((shiftUs > 0L || speed != 1.0f || hasRamp) && rawDoc.lines.isNotEmpty()) {
                    fun mapUs(sourceUs: Long): Long = if (hasRamp) {
                        val timelineMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                            sourceOffsetMs = (sourceUs / 1_000L).coerceIn(0L, sourceSpanMs),
                            sourceSpanMs = sourceSpanMs,
                            baseSpeed = speed,
                            preset = audioSource.speedRamp,
                        )
                        timelineMs * 1_000L + shiftUs
                    } else {
                        (sourceUs.toDouble() / speed.toDouble()).toLong() + shiftUs
                    }
                    val shiftedWords = rawDoc.rawWords.map { w ->
                        val start = mapUs(w.startUs)
                        val end = mapUs(w.endUs).coerceAtLeast(start + 1L)
                        w.copy(startUs = start, endUs = end)
                    }
                    val shiftedLines = rawDoc.lines.map { line ->
                        val start = mapUs(line.startTimeUs)
                        val end = mapUs(line.endTimeUs).coerceAtLeast(start + 1L)
                        line.copy(
                            startTimeUs = start,
                            endTimeUs = end,
                            words = line.words.map { w ->
                                val ws = mapUs(w.startUs)
                                val we = mapUs(w.endUs).coerceAtLeast(ws + 1L)
                                w.copy(startUs = ws, endUs = we)
                            },
                        )
                    }
                    rawDoc.copy(rawWords = shiftedWords, lines = shiftedLines)
                } else {
                    rawDoc
                }
            }
            currentCoroutineContext().ensureActive()
            if (activeCaptionRunId.get() != runId) return
            if (generated.lines.isEmpty()) {
                val emptyError = if (alignmentMethod == LyricsIsolationAndAlignEngine.ALIGNMENT_NON_ENGLISH_DRIFT) {
                    EditorError.CAPTIONS_NON_ENGLISH_DRIFT
                } else {
                    EditorError.CAPTIONS_FAILED
                }
                store.updateLoaded {
                    it.copy(
                        isTranscribingCaptions = false,
                        captionProgressStage = CaptionProgressStage.IDLE,
                        captionProgressPercent = 0,
                        captionProgressDetail = null,
                        error = emptyError,
                    )
                }
                return
            }
            store.updateLoaded { it.copy(captionProgressStage = CaptionProgressStage.SYNCING_TIMELINE, captionProgressDetail = null) }
            val commitOutcome = store.commitCaptions(
                targetCaptions = generated,
                undoable = true,
                allowBusy = true,
                shouldCommit = { activeCaptionRunId.get() == runId },
                extraUpdate = {
                    it.copy(
                        isTranscribingCaptions = false,
                        captionProgressStage = CaptionProgressStage.IDLE,
                        captionProgressPercent = 0,
                        captionProgressDetail = null,
                    )
                },
            )
            if (commitOutcome == EditorEditOutcome.FAILED && activeCaptionRunId.get() == runId) {
                store.updateLoaded {
                    it.copy(
                        isTranscribingCaptions = false,
                        captionProgressStage = CaptionProgressStage.IDLE,
                        captionProgressPercent = 0,
                        captionProgressDetail = null,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            if (activeCaptionRunId.get() == runId) {
                store.updateLoaded {
                    it.copy(
                        isTranscribingCaptions = false,
                        captionProgressStage = CaptionProgressStage.IDLE,
                        captionProgressPercent = 0,
                        captionProgressDetail = null,
                    )
                }
            }
            throw cancelled
        } catch (ignored: Exception) {
            if (activeCaptionRunId.get() == runId) {
                store.updateLoaded {
                    it.copy(
                        isTranscribingCaptions = false,
                        captionProgressStage = CaptionProgressStage.IDLE,
                        captionProgressPercent = 0,
                        captionProgressDetail = null,
                        error = EditorError.CAPTIONS_FAILED,
                    )
                }
            }
        }
    }


    suspend fun selectCaptionTemplate(templateId: CaptionTemplateId) {
        updateCaptionDocument { doc ->
            val prevDefault = CaptionPresets.defaultStyleFor(doc.style.templateId)
            val nextDefault = CaptionPresets.defaultStyleFor(templateId)
            val isDefaultY = kotlin.math.abs(doc.style.yFraction - prevDefault.yFraction) < 0.01f ||
                kotlin.math.abs(doc.style.yFraction - CaptionStyle().yFraction) < 0.01f
            val updatedStyle = doc.style.copy(
                templateId = templateId,
                customMotionPackPath = null,
                yFraction = if (isDefaultY) nextDefault.yFraction else doc.style.yFraction,
            )
            val repaced = if (doc.rawWords.isNotEmpty()) {
                LyricsPacingEngine.buildLines(doc.rawWords, updatedStyle)
            } else {
                doc.lines
            }
            doc.copy(style = updatedStyle, lines = repaced)
        }
    }

    suspend fun updateCaptionOffsetUs(offsetUs: Long) {
        updateCaptionDocument { doc -> doc.copy(globalOffsetUs = offsetUs) }
    }

    suspend fun updateCaptionStyle(style: CaptionStyle) {
        updateCaptionDocument { doc ->
            val needsRepace = doc.rawWords.isNotEmpty() && (
                doc.style.pacingPresetId != style.pacingPresetId ||
                    doc.style.fontSizeScale != style.fontSizeScale ||
                    doc.style.templateId != style.templateId
                )
            val updatedLines = if (needsRepace) {
                LyricsPacingEngine.buildLines(doc.rawWords, style)
            } else {
                doc.lines
            }
            doc.copy(style = style, lines = updatedLines)
        }
    }

    suspend fun updateCaptionWordText(wordId: String, newText: String) {
        val cleaned = newText.trim()
        if (cleaned.isEmpty()) return
        updateCaptionDocument { doc ->
            val updatedWords = doc.rawWords.map { word ->
                if (word.id == wordId) word.copy(text = cleaned) else word
            }
            val repacedLines = LyricsPacingEngine.buildLines(updatedWords, doc.style)
            doc.copy(rawWords = updatedWords, lines = repacedLines)
        }
    }

    suspend fun importSrtCaptions(srtText: String) {
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        val existingStyle = loaded.captionDocument?.style ?: CaptionStyle()
        val rawParsed = if (LrcCaptionCodec.looksLikeLrc(srtText)) {
            LrcCaptionCodec.decode(
                projectId = loaded.project.id,
                lrcText = srtText,
                style = existingStyle,
            )
        } else {
            SrtCaptionCodec.decode(
                projectId = loaded.project.id,
                srtText = srtText,
                style = existingStyle,
            )
        }
        if (rawParsed.lines.isEmpty()) {
            store.updateLoaded { it.copy(error = EditorError.CAPTIONS_FAILED) }
            return
        }
        val activeSource = loaded.project.audioClips().firstOrNull()
            ?: loaded.project.videoClips().firstOrNull { !it.isStillImage }
        val parsed = if (activeSource != null) {
            val trimStartUs = TimelineSanitizer.effectiveTrimStartMs(activeSource) * 1_000L
            val trimEndUs = TimelineSanitizer.effectiveTrimEndMs(activeSource) * 1_000L
            val shiftUs = activeSource.startTimeMs.coerceAtLeast(0L) * 1_000L
            val speed = TimelineSanitizer.effectiveSpeed(activeSource).coerceAtLeast(0.1f)
            val hasRamp = activeSource.speedRamp != SpeedRampPreset.NONE
            val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(activeSource).coerceAtLeast(1L)
            val sourceDurationUs = TimelineSanitizer.effectiveSourceDurationMs(activeSource) * 1_000L
            val hasRightTrim = trimEndUs > trimStartUs && sourceDurationUs > 0L && trimEndUs < sourceDurationUs
            if (trimStartUs > 0L || hasRightTrim || shiftUs > 0L || speed != 1.0f || hasRamp) {
                fun mapSourceUs(srcUs: Long): Long {
                    val relUs = (srcUs - trimStartUs).coerceAtLeast(0L)
                    return if (hasRamp) {
                        val timelineMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                            sourceOffsetMs = (relUs / 1_000L).coerceIn(0L, sourceSpanMs),
                            sourceSpanMs = sourceSpanMs,
                            baseSpeed = speed,
                            preset = activeSource.speedRamp,
                        )
                        timelineMs * 1_000L + shiftUs
                    } else {
                        (relUs.toDouble() / speed.toDouble()).toLong() + shiftUs
                    }
                }
                val mappedLines = rawParsed.lines.mapNotNull { line ->
                    if (trimEndUs > trimStartUs && (line.endTimeUs <= trimStartUs || line.startTimeUs >= trimEndUs)) {
                        return@mapNotNull null
                    }
                    val start = mapSourceUs(line.startTimeUs.coerceAtLeast(trimStartUs))
                    val end = mapSourceUs(line.endTimeUs.coerceAtMost(if (trimEndUs > trimStartUs) trimEndUs else line.endTimeUs))
                        .coerceAtLeast(start + 120_000L)
                    val mappedWords = line.words.mapNotNull { w ->
                        if (trimEndUs > trimStartUs && (w.endUs <= trimStartUs || w.startUs >= trimEndUs)) {
                            return@mapNotNull null
                        }
                        val ws = mapSourceUs(w.startUs.coerceAtLeast(trimStartUs))
                        val we = mapSourceUs(w.endUs.coerceAtMost(if (trimEndUs > trimStartUs) trimEndUs else w.endUs))
                            .coerceAtLeast(ws + 40_000L)
                        w.copy(startUs = ws, endUs = we)
                    }
                    line.copy(startTimeUs = start, endTimeUs = end, words = mappedWords)
                }
                if (mappedLines.isNotEmpty()) {
                    rawParsed.copy(
                        rawWords = mappedLines.flatMap { it.words },
                        lines = mappedLines,
                    )
                } else {
                    rawParsed
                }
            } else {
                rawParsed
            }
        } else {
            rawParsed
        }
        store.commitCaptions(targetCaptions = parsed, undoable = true)
    }

    suspend fun clearCaptions() {
        store.commitCaptions(targetCaptions = null, undoable = true)
    }

    fun updateBeatDetectionOptions(
        mode: BeatDetectionMode,
        sensitivity: BeatSensitivity,
        percussiveFocus: Boolean,
    ) {
        store.updateLoaded { current ->
            if (current.isDetectingBeats) {
                current
            } else {
                current.copy(
                    beatDetectionMode = mode,
                    beatSensitivity = sensitivity,
                    beatPercussiveFocus = percussiveFocus,
                )
            }
        }
    }

    suspend fun autoDetectBeats() {
        var claimedProject: Project? = null
        var claimedMode = BeatDetectionMode.ALL_BEATS
        var claimedSensitivity = BeatSensitivity.BALANCED
        var claimedPercussiveFocus = true
        store.updateLoaded { current ->
            if (current.isBusy) {
                claimedProject = null
                current
            } else {
                claimedProject = current.project
                claimedMode = current.beatDetectionMode
                claimedSensitivity = current.beatSensitivity
                claimedPercussiveFocus = current.beatPercussiveFocus
                current.copy(isDetectingBeats = true, error = null)
            }
        }
        val projectSnapshot = claimedProject ?: return
        try {
            val allSourceClips = projectSnapshot.audioClips()
                .ifEmpty { projectSnapshot.videoClips().filter { !it.isStillImage } }
                .sortedBy { it.startTimeMs }
            if (allSourceClips.isEmpty()) {
                store.updateLoaded { it.copy(detectedBeatBpm = null, error = EditorError.BEATS_DETECT_FAILED) }
                return
            }
            val hasSubstantialClips = allSourceClips.any {
                TimelineSanitizer.effectiveSourceSpanMs(it) >= MIN_SUBSTANTIAL_CLIP_MS
            }
            val sourceClips = allSourceClips
                .filter { !hasSubstantialClips || TimelineSanitizer.effectiveSourceSpanMs(it) >= MIN_SUBSTANTIAL_CLIP_MS }
                .take(MAX_BEAT_SOURCE_CLIPS)

            val allMarkers = ArrayList<BeatMarker>()
            var weightedBpmSum = 0.0
            var weightedBpmCount = 0
            var decodedSourceMs = 0L

            for (sourceClip in sourceClips) {
                currentCoroutineContext().ensureActive()
                val clipSourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(sourceClip).coerceAtLeast(1L)
                if (decodedSourceMs > 0L && decodedSourceMs + clipSourceSpanMs > MAX_BEAT_TOTAL_SOURCE_MS) {
                    break
                }
                val mediaFile = mediaStorage.resolve(sourceClip.mediaUri) ?: continue
                val pcm = runInterruptible(ioDispatcher) {
                    pcmAudioExtractor.extractMono16k(
                        mediaFile = mediaFile,
                        trimStartMs = TimelineSanitizer.effectiveTrimStartMs(sourceClip),
                        trimEndMs = TimelineSanitizer.effectiveTrimEndMs(sourceClip),
                    )
                }
                decodedSourceMs += clipSourceSpanMs
                currentCoroutineContext().ensureActive()
                if (pcm.isEmpty()) continue
                val clipSpeed = TimelineSanitizer.effectiveSpeed(sourceClip).toDouble().coerceAtLeast(0.1)
                val clipResult = withContext(Dispatchers.Default) {
                    val primary = detectOnsetMarkers(
                        samples = pcm,
                        sampleRateHz = 16_000,
                        baseOffsetMs = sourceClip.startTimeMs.coerceAtLeast(0L),
                        speed = clipSpeed,
                        sourceSpanMs = clipSourceSpanMs,
                        speedRamp = sourceClip.speedRamp,
                        mode = claimedMode,
                        sensitivity = claimedSensitivity,
                        percussiveFocus = claimedPercussiveFocus,
                        isCancelled = { !isActive },
                    )
                    if (!isActive || primary.markers.isNotEmpty() || (!claimedPercussiveFocus && claimedSensitivity == BeatSensitivity.HIGH)) {
                        primary
                    } else {
                        // Soft/ambient tracks (e.g. glockenspiel/acoustic) can score below strict drum HPSS thresholds;
                        // retry once with full-band onset tracking + high sensitivity before reporting failure.
                        detectOnsetMarkers(
                            samples = pcm,
                            sampleRateHz = 16_000,
                            baseOffsetMs = sourceClip.startTimeMs.coerceAtLeast(0L),
                            speed = clipSpeed,
                            sourceSpanMs = clipSourceSpanMs,
                            speedRamp = sourceClip.speedRamp,
                            mode = claimedMode,
                            sensitivity = BeatSensitivity.HIGH,
                            percussiveFocus = false,
                            isCancelled = { !isActive },
                        )
                    }
                }
                currentCoroutineContext().ensureActive()
                if (clipResult.markers.isNotEmpty()) {
                    allMarkers.addAll(clipResult.markers)
                    if (clipResult.bpm > 0f && sourceClip.speedRamp == SpeedRampPreset.NONE) {
                        val timelineBpm = (clipResult.bpm.toDouble() * clipSpeed).coerceIn(30.0, 300.0)
                        weightedBpmSum += timelineBpm * clipResult.markers.size.toDouble()
                        weightedBpmCount += clipResult.markers.size
                    }
                }
            }

            val mergeSpacingMs = if (claimedMode == BeatDetectionMode.BASS_DROPS) {
                BASS_DROP_SPACING_MS
            } else {
                MIN_BEAT_SPACING_MS
            }
            val mergedMarkers = mergeAndCapBeatMarkers(allMarkers, mergeSpacingMs)
            if (mergedMarkers.isEmpty()) {
                store.updateLoaded { it.copy(detectedBeatBpm = null, error = EditorError.BEATS_DETECT_FAILED) }
                return
            }
            val resolvedBpm = if (weightedBpmCount > 0) {
                (weightedBpmSum / weightedBpmCount.toDouble()).toFloat()
            } else {
                null
            }
            val outcome = store.transition(keepActiveDialog = true, undoable = true, allowBusy = true) { project ->
                BeatSyncEngine.replaceMarkers(project, mergedMarkers)
            }
            if (outcome == EditorEditOutcome.APPLIED) {
                store.updateLoaded { it.copy(detectedBeatBpm = resolvedBpm) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(detectedBeatBpm = null, error = EditorError.BEATS_DETECT_FAILED) }
        } finally {
            store.updateLoaded { it.copy(isDetectingBeats = false) }
        }
    }

    private suspend fun updateCaptionDocument(transform: (CaptionDocument) -> CaptionDocument) {
        store.transformCaptions(undoable = true) { project, existing ->
            val current = existing ?: CaptionDocument(
                projectId = project.id,
                rawWords = emptyList(),
                lines = emptyList(),
            )
            val updated = transform(current)
            if (updated == current) existing else updated
        }
    }

    /**
     * Offline spectral-flux + Ellis DP beat tracker powered by [SpectralAudioEngine]
     * (librosa-inspired, zero network/native libs).
     */
    private data class ClipBeatDetectionResult(
        val markers: List<BeatMarker>,
        val bpm: Float,
    )

    private fun detectOnsetMarkers(
        samples: ShortArray,
        sampleRateHz: Int,
        baseOffsetMs: Long,
        speed: Double = 1.0,
        sourceSpanMs: Long = 1L,
        speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
        mode: BeatDetectionMode = BeatDetectionMode.ALL_BEATS,
        sensitivity: BeatSensitivity = BeatSensitivity.BALANCED,
        percussiveFocus: Boolean = true,
        isCancelled: () -> Boolean = { false },
    ): ClipBeatDetectionResult {
        if (samples.isEmpty() || sampleRateHz <= 0) return ClipBeatDetectionResult(emptyList(), 0f)
        val safeSpeed = speed.coerceAtLeast(0.1)
        val timelineMinSpacingMs = if (mode == BeatDetectionMode.BASS_DROPS) {
            BASS_DROP_SPACING_MS
        } else {
            MIN_BEAT_SPACING_MS
        }
        val sourceMinSpacingMs = (timelineMinSpacingMs * safeSpeed)
            .roundToLong()
            .coerceIn(120L, MAX_SOURCE_MIN_SPACING_MS)
        val tracked = SpectralAudioEngine.trackBeats(
            samples = samples,
            sampleRateHz = sampleRateHz,
            minSpacingMs = sourceMinSpacingMs,
            isCancelled = isCancelled,
            mode = mode,
            sensitivity = sensitivity,
            percussiveFocus = percussiveFocus,
        )
        if (tracked.beatTimesMs.isEmpty()) return ClipBeatDetectionResult(emptyList(), 0f)
        val markers = ArrayList<BeatMarker>(tracked.beatTimesMs.size)
        var lastBeatMs = -MIN_BEAT_SPACING_MS
        for (i in tracked.beatTimesMs.indices) {
            val sourceMs = tracked.beatTimesMs[i]
            val timeMs = if (speedRamp != SpeedRampPreset.NONE) {
                baseOffsetMs + SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                    sourceOffsetMs = sourceMs.coerceIn(0L, sourceSpanMs),
                    sourceSpanMs = sourceSpanMs,
                    baseSpeed = safeSpeed.toFloat(),
                    preset = speedRamp,
                )
            } else {
                baseOffsetMs + (sourceMs.toDouble() / safeSpeed).toLong()
            }
            if (timeMs - lastBeatMs >= MIN_BEAT_SPACING_MS) {
                val strength = tracked.beatStrengths.getOrElse(i) { BeatMarker.DEFAULT_INTENSITY }
                    .coerceIn(0.1f, 1.0f)
                markers.add(
                    BeatMarker(
                        id = idProvider(),
                        timeMs = timeMs,
                        effect = BeatEffectKind.NONE,
                        strength = strength,
                    ),
                )
                lastBeatMs = timeMs
            }
        }
        return ClipBeatDetectionResult(markers = markers, bpm = tracked.bpm)
    }

    private fun mergeAndCapBeatMarkers(
        raw: List<BeatMarker>,
        minSpacingMs: Long = MIN_BEAT_SPACING_MS,
    ): List<BeatMarker> {
        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.timeMs }
        val merged = ArrayList<BeatMarker>(minOf(sorted.size, MAX_AUTO_BEAT_MARKERS))
        for (marker in sorted) {
            if (merged.size >= MAX_AUTO_BEAT_MARKERS) break
            val prev = merged.lastOrNull()
            if (prev == null || marker.timeMs - prev.timeMs >= minSpacingMs) {
                merged.add(marker)
            } else if (marker.strength > prev.strength) {
                merged[merged.lastIndex] = marker
            }
        }
        return merged
    }

    private companion object {
        const val MIN_BEAT_SPACING_MS = 280L
        const val BASS_DROP_SPACING_MS = 420L
        const val MAX_SOURCE_MIN_SPACING_MS = 2_000L
        const val MIN_SUBSTANTIAL_CLIP_MS = 600L
        const val MAX_BEAT_SOURCE_CLIPS = 32
        const val MAX_BEAT_TOTAL_SOURCE_MS = 15L * 60_000L
        const val MAX_AUTO_BEAT_MARKERS = 2_000
    }
}

/**
 * Owns export preference persistence, pre-flight validation, Media3 export progress + stopwatch
 * timing, gallery/SAF saving, and clean cancellation.
 */
class EditorExportCoordinator(
    private val store: EditorProjectStore,
    private val mediaStorage: ProjectMediaStorage,
    private val videoExporter: VideoExporter,
    private val exportSaver: ExportSaver,
    private val cacheSpaceProvider: () -> Long,
    private val tempDirectory: File,
    private val emitEffect: suspend (EditorEffect) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val nanoClock: () -> Long = System::nanoTime,
    private val foregroundController: ExportForegroundController = NoOpExportForegroundController,
) {
    private var exportJob: Job? = null
    private var cancellingExportJob: Job? = null
    private val activeExportRunId = AtomicLong(0L)

    /**
     * Persists the chosen export quality/frame-rate/bitrate on the project model. Deliberately
     * NOT undoable: export preferences follow the documented store exemption for preference
     * semantics (like exportStartedAt bookkeeping) rather than timeline content — the same
     * choice is reachable from multiple sheets/batch flows, and an undo entry here would force
     * the user to undo a rendering setting to reach an earlier timeline edit.
     */
    suspend fun selectExportQuality(
        quality: ExportQuality,
        frameRate: ExportFrameRate?,
        bitrate: ExportBitrate?,
    ) {
        store.transition(keepActiveDialog = true, undoable = false) { project ->
            val updated = project.copy(
                exportQuality = quality,
                exportFrameRate = frameRate ?: project.exportFrameRate,
                exportBitrate = bitrate ?: project.exportBitrate,
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun startExport(
        destinationUri: String?,
        quality: ExportQuality?,
        frameRate: ExportFrameRate?,
        bitrate: ExportBitrate?,
    ) {
        cancellingExportJob?.join()
        cancellingExportJob = null
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        if (!loaded.project.hasVideoContent()) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_NOTHING) }
            return
        }
        if (quality != null || frameRate != null || bitrate != null) {
            selectExportQuality(
                quality = quality ?: loaded.project.exportQuality,
                frameRate = frameRate,
                bitrate = bitrate,
            )
        }
        val freshLoaded = store.loadedOrNull ?: return
        if (freshLoaded.missingMediaCount > 0) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_FAILED) }
            return
        }
        if (destinationUri == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            emitEffect(
                EditorEffect.RequestExportDocument(
                    suggestedName = buildExportFileName(freshLoaded.project.title, clockMs()),
                ),
            )
            return
        }
        val requiredBytes = ExportResolutionPlanner.requiredExportBytes(
            project = freshLoaded.project,
            durationMs = freshLoaded.project.timelineDurationMs(),
        )
        if (cacheSpaceProvider() < requiredBytes) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_NO_SPACE) }
            return
        }

        val startNanos = nanoClock()
        var claimed = false
        store.updateLoaded { current ->
            if (current.isBusy) {
                claimed = false
                current
            } else {
                claimed = true
                current.copy(
                    activeDialog = null,
                    export = ExportUiState.Running(0),
                    exportElapsedMs = 0L,
                    error = null,
                )
            }
        }
        if (!claimed) return
        val runId = activeExportRunId.incrementAndGet()
        val outputFile = File(tempDirectory, "export_${idProvider()}.mp4")
        try {
            foregroundController.setOnTimeoutListener { handleForegroundTimeout(runId) }
            foregroundController.start()
            withContext(ioDispatcher) {
                outputFile.parentFile?.mkdirs()
                videoExporter.export(
                    project = freshLoaded.project,
                    mediaStorage = mediaStorage,
                    outputFile = outputFile,
                    captionDocument = freshLoaded.captionDocument,
                    onProgress = { percent ->
                        if (activeExportRunId.get() != runId) return@export
                        val clamped = percent.coerceIn(0, 99)
                        foregroundController.updateProgress(clamped)
                        val elapsedMs = ((nanoClock() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                        store.updateLoaded { state ->
                            if (state.export is ExportUiState.Running && activeExportRunId.get() == runId) {
                                state.copy(
                                    export = ExportUiState.Running(percent.coerceIn(0, 99)),
                                    exportElapsedMs = elapsedMs,
                                )
                            } else {
                                state
                            }
                        }
                    },
                )
            }
            currentCoroutineContext().ensureActive()
            if (activeExportRunId.get() != runId) return
            val saved = withContext(ioDispatcher) {
                if (destinationUri != null) {
                    exportSaver.saveToUriCancellable(outputFile, destinationUri)
                    null
                } else {
                    exportSaver.saveToGalleryCancellable(outputFile, freshLoaded.project.title)
                }
            }
            currentCoroutineContext().ensureActive()
            if (activeExportRunId.get() != runId) return
            val elapsedMs = ((nanoClock() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            store.updateLoaded {
                if (activeExportRunId.get() == runId) {
                    it.copy(
                        export = ExportUiState.Done(
                            savedToGallery = destinationUri == null,
                            shareUri = saved?.contentUri ?: destinationUri,
                        ),
                        exportElapsedMs = elapsedMs,
                        exportFinishedAtEpochMs = clockMs(),
                    )
                } else {
                    it
                }
            }
        } catch (cancelled: CancellationException) {
            if (activeExportRunId.get() == runId) {
                store.updateLoaded { it.copy(export = ExportUiState.Idle) }
            }
            throw cancelled
        } catch (failure: VideoExportException) {
            if (activeExportRunId.get() == runId) {
                store.updateLoaded {
                    it.copy(export = ExportUiState.Idle, error = mapExportError(failure.reason))
                }
            }
        } catch (ignored: Exception) {
            if (activeExportRunId.get() == runId) {
                val mappedError = if (isNoSpaceError(ignored)) {
                    EditorError.EXPORT_NO_SPACE
                } else {
                    EditorError.EXPORT_SAVE_FAILED
                }
                store.updateLoaded {
                    it.copy(export = ExportUiState.Idle, error = mappedError)
                }
            }
        } finally {
            if (activeExportRunId.get() == runId) {
                foregroundController.setOnTimeoutListener(null)
                foregroundController.stop()
            }
            runCatching { if (outputFile.exists()) outputFile.delete() }
        }
    }

    val isExporting: Boolean
        get() = exportJob?.isActive == true

    fun trackExportJob(job: Job) {
        exportJob = job
    }

    fun addBatchExportRange(label: String, startMs: Long, endMs: Long) {
        val loaded = store.loadedOrNull ?: return
        val totalMs = loaded.project.timelineDurationMs()
        if (totalMs < TimelineRangeSlicer.MIN_RANGE_DURATION_MS) return
        val clampedStart = startMs.coerceIn(0L, totalMs)
        val clampedEnd = endMs.coerceIn(0L, totalMs)
        if (clampedEnd - clampedStart < TimelineRangeSlicer.MIN_RANGE_DURATION_MS) return
        val nextIndex = loaded.batchExportRanges.size + 1
        val cleanLabel = label.trim().ifBlank { "Clip $nextIndex" }.take(32)
        val newRange = ExportTimelineRange(
            id = idProvider(),
            label = cleanLabel,
            startMs = clampedStart,
            endMs = clampedEnd,
        )
        store.updateLoaded { state ->
            if (state.batchExportRanges.size >= MAX_BATCH_RANGES) state
            else state.copy(batchExportRanges = state.batchExportRanges + newRange)
        }
    }

    fun removeBatchExportRange(rangeId: String) {
        store.updateLoaded { state ->
            state.copy(batchExportRanges = state.batchExportRanges.filterNot { it.id == rangeId })
        }
    }

    fun clearBatchExportRanges() {
        store.updateLoaded { it.copy(batchExportRanges = emptyList()) }
    }

    suspend fun startBatchExport(
        quality: ExportQuality?,
        frameRate: ExportFrameRate?,
        bitrate: ExportBitrate?,
    ) {
        cancellingExportJob?.join()
        cancellingExportJob = null
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        if (!loaded.project.hasVideoContent()) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_NOTHING) }
            return
        }
        val totalMs = loaded.project.timelineDurationMs()
        val ranges = TimelineRangeSlicer.sanitizeRanges(loaded.batchExportRanges, totalMs)
        if (ranges.isEmpty()) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_NOTHING) }
            return
        }
        if (quality != null || frameRate != null || bitrate != null) {
            selectExportQuality(
                quality = quality ?: loaded.project.exportQuality,
                frameRate = frameRate,
                bitrate = bitrate,
            )
        }
        val freshLoaded = store.loadedOrNull ?: return
        if (freshLoaded.missingMediaCount > 0) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_FAILED) }
            return
        }
        // Multi-range batch export persists every range via MediaStore RELATIVE_PATH (API 29+).
        // Gate BEFORE rendering: on API 26-28 every range would otherwise render end-to-end into
        // the cache and then be discarded, wasting minutes of encoder work for nothing.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_UNSUPPORTED) }
            return
        }
        // Each range renders into cache, saves to Gallery/Movies, and deletes its temp cache MP4 before the next.
        // Sum all saved outputs on /data + 1 peak temp cache file + export headroom.
        val maxRangeDurationMs = ranges.maxOf { it.durationMs }
        val exportSpec = ExportResolutionPlanner.plan(freshLoaded.project)
        val totalSavedBytes = ranges.sumOf { ExportResolutionPlanner.estimateOutputBytes(exportSpec, it.durationMs) }
        val peakTempBytes = ExportResolutionPlanner.estimateOutputBytes(exportSpec, maxRangeDurationMs)
        val requiredBytes = totalSavedBytes + peakTempBytes + ExportResolutionPlanner.MIN_EXPORT_HEADROOM_BYTES
        if (cacheSpaceProvider() < requiredBytes) {
            store.updateLoaded { it.copy(error = EditorError.EXPORT_NO_SPACE) }
            return
        }

        val startNanos = nanoClock()
        var claimed = false
        store.updateLoaded { current ->
            if (current.isBusy) {
                claimed = false
                current
            } else {
                claimed = true
                current.copy(
                    activeDialog = null,
                    export = ExportUiState.Running(
                        percent = 0,
                        batchIndex = 0,
                        batchTotal = ranges.size,
                        currentLabel = ranges.first().label,
                    ),
                    exportElapsedMs = 0L,
                    error = null,
                )
            }
        }
        if (!claimed) return

        val runId = activeExportRunId.incrementAndGet()
        val total = ranges.size
        var exportedCount = 0
        var lastShareUri: String? = null
        val failedLabels = mutableListOf<String>()
        var lastError: EditorError? = null

        try {
            foregroundController.setOnTimeoutListener { handleForegroundTimeout(runId) }
            foregroundController.start()
            for ((index, range) in ranges.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (activeExportRunId.get() != runId) return
                val initElapsedMs = ((nanoClock() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                foregroundController.updateProgress(((index * 100) / total).coerceIn(0, 99))
                store.updateLoaded { state ->
                    if (state.export is ExportUiState.Running && activeExportRunId.get() == runId) {
                        state.copy(
                            export = ExportUiState.Running(
                                percent = 0,
                                batchIndex = index,
                                batchTotal = total,
                                currentLabel = range.label,
                            ),
                            exportElapsedMs = initElapsedMs,
                        )
                    } else {
                        state
                    }
                }

                val slicedProject = TimelineRangeSlicer.sliceProject(
                    project = freshLoaded.project,
                    startMs = range.startMs,
                    endMs = range.endMs,
                )
                if (!slicedProject.hasVideoContent()) {
                    failedLabels.add(range.label)
                    continue
                }
                val slicedCaptions = CaptionRangeSlicer.slice(
                    document = freshLoaded.captionDocument,
                    rangeStartMs = range.startMs,
                    rangeEndMs = range.endMs,
                )
                val outputFile = File(tempDirectory, "export_${idProvider()}.mp4")
                try {
                    withContext(ioDispatcher) {
                        outputFile.parentFile?.mkdirs()
                        videoExporter.export(
                            project = slicedProject,
                            mediaStorage = mediaStorage,
                            outputFile = outputFile,
                            captionDocument = slicedCaptions,
                            onProgress = { clipPercent ->
                                if (activeExportRunId.get() != runId) return@export
                                val overall = (((index * 100) + clipPercent.coerceIn(0, 99)) / total).coerceIn(0, 99)
                                foregroundController.updateProgress(overall)
                                val elapsedMs = ((nanoClock() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                                store.updateLoaded { state ->
                                    if (state.export is ExportUiState.Running && activeExportRunId.get() == runId) {
                                        state.copy(
                                            export = ExportUiState.Running(
                                                percent = clipPercent.coerceIn(0, 99),
                                                batchIndex = index,
                                                batchTotal = total,
                                                currentLabel = range.label,
                                            ),
                                            exportElapsedMs = elapsedMs,
                                        )
                                    } else {
                                        state
                                    }
                                }
                            },
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    if (activeExportRunId.get() != runId) return
                    val safeTitle = freshLoaded.project.title.trim().take(20).ifBlank { "Project" }
                    val safeLabel = range.label.trim().take(12).ifBlank { "Clip" }
                    val saved = withContext(ioDispatcher) {
                        exportSaver.saveToGalleryCancellable(outputFile, "${safeTitle}_${safeLabel}_${index + 1}")
                    }
                    exportedCount += 1
                    lastShareUri = saved.contentUri ?: lastShareUri
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: VideoExportException) {
                    failedLabels.add(range.label)
                    lastError = mapExportError(failure.reason)
                } catch (ignored: Exception) {
                    failedLabels.add(range.label)
                    lastError = if (isNoSpaceError(ignored)) EditorError.EXPORT_NO_SPACE else EditorError.EXPORT_SAVE_FAILED
                } finally {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                }
            }

            currentCoroutineContext().ensureActive()
            if (activeExportRunId.get() != runId) return
            val elapsedMs = ((nanoClock() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            store.updateLoaded { state ->
                if (activeExportRunId.get() != runId) {
                    state
                } else if (exportedCount == 0) {
                    state.copy(
                        export = ExportUiState.Idle,
                        error = lastError ?: EditorError.EXPORT_FAILED,
                    )
                } else {
                    state.copy(
                        export = ExportUiState.Done(
                            savedToGallery = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
                            shareUri = lastShareUri,
                            exportedCount = exportedCount,
                            failedLabels = failedLabels.toList(),
                        ),
                        exportElapsedMs = elapsedMs,
                        exportFinishedAtEpochMs = clockMs(),
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            if (activeExportRunId.get() == runId) {
                store.updateLoaded { it.copy(export = ExportUiState.Idle) }
            }
            throw cancelled
        } catch (failure: Exception) {
            if (activeExportRunId.get() == runId) {
                store.updateLoaded {
                    it.copy(
                        export = ExportUiState.Idle,
                        error = if (isNoSpaceError(failure)) EditorError.EXPORT_NO_SPACE else EditorError.EXPORT_FAILED,
                    )
                }
            }
        } finally {
            if (activeExportRunId.get() == runId) {
                foregroundController.setOnTimeoutListener(null)
                foregroundController.stop()
            }
        }
    }

    private fun handleForegroundTimeout(runId: Long) {
        if (!activeExportRunId.compareAndSet(runId, runId + 1L)) return
        foregroundController.setOnTimeoutListener(null)
        val active = exportJob
        if (active != null) cancellingExportJob = active
        active?.cancel()
        exportJob = null
        store.updateLoaded { it.copy(export = ExportUiState.Idle, error = EditorError.EXPORT_FAILED) }
    }

    fun cancelExport() {
        activeExportRunId.incrementAndGet()
        foregroundController.setOnTimeoutListener(null)
        foregroundController.stop()
        val active = exportJob
        if (active != null) cancellingExportJob = active
        active?.cancel()
        exportJob = null
        store.updateLoaded { it.copy(export = ExportUiState.Idle) }
    }

    fun dismissExportDone() {
        store.updateLoaded { it.copy(export = ExportUiState.Idle) }
    }

    private companion object {
        const val MAX_BATCH_RANGES = 20
    }
}
