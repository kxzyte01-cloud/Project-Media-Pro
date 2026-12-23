package com.projectmediapro.app.data.export

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import com.google.common.collect.ImmutableList
import com.projectmediapro.core.model.CanvasBackground
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.app.editor.resolveActivePlaybackSpeed
import com.projectmediapro.app.playback.CaptionFrameSource
import com.projectmediapro.app.playback.LiveAudioEnhanceProcessor
import com.projectmediapro.app.playback.effects.BeatFxSnapshot
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.LiveColorGradeGlEffect
import com.projectmediapro.app.playback.effects.MorphCutClipSpan
import com.projectmediapro.app.playback.effects.MorphCutGlEffect
import com.projectmediapro.app.playback.effects.MorphCutMath
import com.projectmediapro.app.playback.DeviceMemoryBudget
import com.projectmediapro.app.playback.effects.CornerPinGlEffect
import com.projectmediapro.app.playback.effects.CornerPinParams
import com.projectmediapro.app.playback.effects.CubeLutGlEffect
import com.projectmediapro.app.playback.effects.CubeLutParams
import com.projectmediapro.app.playback.effects.GlowGlEffect
import com.projectmediapro.app.playback.effects.GlowParams
import com.projectmediapro.app.playback.effects.RainGlassGlEffect
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.AutoCutoutGlEffect
import com.projectmediapro.app.playback.effects.AutoCutoutParams
import com.projectmediapro.app.playback.effects.DepthBlurGlEffect
import com.projectmediapro.app.playback.effects.DepthBlurParams
import com.projectmediapro.app.playback.effects.ShapeMaskGlEffect
import com.projectmediapro.app.playback.effects.ShapeMaskParams
import com.projectmediapro.core.model.AudioDuckingEnvelope
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.SpeechWindowMs
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.tracksOf
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionCanvasRenderer
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Media3 1.4.1 [Transformer] WYSIWYG exporter.
 *
 * All Media3 1.4.1 invariants verified:
 * - Uses `LiveAudioEnhanceProcessor.update(...)` for 4x boost + soft-knee limiter + EQ + sweep.
 * - Uses `Effects.createExperimentalSpeedChangingEffect(speedProvider)` for video & audio speed.
 * - Preserves positioned multi-lane audio offsets & gaps using a temporary silent PCM WAV file
 *   (Media3 1.4.1 predates 1.5.0's `addGap`) and spills overlapping clips into parallel sequences.
 * - Skips muted audio clips instead of setting both `removeVideo = true` and `removeAudio = true`.
 * - Rebuilds a fresh [Composition] on HEVC -> H.264 graceful fallback so no stateful processors
 *   or GL effects are ever reused across runs.
 * - Probes first video clip's source dimensions so `CanvasAspect.ORIGINAL` preserves portrait 9:16.
 * - Burns all 31 kinetic caption templates frame-for-frame via an isolated [CaptionCanvasRenderer]
 *   instance passed into [ExportOverlayCompositor].
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Media3VideoExporter(
    context: Context,
) : VideoExporter {

    private val appContext = context.applicationContext

    override suspend fun export(
        project: Project,
        mediaStorage: ProjectMediaStorage,
        outputFile: File,
        captionDocument: CaptionDocument?,
        onProgress: (Int) -> Unit,
    ) {
        val (srcW, srcH) = probeFirstVideoDimensions(project, mediaStorage)
        val spec = ExportResolutionPlanner.plan(project, srcW, srcH)
        val silentGapFile = File(outputFile.parentFile ?: appContext.cacheDir, "silence_gap_${System.nanoTime()}.wav")
        try {
            val (primaryComposition, primaryCompositor) = buildComposition(project, mediaStorage, spec, silentGapFile, captionDocument)
            try {
                try {
                    runTransformer(
                        composition = primaryComposition,
                        outputFile = outputFile,
                        spec = spec,
                        videoMimeType = spec.primaryVideoMimeType,
                        onProgress = onProgress,
                    )
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable + Dispatchers.Main) {
                        kotlinx.coroutines.yield()
                    }
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    throw cancelled
                } finally {
                    primaryCompositor?.releaseHostResources()
                }
            } catch (primaryErr: VideoExportException) {
                val canFallbackToH264 = spec.primaryVideoMimeType != spec.fallbackVideoMimeType &&
                    primaryErr.reason != VideoExportException.Reason.NO_SPACE
                if (!canFallbackToH264) {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    throw primaryErr
                }
                runCatching { if (outputFile.exists()) outputFile.delete() }
                val (fallbackComposition, fallbackCompositor) = buildComposition(project, mediaStorage, spec, silentGapFile, captionDocument)
                try {
                    runTransformer(
                        composition = fallbackComposition,
                        outputFile = outputFile,
                        spec = spec,
                        videoMimeType = spec.fallbackVideoMimeType,
                        onProgress = onProgress,
                    )
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable + Dispatchers.Main) {
                        kotlinx.coroutines.yield()
                    }
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    throw cancelled
                } catch (fallbackErr: Throwable) {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    throw fallbackErr
                } finally {
                    fallbackCompositor?.releaseHostResources()
                }
            } catch (primaryUnexpected: Throwable) {
                if (primaryUnexpected !is CancellationException) {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                }
                throw primaryUnexpected
            }
        } finally {
            runCatching { if (silentGapFile.exists()) silentGapFile.delete() }
        }
    }

    private fun buildComposition(
        project: Project,
        mediaStorage: ProjectMediaStorage,
        spec: ExportSpec,
        silentGapFile: File,
        captionDocument: CaptionDocument?,
    ): Pair<Composition, ExportOverlayCompositor?> {
        val captionOffsetUs = captionDocument?.globalOffsetUs ?: 0L
        val speechWindows = AudioDuckingEnvelope.mergeWindows(
            captionDocument?.lines
                ?.filter { it.endTimeUs > it.startTimeUs }
                ?.mapNotNull { line ->
                    val startMs = ((line.startTimeUs + captionOffsetUs) / 1_000L).coerceAtLeast(0L)
                    val endMs = ((line.endTimeUs + captionOffsetUs) / 1_000L).coerceAtLeast(0L)
                    if (endMs > startMs) SpeechWindowMs(startMs = startMs, endMs = endMs) else null
                }
                .orEmpty(),
        )
        val duckGainAtTimelineMs: ((Long) -> Float)? = if (speechWindows.isNotEmpty()) {
            { timelineMs -> AudioDuckingEnvelope.gainAt(timelineMs, speechWindows).toFloat().coerceIn(0f, 1f) }
        } else {
            null
        }
        val hasBeatFx = project.beatMarkers.isNotEmpty() &&
            (project.soundReactiveEnabled || project.beatMarkers.any { it.effect != BeatEffectKind.NONE })

        val resolvedVideoEntries = mutableListOf<Triple<Clip, File, Long>>()
        val exportSpans = mutableListOf<MorphCutClipSpan>()
        var spanCursorMs = 0L
        for (clip in project.videoClips()) {
            val file = mediaStorage.resolve(clip.mediaUri)
            if (file == null || !file.exists() || file.length() <= 0L) {
                throw VideoExportException(
                    reason = VideoExportException.Reason.FAILED,
                    message = "Missing video or image file for clip ${clip.id}.",
                )
            }
            val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip)
            if (clipDurMs <= 0L) continue
            resolvedVideoEntries.add(Triple(clip, file, clipDurMs))
            exportSpans.add(MorphCutClipSpan(clip.id, spanCursorMs, clipDurMs, clip.visualEffects))
            spanCursorMs += clipDurMs
        }
        val morphCutWindows = MorphCutMath.buildExportWindows(exportSpans)
        val hasAnyCornerPin = resolvedVideoEntries.any { it.first.visualEffects?.hasCornerPin == true }
        val hasAnyAutoCutout = resolvedVideoEntries.any { it.first.visualEffects?.hasAutoCutout == true }
        val hasAnyDepthBlur = resolvedVideoEntries.any { it.first.visualEffects?.hasDepthBlur == true }
        val hasAnyMask = resolvedVideoEntries.any { it.first.hasActiveMask }
        val hasCompositionCanvasBg =
            (hasAnyMask || hasAnyCornerPin || hasAnyAutoCutout) && project.canvasBackground != CanvasBackground.BLACK

        val videoItems = mutableListOf<EditedMediaItem>()
        val exportVideoIntervals = mutableListOf<Triple<Long, Long, Clip>>()
        var videoCursorMs = 0L
        var hasAudioLessVideoItem = false
        var hasAudioBearingVideoItem = false
        for (idx in resolvedVideoEntries.indices) {
            val (clip, file, clipDurMs) = resolvedVideoEntries[idx]
            if (clip.isStillImage || clip.muted || !hasAudioTrack(file)) {
                hasAudioLessVideoItem = true
            } else {
                hasAudioBearingVideoItem = true
            }
            val morphIn = idx > 0 && MorphCutMath.junctionDurationMs(exportSpans[idx - 1], exportSpans[idx]) > 0L
            val morphOut = idx + 1 < exportSpans.size && MorphCutMath.junctionDurationMs(exportSpans[idx], exportSpans[idx + 1]) > 0L
            videoItems.add(
                buildVideoEditedItem(
                    project = project,
                    clip = clip,
                    file = file,
                    spec = spec,
                    clipTimelineStartMs = videoCursorMs,
                    duckGainAtTimelineMs = duckGainAtTimelineMs,
                    morphAudioSeamIn = morphIn,
                    morphAudioSeamOut = morphOut,
                    deferCanvasBgToComposition = hasCompositionCanvasBg,
                ),
            )
            exportVideoIntervals.add(Triple(videoCursorMs, videoCursorMs + clipDurMs, clip))
            videoCursorMs += clipDurMs
        }
        if (videoItems.isEmpty()) {
            throw VideoExportException(
                reason = VideoExportException.Reason.FAILED,
                message = "No playable video or image clips to export.",
            )
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences.add(EditedMediaItemSequence(videoItems))

        val totalVideoDurationMs = videoCursorMs.coerceAtLeast(1L)

        // Positioned multi-lane audio sequences clamped to totalVideoDurationMs so audio never outruns video.
        var silenceReady = false
        for (audioTrack in project.tracksOf(TrackType.AUDIO)) {
            val activeClips = audioTrack.clips
                .filter { !it.muted }
                .sortedBy { it.startTimeMs }
            if (activeClips.isEmpty()) continue

            val laneItems = mutableListOf<EditedMediaItem>()
            var cursorMs = 0L

            for (clip in activeClips) {
                val file = mediaStorage.resolve(clip.mediaUri) ?: continue
                if (!file.exists() || file.length() <= 0L) continue
                val startMs = clip.startTimeMs.coerceAtLeast(0L)
                if (startMs >= totalVideoDurationMs) continue
                val rawDurMs = TimelineSanitizer.effectiveDurationMs(clip)
                val maxAllowedDurMs = (totalVideoDurationMs - startMs).coerceAtLeast(0L)
                val durMs = rawDurMs.coerceAtMost(maxAllowedDurMs)
                if (durMs <= 0L) continue

                if (startMs < cursorMs) {
                    // Overlap on same track: spill into its own positioned sequence
                    if (!silenceReady) {
                        writeSilentWav(silentGapFile, SILENT_WAV_CHUNK_MS)
                        silenceReady = true
                    }
                    val spillItems = mutableListOf<EditedMediaItem>()
                    appendSilentGapItems(spillItems, silentGapFile, startMs)
                    spillItems.add(buildAudioEditedItem(clip, file, startMs, maxAllowedDurMs, duckGainAtTimelineMs))
                    sequences.add(EditedMediaItemSequence(spillItems))
                } else {
                    val gapMs = startMs - cursorMs
                    if (gapMs > 0L) {
                        if (!silenceReady) {
                            writeSilentWav(silentGapFile, SILENT_WAV_CHUNK_MS)
                            silenceReady = true
                        }
                        appendSilentGapItems(laneItems, silentGapFile, gapMs)
                    }
                    laneItems.add(buildAudioEditedItem(clip, file, startMs, maxAllowedDurMs, duckGainAtTimelineMs))
                    cursorMs = startMs + durMs
                }
            }
            if (laneItems.isNotEmpty()) {
                sequences.add(EditedMediaItemSequence(laneItems))
            }
        }

        // Unmuted PiP video overlay audio (positioned & clamped to totalVideoDurationMs)
        for (pipClip in project.overlayClips().filter { it.isVideo && !it.muted }) {
            val file = mediaStorage.resolve(pipClip.mediaUri) ?: continue
            if (!file.exists() || file.length() <= 0L || !hasAudioTrack(file)) continue
            val startMs = pipClip.startTimeMs.coerceAtLeast(0L)
            if (startMs >= totalVideoDurationMs) continue
            val maxAllowedDurMs = (totalVideoDurationMs - startMs).coerceAtLeast(0L)
            if (TimelineSanitizer.effectiveDurationMs(pipClip).coerceAtMost(maxAllowedDurMs) <= 0L) continue
            val pipAudioItems = mutableListOf<EditedMediaItem>()
            if (startMs > 0L) {
                if (!silenceReady) {
                    writeSilentWav(silentGapFile, SILENT_WAV_CHUNK_MS)
                    silenceReady = true
                }
                appendSilentGapItems(pipAudioItems, silentGapFile, startMs)
            }
            pipAudioItems.add(buildAudioEditedItem(pipClip, file, startMs, maxAllowedDurMs, duckGainAtTimelineMs))
            sequences.add(EditedMediaItemSequence(pipAudioItems))
        }

        val compositionBuilder = Composition.Builder(sequences)
        if (hasAudioLessVideoItem && hasAudioBearingVideoItem) {
            compositionBuilder.experimentalSetForceAudioTrack(true)
        }
        val memoryBudget = DeviceMemoryBudget.resolve(appContext)
        val hasOverlays = ExportOverlayCompositor.hasOverlayContent(project, captionDocument)
        val hasAnyLut = exportVideoIntervals.any { it.third.visualEffects?.hasCustomLut == true }
        val hasAnyRain = exportVideoIntervals.any { it.third.visualEffects?.rainGlass?.enabled == true }
        val hasAnyGlow = exportVideoIntervals.any { it.third.visualEffects?.hasGlow == true }
        // hasAnyCornerPin and hasAnyMask hoisted above per-clip build so deferCanvasBgToComposition matches composition level.
        val hasGlVideoEffects = hasBeatFx || hasAnyLut || hasAnyDepthBlur || hasAnyRain || hasAnyGlow || hasAnyCornerPin || hasAnyAutoCutout || hasAnyMask || project.videoClips().any { clip ->
            clip.visualEffects?.hasFades == true ||
                clip.hasActiveAnimation ||
                !EditorPlaybackMapper.toColorGradeParams(clip.visualEffects).isIdentity
        }
        if (hasOverlays || hasGlVideoEffects || project.canvasBackground != CanvasBackground.BLACK) {
            compositionBuilder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }
        val compositionVideoEffects = mutableListOf<Effect>()
        if (morphCutWindows.isNotEmpty()) {
            compositionVideoEffects.add(
                MorphCutGlEffect(
                    exportWindows = morphCutWindows,
                    maxWorkingDimension = minOf(maxOf(spec.width, spec.height), memoryBudget.maxWorkingDimension),
                ),
            )
        }
        // Composition-level ColorGrade, LUT, Rain, Glow, CornerPin, and ShapeMask avoid Media3 1.4.1 multi-item per-clip GlEffect drops.
        val hasAnyColorGrade = hasBeatFx || exportVideoIntervals.any { (_, _, clip) ->
            clip.visualEffects?.hasGradeTransitions == true ||
                clip.hasActiveAnimation ||
                !EditorPlaybackMapper.toColorGradeParams(clip.visualEffects).isIdentity
        }
        if (hasAnyColorGrade) {
            val gradeIntervals = exportVideoIntervals.toList()
            val beatProvider: ((Long) -> BeatFxSnapshot)? = if (hasBeatFx) {
                { ptsUs ->
                    EditorPlaybackMapper.evaluateBeatFx(project, (ptsUs / 1_000L).coerceAtLeast(0L))
                }
            } else {
                null
            }
            val gradeProvider: (Long) -> ColorGradeParams = { ptsUs ->
                val timelineMs = (ptsUs / 1_000L).coerceAtLeast(0L)
                val match = gradeIntervals.firstOrNull { (start, end, _) -> timelineMs in start until end }
                    ?: gradeIntervals.lastOrNull { (start, _, _) -> timelineMs >= start }
                    ?: gradeIntervals.firstOrNull()
                if (match == null) {
                    ColorGradeParams()
                } else {
                    val (startMs, endMs, clip) = match
                    val durMs = (endMs - startMs).coerceAtLeast(1L)
                    val posInClipMs = (timelineMs - startMs).coerceIn(0L, durMs)
                    EditorPlaybackMapper.toColorGradeParamsAt(clip.visualEffects, posInClipMs, durMs, clip.animation)
                }
            }
            compositionVideoEffects.add(
                LiveColorGradeGlEffect(
                    beatFxProvider = beatProvider,
                    paramsProvider = gradeProvider,
                ),
            )
        }
        if (hasAnyLut) {
            val lutIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, EditorPlaybackMapper.toCubeLutParams(clip.visualEffects?.customLut))
            }
            compositionVideoEffects.add(
                CubeLutGlEffect(
                    context = appContext,
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(lutIntervals, ptsUs / 1_000L, CubeLutParams.DISABLED)
                    },
                    loadSynchronously = true,
                ),
            )
        }
        if (hasAnyDepthBlur) {
            val depthBlurIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, DepthBlurParams.fromConfig(clip.visualEffects?.depthBlur))
            }
            compositionVideoEffects.add(
                DepthBlurGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(depthBlurIntervals, ptsUs / 1_000L, DepthBlurParams.DISABLED)
                    },
                    runSynchronously = true,
                ),
            )
        }
        if (hasAnyRain) {
            val rainIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, EditorPlaybackMapper.toRainGlassParams(clip.visualEffects?.rainGlass))
            }
            compositionVideoEffects.add(
                RainGlassGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(rainIntervals, ptsUs / 1_000L, RainGlassParams(enabled = false))
                    },
                ),
            )
        }
        if (hasAnyGlow) {
            val glowIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, EditorPlaybackMapper.toGlowParams(clip.visualEffects?.glow))
            }
            compositionVideoEffects.add(
                GlowGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(glowIntervals, ptsUs / 1_000L, GlowParams.DISABLED)
                    },
                ),
            )
        }
        if (hasAnyCornerPin) {
            val cornerPinIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, CornerPinParams.fromConfig(clip.visualEffects?.cornerPin))
            }
            compositionVideoEffects.add(
                CornerPinGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(cornerPinIntervals, ptsUs / 1_000L, CornerPinParams.DISABLED)
                    },
                ),
            )
        }
        if (hasAnyAutoCutout) {
            val autoCutoutIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, AutoCutoutParams.fromConfig(clip.visualEffects?.autoCutout))
            }
            compositionVideoEffects.add(
                AutoCutoutGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(autoCutoutIntervals, ptsUs / 1_000L, AutoCutoutParams.DISABLED)
                    },
                    runSynchronously = true,
                ),
            )
        }
        if (hasAnyMask) {
            val maskIntervals = exportVideoIntervals.map { (start, end, clip) ->
                Triple(start, end, ShapeMaskParams.fromStack(clip.mask))
            }
            compositionVideoEffects.add(
                ShapeMaskGlEffect(
                    paramsProvider = { ptsUs ->
                        resolveIntervalParam(maskIntervals, ptsUs / 1_000L, ShapeMaskParams.DISABLED)
                    },
                ),
            )
        }
        if (hasCompositionCanvasBg) {
            compositionVideoEffects.add(
                CanvasBackgroundGlEffect(
                    targetWidth = spec.width,
                    targetHeight = spec.height,
                    background = project.canvasBackground,
                    customColorArgb = project.canvasBackgroundColorArgb,
                ),
            )
        }
        var activeCompositor: ExportOverlayCompositor? = null
        if (hasOverlays) {
            var exportRendererRef: CaptionCanvasRenderer? = null
            val exportCaptionSource = if (captionDocument != null) {
                val exportRenderer = CaptionCanvasRenderer(File(appContext.filesDir, "fonts")).apply {
                    updateSpeedResolver { posMs -> resolveActivePlaybackSpeed(project, posMs) }
                    updateDanceSettings(project.lyricDanceSettings)
                    updateBeatMarkers(project.beatMarkers)
                    updateDocument(captionDocument)
                }.also { exportRendererRef = it }
                CaptionFrameSource { canvas, w, h, posMs ->
                    val glow = EditorPlaybackMapper.evaluateBeatFx(project, posMs).reactiveGlow
                    exportRenderer.drawFrame(canvas, w, h, posMs, glow)
                }
            } else {
                null
            }
            val compositor = try {
                ExportOverlayCompositor(
                    project = project,
                    mediaStorage = mediaStorage,
                    widthPx = spec.width,
                    heightPx = spec.height,
                    captionDocument = captionDocument,
                    captionFrameSource = exportCaptionSource,
                    onHostRelease = { exportRendererRef?.release() },
                    maxCompositorLongEdge = memoryBudget.compositorMaxLongEdge,
                )
            } catch (t: Throwable) {
                runCatching { exportRendererRef?.release() }
                throw t
            }
            activeCompositor = compositor
            compositionVideoEffects.add(OverlayEffect(ImmutableList.of<TextureOverlay>(compositor)))
        }
        if (compositionVideoEffects.isNotEmpty()) {
            compositionBuilder.setEffects(Effects(emptyList(), compositionVideoEffects))
        }
        return compositionBuilder.build() to activeCompositor
    }

    private fun buildVideoEditedItem(
        project: Project,
        clip: Clip,
        file: File,
        spec: ExportSpec,
        clipTimelineStartMs: Long,
        duckGainAtTimelineMs: ((Long) -> Float)?,
        morphAudioSeamIn: Boolean = false,
        morphAudioSeamOut: Boolean = false,
        deferCanvasBgToComposition: Boolean = false,
    ): EditedMediaItem {
        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
        val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val trimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val speed = TimelineSanitizer.effectiveSpeed(clip)

        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(file))
        if (!clip.isStillImage && trimEnd > trimStart) {
            mediaItemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(trimStart)
                    .setEndPositionMs(trimEnd)
                    .build(),
            )
        }

        val videoEffects = mutableListOf<Effect>()
        val audioProcessors = mutableListOf<AudioProcessor>()

        // True Media3 1.4.1 speed retiming (constant speed or SpeedRampEvaluator curve)
        val hasSpeedRamp = clip.speedRamp != SpeedRampPreset.NONE
        if (!clip.isStillImage && (speed != 1.0f || hasSpeedRamp)) {
            val provider = if (hasSpeedRamp) {
                val sourceSpanUs = TimelineSanitizer.effectiveSourceSpanMs(clip).coerceAtLeast(1L) * 1_000L
                rampSpeedProvider(clip.speedRamp, sourceSpanUs)
            } else {
                constantSpeedProvider(speed)
            }
            val speedPair = Effects.createExperimentalSpeedChangingEffect(provider)
            if (!clip.muted) {
                audioProcessors.add(speedPair.first)
            }
            videoEffects.add(speedPair.second)
        }

        val crop = clip.crop?.sanitized()?.takeUnless { it.isIdentity }
        if (crop != null) {
            val leftNdc = (crop.left * 2f) - 1f
            val rightNdc = (crop.right * 2f) - 1f
            val topNdc = 1f - (crop.top * 2f)
            val bottomNdc = 1f - (crop.bottom * 2f)
            videoEffects.add(Crop(leftNdc, rightNdc, bottomNdc, topNdc))
        }

        if (clip.rotationDegrees != 0 || clip.flipHorizontal || clip.flipVertical) {
            videoEffects.add(
                ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees((-clip.rotationDegrees).toFloat())
                    .setScale(
                        if (clip.flipHorizontal) -1f else 1f,
                        if (clip.flipVertical) -1f else 1f,
                    )
                    .build(),
            )
        }

        if (spec.enforceFrameRate && !clip.isStillImage) {
            videoEffects.add(FrameDropEffect.createDefaultFrameDropEffect(spec.frameRate.toFloat()))
        }

        // LiveColorGradeGlEffect is applied at composition-level above so multi-clip exports never drop per-clip GlEffects.

        if (project.canvasBackground == CanvasBackground.BLACK || deferCanvasBgToComposition) {
            videoEffects.add(
                Presentation.createForWidthAndHeight(
                    spec.width,
                    spec.height,
                    Presentation.LAYOUT_SCALE_TO_FIT,
                ),
            )
        } else {
            videoEffects.add(
                CanvasBackgroundGlEffect(
                    targetWidth = spec.width,
                    targetHeight = spec.height,
                    background = project.canvasBackground,
                    customColorArgb = project.canvasBackgroundColorArgb,
                ),
            )
        }

        if (!clip.isStillImage && !clip.muted) {
            val baseDsp = EditorPlaybackMapper.toAudioDspConfig(clip, durMs)
            val effectiveDsp = if (morphAudioSeamIn || morphAudioSeamOut) {
                baseDsp.copy(
                    fadeInMs = MorphCutMath.effectiveAudioSeamFadeMs(baseDsp.fadeInMs, morphAudioSeamIn, durMs),
                    fadeOutMs = MorphCutMath.effectiveAudioSeamFadeMs(baseDsp.fadeOutMs, morphAudioSeamOut, durMs),
                )
            } else {
                baseDsp
            }
            val dsp = LiveAudioEnhanceProcessor(
                clipTimelineStartMs = clipTimelineStartMs,
                duckGainAtTimelineMs = duckGainAtTimelineMs,
            ).apply {
                update(effectiveDsp)
            }
            audioProcessors.add(dsp)
        }

        val builder = EditedMediaItem.Builder(mediaItemBuilder.build())
            .setEffects(Effects(audioProcessors, videoEffects))
            .setRemoveAudio(clip.isStillImage || clip.muted)

        if (clip.isStillImage) {
            builder.setDurationUs(durMs.coerceAtLeast(1L) * 1_000L)
            builder.setFrameRate(spec.frameRate)
        }
        return builder.build()
    }

    private fun <T> resolveIntervalParam(
        intervals: List<Triple<Long, Long, T>>,
        timelineMs: Long,
        fallback: T,
    ): T {
        val ms = timelineMs.coerceAtLeast(0L)
        for ((start, end, value) in intervals) {
            if (ms >= start && ms < end) return value
        }
        val last = intervals.lastOrNull()
        if (last != null && ms >= last.second) return last.third
        return fallback
    }

    private fun buildAudioEditedItem(
        clip: Clip,
        file: File,
        clipTimelineStartMs: Long,
        maxTimelineDurationMs: Long,
        duckGainAtTimelineMs: ((Long) -> Float)?,
    ): EditedMediaItem {
        val rawDurMs = TimelineSanitizer.effectiveDurationMs(clip)
        val durMs = rawDurMs.coerceAtMost(maxTimelineDurationMs.coerceAtLeast(1L))
        val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val rawTrimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val speed = TimelineSanitizer.effectiveSpeed(clip)
        val trimEnd = when {
            durMs < rawDurMs && rawTrimEnd > trimStart -> {
                val clampedSourceSpan = if (clip.speedRamp != SpeedRampPreset.NONE) {
                    SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                        timelineOffsetMs = durMs,
                        sourceSpanMs = (rawTrimEnd - trimStart).coerceAtLeast(1L),
                        baseSpeed = speed,
                        preset = clip.speedRamp,
                    )
                } else {
                    (durMs.toDouble() * speed.toDouble()).toLong()
                }.coerceAtLeast(1L)
                (trimStart + clampedSourceSpan).coerceAtMost(rawTrimEnd)
            }
            rawTrimEnd <= trimStart && durMs > 0L -> {
                val fallbackSourceSpan = (durMs.toDouble() * speed.toDouble()).toLong().coerceAtLeast(1L)
                trimStart + fallbackSourceSpan
            }
            else -> rawTrimEnd
        }

        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(file))
        if (trimEnd > trimStart) {
            mediaItemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(trimStart)
                    .setEndPositionMs(trimEnd)
                    .build(),
            )
        }
        val audioProcessors = mutableListOf<AudioProcessor>()
        val hasSpeedRamp = clip.speedRamp != SpeedRampPreset.NONE
        if (speed != 1.0f || hasSpeedRamp) {
            val provider = if (hasSpeedRamp) {
                val sourceSpanUs = TimelineSanitizer.effectiveSourceSpanMs(clip).coerceAtLeast(1L) * 1_000L
                rampSpeedProvider(clip.speedRamp, sourceSpanUs)
            } else {
                constantSpeedProvider(speed)
            }
            val speedPair = Effects.createExperimentalSpeedChangingEffect(provider)
            audioProcessors.add(speedPair.first)
        }
        val dsp = LiveAudioEnhanceProcessor(
            clipTimelineStartMs = clipTimelineStartMs,
            duckGainAtTimelineMs = duckGainAtTimelineMs,
        ).apply {
            update(EditorPlaybackMapper.toAudioDspConfig(clip, durMs))
        }
        audioProcessors.add(dsp)

        return EditedMediaItem.Builder(mediaItemBuilder.build())
            .setRemoveVideo(true)
            .setEffects(Effects(audioProcessors, emptyList()))
            .build()
    }

    private fun constantSpeedProvider(speed: Float): SpeedProvider = object : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    private fun rampSpeedProvider(preset: SpeedRampPreset, sourceDurationUs: Long): SpeedProvider =
        object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float = SpeedRampEvaluator.speedAt(
                preset = preset,
                sourceTimeUs = timeUs.coerceIn(0L, sourceDurationUs),
                sourceDurationUs = sourceDurationUs,
            ).coerceIn(0.25f, 4.0f)

            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
                val next = SpeedRampEvaluator.nextChangeTimeUs(preset, timeUs, sourceDurationUs)
                return if (next < 0L) C.TIME_UNSET else next
            }
        }

    private fun appendSilentGapItems(
        target: MutableList<EditedMediaItem>,
        silentWavFile: File,
        totalGapMs: Long,
    ) {
        var remaining = totalGapMs
        while (remaining > 0L) {
            val chunk = remaining.coerceAtMost(SILENT_WAV_CHUNK_MS)
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(silentWavFile))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(0L)
                        .setEndPositionMs(chunk)
                        .build(),
                )
                .build()
            target.add(
                EditedMediaItem.Builder(item)
                    .setRemoveVideo(true)
                    .build(),
            )
            remaining -= chunk
        }
    }

    private fun hasAudioTrack(file: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } catch (ignored: Exception) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun writeSilentWav(file: File, durationMs: Long) {
        val sampleRate = 48_000
        val channels = 2
        val bitsPerSample = 16
        val totalSamples = ((sampleRate * durationMs) / 1_000L).toInt().coerceAtLeast(160)
        val dataSize = totalSamples * channels * (bitsPerSample / 8)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * (bitsPerSample / 8))
            putShort((channels * (bitsPerSample / 8)).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        file.parentFile?.mkdirs()
        try {
            FileOutputStream(file).use { out ->
                out.write(header)
                val zeros = ByteArray(8_192)
                var left = dataSize
                while (left > 0) {
                    val n = left.coerceAtMost(zeros.size)
                    out.write(zeros, 0, n)
                    left -= n
                }
            }
        } catch (io: IOException) {
            if (isNoSpaceError(io)) {
                throw VideoExportException(
                    reason = VideoExportException.Reason.NO_SPACE,
                    message = io.message,
                    cause = io,
                )
            }
            throw io
        }
    }

    private fun probeFirstVideoDimensions(
        project: Project,
        mediaStorage: ProjectMediaStorage,
    ): Pair<Int?, Int?> {
        val first = project.videoClips().firstOrNull() ?: return null to null
        val userRot = ((first.rotationDegrees % 360) + 360) % 360
        val userQuarterTurn = userRot == 90 || userRot == 270
        if (first.isStillImage) {
            val stillFile = mediaStorage.resolve(first.mediaUri) ?: return null to null
            if (!stillFile.exists()) return null to null
            return try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(stillFile.absolutePath, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    val orientation = runCatching {
                        ExifInterface(stillFile.absolutePath).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                    val exifQuarterTurn = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                        orientation == ExifInterface.ORIENTATION_TRANSVERSE
                    val swap = exifQuarterTurn xor userQuarterTurn
                    if (swap) opts.outHeight to opts.outWidth else opts.outWidth to opts.outHeight
                } else {
                    null to null
                }
            } catch (ignored: Exception) {
                null to null
            }
        }
        val file = mediaStorage.resolve(first.mediaUri) ?: return null to null
        if (!file.exists()) return null to null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val totalRot = (((rot + userRot) % 360) + 360) % 360
            if (w != null && h != null && (totalRot == 90 || totalRot == 270)) h to w else w to h
        } catch (ignored: Exception) {
            null to null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun runTransformer(
        composition: Composition,
        outputFile: File,
        spec: ExportSpec,
        videoMimeType: String,
        onProgress: (Int) -> Unit,
    ): Unit = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { cont ->
            val mainHandler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            val finished = AtomicBoolean(false)

            val encoderFactory = DefaultEncoderFactory.Builder(appContext)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(spec.videoBitrateBps)
                        .build(),
                )
                .setEnableFallback(true)
                .build()

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (!finished.compareAndSet(false, true)) return
                    mainHandler.removeCallbacksAndMessages(null)
                    if (cont.isActive) {
                        onProgress(100)
                        cont.resume(Unit)
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    if (!finished.compareAndSet(false, true)) return
                    mainHandler.removeCallbacksAndMessages(null)
                    if (cont.isActive) {
                        cont.resumeWithException(
                            VideoExportException(
                                reason = mapExportExceptionReason(exportException),
                                message = exportException.message,
                                cause = exportException,
                            ),
                        )
                    }
                }
            }

            val transformer = Transformer.Builder(appContext)
                .setVideoMimeType(videoMimeType)
                .setAudioMimeType(spec.audioMimeType)
                .setEncoderFactory(encoderFactory)
                .addListener(listener)
                .build()

            val pollRunnable = object : Runnable {
                override fun run() {
                    if (finished.get() || !cont.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress.coerceIn(0, 99))
                    }
                    mainHandler.postDelayed(this, PROGRESS_POLL_MS)
                }
            }

            cont.invokeOnCancellation {
                finished.set(true)
                val cancelAction = Runnable {
                    mainHandler.removeCallbacksAndMessages(null)
                    runCatching { transformer.cancel() }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    cancelAction.run()
                } else {
                    mainHandler.post(cancelAction)
                }
            }

            try {
                transformer.start(composition, outputFile.absolutePath)
                mainHandler.postDelayed(pollRunnable, PROGRESS_POLL_MS)
            } catch (err: Exception) {
                if (finished.compareAndSet(false, true)) {
                    mainHandler.removeCallbacksAndMessages(null)
                    if (cont.isActive) {
                        val reason = if (isNoSpaceError(err)) {
                            VideoExportException.Reason.NO_SPACE
                        } else {
                            VideoExportException.Reason.FAILED
                        }
                        cont.resumeWithException(
                            VideoExportException(
                                reason = reason,
                                message = err.message,
                                cause = err,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun mapExportExceptionReason(err: ExportException): VideoExportException.Reason {
        return when {
            isNoSpaceError(err) -> VideoExportException.Reason.NO_SPACE
            err.errorCode == ExportException.ERROR_CODE_ENCODER_INIT_FAILED ||
                err.errorCode == ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                err.errorCode == ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED ->
                VideoExportException.Reason.UNSUPPORTED
            else -> VideoExportException.Reason.FAILED
        }
    }

    private companion object {
        const val PROGRESS_POLL_MS = 150L
        const val SILENT_WAV_CHUNK_MS = 10_000L
    }
}
