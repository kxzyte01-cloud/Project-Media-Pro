package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips


/** Resolved position of a clip inside its owning track, with track-aware capabilities. */
internal data class ClipLocation(
    val trackType: TrackType,
    val clip: Clip,
    val indexInTrack: Int,
    val trackClips: List<Clip>,
) {
    val isVideo: Boolean get() = trackType == TrackType.VIDEO
    val isAudio: Boolean get() = trackType == TrackType.AUDIO
    val isOverlay: Boolean get() = trackType == TrackType.OVERLAY
    val isText: Boolean get() = trackType == TrackType.TEXT
    val isFreeTimed: Boolean get() = isOverlay || isText
    val clipNumber: Int get() = indexInTrack + 1
    val canMoveEarlier: Boolean get() = if (isAudio) clip.startTimeMs > 0L else !isFreeTimed && indexInTrack > 0
    val canMoveLater: Boolean get() = if (isAudio) true else !isFreeTimed && indexInTrack in 0 until trackClips.lastIndex
}


internal fun Project.findClipLocation(clipId: String?): ClipLocation? {
    if (clipId == null) return null
    val tracksToCheck = listOf(
        TrackType.VIDEO to videoClips(),
        TrackType.AUDIO to audioClips(),
        TrackType.OVERLAY to overlayClips(),
        TrackType.TEXT to textClips(),
    )
    for ((trackType, clips) in tracksToCheck) {
        val index = clips.indexOfFirst { it.id == clipId }
        if (index >= 0) {
            return ClipLocation(trackType, clips[index], index, clips)
        }
    }
    return null
}


/**
 * Keeps the user's selection stable across edits: retain the same id when it survives,
 * otherwise fall back to the same track index (e.g. after a split), otherwise the first
 * clip of the first non-empty track.
 */
internal fun resolveClipSelection(
    previousProject: Project,
    previousSelectedId: String?,
    updatedProject: Project,
): String? {
    val newVideos = updatedProject.videoClips()
    val newAudios = updatedProject.audioClips()
    val newOverlays = updatedProject.overlayClips()
    val newTexts = updatedProject.textClips()
    if (newVideos.isEmpty() && newAudios.isEmpty() && newOverlays.isEmpty() && newTexts.isEmpty()) {
        return null
    }
    if (previousSelectedId != null) {
        if (updatedProject.findClipLocation(previousSelectedId) != null) {
            return previousSelectedId
        }
        val oldLocation = previousProject.findClipLocation(previousSelectedId)
        if (oldLocation != null) {
            val sameTrackNewClips = when (oldLocation.trackType) {
                TrackType.VIDEO -> newVideos
                TrackType.AUDIO -> newAudios
                TrackType.OVERLAY -> newOverlays
                TrackType.TEXT -> newTexts
            }
            if (sameTrackNewClips.isNotEmpty()) {
                return sameTrackNewClips[oldLocation.indexInTrack.coerceAtMost(sameTrackNewClips.lastIndex)].id
            }
        }
    }
    return newVideos.firstOrNull()?.id
        ?: newAudios.firstOrNull()?.id
        ?: newOverlays.firstOrNull()?.id
        ?: newTexts.firstOrNull()?.id
}
