package com.projectmediapro.core.model

internal object TrackMutations {
    fun normalizeForTrack(trackType: TrackType, clips: List<Clip>): List<Clip> = when (trackType) {
        TrackType.VIDEO -> TimelineSanitizer.repositionSequential(clips)
        else -> clips.sortedBy { it.startTimeMs }
    }

    fun updateTrack(project: Project, trackIndex: Int, clips: List<Clip>): Project {
        val track = project.tracks[trackIndex]
        val updatedTracks = project.tracks.toMutableList().apply {
            set(trackIndex, track.copy(clips = normalizeForTrack(track.type, clips)))
        }
        return project.copy(tracks = updatedTracks, durationMs = TimelineSanitizer.latestClipEndMs(updatedTracks))
    }

    inline fun modifyClipTrack(
        project: Project,
        clipId: String,
        requiredTrackType: TrackType? = null,
        trackFilter: (TrackType) -> Boolean = { true },
        transform: (clips: List<Clip>, clipIndex: Int) -> List<Clip>?,
    ): Project {
        for (trackIndex in project.tracks.indices) {
            val track = project.tracks[trackIndex]
            if (requiredTrackType != null && track.type != requiredTrackType) continue
            if (!trackFilter(track.type)) continue
            val clips = track.clips
            val clipIndex = clips.indexOfFirst { it.id == clipId }
            if (clipIndex >= 0) {
                val updatedClips = transform(clips, clipIndex) ?: return project
                return updateTrack(project, trackIndex, updatedClips)
            }
        }
        return project
    }

    fun appendClip(
        project: Project,
        clip: Clip,
        newTrackId: String,
        trackType: TrackType,
        audioLane: AudioLane = AudioLane.MUSIC,
    ): Project {
        val laneTracks = project.tracks.filter { it.type == trackType }
        val targetTrack = when (trackType) {
            TrackType.AUDIO -> laneTracks.firstOrNull { it.audioLane == audioLane }
            else -> laneTracks.firstOrNull()
        }
        val existingIndex = if (targetTrack != null) project.tracks.indexOf(targetTrack) else -1
        if (existingIndex >= 0) {
            val track = project.tracks[existingIndex]
            return updateTrack(project, existingIndex, track.clips + clip)
        }
        val newTrack = Track(id = newTrackId, type = trackType, clips = normalizeForTrack(trackType, listOf(clip)), audioLane = audioLane)
        val updatedTracks = project.tracks + newTrack
        return project.copy(tracks = updatedTracks, durationMs = TimelineSanitizer.latestClipEndMs(updatedTracks))
    }
}
