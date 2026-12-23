package com.projectmediapro.app.editor

import com.projectmediapro.app.data.media.ProjectMediaHealthChecker
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioTrackEngine
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.BeatSyncEngine
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.AutoCutoutConfig
import com.projectmediapro.core.model.ClipMaskStack
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.ClipTransformEngine
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.BrushStrokeConfig
import com.projectmediapro.core.model.MorphShapeConfig
import com.projectmediapro.core.model.NewsBrandPreset
import com.projectmediapro.core.model.NewsOverlayEngine
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.OverlayTrackEngine
import com.projectmediapro.core.model.OverlayVisualStyle
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.TextTrackEngine
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoTrackEngine
import java.util.UUID

/**
 * Owns all pure timeline, audio-mix, visual-effects (including Raindrop Glass & Motion Blur),
 * overlay/text, chroma-key, and beat-sync mutations through [EditorProjectStore].
 * Uses Chunk 1's modular `:core:model` engines exclusively (zero `ProjectTimeline` references).
 */
class EditorTimelineCoordinator(
    private val store: EditorProjectStore,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun applyTrim(startMs: Long, endMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = VideoTrackEngine.trimClip(project, selected.clip.id, startMs, endMs)
            updated.takeIf { it != project }
        }
    }

    suspend fun setStillImageDuration(clipId: String?, durationMs: Long): EditorEditOutcome {
        val loaded = store.loadedOrNull ?: return EditorEditOutcome.NO_CHANGE
        val location = if (clipId != null) {
            loaded.project.findClipLocation(clipId)
        } else {
            loaded.selectedLocation()
        } ?: return EditorEditOutcome.NO_CHANGE
        if (location.trackType != TrackType.VIDEO || !location.clip.isStillImage) {
            return EditorEditOutcome.NO_CHANGE
        }
        return store.transition(undoable = true) { project ->
            val updated = VideoTrackEngine.setStillImageDuration(project, location.clip.id, durationMs)
            updated.takeIf { it != project }
        }
    }

    suspend fun splitAtPlayhead(timelinePositionMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation()
        val targetId = selected?.takeIf { it.trackType == TrackType.VIDEO }?.clip?.id
        val newId = idProvider()
        return store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
            val updated = VideoTrackEngine.splitAtPlayhead(project, timelinePositionMs, newId, targetId)
            updated.takeIf { it != project }
        }
    }

    /**
     * "From Here": trims the start of the selected clip (video, audio, overlay, or text) to
     * [timelinePositionMs], discarding everything before the playhead so the clip begins here.
     */
    suspend fun trimLeftToPlayhead(timelinePositionMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation()
        return store.transition(undoable = true) { project ->
            val updated = when (selected?.trackType) {
                TrackType.AUDIO -> trimAudioClipToPlayhead(project, selected.clip.id, timelinePositionMs, trimLeft = true)
                TrackType.OVERLAY -> trimTimedOverlayOrText(project, selected.clip.id, timelinePositionMs, trimLeft = true, isOverlay = true)
                TrackType.TEXT -> trimTimedOverlayOrText(project, selected.clip.id, timelinePositionMs, trimLeft = true, isOverlay = false)
                TrackType.VIDEO, null -> VideoTrackEngine.trimLeftToPlayhead(project, timelinePositionMs, selected?.clip?.id)
            }
            updated.takeIf { it != project }
        }
    }

    /**
     * "Till Here": trims the end of the selected clip (video, audio, overlay, or text) to
     * [timelinePositionMs], discarding everything after the playhead so the clip ends here.
     */
    suspend fun trimRightToPlayhead(timelinePositionMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation()
        return store.transition(undoable = true) { project ->
            val updated = when (selected?.trackType) {
                TrackType.AUDIO -> trimAudioClipToPlayhead(project, selected.clip.id, timelinePositionMs, trimLeft = false)
                TrackType.OVERLAY -> trimTimedOverlayOrText(project, selected.clip.id, timelinePositionMs, trimLeft = false, isOverlay = true)
                TrackType.TEXT -> trimTimedOverlayOrText(project, selected.clip.id, timelinePositionMs, trimLeft = false, isOverlay = false)
                TrackType.VIDEO, null -> VideoTrackEngine.trimRightToPlayhead(project, timelinePositionMs, selected?.clip?.id)
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun applySpeed(
        speed: Float,
        speedRamp: SpeedRampPreset,
        preservePitch: Boolean = true,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (selected.trackType) {
                TrackType.OVERLAY -> OverlayTrackEngine.setPipSpeed(project, selected.clip.id, speed)
                TrackType.VIDEO, TrackType.AUDIO ->
                    ClipTransformEngine.setSpeed(project, selected.clip.id, speed, speedRamp, preservePitch)
                TrackType.TEXT -> project
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun applyTransform(
        rotationDegrees: Int,
        flipHorizontal: Boolean,
        flipVertical: Boolean,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.setTransform(
                project, selected.clip.id, rotationDegrees, flipHorizontal, flipVertical,
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun applyCrop(crop: ClipCrop?): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.setCrop(project, selected.clip.id, crop)
            updated.takeIf { it != project }
        }
    }

    suspend fun moveSelected(delta: Int): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (selected.trackType) {
                TrackType.VIDEO -> VideoTrackEngine.moveClip(project, selected.clip.id, delta)
                TrackType.AUDIO -> AudioTrackEngine.nudgeClip(project, selected.clip.id, delta * 500L)
                else -> project
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun duplicateSelected(): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        val newId = idProvider()
        return when (selected.trackType) {
            TrackType.VIDEO -> store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
                val updated = VideoTrackEngine.duplicateClip(project, selected.clip.id, newId)
                updated.takeIf { it != project }
            }
            TrackType.OVERLAY -> store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
                val updated = OverlayTrackEngine.duplicateClip(project, selected.clip.id, newId)
                updated.takeIf { it != project }
            }
            TrackType.TEXT -> store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
                val updated = TextTrackEngine.duplicateClip(project, selected.clip.id, newId)
                updated.takeIf { it != project }
            }
            TrackType.AUDIO -> EditorEditOutcome.NO_CHANGE
        }
    }

    suspend fun copyFromHere(playheadMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        val newId = idProvider()
        return store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
            val updated = VideoTrackEngine.copyClipFromPlayhead(project, selected.clip.id, playheadMs, newId)
            updated.takeIf { it != project }
        }
    }

    suspend fun copyTillHere(playheadMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        val newId = idProvider()
        return store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
            val updated = VideoTrackEngine.copyClipTillPlayhead(project, selected.clip.id, playheadMs, newId)
            updated.takeIf { it != project }
        }
    }

    suspend fun removeClip(clipId: String): EditorEditOutcome {
        val location = store.loadedOrNull?.project?.findClipLocation(clipId)
            ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (location.trackType) {
                TrackType.VIDEO -> VideoTrackEngine.removeClip(project, clipId)
                TrackType.AUDIO -> AudioTrackEngine.removeClip(project, clipId)
                TrackType.OVERLAY -> OverlayTrackEngine.removeClip(project, clipId)
                TrackType.TEXT -> TextTrackEngine.removeClip(project, clipId)
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun removeMissingMediaClips(): EditorEditOutcome {
        val loaded = store.loadedOrNull ?: return EditorEditOutcome.NO_CHANGE
        val missingIds = store.mediaIndexFor(loaded.project).missingClipIds.toSet()
        if (missingIds.isEmpty()) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val cleaned = ProjectMediaHealthChecker.removeMissingClips(project, missingIds)
            cleaned.takeIf { it != project }
        }
    }

    suspend fun applyVolume(
        volume: Float,
        audioBoost: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
        audioEnhance: AudioEnhanceConfig?,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (selected.trackType) {
                TrackType.AUDIO -> AudioTrackEngine.setAudioMix(
                    project, selected.clip.id, volume, audioBoost, fadeInMs, fadeOutMs, audioEnhance,
                )
                TrackType.VIDEO -> updateSingleVideoAudioMix(
                    project, selected.clip.id, volume, audioBoost, fadeInMs, fadeOutMs, audioEnhance,
                )
                else -> project
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun applyVolumeToAll(
        volume: Float,
        audioBoost: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
        audioEnhance: AudioEnhanceConfig?,
    ): EditorEditOutcome {
        val selectedType = store.loadedOrNull?.selectedLocation()?.trackType ?: TrackType.AUDIO
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.applyAudioMixToAll(
                project, selectedType, volume, audioBoost, fadeInMs, fadeOutMs, audioEnhance,
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun toggleSelectedMute(): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (selected.trackType) {
                TrackType.AUDIO -> AudioTrackEngine.toggleMute(project, selected.clip.id)
                TrackType.OVERLAY -> OverlayTrackEngine.togglePipMute(project, selected.clip.id)
                TrackType.VIDEO -> toggleVideoMute(project, selected.clip.id)
                TrackType.TEXT -> project
            }
            updated.takeIf { it != project }
        }
    }


    suspend fun splitSelectedAudioAtPlayhead(timelinePositionMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.AUDIO) return EditorEditOutcome.NO_CHANGE
        val newId = idProvider()
        return store.transition(preferredSelectedClipId = newId, undoable = true) { project ->
            val updated = AudioTrackEngine.splitAt(project, selected.clip.id, timelinePositionMs, newId)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyClipEffects(effects: ClipVisualEffects, keepDialogOpen: Boolean = false): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO) return EditorEditOutcome.NO_CHANGE
        return store.transition(keepActiveDialog = keepDialogOpen, undoable = true) { project ->
            val updated = ClipTransformEngine.setVisualEffects(project, selected.clip.id, effects)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyClipEffectsToAll(effects: ClipVisualEffects): EditorEditOutcome =
        store.transition(undoable = true) { project ->
            val updated = VideoTrackEngine.applyVisualEffectsToAll(project, effects)
            updated.takeIf { it != project }
        }

    suspend fun applyKeyframes(keyframes: List<OverlayKeyframe>): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.setKeyframes(project, selected.clip.id, keyframes)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyClipAnimation(animation: ClipAnimationConfig?): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType == TrackType.AUDIO) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.setAnimation(project, selected.clip.id, animation)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyClipMask(mask: ClipMaskStack?): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO && selected.trackType != TrackType.OVERLAY) {
            return EditorEditOutcome.NO_CHANGE
        }
        return store.transition(undoable = true) { project ->
            val updated = ClipTransformEngine.setMask(project, selected.clip.id, mask)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyClipMaskAndAutoCutout(
        mask: ClipMaskStack?,
        autoCutout: AutoCutoutConfig?,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.VIDEO && selected.trackType != TrackType.OVERLAY) {
            return EditorEditOutcome.NO_CHANGE
        }
        return store.transition(undoable = true) { project ->
            var updated = ClipTransformEngine.setMask(project, selected.clip.id, mask)
            if (selected.trackType == TrackType.VIDEO) {
                val cleanCutout = autoCutout?.sanitized()?.takeUnless { it.isIdentity }
                val baseFx = selected.clip.visualEffects ?: ClipVisualEffects()
                val nextFx = baseFx.copy(autoCutout = cleanCutout).sanitized()
                updated = ClipTransformEngine.setVisualEffects(updated, selected.clip.id, nextFx)
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun applyCanvas(
        aspect: CanvasAspect,
        background: CanvasBackground,
        customColorArgb: Long? = null,
    ): EditorEditOutcome =
        store.transition(undoable = true) { project ->
            val nextColor = customColorArgb ?: project.canvasBackgroundColorArgb
            if (project.canvasAspect == aspect &&
                project.canvasBackground == background &&
                project.canvasBackgroundColorArgb == nextColor
            ) {
                null
            } else {
                project.copy(
                    canvasAspect = aspect,
                    canvasBackground = background,
                    canvasBackgroundColorArgb = nextColor,
                )
            }
        }

    suspend fun applyChromaKey(
        config: ChromaKeyConfig,
        keepActiveDialog: Boolean = false,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.OVERLAY) return EditorEditOutcome.NO_CHANGE
        return store.transition(keepActiveDialog = keepActiveDialog, undoable = true) { project ->
            val updated = OverlayTrackEngine.setChromaKey(project, selected.clip.id, config)
            updated.takeIf { it != project }
        }
    }

    suspend fun applyOverlayPosition(
        centerX: Float,
        centerY: Float,
        widthFraction: Float,
        style: OverlayVisualStyle?,
        rotationDegrees: Int? = null,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.OVERLAY) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            var updated = OverlayTrackEngine.updateTransform(
                project, selected.clip.id, centerX, centerY, widthFraction, rotationDegrees,
            )
            if (style != null) {
                updated = OverlayTrackEngine.updateStyle(updated, selected.clip.id, style)
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun applyOverlayTiming(startTimeMs: Long, durationMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.OVERLAY) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = OverlayTrackEngine.updateTiming(project, selected.clip.id, startTimeMs, durationMs)
            updated.takeIf { it != project }
        }
    }


    suspend fun applyMorphShape(
        config: MorphShapeConfig,
        playheadMs: Long,
        editingClipId: String? = null,
    ): EditorEditOutcome {
        val dialog = store.loadedOrNull?.activeDialog as? EditorDialog.MorphShapeEdit
        val editingId = editingClipId ?: dialog?.clipId
        if (editingId != null) {
            return store.transition(preferredSelectedClipId = editingId, undoable = true) { project ->
                val updated = OverlayTrackEngine.updateMorphShape(project, editingId, config)
                updated.takeIf { it != project }
            }
        }
        val newClipId = idProvider()
        val newTrackId = idProvider()
        return store.transition(preferredSelectedClipId = newClipId, undoable = true) { project ->
            val updated = OverlayTrackEngine.addMorphShapeClip(
                project = project,
                clipId = newClipId,
                config = config,
                newTrackId = newTrackId,
                startTimeMs = playheadMs.coerceAtLeast(0L),
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun applyBrushStroke(
        config: BrushStrokeConfig,
        playheadMs: Long,
        editingClipId: String? = null,
    ): EditorEditOutcome {
        val dialog = store.loadedOrNull?.activeDialog as? EditorDialog.BrushStrokeEdit
        val editingId = editingClipId ?: dialog?.clipId
        if (editingId != null) {
            return store.transition(preferredSelectedClipId = editingId, undoable = true) { project ->
                val updated = OverlayTrackEngine.updateBrushStroke(project, editingId, config)
                updated.takeIf { it != project }
            }
        }
        val newClipId = idProvider()
        val newTrackId = idProvider()
        return store.transition(preferredSelectedClipId = newClipId, undoable = true) { project ->
            val updated = OverlayTrackEngine.addBrushStrokeClip(
                project = project,
                clipId = newClipId,
                config = config,
                newTrackId = newTrackId,
                startTimeMs = playheadMs.coerceAtLeast(0L),
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun applyText(
        text: String,
        style: TextOverlayStyle,
        playheadMs: Long,
        editingClipId: String? = null,
    ): EditorEditOutcome {
        val dialog = store.loadedOrNull?.activeDialog as? EditorDialog.TextEdit
        val editingId = editingClipId ?: dialog?.clipId
        if (editingId != null) {
            return store.transition(preferredSelectedClipId = editingId, undoable = true) { project ->
                val updated = TextTrackEngine.updateClip(project, editingId, text, style)
                updated.takeIf { it != project }
            }
        }
        val newClipId = idProvider()
        val newTrackId = idProvider()
        return store.transition(preferredSelectedClipId = newClipId, undoable = true) { project ->
            val updated = TextTrackEngine.addClip(
                project = project,
                clipId = newClipId,
                text = text,
                style = style,
                newTrackId = newTrackId,
                startTimeMs = playheadMs.coerceAtLeast(0L),
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun applyTextPosition(
        centerX: Float,
        centerY: Float,
        widthFraction: Float,
        rotationDegrees: Int? = null,
    ): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.TEXT) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = TextTrackEngine.updateTransform(
                project, selected.clip.id, centerX, centerY, widthFraction, rotationDegrees,
            )
            updated.takeIf { it != project }
        }
    }

    suspend fun resetSelectedTransform(): EditorEditOutcome {
        val loaded = store.loadedOrNull ?: return EditorEditOutcome.NO_CHANGE
        val selected = loaded.selectedLocation()
        if (selected != null) {
            return when (selected.trackType) {
                TrackType.OVERLAY -> store.transition(undoable = true) { project ->
                    val updated = OverlayTrackEngine.updateTransform(
                        project, selected.clip.id, 0.5f, 0.5f, 0.35f, 0,
                    )
                    updated.takeIf { it != project }
                }
                TrackType.TEXT -> store.transition(undoable = true) { project ->
                    val updated = TextTrackEngine.updateTransform(
                        project, selected.clip.id, 0.5f, 0.82f, 0.8f, 0,
                    )
                    updated.takeIf { it != project }
                }
                else -> EditorEditOutcome.NO_CHANGE
            }
        }
        val newsId = loaded.selectedNewsOverlayId ?: return EditorEditOutcome.NO_CHANGE
        val newsItem = loaded.project.newsOverlays.firstOrNull { it.id == newsId }
            ?: return EditorEditOutcome.NO_CHANGE
        return updateNewsOverlay(
            newsItem.copy(
                motion = newsItem.motion.copy(
                    anchorX = 0.5f,
                    anchorY = 0.5f,
                    scale = 1.0f,
                    rotationDegrees = 0f,
                ),
            ),
        )
    }

    suspend fun applyTextTiming(startTimeMs: Long, durationMs: Long): EditorEditOutcome {
        val selected = store.loadedOrNull?.selectedLocation() ?: return EditorEditOutcome.NO_CHANGE
        if (selected.trackType != TrackType.TEXT) return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = TextTrackEngine.updateTiming(project, selected.clip.id, startTimeMs, durationMs)
            updated.takeIf { it != project }
        }
    }

    suspend fun resizeTimedClip(clipId: String, startTimeMs: Long, durationMs: Long): EditorEditOutcome {
        val location = store.loadedOrNull?.project?.findClipLocation(clipId)
            ?: return EditorEditOutcome.NO_CHANGE
        return store.transition(undoable = true) { project ->
            val updated = when (location.trackType) {
                TrackType.OVERLAY -> OverlayTrackEngine.updateTiming(project, clipId, startTimeMs, durationMs)
                TrackType.TEXT -> TextTrackEngine.updateTiming(project, clipId, startTimeMs, durationMs)
                TrackType.AUDIO -> AudioTrackEngine.updateTiming(project, clipId, startTimeMs, durationMs)
                TrackType.VIDEO -> project
            }
            updated.takeIf { it != project }
        }
    }

    suspend fun clearCustomFontPath(fontPath: String): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = false) { project ->
            val updated = TextTrackEngine.clearCustomFontPath(project, fontPath)
            updated.takeIf { it != project }
        }

    suspend fun addNewsOverlays(items: List<NewsOverlayItem>): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = NewsOverlayEngine.addAll(project, items)
            updated.takeIf { it != project }
        }

    suspend fun addNewsOverlay(item: NewsOverlayItem): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = NewsOverlayEngine.add(project, item)
            updated.takeIf { it != project }
        }

    suspend fun updateNewsOverlay(item: NewsOverlayItem): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = NewsOverlayEngine.update(project, item)
            updated.takeIf { it != project }
        }

    suspend fun removeNewsOverlay(overlayId: String): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = NewsOverlayEngine.remove(project, overlayId)
            updated.takeIf { it != project }
        }

    suspend fun applyNewsBrandPresetToAll(preset: NewsBrandPreset): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = NewsOverlayEngine.applyBrandPresetToAll(project, preset)
            updated.takeIf { it != project }
        }

    suspend fun tapBeatMarker(timeMs: Long, effect: BeatEffectKind): EditorEditOutcome {
        val marker = BeatMarker(id = idProvider(), timeMs = timeMs, effect = effect)
        return store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = BeatSyncEngine.addMarker(project, marker)
            updated.takeIf { it != project }
        }
    }

    suspend fun removeBeatMarker(markerId: String): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = BeatSyncEngine.removeMarker(project, markerId)
            updated.takeIf { it != project }
        }

    /** Paused-friendly single beat effect update (tap any beat marker to change its effect). */
    suspend fun updateBeatMarkerEffect(markerId: String, effect: BeatEffectKind): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val idx = project.beatMarkers.indexOfFirst { it.id == markerId }
            if (idx < 0 || project.beatMarkers[idx].effect == effect) return@transition null
            val updated = project.beatMarkers.toMutableList()
            updated[idx] = updated[idx].copy(effect = effect)
            BeatSyncEngine.replaceMarkers(project, updated)
        }

    /** One-tap bulk beat effect assignment (e.g., set all beats to None, Zoom, Flash, or Shake). */
    suspend fun applyBeatEffectToAll(effect: BeatEffectKind): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            if (project.beatMarkers.isEmpty()) return@transition null
            if (project.beatMarkers.all { it.effect == effect }) return@transition null
            val updated = project.beatMarkers.map { it.copy(effect = effect) }
            BeatSyncEngine.replaceMarkers(project, updated)
        }

    suspend fun clearBeatMarkers(): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = BeatSyncEngine.clearMarkers(project)
            updated.takeIf { it != project }
        }

    suspend fun autoCutOnBeats(): EditorEditOutcome =
        store.transition(undoable = true) { project ->
            val updated = BeatSyncEngine.autoSplitOnBeats(project, idProvider)
            updated.takeIf { it != project }
        }

    suspend fun snapCutsToBeats(): EditorEditOutcome =
        store.transition(undoable = true) { project ->
            val updated = BeatSyncEngine.snapCutsToBeats(project)
            updated.takeIf { it != project }
        }

    suspend fun toggleSoundReactive(enabled: Boolean): EditorEditOutcome =
        store.transition(keepActiveDialog = true, undoable = true) { project ->
            val updated = BeatSyncEngine.setSoundReactiveEnabled(project, enabled)
            updated.takeIf { it != project }
        }

    private fun toggleVideoMute(project: Project, clipId: String): Project {
        val trackIdx = project.tracks.indexOfFirst { it.type == TrackType.VIDEO }
        if (trackIdx < 0) return project
        val clips = project.tracks[trackIdx].clips
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0 || clips[idx].isStillImage) return project
        val clip = clips[idx]
        val next = if (!clip.muted) {
            clip.copy(muted = true, volumeBeforeMute = TimelineSanitizer.sanitizeVolume(clip.volume), volume = 0f)
        } else {
            val restored = TimelineSanitizer.sanitizeVolume(clip.volumeBeforeMute).let { if (it <= 0f) 1f else it }
            clip.copy(muted = false, volume = restored)
        }
        val updatedTracks = project.tracks.toMutableList().apply {
            set(trackIdx, project.tracks[trackIdx].copy(clips = clips.toMutableList().apply { set(idx, next) }))
        }
        return project.copy(tracks = updatedTracks)
    }

    private fun updateSingleVideoAudioMix(
        project: Project,
        clipId: String,
        volume: Float,
        audioBoost: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
        audioEnhance: AudioEnhanceConfig?,
    ): Project {
        val trackIdx = project.tracks.indexOfFirst { it.type == TrackType.VIDEO }
        if (trackIdx < 0) return project
        val clips = project.tracks[trackIdx].clips
        val idx = clips.indexOfFirst { it.id == clipId }
        if (idx < 0 || clips[idx].isStillImage) return project
        val clip = clips[idx]
        val safeVol = TimelineSanitizer.sanitizeVolume(volume)
        val safeBoost = if (safeVol < 1f) 1f else TimelineSanitizer.sanitizeAudioBoost(audioBoost)
        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
        val cleanIn = TimelineSanitizer.sanitizeAudioFadeMs(fadeInMs, durMs)
        val cleanOut = TimelineSanitizer.sanitizeAudioFadeMs(fadeOutMs, durMs)
        val sanitizedEnhance = audioEnhance?.copy(autoDuckMusicEnabled = false)?.takeUnless { it.isIdentity }
        val nextMuted = if (safeVol > 0f) false else clip.muted
        val next = clip.copy(
            volume = safeVol,
            muted = nextMuted,
            volumeBeforeMute = if (safeVol > 0f) safeVol else clip.volumeBeforeMute,
            audioBoost = safeBoost,
            audioFadeInMs = cleanIn,
            audioFadeOutMs = cleanOut,
            audioEnhance = sanitizedEnhance,
        )
        if (next == clip) return project
        val updatedTracks = project.tracks.toMutableList().apply {
            set(trackIdx, project.tracks[trackIdx].copy(clips = clips.toMutableList().apply { set(idx, next) }))
        }
        return project.copy(tracks = updatedTracks)
    }

    private fun trimAudioClipToPlayhead(
        project: Project,
        clipId: String,
        timelinePositionMs: Long,
        trimLeft: Boolean,
    ): Project {
        val trackIdx = project.tracks.indexOfFirst { t ->
            t.type == TrackType.AUDIO && t.clips.any { it.id == clipId }
        }
        if (trackIdx < 0) return project
        val track = project.tracks[trackIdx]
        val clipIdx = track.clips.indexOfFirst { it.id == clipId }
        if (clipIdx < 0) return project
        val clip = track.clips[clipIdx]
        val clipStart = clip.startTimeMs.coerceAtLeast(0L)
        val clipDur = TimelineSanitizer.effectiveDurationMs(clip)
        val clipEnd = clipStart + clipDur
        if (timelinePositionMs <= clipStart + MIN_TRIM_SLICE_MS || timelinePositionMs >= clipEnd - MIN_TRIM_SLICE_MS) {
            return project
        }
        val curTrimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val curTrimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val curSourceSpan = curTrimEnd - curTrimStart
        if (curSourceSpan <= MIN_TRIM_SLICE_MS) return project

        val speed = TimelineSanitizer.effectiveSpeed(clip)
        val deltaTimelineMs = timelinePositionMs - clipStart
        val deltaSourceMs = if (clip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = deltaTimelineMs,
                sourceSpanMs = curSourceSpan,
                baseSpeed = speed,
                preset = clip.speedRamp,
            )
        } else {
            (deltaTimelineMs.toDouble() * speed.toDouble()).toLong()
        }.coerceAtLeast(1L)

        val nextTrimStart = if (trimLeft) {
            (curTrimStart + deltaSourceMs).coerceIn(curTrimStart, curTrimEnd - MIN_TRIM_SLICE_MS)
        } else {
            curTrimStart
        }
        val nextTrimEnd = if (trimLeft) {
            curTrimEnd
        } else {
            (curTrimStart + deltaSourceMs).coerceIn(curTrimStart + MIN_TRIM_SLICE_MS, curTrimEnd)
        }
        val nextSourceSpan = (nextTrimEnd - nextTrimStart).coerceAtLeast(MIN_TRIM_SLICE_MS)
        val nextDuration = if (clip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.scaledDurationMs(nextSourceSpan, speed, clip.speedRamp)
        } else {
            TimelineSanitizer.scaledDurationMs(nextSourceSpan, speed)
        }.coerceAtLeast(MIN_TRIM_SLICE_MS)

        val clampedFadeIn = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, nextDuration)
        val clampedFadeOut = TimelineSanitizer.sanitizeAudioFadeMs(
            clip.audioFadeOutMs,
            (nextDuration - clampedFadeIn).coerceAtLeast(0L),
        )
        val updatedClip = clip.copy(
            startTimeMs = if (trimLeft) timelinePositionMs else clipStart,
            trimStartMs = nextTrimStart,
            trimEndMs = nextTrimEnd,
            durationMs = nextDuration,
            audioFadeInMs = clampedFadeIn,
            audioFadeOutMs = clampedFadeOut,
        )
        val nextClips = track.clips.toMutableList().apply {
            set(clipIdx, updatedClip)
            if (trimLeft) sortBy { it.startTimeMs }
        }
        val nextTracks = project.tracks.toMutableList().apply { set(trackIdx, track.copy(clips = nextClips)) }
        return project.copy(
            tracks = nextTracks,
            durationMs = TimelineSanitizer.latestClipEndMs(nextTracks),
        )
    }

    private fun trimTimedOverlayOrText(
        project: Project,
        clipId: String,
        timelinePositionMs: Long,
        trimLeft: Boolean,
        isOverlay: Boolean,
    ): Project {
        val loc = project.findClipLocation(clipId) ?: return project
        val clip = loc.clip
        val clipStart = clip.startTimeMs.coerceAtLeast(0L)
        val clipDur = TimelineSanitizer.effectiveDurationMs(clip)
        val clipEnd = clipStart + clipDur
        if (timelinePositionMs <= clipStart + MIN_TRIM_SLICE_MS || timelinePositionMs >= clipEnd - MIN_TRIM_SLICE_MS) {
            return project
        }
        if (isOverlay && clip.isVideo) {
            val curTrimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
            val curTrimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
            if (curTrimEnd - curTrimStart <= MIN_TRIM_SLICE_MS) return project
            val speed = TimelineSanitizer.effectiveSpeed(clip)
            val deltaTimelineMs = timelinePositionMs - clipStart
            val deltaSourceMs = (deltaTimelineMs.toDouble() * speed.toDouble()).toLong().coerceAtLeast(1L)
            val nextTrimStart = if (trimLeft) {
                (curTrimStart + deltaSourceMs).coerceIn(curTrimStart, curTrimEnd - MIN_TRIM_SLICE_MS)
            } else {
                curTrimStart
            }
            val nextTrimEnd = if (trimLeft) {
                curTrimEnd
            } else {
                (curTrimStart + deltaSourceMs).coerceIn(curTrimStart + MIN_TRIM_SLICE_MS, curTrimEnd)
            }
            val nextDuration = TimelineSanitizer.scaledDurationMs(nextTrimEnd - nextTrimStart, speed)
                .coerceAtLeast(MIN_TRIM_SLICE_MS)
            val nextStart = if (trimLeft) timelinePositionMs else clipStart
            val trackIdx = project.tracks.indexOfFirst { it.type == TrackType.OVERLAY && it.clips.any { c -> c.id == clipId } }
            if (trackIdx < 0) return project
            val track = project.tracks[trackIdx]
            val clipIdx = track.clips.indexOfFirst { it.id == clipId }
            if (clipIdx < 0) return project
            val updatedClip = clip.copy(
                startTimeMs = nextStart,
                durationMs = nextDuration,
                trimStartMs = nextTrimStart,
                trimEndMs = nextTrimEnd,
            )
            val nextClips = track.clips.toMutableList().apply {
                set(clipIdx, updatedClip)
                if (trimLeft) sortBy { it.startTimeMs }
            }
            val nextTracks = project.tracks.toMutableList().apply { set(trackIdx, track.copy(clips = nextClips)) }
            return project.copy(
                tracks = nextTracks,
                durationMs = TimelineSanitizer.latestClipEndMs(nextTracks),
            )
        }
        val nextStart = if (trimLeft) timelinePositionMs else clipStart
        val nextDuration = if (trimLeft) clipEnd - timelinePositionMs else timelinePositionMs - clipStart
        return if (isOverlay) {
            OverlayTrackEngine.updateTiming(project, clipId, nextStart, nextDuration)
        } else {
            TextTrackEngine.updateTiming(project, clipId, nextStart, nextDuration)
        }
    }

    private companion object {
        const val MIN_TRIM_SLICE_MS = 100L
    }
}
