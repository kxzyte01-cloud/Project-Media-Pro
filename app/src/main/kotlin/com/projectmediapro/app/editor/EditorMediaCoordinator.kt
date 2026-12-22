package com.projectmediapro.app.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import com.projectmediapro.app.data.export.FrameSnapshotSaver
import com.projectmediapro.app.data.export.buildSnapshotFileName
import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.FreezeFrameExtractor
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoAudioExtractor
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.AudioTrackEngine
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.OverlayTrackEngine
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.SilenceCutEngine
import com.projectmediapro.core.model.SilenceDetectionConfig
import com.projectmediapro.core.model.SilenceDetectionMode
import com.projectmediapro.core.model.SilenceDetector
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoTrackEngine
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.PcmAudioExtractor
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * Handles media imports, clip replacement, freeze frames, audio extraction, frame snapshots,
 * voiceover insertion, and offline silence scanning/cutting. All disk & codec work runs on [ioDispatcher].
 */
class EditorMediaCoordinator(
    private val store: EditorProjectStore,
    private val mediaStorage: ProjectMediaStorage,
    private val videoImporter: VideoImporter,
    private val audioImporter: AudioImporter,
    private val overlayImporter: OverlayImporter,
    private val freezeFrameExtractor: FreezeFrameExtractor,
    private val videoAudioExtractor: VideoAudioExtractor,
    private val frameSnapshotSaver: FrameSnapshotSaver,
    private val pcmAudioExtractor: PcmAudioExtractor,
    private val tempDirectory: File,
    private val emitEffect: suspend (EditorEffect) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val sileroVadDetector: (suspend (ShortArray) -> List<LongRange>?)? = null,
) {
    private var silenceScanJob: Job? = null
    private var cachedSilenceSamples: ShortArray? = null
    private var cachedSilenceClipId: String? = null
    private var cachedVadSpeechRangesMs: List<LongRange>? = null

    suspend fun importVideos(sourceUris: List<String>) {
        val validUris = sourceUris.filter { it.isNotBlank() }.take(MAX_MULTI_VIDEO_IMPORT)
        if (validUris.isEmpty()) return
        if (validUris.size == 1) {
            importVideo(validUris.first())
            return
        }
        val projectId = claimImportSlot(TrackType.VIDEO) ?: return
        val total = validUris.size
        var lastError: EditorError? = null
        try {
            for ((index, sourceUri) in validUris.withIndex()) {
                var importedPath: String? = null
                var committed = false
                try {
                    val imported = videoImporter.importVideo(
                        projectId,
                        sourceUri,
                        onProgress = { pct ->
                            val overall = ((index * 100) + pct.coerceIn(0, 100)) / total
                            updateImportProgress(overall)
                        },
                    )
                    importedPath = imported.relativePath
                    val newClipId = idProvider()
                    val newTrackId = idProvider()
                    val clip = Clip(
                        id = newClipId,
                        mediaUri = imported.relativePath,
                        startTimeMs = 0L,
                        durationMs = imported.durationMs,
                        trimStartMs = 0L,
                        trimEndMs = imported.durationMs,
                        sourceDurationMs = imported.durationMs,
                        volume = if (imported.isStillImage) 0f else 1.0f,
                        isVideo = !imported.isStillImage,
                        isStillImage = imported.isStillImage,
                        displayName = imported.displayName,
                    )
                    val outcome = store.transition(
                        preferredSelectedClipId = newClipId,
                        resetHistoryOnSave = true,
                        allowBusy = true,
                    ) { project ->
                        VideoTrackEngine.appendClip(project, clip, newTrackId)
                    }
                    committed = outcome == EditorEditOutcome.APPLIED
                    updateImportProgress(((index + 1) * 100) / total)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: VideoImportException) {
                    lastError = mapImportError(failure.reason, TrackType.VIDEO)
                    if (failure.reason == VideoImportException.Reason.NO_SPACE) break
                } catch (ignored: Exception) {
                    lastError = EditorError.IMPORT_FAILED
                } finally {
                    if (!committed) {
                        importedPath?.let { path ->
                            withContext(NonCancellable + ioDispatcher) {
                                runCatching { mediaStorage.deleteClipFile(path) }
                            }
                        }
                    }
                }
            }
        } finally {
            store.updateLoaded { current ->
                current.copy(
                    importingTrack = null,
                    importProgressPercent = null,
                    error = lastError ?: current.error,
                )
            }
        }
    }

    suspend fun importVideo(sourceUri: String?) {
        if (sourceUri.isNullOrBlank()) return
        val projectId = claimImportSlot(TrackType.VIDEO) ?: return
        var importedPath: String? = null
        var committed = false
        try {
            val imported = videoImporter.importVideo(projectId, sourceUri, onProgress = ::updateImportProgress)
            importedPath = imported.relativePath
            val newClipId = idProvider()
            val newTrackId = idProvider()
            val clip = Clip(
                id = newClipId,
                mediaUri = imported.relativePath,
                startTimeMs = 0L,
                durationMs = imported.durationMs,
                trimStartMs = 0L,
                trimEndMs = imported.durationMs,
                sourceDurationMs = imported.durationMs,
                volume = if (imported.isStillImage) 0f else 1.0f,
                isVideo = !imported.isStillImage,
                isStillImage = imported.isStillImage,
                displayName = imported.displayName,
            )
            val outcome = store.transition(
                preferredSelectedClipId = newClipId,
                resetHistoryOnSave = true,
                allowBusy = true,
            ) { project ->
                VideoTrackEngine.appendClip(project, clip, newTrackId)
            }
            committed = outcome == EditorEditOutcome.APPLIED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: VideoImportException) {
            store.updateLoaded {
                it.copy(error = mapImportError(failure.reason, TrackType.VIDEO))
            }
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(error = EditorError.IMPORT_FAILED) }
        } finally {
            if (!committed) importedPath?.let { path -> withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(path) } } }
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    private fun claimImportSlot(trackType: TrackType): String? {
        var claimedProjectId: String? = null
        store.updateLoaded { current ->
            if (current.isBusy) {
                claimedProjectId = null
                current
            } else {
                claimedProjectId = current.project.id
                current.copy(
                    importingTrack = trackType,
                    importProgressPercent = null,
                    activeDialog = null,
                    pendingRemoveClipId = null,
                    error = null,
                )
            }
        }
        return claimedProjectId
    }

    private fun updateImportProgress(percent: Int) {
        val next = if (percent in 0..100) percent else null
        store.updateLoaded { current ->
            if (current.importingTrack == null || current.importProgressPercent == next) {
                current
            } else {
                current.copy(importProgressPercent = next)
            }
        }
    }

    suspend fun importAudio(sourceUri: String?, startTimeMs: Long = 0L) {
        if (sourceUri.isNullOrBlank()) return
        val projectId = claimImportSlot(TrackType.AUDIO) ?: return
        var importedPath: String? = null
        var committed = false
        try {
            val imported = audioImporter.importAudio(projectId, sourceUri, onProgress = ::updateImportProgress)
            importedPath = imported.relativePath
            val newClipId = idProvider()
            val newTrackId = idProvider()
            val outcome = store.transition(
                preferredSelectedClipId = newClipId,
                resetHistoryOnSave = true,
                allowBusy = true,
            ) { project ->
                AudioTrackEngine.addMusicClip(
                    project = project,
                    clipId = newClipId,
                    mediaUri = imported.relativePath,
                    sourceDurationMs = imported.durationMs,
                    newTrackId = newTrackId,
                    startTimeMs = startTimeMs.coerceAtLeast(0L),
                    displayName = imported.displayName,
                )
            }
            committed = outcome == EditorEditOutcome.APPLIED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: VideoImportException) {
            store.updateLoaded {
                it.copy(error = mapImportError(failure.reason, TrackType.AUDIO))
            }
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(error = EditorError.IMPORT_FAILED) }
        } finally {
            if (!committed) importedPath?.let { path -> withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(path) } } }
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    suspend fun importOverlay(sourceUri: String?) {
        if (sourceUri.isNullOrBlank()) return
        val projectId = claimImportSlot(TrackType.OVERLAY) ?: return
        var importedPath: String? = null
        var committed = false
        try {
            val imported = overlayImporter.importOverlay(projectId, sourceUri, onProgress = ::updateImportProgress)
            importedPath = imported.relativePath
            val newClipId = idProvider()
            val newTrackId = idProvider()
            val outcome = store.transition(
                preferredSelectedClipId = newClipId,
                resetHistoryOnSave = true,
                allowBusy = true,
            ) { project ->
                if (imported.isVideo) {
                    OverlayTrackEngine.addVideoPipClip(
                        project = project,
                        clipId = newClipId,
                        mediaUri = imported.relativePath,
                        newTrackId = newTrackId,
                        sourceDurationMs = imported.durationMs,
                        displayName = imported.displayName,
                    )
                } else {
                    OverlayTrackEngine.addImageClip(
                        project = project,
                        clipId = newClipId,
                        mediaUri = imported.relativePath,
                        newTrackId = newTrackId,
                        displayName = imported.displayName,
                    )
                }
            }
            committed = outcome == EditorEditOutcome.APPLIED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: VideoImportException) {
            store.updateLoaded {
                it.copy(error = mapImportError(failure.reason, TrackType.OVERLAY))
            }
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(error = EditorError.IMPORT_FAILED) }
        } finally {
            if (!committed) importedPath?.let { path -> withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(path) } } }
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    suspend fun replaceSelectedClip(sourceUri: String?) {
        if (sourceUri.isNullOrBlank()) return
        var claimedProjectId: String? = null
        var targetClipId: String? = null
        store.updateLoaded { current ->
            val sel = current.selectedLocation()
            if (current.isBusy || sel == null || sel.trackType != TrackType.VIDEO) {
                claimedProjectId = null
                targetClipId = null
                current
            } else {
                claimedProjectId = current.project.id
                targetClipId = sel.clip.id
                current.copy(
                    importingTrack = TrackType.VIDEO,
                    importProgressPercent = null,
                    activeDialog = null,
                    pendingRemoveClipId = null,
                    error = null,
                )
            }
        }
        val projectId = claimedProjectId ?: return
        val clipId = targetClipId ?: return
        var importedPath: String? = null
        var committed = false
        try {
            val imported = videoImporter.importVideo(projectId, sourceUri, onProgress = ::updateImportProgress)
            importedPath = imported.relativePath
            val outcome = store.transition(
                preferredSelectedClipId = clipId,
                resetHistoryOnSave = true,
                allowBusy = true,
            ) { project ->
                VideoTrackEngine.replaceClipMedia(
                    project = project,
                    clipId = clipId,
                    newMediaUri = imported.relativePath,
                    newDurationMs = imported.durationMs,
                    isStillImage = imported.isStillImage,
                    newDisplayName = imported.displayName,
                ).takeIf { it != project }
            }
            committed = outcome == EditorEditOutcome.APPLIED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: VideoImportException) {
            store.updateLoaded {
                it.copy(error = mapImportError(failure.reason, TrackType.VIDEO))
            }
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(error = EditorError.IMPORT_FAILED) }
        } finally {
            if (!committed) importedPath?.let { path -> withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(path) } } }
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    suspend fun insertVoiceover(relativePath: String, durationMs: Long, startTimeMs: Long) {
        if (relativePath.isBlank() || durationMs <= 0L) return
        val newClipId = idProvider()
        val newTrackId = idProvider()
        val clip = Clip(
            id = newClipId,
            mediaUri = relativePath,
            startTimeMs = startTimeMs.coerceAtLeast(0L),
            durationMs = durationMs,
            trimStartMs = 0L,
            trimEndMs = durationMs,
            sourceDurationMs = durationMs,
        )
        var committed = false
        try {
            if (store.loadedOrNull?.isBusy == true) {
                store.updateLoaded { it.copy(error = EditorError.SAVE_FAILED) }
                return
            }
            val outcome = store.transition(preferredSelectedClipId = newClipId, undoable = true) { project ->
                AudioTrackEngine.addPositionedClip(project, clip, newTrackId, AudioLane.VOICEOVER)
            }
            committed = outcome == EditorEditOutcome.APPLIED
            if (!committed) {
                store.updateLoaded { it.copy(error = EditorError.SAVE_FAILED) }
            }
        } finally {
            if (!committed) withContext(NonCancellable + ioDispatcher) { mediaStorage.deleteClipFile(relativePath) }
        }
    }

    suspend fun applyFreezeFrame(sourceTimeMs: Long, durationMs: Long) {
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        val selected = loaded.selectedLocation() ?: return
        if (selected.trackType != TrackType.VIDEO || selected.clip.isStillImage) return
        val videoFile = mediaStorage.resolve(selected.clip.mediaUri) ?: run {
            store.updateLoaded { it.copy(error = EditorError.FREEZE_FRAME_FAILED) }
            return
        }
        val newClipId = idProvider()
        val relPath = mediaStorage.clipRelativePath(loaded.project.id, newClipId, "png")
        val outFile = mediaStorage.resolve(relPath) ?: run {
            store.updateLoaded { it.copy(error = EditorError.FREEZE_FRAME_FAILED) }
            return
        }
        claimImportSlot(TrackType.VIDEO) ?: return
        try {
            freezeFrameExtractor.extractFrame(videoFile, sourceTimeMs.coerceAtLeast(0L) * 1_000L, outFile)
            val outcome = store.transition(preferredSelectedClipId = newClipId, undoable = true, allowBusy = true) { project ->
                VideoTrackEngine.insertFreezeFrame(project, selected.clip.id, newClipId, relPath, durationMs)
                    .takeIf { it != project }
            }
            if (outcome != EditorEditOutcome.APPLIED) {
                withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            throw cancelled
        } catch (ignored: Exception) {
            withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            store.updateLoaded { it.copy(error = EditorError.FREEZE_FRAME_FAILED) }
        } finally {
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    suspend fun extractAudioFromSelected() {
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        val selected = loaded.selectedLocation() ?: return
        if (selected.trackType != TrackType.VIDEO || selected.clip.isStillImage) return
        val videoFile = mediaStorage.resolve(selected.clip.mediaUri) ?: run {
            store.updateLoaded { it.copy(error = EditorError.EXTRACT_AUDIO_FAILED) }
            return
        }
        val newAudioId = idProvider()
        val newTrackId = idProvider()
        val audioExt = withContext(ioDispatcher) { videoAudioExtractor.preferredOutputExtension(videoFile) }
        val relPath = mediaStorage.clipRelativePath(loaded.project.id, newAudioId, audioExt)
        val outFile = mediaStorage.resolve(relPath) ?: run {
            store.updateLoaded { it.copy(error = EditorError.EXTRACT_AUDIO_FAILED) }
            return
        }
        claimImportSlot(TrackType.AUDIO) ?: return
        try {
            val extracted = videoAudioExtractor.extractAudio(
                videoFile = videoFile,
                trimStartMs = TimelineSanitizer.effectiveTrimStartMs(selected.clip),
                trimEndMs = TimelineSanitizer.effectiveTrimEndMs(selected.clip),
                outputFile = outFile,
            )
            val outcome = store.transition(preferredSelectedClipId = newAudioId, undoable = true, allowBusy = true) { project ->
                AudioTrackEngine.extractFromVideoClip(
                    project = project,
                    sourceClipId = selected.clip.id,
                    newAudioClipId = newAudioId,
                    audioMediaUri = relPath,
                    audioDurationMs = extracted.durationMs,
                    newAudioTrackId = newTrackId,
                ).takeIf { it != project }
            }
            if (outcome != EditorEditOutcome.APPLIED) {
                withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            throw cancelled
        } catch (ignored: Exception) {
            withContext(NonCancellable + ioDispatcher) { runCatching { mediaStorage.deleteClipFile(relPath) } }
            store.updateLoaded { it.copy(error = EditorError.EXTRACT_AUDIO_FAILED) }
        } finally {
            store.updateLoaded { it.copy(importingTrack = null, importProgressPercent = null) }
        }
    }

    suspend fun saveFrameSnapshot(timelinePositionMs: Long, destinationUri: String?) {
        val loaded = store.loadedOrNull ?: return
        if (destinationUri == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            emitEffect(
                EditorEffect.RequestSnapshotDocument(
                    suggestedName = buildSnapshotFileName(loaded.project.title, clockMs()),
                    timelinePositionMs = timelinePositionMs,
                ),
            )
            return
        }
        val targetClip = loaded.project.videoClips().firstOrNull { clip ->
            val end = TimelineSanitizer.saturatingAdd(clip.startTimeMs, TimelineSanitizer.effectiveDurationMs(clip))
            timelinePositionMs >= clip.startTimeMs && timelinePositionMs <= end
        } ?: loaded.project.videoClips().firstOrNull() ?: run {
            store.updateLoaded { it.copy(error = EditorError.SNAPSHOT_FAILED) }
            return
        }
        val videoFile = mediaStorage.resolve(targetClip.mediaUri) ?: run {
            store.updateLoaded { it.copy(error = EditorError.SNAPSHOT_FAILED) }
            return
        }
        val deltaTimelineMs = (timelinePositionMs - targetClip.startTimeMs).coerceAtLeast(0L)
        val sourceOffsetMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = deltaTimelineMs,
            sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(targetClip),
            baseSpeed = targetClip.playbackSpeed,
            preset = targetClip.speedRamp,
        )
        val absoluteSourceUs = (TimelineSanitizer.effectiveTrimStartMs(targetClip) + sourceOffsetMs) * 1_000L
        val tempPng = File(tempDirectory, "snapshot_${idProvider()}.png")
        try {
            val sourcePng = if (targetClip.isStillImage) {
                val canUseDirectPng = videoFile.name.endsWith(".png", ignoreCase = true) &&
                    withContext(ioDispatcher) { isDirectSnapshotPngSafe(videoFile.absolutePath, MAX_SNAPSHOT_LONG_EDGE) }
                if (canUseDirectPng) {
                    videoFile
                } else {
                    withContext(ioDispatcher) {
                        val decoded = decodeSampledSnapshotBitmap(videoFile.absolutePath, MAX_SNAPSHOT_LONG_EDGE)
                            ?: throw IOException("Unable to decode still image snapshot")
                        try {
                            tempPng.outputStream().use { out ->
                                if (!decoded.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                    throw IOException("Unable to encode snapshot PNG")
                                }
                            }
                        } finally {
                            if (!decoded.isRecycled) decoded.recycle()
                        }
                    }
                    tempPng
                }
            } else {
                freezeFrameExtractor.extractFrame(videoFile, absoluteSourceUs, tempPng)
                tempPng
            }
            if (destinationUri != null) {
                frameSnapshotSaver.savePngToUri(sourcePng, destinationUri)
            } else {
                frameSnapshotSaver.savePngToGallery(sourcePng, loaded.project.title)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: IOException) {
            store.updateLoaded { it.copy(error = EditorError.SNAPSHOT_FAILED) }
        } catch (ignored: Exception) {
            store.updateLoaded { it.copy(error = EditorError.SNAPSHOT_FAILED) }
        } finally {
            runCatching { if (tempPng.exists()) tempPng.delete() }
        }
    }

    suspend fun startSilenceScan(clip: Clip) {
        silenceScanJob?.cancel()
        val currentJob = currentCoroutineContext()[Job]
        silenceScanJob = currentJob
        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
        store.updateLoaded {
            it.copy(
                activeDialog = EditorDialog.SilenceCut(clip.id),
                silenceScan = SilenceScanUiState(clipId = clip.id, clipDurationMs = durMs, isScanning = true),
            )
        }
        val file = mediaStorage.resolve(clip.mediaUri) ?: run {
            store.updateLoaded { it.copy(silenceScan = it.silenceScan?.copy(isScanning = false)) }
            return
        }
        try {
            val (samples, adaptiveDb, vadRanges) = withContext(ioDispatcher) {
                val pcm = pcmAudioExtractor.extractMono16k(
                    mediaFile = file,
                    trimStartMs = TimelineSanitizer.effectiveTrimStartMs(clip),
                    trimEndMs = TimelineSanitizer.effectiveTrimEndMs(clip),
                )
                val autoDb = SilenceDetector.estimateAdaptiveThresholdDb(pcm, sampleRateHz = 16_000)
                val vad = if (sileroVadDetector != null && pcm.isNotEmpty()) {
                    try {
                        sileroVadDetector.invoke(pcm)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
                Triple(pcm, autoDb, vad)
            }
            if (silenceScanJob === currentJob && store.loadedOrNull?.silenceScan?.clipId == clip.id) {
                cachedSilenceSamples = samples
                cachedSilenceClipId = clip.id
                cachedVadSpeechRangesMs = vadRanges
                store.updateLoaded { loaded ->
                    val currentScan = loaded.silenceScan ?: return@updateLoaded loaded
                    if (currentScan.clipId != clip.id) return@updateLoaded loaded
                    loaded.copy(
                        silenceScan = currentScan.copy(
                            thresholdDb = adaptiveDb,
                            usedSileroVad = !vadRanges.isNullOrEmpty(),
                            detectedNoiseFloorDb = adaptiveDb,
                        ),
                    )
                }
                recomputeSilenceSegments()
            }
        } catch (cancelled: CancellationException) {
            if (silenceScanJob === currentJob) {
                silenceScanJob = null
                store.updateLoaded { it.copy(silenceScan = null, activeDialog = null) }
            }
            throw cancelled
        } catch (ignored: Exception) {
            if (silenceScanJob === currentJob) {
                store.updateLoaded { it.copy(silenceScan = it.silenceScan?.copy(isScanning = false)) }
            }
        } finally {
            if (silenceScanJob === currentJob) silenceScanJob = null
        }
    }

    suspend fun updateSilenceDetectionMode(mode: SilenceDetectionMode) {
        store.updateLoaded { loaded ->
            loaded.copy(silenceScan = loaded.silenceScan?.copy(detectionMode = mode))
        }
        recomputeSilenceSegments()
    }

    suspend fun updateSilenceThreshold(thresholdDb: Float) {
        store.updateLoaded { loaded ->
            loaded.copy(silenceScan = loaded.silenceScan?.copy(thresholdDb = thresholdDb))
        }
        recomputeSilenceSegments()
    }

    suspend fun updateMinSilenceMs(minSilenceMs: Long) {
        val clamped = minSilenceMs.coerceIn(
            SilenceDetectionConfig.MIN_SILENCE_MS_FLOOR,
            SilenceDetectionConfig.MAX_SILENCE_MS_CEILING,
        )
        store.updateLoaded { loaded ->
            loaded.copy(silenceScan = loaded.silenceScan?.copy(minSilenceMs = clamped))
        }
        recomputeSilenceSegments()
    }

    fun toggleSilenceSegment(segmentId: String) {
        store.updateLoaded { loaded ->
            val scan = loaded.silenceScan ?: return@updateLoaded loaded
            val updated = scan.segments.map { seg ->
                if (seg.id == segmentId) seg.copy(selected = !seg.selected) else seg
            }
            loaded.copy(silenceScan = scan.copy(segments = updated))
        }
    }

    fun toggleSilenceMorphCut(enabled: Boolean) {
        store.updateLoaded { loaded ->
            val scan = loaded.silenceScan ?: return@updateLoaded loaded
            loaded.copy(silenceScan = scan.copy(applyMorphCut = enabled))
        }
    }

    fun updateSilenceMorphCutMs(durationMs: Long) {
        val clamped = durationMs.coerceIn(
            ClipVisualEffects.MIN_MORPH_CUT_MS,
            ClipVisualEffects.MAX_MORPH_CUT_MS,
        )
        store.updateLoaded { loaded ->
            val scan = loaded.silenceScan ?: return@updateLoaded loaded
            loaded.copy(silenceScan = scan.copy(morphCutDurationMs = clamped))
        }
    }

    fun cancelSilenceScan() {
        silenceScanJob?.cancel()
        silenceScanJob = null
        cachedSilenceSamples = null
        cachedSilenceClipId = null
        cachedVadSpeechRangesMs = null
        store.updateLoaded { it.copy(silenceScan = null, activeDialog = null) }
    }

    suspend fun applySilenceCut(): EditorEditOutcome {
        val loaded = store.loadedOrNull ?: return EditorEditOutcome.NO_CHANGE
        val scan = loaded.silenceScan ?: return EditorEditOutcome.NO_CHANGE
        val captionDoc = loaded.captionDocument
        val outcome = store.transition(undoable = true) { project ->
            val targetClip = project.videoClips().firstOrNull { it.id == scan.clipId }
            val protectedRanges = if (targetClip != null && captionDoc != null) {
                protectedSourceRangesForClip(targetClip, captionDoc)
            } else {
                emptyList()
            }
            SilenceCutEngine.removeSilencesFromVideoClip(
                project = project,
                clipId = scan.clipId,
                silences = scan.segments,
                protectedSpeechRangesMs = protectedRanges,
                seamTransition = if (scan.applyMorphCut) ClipTransition.MORPH_CUT else ClipTransition.NONE,
                seamTransitionMs = scan.morphCutDurationMs,
                idProvider = idProvider,
            ).takeIf { it != project }
        }
        cancelSilenceScan()
        return outcome
    }

    private suspend fun recomputeSilenceSegments() {
        val loaded = store.loadedOrNull ?: return
        val scan = loaded.silenceScan ?: return
        val samples = cachedSilenceSamples?.takeIf { cachedSilenceClipId == scan.clipId } ?: return
        val targetClip = loaded.project.videoClips().firstOrNull { it.id == scan.clipId }
        val captionDoc = loaded.captionDocument
        val vadRanges = cachedVadSpeechRangesMs?.takeIf { cachedSilenceClipId == scan.clipId }
        val segments = withContext(ioDispatcher) {
            val rawSegments = if (scan.detectionMode == SilenceDetectionMode.SMART_SPEECH && !vadRanges.isNullOrEmpty()) {
                val totalDurationMs = (samples.size.toLong() * 1_000L) / 16_000L
                SilenceDetector.silencesFromVoicedIntervals(
                    totalDurationMs = totalDurationMs,
                    voicedRangesMs = vadRanges,
                    minSilenceMs = scan.minSilenceMs,
                )
            } else {
                val activeThresholdDb = if (scan.detectionMode == SilenceDetectionMode.SMART_SPEECH) {
                    scan.detectedNoiseFloorDb ?: scan.thresholdDb
                } else {
                    scan.thresholdDb
                }
                SilenceDetector.detectSilences(
                    samples = samples,
                    sampleRateHz = 16_000,
                    config = SilenceDetectionConfig(
                        thresholdDb = activeThresholdDb,
                        minSilenceMs = scan.minSilenceMs,
                    ),
                )
            }
            if (targetClip != null && captionDoc != null) {
                SilenceDetector.protectSpeechIntervals(
                    silences = rawSegments,
                    protectedRangesMs = protectedSourceRangesForClip(targetClip, captionDoc),
                )
            } else {
                rawSegments
            }
        }
        store.updateLoaded { current ->
            val latestScan = current.silenceScan ?: return@updateLoaded current
            if (latestScan.clipId != scan.clipId ||
                latestScan.detectionMode != scan.detectionMode ||
                latestScan.thresholdDb != scan.thresholdDb ||
                latestScan.minSilenceMs != scan.minSilenceMs
            ) {
                return@updateLoaded current
            }
            current.copy(silenceScan = latestScan.copy(segments = segments, isScanning = false))
        }
    }

    private fun protectedSourceRangesForClip(
        clip: Clip,
        captionDocument: CaptionDocument,
    ): List<LongRange> {
        if (captionDocument.lines.isEmpty() && captionDocument.rawWords.isEmpty()) return emptyList()
        val clipStartMs = clip.startTimeMs
        val clipDurationMs = TimelineSanitizer.effectiveDurationMs(clip)
        if (clipDurationMs <= 0L) return emptyList()
        val clipEndMs = TimelineSanitizer.saturatingAdd(clipStartMs, clipDurationMs)
        val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip)
        if (sourceSpanMs <= 0L) return emptyList()
        val offsetUs = captionDocument.globalOffsetUs

        fun signedSaturatingAddNonNegative(a: Long, b: Long): Long {
            val sum = when {
                b > 0L && a > Long.MAX_VALUE - b -> Long.MAX_VALUE
                b < 0L && a < Long.MIN_VALUE - b -> Long.MIN_VALUE
                else -> a + b
            }
            return sum.coerceAtLeast(0L)
        }

        val protected = ArrayList<LongRange>()
        fun recordSpanUs(startUs: Long, endUs: Long) {
            val spanStartMs = signedSaturatingAddNonNegative(startUs, offsetUs) / 1_000L
            val spanEndMs = signedSaturatingAddNonNegative(endUs, offsetUs) / 1_000L
            if (spanEndMs <= spanStartMs || spanEndMs <= clipStartMs || spanStartMs >= clipEndMs) return
            val relStartTimelineMs = (spanStartMs - clipStartMs).coerceIn(0L, clipDurationMs)
            val relEndTimelineMs = (spanEndMs - clipStartMs).coerceIn(relStartTimelineMs, clipDurationMs)
            val srcStartMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = relStartTimelineMs,
                sourceSpanMs = sourceSpanMs,
                baseSpeed = clip.playbackSpeed,
                preset = clip.speedRamp,
            ).coerceIn(0L, sourceSpanMs)
            val srcEndMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = relEndTimelineMs,
                sourceSpanMs = sourceSpanMs,
                baseSpeed = clip.playbackSpeed,
                preset = clip.speedRamp,
            ).coerceIn(srcStartMs, sourceSpanMs)
            if (srcEndMs > srcStartMs) {
                protected.add(srcStartMs..srcEndMs)
            }
        }

        if (captionDocument.lines.isNotEmpty()) {
            for (line in captionDocument.lines) {
                recordSpanUs(line.startTimeUs, line.endTimeUs)
            }
        } else {
            for (word in captionDocument.rawWords) {
                recordSpanUs(word.startUs, word.endUs)
            }
        }
        return protected
    }

    private fun isDirectSnapshotPngSafe(path: String, maxDimPx: Int): Boolean {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        if (orientation != ExifInterface.ORIENTATION_NORMAL && orientation != ExifInterface.ORIENTATION_UNDEFINED) {
            return false
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        return bounds.outWidth in 1..maxDimPx && bounds.outHeight in 1..maxDimPx
    }

    private fun decodeSampledSnapshotBitmap(path: String, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimPx || bounds.outHeight / sampleSize > maxDimPx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = try {
            BitmapFactory.decodeFile(path, opts)
        } catch (_: OutOfMemoryError) {
            val fallbackOpts = BitmapFactory.Options().apply {
                inSampleSize = (sampleSize * 2).coerceAtLeast(2)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            try {
                BitmapFactory.decodeFile(path, fallbackOpts)
            } catch (_: OutOfMemoryError) {
                null
            }
        } ?: return null
        return applyExifOrientation(path, raw)
    }

    private fun applyExifOrientation(path: String, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (transformed !== bitmap && !bitmap.isRecycled) bitmap.recycle()
            transformed
        }.getOrDefault(bitmap)
    }

    private companion object {
        const val MAX_SNAPSHOT_LONG_EDGE: Int = 4096
    }
}

internal const val MAX_MULTI_VIDEO_IMPORT = 30
