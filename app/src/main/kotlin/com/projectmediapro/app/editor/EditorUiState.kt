package com.projectmediapro.app.editor


import com.projectmediapro.core.model.BeatDetectionMode
import com.projectmediapro.core.model.BeatSensitivity
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ExportTimelineRange
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.SilenceDetectionConfig
import com.projectmediapro.core.model.SilenceDetectionMode
import com.projectmediapro.core.model.SilenceSegment
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.feature.captions.CaptionDocument


/** Progress stage for the dedicated cancelable caption generation loading overlay. */
enum class CaptionProgressStage {
    IDLE,
    EXTRACTING_AUDIO,
    TRANSCRIBING,
    SYNCING_TIMELINE,
}


/** Lifecycle of a single export run, rendered by the full-screen stopwatch overlay. */
sealed interface ExportUiState {
    data object Idle : ExportUiState
    data class Running(
        val percent: Int,
        val batchIndex: Int = 0,
        val batchTotal: Int = 1,
        val currentLabel: String? = null,
    ) : ExportUiState
    data class Done(
        val savedToGallery: Boolean,
        val shareUri: String? = null,
        val exportedCount: Int = 1,
        val failedLabels: List<String> = emptyList(),
    ) : ExportUiState
}


/** Interactive offline silence-scan session backing the Auto-Cut Silences sheet. */
data class SilenceScanUiState(
    val clipId: String,
    val clipDurationMs: Long,
    val thresholdDb: Float = SilenceDetectionConfig.DEFAULT_THRESHOLD_DB,
    val minSilenceMs: Long = SilenceDetectionConfig.DEFAULT_MIN_SILENCE_MS,
    val segments: List<SilenceSegment> = emptyList(),
    val isScanning: Boolean = false,
    val applyMorphCut: Boolean = false,
    val morphCutDurationMs: Long = ClipVisualEffects.DEFAULT_MORPH_CUT_MS,
    val detectionMode: SilenceDetectionMode = SilenceDetectionMode.SMART_SPEECH,
    val usedSileroVad: Boolean = false,
    val detectedNoiseFloorDb: Float? = null,
)


/**
 * Structural editor state. Deliberately contains NO playhead position: the 60 FPS clock
 * lives in `StudioPlaybackEngine.playheadMs` and is consumed via draw-phase lambdas so
 * playback never recomposes the editor root.
 */
sealed interface EditorUiState {
    data object Loading : EditorUiState
    data object NotFound : EditorUiState
    data object Error : EditorUiState


    data class Loaded(
        val project: Project,
        val overlayFilePaths: Map<String, String> = emptyMap(),
        val clipFilePaths: Map<String, String> = emptyMap(),
        val selectedClipId: String? = null,
        val selectedNewsOverlayId: String? = null,
        val isCaptionsSelected: Boolean = false,
        val canUndo: Boolean = false,
        val canRedo: Boolean = false,
        val activeDialog: EditorDialog? = null,
        val importingTrack: TrackType? = null,
        val importProgressPercent: Int? = null,
        val pendingRemoveClipId: String? = null,
        val captionDocument: CaptionDocument? = null,
        val isTranscribingCaptions: Boolean = false,
        val captionProgressStage: CaptionProgressStage = CaptionProgressStage.IDLE,
        val captionProgressPercent: Int = 0,
        val captionProgressDetail: String? = null,
        val isDetectingBeats: Boolean = false,
        val beatDetectionMode: BeatDetectionMode = BeatDetectionMode.ALL_BEATS,
        val beatSensitivity: BeatSensitivity = BeatSensitivity.BALANCED,
        val beatPercussiveFocus: Boolean = true,
        val detectedBeatBpm: Float? = null,
        val silenceScan: SilenceScanUiState? = null,
        val batchExportRanges: List<ExportTimelineRange> = emptyList(),
        val export: ExportUiState = ExportUiState.Idle,
        val exportStartedAtNanos: Long = 0L,
        val exportElapsedMs: Long = 0L,
        val exportFinishedAtEpochMs: Long = 0L,
        val missingMediaCount: Int = 0,
        val customFontPaths: List<String> = emptyList(),
        val customMotionPacks: List<com.projectmediapro.app.data.media.InstalledMotionLyricPack> = emptyList(),
        val isSavingTemplate: Boolean = false,
        val error: EditorError? = null,
    ) : EditorUiState {
        val isImporting: Boolean get() = importingTrack != null
        val isImportingAudio: Boolean get() = importingTrack == TrackType.AUDIO
        val isImportingOverlay: Boolean get() = importingTrack == TrackType.OVERLAY


        /**
         * Long-running analysis that reads a snapshot of the clip lists and is about to
         * write a derived document (captions) or derived marker set (beats).
         */
        val isBackgroundProcessing: Boolean
            get() = isTranscribingCaptions || isDetectingBeats


        /**
         * True while any operation owns the project or its derived documents. Background
         * processing blocks export and destructive edits for the same reason an import does.
         */
        val isBusy: Boolean
            get() = importingTrack != null ||
                export is ExportUiState.Running ||
                isBackgroundProcessing ||
                isSavingTemplate
    }
}


/** Convenience for coordinators: the currently selected clip's resolved location. */
internal fun EditorUiState.Loaded.selectedLocation(): ClipLocation? =
    project.findClipLocation(selectedClipId)


/** Convenience for sheets: resolves a dialog's target clip from the committed project. */
internal fun EditorUiState.Loaded.clipFor(clipId: String): Clip? =
    project.findClipLocation(clipId)?.clip
