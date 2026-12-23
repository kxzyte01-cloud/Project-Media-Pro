package com.projectmediapro.app.editor

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.app.data.export.ExportSaver
import com.projectmediapro.app.data.export.FrameSnapshotSaver
import com.projectmediapro.app.data.export.VideoExporter
import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.CustomFontStorage
import com.projectmediapro.app.data.media.MotionLyricPackStorage
import com.projectmediapro.app.data.media.FreezeFrameExtractor
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoAudioExtractor
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.app.data.media.VoiceoverRecorder
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.app.export.ExportForegroundController
import com.projectmediapro.app.export.NoOpExportForegroundController
import com.projectmediapro.app.data.template.ProjectTemplateSaver
import com.projectmediapro.app.data.template.TemplateRepository
import com.projectmediapro.app.playback.StudioPlaybackEngine
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionStyle
import kotlinx.coroutines.withContext
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.PcmAudioExtractor
import com.projectmediapro.feature.captions.LyricsIsolationAndAlignEngine
import com.projectmediapro.feature.captions.OnnxModelManager
import com.projectmediapro.feature.captions.ReflectiveSherpaBackend
import com.projectmediapro.feature.captions.TranscriptionEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * Thin MVI orchestrator for the video editor screen.
 *
 * Delegates all state persistence to [EditorProjectStore], playback synchronization to
 * [EditorPlaybackCoordinator], pure timeline edits to [EditorTimelineCoordinator], media
 * imports/extraction/silence scanning to [EditorMediaCoordinator], captions/beats to
 * [EditorCaptionsAndBeatsCoordinator], and export execution to [EditorExportCoordinator].
 */
class EditorViewModel(
    private val projectId: String,
    private val store: EditorProjectStore,
    private val timelineCoordinator: EditorTimelineCoordinator,
    private val mediaCoordinator: EditorMediaCoordinator,
    private val captionsAndBeatsCoordinator: EditorCaptionsAndBeatsCoordinator,
    private val exportCoordinator: EditorExportCoordinator,
    val playback: EditorPlaybackCoordinator = EditorPlaybackCoordinator(),
    private val effectChannel: Channel<EditorEffect> = Channel(Channel.BUFFERED),
    val projectTemplateSaver: ProjectTemplateSaver? = null,
    val templateRepository: TemplateRepository? = null,
    val customFontStorage: CustomFontStorage? = null,
    val motionLyricPackStorage: MotionLyricPackStorage? = null,
    val newVoiceoverRecorder: ((String) -> VoiceoverRecorder)? = null,
    private val registerCacheTrimmer: ((() -> Unit) -> () -> Unit)? = null,
) : ViewModel() {

    val uiState: StateFlow<EditorUiState> = store.uiState
    private var captionJob: Job? = null
    private var silenceRecomputeJob: Job? = null
    private var beatDetectJob: Job? = null
    private var unregisterCacheTrimmer: (() -> Unit)? = null
    val effects: Flow<EditorEffect> = effectChannel.receiveAsFlow()
    private val serialEvents = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        viewModelScope.launch {
            for (action in serialEvents) {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    // Last-resort guard: coordinators already map their specific failures into
                    // state.error and swallow them, so anything escaping to here is unexpected.
                    // Never clobber a more specific error a coordinator may have just set.
                    store.updateLoaded { state ->
                        if (state.error != null) state else state.copy(error = EditorError.SAVE_FAILED)
                    }
                }
            }
        }
        viewModelScope.launch {
            store.load(projectId)
            refreshCustomFonts()
            refreshCustomMotionPacks()
        }
        viewModelScope.launch {
            store.uiState
                .distinctUntilChangedBy { state ->
                    if (state is EditorUiState.Loaded) {
                        listOf(state.project, state.clipFilePaths, state.overlayFilePaths, state.captionDocument)
                    } else {
                        state
                    }
                }
                .collect { state ->
                    if (state is EditorUiState.Loaded) {
                        playback.syncFromState(state)
                    }
                }
        }
        // Register lightweight mask bitmap cache trimmer; ExoPlayer releases stay serialized on StudioPlaybackEngine.
        unregisterCacheTrimmer = registerCacheTrimmer?.invoke { ClipMaskBitmapHelper.clearCache() }
    }

    fun attachPlaybackEngine(engine: StudioPlaybackEngine, lifecycle: Lifecycle? = null) {
        val hadPreviousSync = playback.hasCachedState
        val alreadySynced = playback.attachedEngine === engine
        playback.attachEngine(engine, lifecycle)
        if (!alreadySynced && !hadPreviousSync) {
            store.loadedOrNull?.let { playback.syncFromState(it) }
        }
    }

    fun clearError() {
        store.updateLoaded { it.copy(error = null) }
    }

    fun onEvent(event: EditorEvent) {
        when (event) {
            // ---- Playback / transport ----
            EditorEvent.TogglePlayPause -> playback.togglePlayPause()
            is EditorEvent.SeekTimeline -> playback.seekTo(event.timelineMs, event.isScrubbing)
            is EditorEvent.StepFrames -> playback.stepFrames(event.frames)
            EditorEvent.JumpToStart -> playback.jumpToStart()
            EditorEvent.JumpToEnd -> playback.jumpToEnd()
            EditorEvent.ToggleMasterMute -> playback.toggleMasterMute()
            EditorEvent.ClearPlaybackDiagnostic -> playback.clearDiagnostic()

            // ---- Selection ----
            is EditorEvent.SelectClip -> {
                store.updateLoaded { loaded ->
                    val exists = loaded.project.findClipLocation(event.clipId) != null
                    if (exists) {
                        loaded.copy(
                            selectedClipId = event.clipId,
                            selectedNewsOverlayId = null,
                            isCaptionsSelected = false,
                            error = null,
                        )
                    } else {
                        loaded
                    }
                }
            }
            is EditorEvent.SelectNewsOverlay -> {
                store.updateLoaded { loaded ->
                    val exists = loaded.project.newsOverlays.any { it.id == event.overlayId }
                    if (exists) {
                        loaded.copy(
                            selectedClipId = null,
                            selectedNewsOverlayId = event.overlayId,
                            isCaptionsSelected = false,
                            error = null,
                        )
                    } else {
                        loaded
                    }
                }
            }
            EditorEvent.SelectCaptions -> {
                store.updateLoaded { loaded ->
                    if (loaded.captionDocument != null) {
                        loaded.copy(
                            selectedClipId = null,
                            selectedNewsOverlayId = null,
                            isCaptionsSelected = true,
                            error = null,
                        )
                    } else {
                        loaded
                    }
                }
            }
            EditorEvent.ClearSelection -> {
                store.updateLoaded {
                    it.copy(
                        selectedClipId = null,
                        selectedNewsOverlayId = null,
                        isCaptionsSelected = false,
                    )
                }
            }
            EditorEvent.ResetSelectedTransform -> launchSerial {
                val loaded = store.loadedOrNull ?: return@launchSerial
                if (loaded.isCaptionsSelected) {
                    val curStyle = loaded.captionDocument?.style ?: return@launchSerial
                    captionsAndBeatsCoordinator.updateCaptionStyle(
                        curStyle.copy(
                            xFraction = CaptionStyle.DEFAULT_X_FRACTION,
                            yFraction = CaptionStyle.DEFAULT_Y_FRACTION,
                            fontSizeScale = 1.0f,
                            rotationDegrees = 0f,
                        ),
                    )
                } else {
                    timelineCoordinator.resetSelectedTransform()
                }
            }

            // ---- Media import / replace ----
            is EditorEvent.VideosPicked -> launchSerial { mediaCoordinator.importVideos(event.sourceUris) }
            is EditorEvent.AudioPicked -> launchSerial {
                mediaCoordinator.importAudio(event.sourceUri, startTimeMs = playback.currentPositionMs())
            }
            is EditorEvent.OverlayPicked -> launchSerial { mediaCoordinator.importOverlay(event.sourceUri) }
            is EditorEvent.ReplaceClipPicked -> launchSerial { mediaCoordinator.replaceSelectedClip(event.sourceUri) }

            // ---- Dialog open / dismiss ----
            EditorEvent.OpenTrim -> openClipDialog(TrackType.VIDEO) { EditorDialog.Trim(it) }
            EditorEvent.OpenSpeed -> openClipDialog(TrackType.VIDEO, TrackType.AUDIO, TrackType.OVERLAY) { EditorDialog.Speed(it) }
            EditorEvent.OpenVolume -> openClipDialog(TrackType.VIDEO, TrackType.AUDIO) { EditorDialog.Volume(it) }
            EditorEvent.OpenTransform -> openClipDialog(TrackType.VIDEO) { EditorDialog.Transform(it) }
            EditorEvent.OpenCrop -> openClipDialog(TrackType.VIDEO) { EditorDialog.Crop(it) }
            EditorEvent.OpenFreezeFrame -> openClipDialog(TrackType.VIDEO) { EditorDialog.FreezeFrame(it) }
            EditorEvent.OpenClipEffects -> openClipDialog(TrackType.VIDEO) { EditorDialog.ClipEffects(it) }
            EditorEvent.OpenOverlayPosition -> openClipDialog(TrackType.OVERLAY) { EditorDialog.OverlayPosition(it) }
            EditorEvent.OpenOverlayTiming -> openClipDialog(TrackType.OVERLAY) { EditorDialog.OverlayTiming(it) }
            EditorEvent.OpenAddText -> {
                openGlobalDialog(EditorDialog.TextEdit(clipId = null))
                viewModelScope.launch { refreshCustomFonts() }
            }
            EditorEvent.OpenEditText -> {
                openClipDialog(TrackType.TEXT) { EditorDialog.TextEdit(it) }
                viewModelScope.launch { refreshCustomFonts() }
            }
            EditorEvent.OpenAddMorphShape -> openGlobalDialog(EditorDialog.MorphShapeEdit(clipId = null))
            EditorEvent.OpenEditMorphShape -> {
                val loc = store.loadedOrNull?.selectedLocation()
                if (loc != null && loc.trackType == TrackType.OVERLAY && loc.clip.isMorphShape) {
                    store.updateLoaded { it.copy(activeDialog = EditorDialog.MorphShapeEdit(loc.clip.id)) }
                }
            }
            EditorEvent.OpenAddBrushStroke -> openGlobalDialog(EditorDialog.BrushStrokeEdit(clipId = null))
            EditorEvent.OpenEditBrushStroke -> {
                val loc = store.loadedOrNull?.selectedLocation()
                if (loc != null && loc.trackType == TrackType.OVERLAY && loc.clip.isBrushStroke) {
                    store.updateLoaded { it.copy(activeDialog = EditorDialog.BrushStrokeEdit(loc.clip.id)) }
                }
            }
            EditorEvent.OpenTextPosition -> openClipDialog(TrackType.TEXT) { EditorDialog.TextPosition(it) }
            EditorEvent.OpenTextTiming -> openClipDialog(TrackType.TEXT) { EditorDialog.TextTiming(it) }
            EditorEvent.OpenKeyframes -> openClipDialog(TrackType.OVERLAY, TrackType.TEXT) {
                EditorDialog.Keyframes(it)
            }
            EditorEvent.OpenClipAnimation -> openClipDialog(TrackType.VIDEO, TrackType.OVERLAY, TrackType.TEXT) {
                EditorDialog.ClipAnimation(it)
            }
            EditorEvent.OpenClipMask -> openClipDialog(TrackType.VIDEO, TrackType.OVERLAY) {
                EditorDialog.ClipMask(it)
            }
            EditorEvent.OpenCaptions -> {
                openGlobalDialog(EditorDialog.Captions)
                viewModelScope.launch {
                    refreshCustomFonts()
                    refreshCustomMotionPacks()
                }
            }
            EditorEvent.OpenNewsStudio -> openGlobalDialog(EditorDialog.NewsStudio)
            EditorEvent.OpenBeats -> openGlobalDialog(EditorDialog.Beats)
            EditorEvent.OpenSilenceCut -> openSilenceCutDialog()
            EditorEvent.OpenCanvas -> openGlobalDialog(EditorDialog.Canvas)
            EditorEvent.OpenVoiceover -> openGlobalDialog(EditorDialog.Voiceover)
            EditorEvent.OpenChromaKey -> openClipDialog(TrackType.OVERLAY) { EditorDialog.ChromaKey(it) }
            EditorEvent.OpenExportQuality -> openGlobalDialog(EditorDialog.ExportQuality)
            EditorEvent.DismissDialog -> {
                silenceRecomputeJob?.cancel()
                silenceRecomputeJob = null
                mediaCoordinator.cancelSilenceScan()
                store.updateLoaded { it.copy(activeDialog = null) }
            }

            // ---- Sequential timeline edits ----
            is EditorEvent.ApplyTrim -> launchSerial { timelineCoordinator.applyTrim(event.startMs, event.endMs) }
            is EditorEvent.SetStillImageDuration -> launchSerial {
                timelineCoordinator.setStillImageDuration(event.clipId, event.durationMs)
            }
            is EditorEvent.SplitAtPlayhead -> launchSerial {
                timelineCoordinator.splitAtPlayhead(event.timelinePositionMs)
            }
            is EditorEvent.TrimLeftToPlayhead -> launchSerial {
                timelineCoordinator.trimLeftToPlayhead(event.timelinePositionMs)
            }
            is EditorEvent.TrimRightToPlayhead -> launchSerial {
                timelineCoordinator.trimRightToPlayhead(event.timelinePositionMs)
            }
            is EditorEvent.ApplySpeed -> launchSerial {
                timelineCoordinator.applySpeed(event.speed, event.speedRamp, event.preservePitch)
            }
            is EditorEvent.ApplyTransform -> launchSerial {
                timelineCoordinator.applyTransform(
                    rotationDegrees = event.rotationDegrees,
                    flipHorizontal = event.flipHorizontal,
                    flipVertical = event.flipVertical,
                )
            }
            is EditorEvent.ApplyCrop -> launchSerial { timelineCoordinator.applyCrop(event.crop) }
            is EditorEvent.ApplyFreezeFrame -> launchSerial {
                mediaCoordinator.applyFreezeFrame(event.sourceTimeMs, event.durationMs)
            }
            is EditorEvent.MoveSelected -> launchSerial { timelineCoordinator.moveSelected(event.delta) }
            EditorEvent.DuplicateSelected -> launchSerial { timelineCoordinator.duplicateSelected() }
            is EditorEvent.CopyFromHere -> launchSerial { timelineCoordinator.copyFromHere(event.playheadMs) }
            is EditorEvent.CopyTillHere -> launchSerial { timelineCoordinator.copyTillHere(event.playheadMs) }
            is EditorEvent.RequestRemoveClip -> {
                store.updateLoaded { it.copy(pendingRemoveClipId = event.clipId) }
            }
            EditorEvent.ConfirmRemoveClip -> launchSerial {
                val clipId = store.loadedOrNull?.pendingRemoveClipId ?: return@launchSerial
                store.updateLoaded { it.copy(pendingRemoveClipId = null) }
                timelineCoordinator.removeClip(clipId)
            }
            EditorEvent.CancelRemoveClip -> {
                store.updateLoaded { it.copy(pendingRemoveClipId = null) }
            }
            EditorEvent.RemoveMissingMediaClips -> launchSerial {
                timelineCoordinator.removeMissingMediaClips()
            }
            EditorEvent.ExtractAudioFromSelected -> launchSerial {
                mediaCoordinator.extractAudioFromSelected()
            }
            is EditorEvent.SaveFrameSnapshot -> launchSerial {
                mediaCoordinator.saveFrameSnapshot(event.timelinePositionMs, event.destinationUri)
            }

            // ---- Audio studio ----
            is EditorEvent.ApplyVolume -> launchSerial {
                timelineCoordinator.applyVolume(
                    volume = event.volume,
                    audioBoost = event.audioBoost,
                    fadeInMs = event.fadeInMs,
                    fadeOutMs = event.fadeOutMs,
                    audioEnhance = event.audioEnhance,
                )
            }
            is EditorEvent.ApplyVolumeToAll -> launchSerial {
                timelineCoordinator.applyVolumeToAll(
                    volume = event.volume,
                    audioBoost = event.audioBoost,
                    fadeInMs = event.fadeInMs,
                    fadeOutMs = event.fadeOutMs,
                    audioEnhance = event.audioEnhance,
                )
            }
            EditorEvent.ToggleSelectedMute -> launchSerial { timelineCoordinator.toggleSelectedMute() }
            EditorEvent.AuditionSelectedAudioClip -> {
                store.loadedOrNull?.let { loaded -> playback.toggleAuditionSelected(loaded) }
            }
            is EditorEvent.SplitSelectedAudioAtPlayhead -> launchSerial {
                timelineCoordinator.splitSelectedAudioAtPlayhead(event.timelinePositionMs)
            }
            is EditorEvent.InsertVoiceover -> launchSerial {
                mediaCoordinator.insertVoiceover(event.relativePath, event.durationMs, event.startTimeMs)
            }

            // ---- Visual effects / keyframes / canvas / chroma ----
            is EditorEvent.ApplyClipEffects -> launchSerial {
                timelineCoordinator.applyClipEffects(event.effects, keepDialogOpen = event.keepDialogOpen)
            }
            is EditorEvent.ApplyClipEffectsToAll -> launchSerial {
                timelineCoordinator.applyClipEffectsToAll(event.effects)
            }
            is EditorEvent.ApplyKeyframes -> launchSerial {
                timelineCoordinator.applyKeyframes(event.keyframes)
            }
            is EditorEvent.ApplyClipAnimation -> launchSerial {
                timelineCoordinator.applyClipAnimation(event.animation)
            }
            is EditorEvent.ApplyClipMask -> launchSerial {
                timelineCoordinator.applyClipMask(event.mask)
            }
            is EditorEvent.ApplyClipMaskAndAutoCutout -> launchSerial {
                timelineCoordinator.applyClipMaskAndAutoCutout(event.mask, event.autoCutout)
            }
            is EditorEvent.ApplyCanvas -> launchSerial {
                timelineCoordinator.applyCanvas(event.aspect, event.background, event.customColorArgb)
            }
            is EditorEvent.ApplyChromaKey -> launchSerial {
                timelineCoordinator.applyChromaKey(event.config, keepActiveDialog = event.keepDialogOpen)
            }

            // ---- Overlay / text ----
            is EditorEvent.ApplyOverlayPosition -> launchSerial {
                timelineCoordinator.applyOverlayPosition(
                    centerX = event.centerX,
                    centerY = event.centerY,
                    widthFraction = event.widthFraction,
                    style = event.style,
                    rotationDegrees = event.rotationDegrees,
                )
            }
            is EditorEvent.ApplyOverlayTiming -> launchSerial {
                timelineCoordinator.applyOverlayTiming(event.startTimeMs, event.durationMs)
            }
            is EditorEvent.ApplyText -> {
                val targetClipId = event.clipId ?: (store.loadedOrNull?.activeDialog as? EditorDialog.TextEdit)?.clipId
                launchSerial {
                    timelineCoordinator.applyText(
                        text = event.text,
                        style = event.style,
                        playheadMs = playback.currentPositionMs(),
                        editingClipId = targetClipId,
                    )
                }
            }
            is EditorEvent.ApplyMorphShape -> {
                val targetClipId = event.clipId ?: (store.loadedOrNull?.activeDialog as? EditorDialog.MorphShapeEdit)?.clipId
                launchSerial {
                    timelineCoordinator.applyMorphShape(
                        config = event.config,
                        playheadMs = playback.currentPositionMs(),
                        editingClipId = targetClipId,
                    )
                }
            }
            is EditorEvent.ApplyBrushStroke -> {
                val targetClipId = event.clipId ?: (store.loadedOrNull?.activeDialog as? EditorDialog.BrushStrokeEdit)?.clipId
                launchSerial {
                    timelineCoordinator.applyBrushStroke(
                        config = event.config,
                        playheadMs = playback.currentPositionMs(),
                        editingClipId = targetClipId,
                    )
                }
            }
            is EditorEvent.ApplyTextPosition -> launchSerial {
                timelineCoordinator.applyTextPosition(
                    centerX = event.centerX,
                    centerY = event.centerY,
                    widthFraction = event.widthFraction,
                    rotationDegrees = event.rotationDegrees,
                )
            }
            is EditorEvent.ApplyTextTiming -> launchSerial {
                timelineCoordinator.applyTextTiming(event.startTimeMs, event.durationMs)
            }
            is EditorEvent.ResizeTimedClip -> launchSerial {
                timelineCoordinator.resizeTimedClip(event.clipId, event.startTimeMs, event.durationMs)
            }

            // ---- Beat sync ----
            EditorEvent.AutoDetectBeats -> {
                if (beatDetectJob?.isActive == true) return
                beatDetectJob = viewModelScope.launch {
                    captionsAndBeatsCoordinator.autoDetectBeats()
                }
            }
            is EditorEvent.UpdateBeatDetectionOptions -> {
                captionsAndBeatsCoordinator.updateBeatDetectionOptions(
                    mode = event.mode,
                    sensitivity = event.sensitivity,
                    percussiveFocus = event.percussiveFocus,
                )
            }
            is EditorEvent.TapBeatMarker -> launchSerial {
                timelineCoordinator.tapBeatMarker(event.timeMs, event.effect)
            }
            is EditorEvent.RemoveBeatMarker -> launchSerial {
                timelineCoordinator.removeBeatMarker(event.markerId)
            }
            is EditorEvent.UpdateBeatMarkerEffect -> launchSerial {
                timelineCoordinator.updateBeatMarkerEffect(event.markerId, event.effect)
            }
            is EditorEvent.ApplyBeatEffectToAll -> launchSerial {
                timelineCoordinator.applyBeatEffectToAll(event.effect)
            }
            EditorEvent.ClearBeatMarkers -> launchSerial {
                timelineCoordinator.clearBeatMarkers()
            }
            EditorEvent.AutoCutOnBeats -> launchSerial {
                timelineCoordinator.autoCutOnBeats()
            }
            EditorEvent.SnapCutsToBeats -> launchSerial {
                timelineCoordinator.snapCutsToBeats()
            }
            is EditorEvent.ToggleSoundReactive -> launchSerial {
                timelineCoordinator.toggleSoundReactive(event.enabled)
            }

            // ---- Silence cut ----
            is EditorEvent.UpdateSilenceDetectionMode -> {
                silenceRecomputeJob?.cancel()
                silenceRecomputeJob = viewModelScope.launch {
                    mediaCoordinator.updateSilenceDetectionMode(event.mode)
                }
            }
            is EditorEvent.UpdateSilenceThreshold -> {
                silenceRecomputeJob?.cancel()
                silenceRecomputeJob = viewModelScope.launch {
                    mediaCoordinator.updateSilenceThreshold(event.thresholdDb)
                }
            }
            is EditorEvent.UpdateMinSilenceMs -> {
                silenceRecomputeJob?.cancel()
                silenceRecomputeJob = viewModelScope.launch {
                    mediaCoordinator.updateMinSilenceMs(event.minSilenceMs)
                }
            }
            is EditorEvent.ToggleSilenceSegment -> mediaCoordinator.toggleSilenceSegment(event.segmentId)
            is EditorEvent.ToggleSilenceMorphCut -> mediaCoordinator.toggleSilenceMorphCut(event.enabled)
            is EditorEvent.UpdateSilenceMorphCutMs -> mediaCoordinator.updateSilenceMorphCutMs(event.durationMs)
            EditorEvent.CancelSilenceScan -> {
                silenceRecomputeJob?.cancel()
                silenceRecomputeJob = null
                mediaCoordinator.cancelSilenceScan()
            }
            EditorEvent.ApplySilenceCut -> launchSerial {
                while (true) {
                    val active = silenceRecomputeJob ?: break
                    active.join()
                    if (silenceRecomputeJob === active) break
                }
                mediaCoordinator.applySilenceCut()
            }

            // ---- Captions ----
            is EditorEvent.GenerateCaptions -> {
                if (captionJob?.isActive != true) {
                    playback.pause()
                    captionJob = viewModelScope.launch {
                        captionsAndBeatsCoordinator.generateCaptions(event.providedScript, event.mode, event.languageHint)
                    }
                }
            }
            EditorEvent.CancelCaptions -> {
                captionJob?.cancel()
                captionJob = null
                captionsAndBeatsCoordinator.cancelActiveCaptions()
            }
            is EditorEvent.SelectCaptionTemplate -> launchSerial {
                captionsAndBeatsCoordinator.selectCaptionTemplate(event.templateId)
            }
            is EditorEvent.UpdateCaptionOffsetUs -> launchSerial {
                captionsAndBeatsCoordinator.updateCaptionOffsetUs(event.offsetUs)
            }
            is EditorEvent.UpdateCaptionStyle -> launchSerial {
                captionsAndBeatsCoordinator.updateCaptionStyle(event.style)
            }
            is EditorEvent.UpdateCaptionWordText -> launchSerial {
                captionsAndBeatsCoordinator.updateCaptionWordText(event.wordId, event.newText)
            }
            is EditorEvent.ImportSrtCaptions -> launchSerial {
                captionsAndBeatsCoordinator.importSrtCaptions(event.srtText)
            }
            EditorEvent.ClearCaptions -> launchSerial {
                captionsAndBeatsCoordinator.clearCaptions()
                if (store.loadedOrNull?.captionDocument == null) {
                    store.updateLoaded { it.copy(isCaptionsSelected = false) }
                }
            }
            is EditorEvent.AddNewsOverlay -> launchSerial { timelineCoordinator.addNewsOverlay(event.item) }
            is EditorEvent.AddNewsOverlayBatch -> launchSerial { timelineCoordinator.addNewsOverlays(event.items) }
            is EditorEvent.UpdateNewsOverlay -> launchSerial { timelineCoordinator.updateNewsOverlay(event.item) }
            is EditorEvent.RemoveNewsOverlay -> launchSerial {
                val outcome = timelineCoordinator.removeNewsOverlay(event.overlayId)
                if (outcome == EditorEditOutcome.APPLIED) {
                    store.updateLoaded {
                        if (it.selectedNewsOverlayId == event.overlayId) it.copy(selectedNewsOverlayId = null) else it
                    }
                }
            }
            is EditorEvent.ApplyNewsBrandPresetToAll -> launchSerial { timelineCoordinator.applyNewsBrandPresetToAll(event.preset) }
            EditorEvent.ReportCaptionError -> {
                store.updateLoaded { it.copy(error = EditorError.CAPTIONS_FAILED) }
            }
            EditorEvent.RequestImportCustomFont -> {
                effectChannel.trySend(EditorEffect.RequestCustomFontImport)
            }
            is EditorEvent.CustomFontImported -> launchSerial {
                refreshCustomFonts()
                val activeDialog = store.loadedOrNull?.activeDialog
                if (activeDialog !is EditorDialog.TextEdit) {
                    val baseStyle = store.loadedOrNull?.captionDocument?.style ?: CaptionStyle()
                    captionsAndBeatsCoordinator.updateCaptionStyle(baseStyle.copy(customFontPath = event.fontPath))
                }
                effectChannel.trySend(EditorEffect.ShowMessage("Custom font imported."))
            }
            is EditorEvent.DeleteCustomFont -> launchSerial {
                if (store.loadedOrNull?.isBusy == true) return@launchSerial
                val storage = customFontStorage ?: return@launchSerial
                withContext(Dispatchers.IO) { storage.deleteFont(File(event.fontPath)) }
                refreshCustomFonts()
                val currentStyle = store.loadedOrNull?.captionDocument?.style
                if (currentStyle?.customFontPath == event.fontPath) {
                    captionsAndBeatsCoordinator.updateCaptionStyle(currentStyle.copy(customFontPath = null))
                }
                timelineCoordinator.clearCustomFontPath(event.fontPath)
            }
            EditorEvent.ReportCustomFontError -> {
                store.updateLoaded { it.copy(error = EditorError.CUSTOM_FONT_FAILED) }
            }
            EditorEvent.RequestImportMotionPack -> {
                effectChannel.trySend(EditorEffect.RequestMotionPackImport)
            }
            is EditorEvent.MotionPackImported -> launchSerial {
                refreshCustomMotionPacks()
                val baseStyle = store.loadedOrNull?.captionDocument?.style ?: CaptionStyle()
                captionsAndBeatsCoordinator.updateCaptionStyle(baseStyle.copy(customMotionPackPath = event.packJsonPath))
                effectChannel.trySend(EditorEffect.ShowMessage("Motion pack imported: ${event.displayName}"))
            }
            is EditorEvent.DeleteMotionPack -> launchSerial {
                if (store.loadedOrNull?.isBusy == true) return@launchSerial
                val storage = motionLyricPackStorage ?: return@launchSerial
                withContext(Dispatchers.IO) { storage.deletePack(File(event.packJsonPath)) }
                refreshCustomMotionPacks()
                val currentStyle = store.loadedOrNull?.captionDocument?.style
                if (currentStyle?.customMotionPackPath == event.packJsonPath) {
                    captionsAndBeatsCoordinator.updateCaptionStyle(currentStyle.copy(customMotionPackPath = null))
                }
            }
            EditorEvent.ReportMotionPackError -> {
                effectChannel.trySend(EditorEffect.ShowMessage("Could not import motion pack (.zip / .json)."))
            }

            // ---- Templates ----
            is EditorEvent.SaveProjectAsTemplate -> saveProjectAsTemplate(
                rawName = event.name,
                rawDescription = event.description,
                replaceableOverlayMedia = event.replaceableOverlayMedia,
                replaceableAudio = event.replaceableAudio,
                exportPackAfterSave = event.exportPackAfterSave,
            )

            // ---- Export ----
            is EditorEvent.SelectExportQuality -> launchSerial {
                exportCoordinator.selectExportQuality(
                    quality = event.quality,
                    frameRate = event.frameRate,
                    bitrate = event.bitrate,
                )
            }
            is EditorEvent.StartExport -> {
                if (exportCoordinator.isExporting) return
                playback.pause()
                val job = viewModelScope.launch {
                    exportCoordinator.startExport(
                        destinationUri = event.destinationUri,
                        quality = event.quality,
                        frameRate = event.frameRate,
                        bitrate = event.bitrate,
                        )
                }
                exportCoordinator.trackExportJob(job)
            }
            is EditorEvent.AddBatchExportRange -> exportCoordinator.addBatchExportRange(event.label, event.startMs, event.endMs)
            is EditorEvent.RemoveBatchExportRange -> exportCoordinator.removeBatchExportRange(event.rangeId)
            EditorEvent.ClearBatchExportRanges -> exportCoordinator.clearBatchExportRanges()
            is EditorEvent.StartBatchExport -> {
                if (exportCoordinator.isExporting) return
                playback.pause()
                val job = viewModelScope.launch {
                    exportCoordinator.startBatchExport(
                        quality = event.quality,
                        frameRate = event.frameRate,
                        bitrate = event.bitrate,
                        )
                }
                exportCoordinator.trackExportJob(job)
            }
            EditorEvent.CancelExport -> exportCoordinator.cancelExport()
            EditorEvent.DismissExportDone -> exportCoordinator.dismissExportDone()

            // ---- History ----
            EditorEvent.Undo -> launchSerial { store.stepHistory(forward = false) }
            EditorEvent.Redo -> launchSerial { store.stepHistory(forward = true) }
        }
    }

    override fun onCleared() {
        unregisterCacheTrimmer?.invoke()
        unregisterCacheTrimmer = null
        captionJob?.cancel()
        exportCoordinator.cancelExport()
        mediaCoordinator.cancelSilenceScan()
        playback.release()
        serialEvents.close()
        effectChannel.close()
        super.onCleared()
    }

    private fun launchSerial(block: suspend () -> Unit) {
        serialEvents.trySend(block)
    }

    private suspend fun refreshCustomFonts() {
        val storage = customFontStorage ?: return
        val fonts = withContext(Dispatchers.IO) {
            storage.listInstalledFonts().map { it.absolutePath }
        }
        store.updateLoaded { it.copy(customFontPaths = fonts) }
    }

    private suspend fun refreshCustomMotionPacks() {
        val storage = motionLyricPackStorage ?: return
        val packs = withContext(Dispatchers.IO) {
            storage.listInstalledPacks()
        }
        store.updateLoaded { it.copy(customMotionPacks = packs) }
    }

    private fun saveProjectAsTemplate(
        rawName: String,
        rawDescription: String,
        replaceableOverlayMedia: Boolean,
        replaceableAudio: Boolean,
        exportPackAfterSave: Boolean,
    ) {
        val saver = projectTemplateSaver
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        if (saver == null) {
            store.updateLoaded { it.copy(error = EditorError.TEMPLATE_SAVE_FAILED) }
            return
        }
        var claimed = false
        store.updateLoaded { current ->
            claimed = false
            if (current.isBusy) {
                current
            } else {
                claimed = true
                current.copy(isSavingTemplate = true, error = null)
            }
        }
        if (!claimed) return
        viewModelScope.launch {
            try {
                val cleanName = rawName.trim().ifBlank { loaded.project.title }
                val replaceableIds = buildSet {
                    addAll(loaded.project.videoClips().map { it.id })
                    if (replaceableOverlayMedia) {
                        addAll(
                            loaded.project.tracks
                                .filter { it.type == TrackType.OVERLAY }
                                .flatMap { it.clips }
                                .filter { !it.isMorphShape && !it.isBrushStroke }
                                .map { it.id },
                        )
                    }
                    if (replaceableAudio) {
                        addAll(
                            loaded.project.tracks
                                .filter { it.type == TrackType.AUDIO }
                                .flatMap { it.clips }
                                .map { it.id },
                        )
                    }
                }
                val saved = saver.saveProjectAsTemplate(
                    project = loaded.project,
                    templateName = cleanName,
                    description = rawDescription.trim(),
                    replaceableClipIds = replaceableIds,
                    captionDocument = loaded.captionDocument,
                )
                if (exportPackAfterSave) {
                    val safeFileStem = saved.name
                        .lowercase()
                        .replace(Regex("[^a-z0-9]+"), "-")
                        .trim('-')
                        .ifBlank { "template" }
                    effectChannel.trySend(
                        EditorEffect.RequestTemplatePackExportDocument(
                            templateId = saved.id,
                            suggestedName = "$safeFileStem.pmptemplate.zip",
                        ),
                    )
                } else {
                    effectChannel.trySend(EditorEffect.ShowMessage("Saved template \"${saved.name}\""))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                store.updateLoaded { it.copy(error = EditorError.TEMPLATE_SAVE_FAILED) }
            } finally {
                store.updateLoaded { it.copy(isSavingTemplate = false) }
            }
        }
    }

    private fun openGlobalDialog(dialog: EditorDialog) {
        store.updateLoaded { loaded ->
            if (loaded.isBusy) loaded else loaded.copy(activeDialog = dialog, error = null)
        }
    }

    private fun openClipDialog(
        vararg allowedTracks: TrackType,
        build: (String) -> EditorDialog,
    ) {
        store.updateLoaded { loaded ->
            if (loaded.isBusy) return@updateLoaded loaded
            val loc = loaded.selectedLocation() ?: return@updateLoaded loaded
            if (loc.trackType !in allowedTracks) return@updateLoaded loaded
            loaded.copy(activeDialog = build(loc.clip.id), error = null)
        }
    }

    private fun openSilenceCutDialog() {
        val loaded = store.loadedOrNull ?: return
        if (loaded.isBusy) return
        val loc = loaded.selectedLocation() ?: return
        if (loc.trackType != TrackType.VIDEO) return
        store.updateLoaded { it.copy(activeDialog = EditorDialog.SilenceCut(loc.clip.id), error = null) }
        viewModelScope.launch { mediaCoordinator.startSilenceScan(loc.clip) }
    }

    companion object {
        @Suppress("LongParameterList")
        fun provideFactory(
            projectId: String,
            repository: ProjectRepository,
            videoImporter: VideoImporter,
            mediaStorage: ProjectMediaStorage,
            audioImporter: AudioImporter,
            overlayImporter: OverlayImporter,
            videoExporter: VideoExporter,
            exportSaver: ExportSaver,
            cacheSpaceProvider: () -> Long,
            tempDirectory: File,
            captionRepository: CaptionRepository,
            pcmAudioExtractor: PcmAudioExtractor,
            transcriptionEngine: TranscriptionEngine,
            freezeFrameExtractor: FreezeFrameExtractor,
            videoAudioExtractor: VideoAudioExtractor,
            frameSnapshotSaver: FrameSnapshotSaver,
            projectTemplateSaver: ProjectTemplateSaver? = null,
            templateRepository: TemplateRepository? = null,
            customFontStorage: CustomFontStorage? = null,
            motionLyricPackStorage: MotionLyricPackStorage? = null,
            registerCacheTrimmer: ((() -> Unit) -> () -> Unit)? = null,
            newVoiceoverRecorder: ((String) -> VoiceoverRecorder)? = null,
            onnxModelManager: OnnxModelManager? = null,
            lyricsEngine: LyricsIsolationAndAlignEngine? = null,
            exportForegroundController: ExportForegroundController = NoOpExportForegroundController,
            aiIntraOpThreads: Int = com.projectmediapro.app.playback.DeviceMemoryBudget.LOW_AI_THREADS,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val effectChannel = Channel<EditorEffect>(Channel.BUFFERED)
                val store = EditorProjectStore(
                    persistence = repositoryPersistence(repository),
                    media = storageMediaIndex(mediaStorage),
                    captions = captionStoreAdapter(captionRepository),
                    ioDispatcher = ioDispatcher,
                )
                val timelineCoordinator = EditorTimelineCoordinator(store = store)
                val sileroVadDetector: (suspend (ShortArray) -> List<LongRange>?)? = onnxModelManager?.let { mgr ->
                    val sherpa = ReflectiveSherpaBackend(intraOpThreads = aiIntraOpThreads)
                    val maxVadSamples = 16_000 * 480 // 8-minute cap aligned with 4 GB RAM budget
                    val detector: suspend (ShortArray) -> List<LongRange>? = { samples ->
                        val vadFile = mgr.resolveModelPaths().sileroVadFile
                        if (vadFile == null || !vadFile.isFile || samples.isEmpty() || samples.size > maxVadSamples) {
                            null
                        } else {
                            try {
                                val mono16k = FloatArray(samples.size) { i -> samples[i].toFloat() / 32768f }
                                val voiced = sherpa.detectVoicedSegments(
                                    mono16k = mono16k,
                                    sileroVadFile = vadFile,
                                    threshold = 0.45f,
                                    minSilenceDurationSec = 0.20f,
                                )
                                voiced?.mapNotNull { seg ->
                                    val startMs = (seg.startSample.toLong() * 1_000L) / 16_000L
                                    val endMs = (seg.endSample.toLong() * 1_000L) / 16_000L
                                    if (endMs > startMs) startMs..endMs else null
                                }
                            } catch (_: OutOfMemoryError) {
                                null
                            }
                        }
                    }
                    detector
                }
                val mediaCoordinator = EditorMediaCoordinator(
                    store = store,
                    mediaStorage = mediaStorage,
                    videoImporter = videoImporter,
                    audioImporter = audioImporter,
                    overlayImporter = overlayImporter,
                    freezeFrameExtractor = freezeFrameExtractor,
                    videoAudioExtractor = videoAudioExtractor,
                    frameSnapshotSaver = frameSnapshotSaver,
                    pcmAudioExtractor = pcmAudioExtractor,
                    tempDirectory = tempDirectory,
                    emitEffect = { effectChannel.send(it) },
                    ioDispatcher = ioDispatcher,
                    sileroVadDetector = sileroVadDetector,
                )
                val captionsAndBeatsCoordinator = EditorCaptionsAndBeatsCoordinator(
                    store = store,
                    mediaStorage = mediaStorage,
                    pcmAudioExtractor = pcmAudioExtractor,
                    transcriptionEngine = transcriptionEngine,
                    onnxModelManager = onnxModelManager,
                    lyricsEngine = lyricsEngine,
                    ioDispatcher = ioDispatcher,
                )
                val exportCoordinator = EditorExportCoordinator(
                    store = store,
                    mediaStorage = mediaStorage,
                    videoExporter = videoExporter,
                    exportSaver = exportSaver,
                    cacheSpaceProvider = cacheSpaceProvider,
                    tempDirectory = tempDirectory,
                    emitEffect = { effectChannel.send(it) },
                    ioDispatcher = ioDispatcher,
                    foregroundController = exportForegroundController,
                )
                return EditorViewModel(
                    projectId = projectId,
                    store = store,
                    timelineCoordinator = timelineCoordinator,
                    mediaCoordinator = mediaCoordinator,
                    captionsAndBeatsCoordinator = captionsAndBeatsCoordinator,
                    exportCoordinator = exportCoordinator,
                    effectChannel = effectChannel,
                    projectTemplateSaver = projectTemplateSaver,
                    templateRepository = templateRepository,
                    customFontStorage = customFontStorage,
                    motionLyricPackStorage = motionLyricPackStorage,
                    newVoiceoverRecorder = newVoiceoverRecorder,
                    registerCacheTrimmer = registerCacheTrimmer,
                ) as T
            }
        }
    }
}
