package com.projectmediapro.core.model

object TextTrackEngine {
    fun addClip(
        project: Project, clipId: String, text: String, style: TextOverlayStyle = TextOverlayStyle(),
        newTrackId: String, startTimeMs: Long = 0L, durationMs: Long = TimelineSanitizer.DEFAULT_TEXT_DURATION_MS,
        centerX: Float = Clip.DEFAULT_TEXT_CENTER_X, centerY: Float = Clip.DEFAULT_TEXT_CENTER_Y, widthFraction: Float = Clip.DEFAULT_TEXT_WIDTH_FRACTION,
    ): Project {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) return project
        val totalVideoMs = videoDurationMs(project)
        val (clampedStartMs, clampedDurationMs) = if (totalVideoMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
            TimelineSanitizer.clampTimedRange(totalVideoMs, startTimeMs, durationMs)
        } else {
            startTimeMs.coerceAtLeast(0L) to durationMs.coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
        }
        val (clampedX, clampedY, clampedWidth) = TimelineSanitizer.sanitizeOverlayTransform(centerX, centerY, widthFraction, Clip.DEFAULT_TEXT_CENTER_X, Clip.DEFAULT_TEXT_CENTER_Y, Clip.DEFAULT_TEXT_WIDTH_FRACTION)
        val textClip = Clip(id = clipId, mediaUri = "", startTimeMs = clampedStartMs, durationMs = clampedDurationMs, overlayCenterX = clampedX, overlayCenterY = clampedY, overlayWidthFraction = clampedWidth, textContent = cleanedText, textStyle = style.sanitized())
        return TrackMutations.appendClip(project, textClip, newTrackId, TrackType.TEXT)
    }

    fun updateClip(project: Project, clipId: String, text: String, style: TextOverlayStyle): Project {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) return project
        val sanitizedStyle = style.sanitized()
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.TEXT) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.textContent == cleanedText && clip.textStyle == sanitizedStyle) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(textContent = cleanedText, textStyle = sanitizedStyle)) }
        }
    }

    fun updateTransform(
        project: Project,
        clipId: String,
        centerX: Float,
        centerY: Float,
        widthFraction: Float,
        rotationDegrees: Int? = null,
    ): Project {
        val (clampedX, clampedY, clampedWidth) = TimelineSanitizer.sanitizeOverlayTransform(centerX, centerY, widthFraction, Clip.DEFAULT_TEXT_CENTER_X, Clip.DEFAULT_TEXT_CENTER_Y, Clip.DEFAULT_TEXT_WIDTH_FRACTION)
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.TEXT) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val nextRotation = rotationDegrees?.let { ((it % 360) + 360) % 360 } ?: clip.rotationDegrees
            if (clip.overlayCenterX == clampedX && clip.overlayCenterY == clampedY && clip.overlayWidthFraction == clampedWidth && clip.rotationDegrees == nextRotation) return@modifyClipTrack null
            val baseX = if (clip.overlayCenterX.isFinite()) clip.overlayCenterX else Clip.DEFAULT_TEXT_CENTER_X
            val baseY = if (clip.overlayCenterY.isFinite()) clip.overlayCenterY else Clip.DEFAULT_TEXT_CENTER_Y
            val dx = clampedX - baseX
            val dy = clampedY - baseY
            val shiftedKeyframes = if (clip.keyframes.isNotEmpty() && (dx != 0f || dy != 0f)) {
                clip.keyframes.map { kf ->
                    val kx = if (kf.centerX.isFinite()) kf.centerX else baseX
                    val ky = if (kf.centerY.isFinite()) kf.centerY else baseY
                    kf.copy(centerX = (kx + dx).coerceIn(0f, 1f), centerY = (ky + dy).coerceIn(0f, 1f))
                }
            } else clip.keyframes
            clips.toMutableList().apply {
                set(
                    clipIndex,
                    clip.copy(
                        overlayCenterX = clampedX,
                        overlayCenterY = clampedY,
                        overlayWidthFraction = clampedWidth,
                        rotationDegrees = nextRotation,
                        keyframes = shiftedKeyframes,
                    ),
                )
            }
        }
    }

    fun updateTiming(project: Project, clipId: String, startTimeMs: Long, durationMs: Long): Project {
        val totalVideoMs = videoDurationMs(project)
        if (totalVideoMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return project
        val (clampedStartMs, clampedDurationMs) = TimelineSanitizer.clampTimedRange(totalVideoMs, startTimeMs, durationMs)
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.TEXT) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.startTimeMs == clampedStartMs && clip.durationMs == clampedDurationMs) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(startTimeMs = clampedStartMs, durationMs = clampedDurationMs)) }
        }
    }

    /** Clears [fontPath] from every text overlay clip referencing a deleted custom font file. */
    fun clearCustomFontPath(project: Project, fontPath: String): Project {
        if (fontPath.isBlank()) return project
        var changed = false
        val updatedTracks = project.tracks.map { track ->
            if (track.type != TrackType.TEXT) return@map track
            var trackChanged = false
            val updatedClips = track.clips.map { clip ->
                val style = clip.textStyle
                if (style != null && style.customFontPath == fontPath) {
                    trackChanged = true
                    changed = true
                    clip.copy(textStyle = style.copy(customFontPath = null))
                } else {
                    clip
                }
            }
            if (trackChanged) track.copy(clips = updatedClips) else track
        }
        return if (changed) project.copy(tracks = updatedTracks) else project
    }

    fun duplicateClip(project: Project, clipId: String, newClipId: String): Project {
        if (newClipId.isBlank() || newClipId == clipId) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.TEXT) { clips, clipIndex ->
            val duplicate = clips[clipIndex].copy(id = newClipId)
            buildList(clips.size + 1) {
                clips.forEachIndexed { index, existing -> add(existing); if (index == clipIndex) add(duplicate) }
            }
        }
    }

    fun removeClip(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.TEXT) { clips, clipIndex ->
            clips.toMutableList().apply { removeAt(clipIndex) }
        }

    private fun videoDurationMs(project: Project): Long {
        var total = 0L
        for (clip in project.videoClips()) total = TimelineSanitizer.saturatingAdd(total, TimelineSanitizer.effectiveDurationMs(clip))
        return total
    }
}
