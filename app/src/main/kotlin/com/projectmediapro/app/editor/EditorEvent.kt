package com.projectmediapro.app.editor

import com.projectmediapro.core.model.SilenceDetectionMode


import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.BeatDetectionMode
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatSensitivity
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.AutoCutoutConfig
import com.projectmediapro.core.model.ClipMaskStack
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.BrushStrokeConfig
import com.projectmediapro.core.model.MorphShapeConfig
import com.projectmediapro.core.model.NewsBrandPreset
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.OverlayVisualStyle
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.LyricsPipelineMode


/**
 * Every user intent entering the editor. The thin [EditorViewModel] routes each event to
 * exactly one focused coordinator; no coordinator handles another coordinator's domain.
 * Playhead-dependent events carry the position read at dispatch time — the structural
 * state never stores the high-frequency clock.
 */
sealed interface EditorEvent {


    // ---- Playback / transport (delegated to the playback coordinator) ----
    data object TogglePlayPause : EditorEvent
    data class SeekTimeline(val timelineMs: Long, val isScrubbing: Boolean = false) : EditorEvent
    data class StepFrames(val frames: Int) : EditorEvent
    data object JumpToStart : EditorEvent
    data object JumpToEnd : EditorEvent
    data object ToggleMasterMute : EditorEvent
    data object ClearPlaybackDiagnostic : EditorEvent


    // ---- Selection ----
    data class SelectClip(val clipId: String) : EditorEvent
    data class SelectNewsOverlay(val overlayId: String) : EditorEvent
    data object SelectCaptions : EditorEvent
    data object ClearSelection : EditorEvent
    data object ResetSelectedTransform : EditorEvent


    // ---- Media import / replace ----
    data class VideosPicked(val sourceUris: List<String>) : EditorEvent
    data class AudioPicked(val sourceUri: String?) : EditorEvent
    data class OverlayPicked(val sourceUri: String?) : EditorEvent
    data class ReplaceClipPicked(val sourceUri: String?) : EditorEvent


    // ---- Dialog open / dismiss ----
    data object OpenTrim : EditorEvent
    data object OpenSpeed : EditorEvent
    data object OpenVolume : EditorEvent
    data object OpenTransform : EditorEvent
    data object OpenCrop : EditorEvent
    data object OpenFreezeFrame : EditorEvent
    data object OpenClipEffects : EditorEvent
    data object OpenOverlayPosition : EditorEvent
    data object OpenOverlayTiming : EditorEvent
    data object OpenAddText : EditorEvent
    data object OpenEditText : EditorEvent
    data object OpenAddMorphShape : EditorEvent
    data object OpenEditMorphShape : EditorEvent
    data object OpenAddBrushStroke : EditorEvent
    data object OpenEditBrushStroke : EditorEvent
    data object OpenTextPosition : EditorEvent
    data object OpenTextTiming : EditorEvent
    data object OpenKeyframes : EditorEvent
    data object OpenClipAnimation : EditorEvent
    data object OpenClipMask : EditorEvent
    data object OpenCaptions : EditorEvent
    data object OpenNewsStudio : EditorEvent
    data object OpenBeats : EditorEvent
    data object OpenSilenceCut : EditorEvent
    data object OpenCanvas : EditorEvent
    data object OpenVoiceover : EditorEvent
    data object OpenChromaKey : EditorEvent
    data object OpenExportQuality : EditorEvent
    data object DismissDialog : EditorEvent


    // ---- Sequential timeline edits ----
    data class ApplyTrim(val startMs: Long, val endMs: Long) : EditorEvent
    data class SetStillImageDuration(val clipId: String? = null, val durationMs: Long) : EditorEvent
    data class SplitAtPlayhead(val timelinePositionMs: Long) : EditorEvent
    data class TrimLeftToPlayhead(val timelinePositionMs: Long) : EditorEvent
    data class TrimRightToPlayhead(val timelinePositionMs: Long) : EditorEvent
    data class ApplySpeed(
        val speed: Float,
        val speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
        val preservePitch: Boolean = true,
    ) : EditorEvent
    data class ApplyTransform(
        val rotationDegrees: Int,
        val flipHorizontal: Boolean,
        val flipVertical: Boolean,
    ) : EditorEvent
    data class ApplyCrop(val crop: ClipCrop?) : EditorEvent
    data class ApplyFreezeFrame(val sourceTimeMs: Long, val durationMs: Long) : EditorEvent
    data class MoveSelected(val delta: Int) : EditorEvent
    data object DuplicateSelected : EditorEvent
    data class CopyFromHere(val playheadMs: Long) : EditorEvent
    data class CopyTillHere(val playheadMs: Long) : EditorEvent
    data class RequestRemoveClip(val clipId: String) : EditorEvent
    data object ConfirmRemoveClip : EditorEvent
    data object CancelRemoveClip : EditorEvent
    data object RemoveMissingMediaClips : EditorEvent
    data object ExtractAudioFromSelected : EditorEvent
    data class SaveFrameSnapshot(val timelinePositionMs: Long, val destinationUri: String? = null) : EditorEvent


    // ---- Audio studio ----
    data class ApplyVolume(
        val volume: Float,
        val audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST,
        val fadeInMs: Long = 0L,
        val fadeOutMs: Long = 0L,
        val audioEnhance: AudioEnhanceConfig? = null,
    ) : EditorEvent
    data class ApplyVolumeToAll(
        val volume: Float,
        val audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST,
        val fadeInMs: Long = 0L,
        val fadeOutMs: Long = 0L,
        val audioEnhance: AudioEnhanceConfig? = null,
    ) : EditorEvent
    data object ToggleSelectedMute : EditorEvent
    data object AuditionSelectedAudioClip : EditorEvent
    data class SplitSelectedAudioAtPlayhead(val timelinePositionMs: Long) : EditorEvent
    data class InsertVoiceover(val relativePath: String, val durationMs: Long, val startTimeMs: Long) : EditorEvent


    // ---- Visual effects / keyframes / canvas ----
    data class ApplyClipEffects(val effects: ClipVisualEffects, val keepDialogOpen: Boolean = false) : EditorEvent
    data class ApplyClipEffectsToAll(val effects: ClipVisualEffects) : EditorEvent
    data class ApplyKeyframes(val keyframes: List<OverlayKeyframe>) : EditorEvent
    data class ApplyClipAnimation(val animation: ClipAnimationConfig?) : EditorEvent
    data class ApplyClipMask(val mask: ClipMaskStack?) : EditorEvent
    data class ApplyClipMaskAndAutoCutout(val mask: ClipMaskStack?, val autoCutout: AutoCutoutConfig?) : EditorEvent
    data class ApplyCanvas(val aspect: CanvasAspect, val background: CanvasBackground, val customColorArgb: Long? = null) : EditorEvent
    data class ApplyChromaKey(val config: ChromaKeyConfig, val keepDialogOpen: Boolean = false) : EditorEvent


    // ---- Overlay / text ----
    data class ApplyOverlayPosition(
        val centerX: Float,
        val centerY: Float,
        val widthFraction: Float,
        val style: OverlayVisualStyle? = null,
        val rotationDegrees: Int? = null,
    ) : EditorEvent
    data class ApplyOverlayTiming(val startTimeMs: Long, val durationMs: Long) : EditorEvent
    data class ApplyText(val text: String, val style: TextOverlayStyle, val clipId: String? = null) : EditorEvent
    data class ApplyMorphShape(val config: MorphShapeConfig, val clipId: String? = null) : EditorEvent
    data class ApplyBrushStroke(val config: BrushStrokeConfig, val clipId: String? = null) : EditorEvent
    data class ApplyTextPosition(
        val centerX: Float,
        val centerY: Float,
        val widthFraction: Float,
        val rotationDegrees: Int? = null,
    ) : EditorEvent
    data class ApplyTextTiming(val startTimeMs: Long, val durationMs: Long) : EditorEvent
    data class ResizeTimedClip(val clipId: String, val startTimeMs: Long, val durationMs: Long) : EditorEvent


    // ---- Beat sync ----
    data object AutoDetectBeats : EditorEvent
    data class UpdateBeatDetectionOptions(
        val mode: BeatDetectionMode,
        val sensitivity: BeatSensitivity,
        val percussiveFocus: Boolean,
    ) : EditorEvent
    data class TapBeatMarker(val timeMs: Long, val effect: BeatEffectKind = BeatEffectKind.NONE) : EditorEvent
    data class RemoveBeatMarker(val markerId: String) : EditorEvent
    data class UpdateBeatMarkerEffect(val markerId: String, val effect: BeatEffectKind) : EditorEvent
    data class ApplyBeatEffectToAll(val effect: BeatEffectKind) : EditorEvent
    data object ClearBeatMarkers : EditorEvent
    data object AutoCutOnBeats : EditorEvent
    data object SnapCutsToBeats : EditorEvent
    data class ToggleSoundReactive(val enabled: Boolean) : EditorEvent


    // ---- Silence cut ----
    data class UpdateSilenceDetectionMode(val mode: SilenceDetectionMode) : EditorEvent
    data class UpdateSilenceThreshold(val thresholdDb: Float) : EditorEvent
    data class UpdateMinSilenceMs(val minSilenceMs: Long) : EditorEvent
    data class ToggleSilenceSegment(val segmentId: String) : EditorEvent
    data class ToggleSilenceMorphCut(val enabled: Boolean) : EditorEvent
    data class UpdateSilenceMorphCutMs(val durationMs: Long) : EditorEvent
    data object CancelSilenceScan : EditorEvent
    data object ApplySilenceCut : EditorEvent


    // ---- Captions ----
    data class GenerateCaptions(
        val providedScript: String? = null,
        val mode: LyricsPipelineMode = LyricsPipelineMode.CAPTIONS_SPEECH,
        val languageHint: String = "auto",
    ) : EditorEvent
    data object CancelCaptions : EditorEvent
    data class SelectCaptionTemplate(val templateId: CaptionTemplateId) : EditorEvent
    data class UpdateCaptionOffsetUs(val offsetUs: Long) : EditorEvent
    data class UpdateCaptionStyle(val style: CaptionStyle) : EditorEvent
    data class UpdateCaptionWordText(val wordId: String, val newText: String) : EditorEvent
    data class ImportSrtCaptions(val srtText: String) : EditorEvent
    data object ClearCaptions : EditorEvent
    data object ReportCaptionError : EditorEvent
    data object RequestImportCustomFont : EditorEvent
    data class CustomFontImported(val fontPath: String) : EditorEvent
    data class DeleteCustomFont(val fontPath: String) : EditorEvent
    data object ReportCustomFontError : EditorEvent
    data object RequestImportMotionPack : EditorEvent
    data class MotionPackImported(val packJsonPath: String, val displayName: String) : EditorEvent
    data class DeleteMotionPack(val packJsonPath: String) : EditorEvent
    data object ReportMotionPackError : EditorEvent

    // ---- Templates ----
    data class SaveProjectAsTemplate(
        val name: String,
        val description: String = "",
        val replaceableOverlayMedia: Boolean = false,
        val replaceableAudio: Boolean = false,
        val exportPackAfterSave: Boolean = false,
    ) : EditorEvent

    // ---- Broadcast News Studio ----
    data class AddNewsOverlay(val item: NewsOverlayItem) : EditorEvent
    data class AddNewsOverlayBatch(val items: List<NewsOverlayItem>) : EditorEvent
    data class UpdateNewsOverlay(val item: NewsOverlayItem) : EditorEvent
    data class RemoveNewsOverlay(val overlayId: String) : EditorEvent
    data class ApplyNewsBrandPresetToAll(val preset: NewsBrandPreset) : EditorEvent


    // ---- Export ----
    data class SelectExportQuality(
        val quality: ExportQuality,
        val frameRate: ExportFrameRate? = null,
        val bitrate: ExportBitrate? = null,
    ) : EditorEvent
    data class StartExport(
        val destinationUri: String? = null,
        val quality: ExportQuality? = null,
        val frameRate: ExportFrameRate? = null,
        val bitrate: ExportBitrate? = null,
    ) : EditorEvent
    data class AddBatchExportRange(val label: String, val startMs: Long, val endMs: Long) : EditorEvent
    data class RemoveBatchExportRange(val rangeId: String) : EditorEvent
    data object ClearBatchExportRanges : EditorEvent
    data class StartBatchExport(
        val quality: ExportQuality? = null,
        val frameRate: ExportFrameRate? = null,
        val bitrate: ExportBitrate? = null,
    ) : EditorEvent
    data object CancelExport : EditorEvent
    data object DismissExportDone : EditorEvent


    // ---- History ----
    data object Undo : EditorEvent
    data object Redo : EditorEvent
}
