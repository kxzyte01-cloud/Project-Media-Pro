package com.projectmediapro.core.model

object AudioTrackEngine {
    fun addPositionedClip(project: Project, clip: Clip, newTrackId: String, lane: AudioLane = AudioLane.MUSIC): Project =
        TrackMutations.appendClip(project, clip, newTrackId, TrackType.AUDIO, lane)

    fun addMusicClip(project: Project, clipId: String, mediaUri: String, sourceDurationMs: Long, newTrackId: String, startTimeMs: Long = 0L, displayName: String = ""): Project =
        addPositionedClip(
            project = project,
            clip = Clip(id = clipId, mediaUri = mediaUri, startTimeMs = startTimeMs.coerceAtLeast(0L), durationMs = sourceDurationMs.coerceAtLeast(0L), trimStartMs = 0L, trimEndMs = sourceDurationMs.coerceAtLeast(0L), sourceDurationMs = sourceDurationMs.coerceAtLeast(0L), displayName = displayName),
            newTrackId = newTrackId,
            lane = AudioLane.MUSIC,
        )

    fun moveClip(project: Project, clipId: String, newStartTimeMs: Long): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val safeStart = newStartTimeMs.coerceAtLeast(0L)
            if (clip.startTimeMs == safeStart) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(startTimeMs = safeStart)) }
        }

    fun updateTiming(project: Project, clipId: String, startTimeMs: Long, durationMs: Long): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val safeStart = startTimeMs.coerceAtLeast(0L)
            val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
            val maxSource = TimelineSanitizer.effectiveSourceDurationMs(clip)
            val speed = TimelineSanitizer.effectiveSpeed(clip)
            val clampedDur = durationMs.coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            val desiredSpan = (clampedDur.toDouble() * speed.toDouble()).toLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            val rawTrimEnd = TimelineSanitizer.saturatingAdd(trimStart, desiredSpan)
            val nextTrimEnd = if (maxSource > trimStart) rawTrimEnd.coerceAtMost(maxSource) else rawTrimEnd
            val actualDuration = TimelineSanitizer.scaledDurationMs(nextTrimEnd - trimStart, speed)
            val safeFadeIn = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, actualDuration)
            val safeFadeOut = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, actualDuration)
            if (clip.startTimeMs == safeStart && clip.durationMs == actualDuration && clip.trimEndMs == nextTrimEnd && clip.audioFadeInMs == safeFadeIn && clip.audioFadeOutMs == safeFadeOut) {
                return@modifyClipTrack null
            }
            clips.toMutableList().apply {
                set(clipIndex, clip.copy(startTimeMs = safeStart, durationMs = actualDuration, trimEndMs = nextTrimEnd, audioFadeInMs = safeFadeIn, audioFadeOutMs = safeFadeOut))
            }
        }

    fun nudgeClip(project: Project, clipId: String, deltaMs: Long): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val nextStart = if (deltaMs > 0L) {
                TimelineSanitizer.saturatingAdd(clip.startTimeMs.coerceAtLeast(0L), deltaMs)
            } else {
                (clip.startTimeMs.coerceAtLeast(0L) + deltaMs).coerceAtLeast(0L)
            }
            if (nextStart == clip.startTimeMs) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(startTimeMs = nextStart)) }
        }

    fun canSplitAt(project: Project, clipId: String, splitPositionMs: Long): Boolean {
        val clip = project.audioClips().firstOrNull { it.id == clipId } ?: return false
        if (clip.isStillImage) return false
        val durationMs = TimelineSanitizer.effectiveDurationMs(clip)
        val offsetMs = splitPositionMs - clip.startTimeMs
        return offsetMs >= TimelineSanitizer.AUDIO_SPLIT_MIN_HALF_MS && (durationMs - offsetMs) >= TimelineSanitizer.AUDIO_SPLIT_MIN_HALF_MS
    }

    fun splitAt(project: Project, clipId: String, splitPositionMs: Long, newClipId: String): Project {
        if (newClipId.isBlank() || newClipId == clipId) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        if (!canSplitAt(project, clipId, splitPositionMs)) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, index ->
            val clip = clips[index]
            val offsetTimelineMs = splitPositionMs - clip.startTimeMs
            val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip)
            val sourceOffsetMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(offsetTimelineMs, sourceSpanMs, clip.playbackSpeed, clip.speedRamp)
            val currentStart = TimelineSanitizer.effectiveTrimStartMs(clip)
            val currentEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
            val splitSourceMs = currentStart + sourceOffsetMs
            val leftSpanMs = sourceOffsetMs
            val rightSpanMs = (currentEnd - splitSourceMs).coerceAtLeast(0L)
            if (leftSpanMs < TimelineSanitizer.AUDIO_SPLIT_MIN_HALF_MS || rightSpanMs < TimelineSanitizer.AUDIO_SPLIT_MIN_HALF_MS) return@modifyClipTrack null
            val leftDurationMs = SpeedRampEvaluator.scaledDurationMs(leftSpanMs, clip.playbackSpeed, clip.speedRamp)
            val rightDurationMs = SpeedRampEvaluator.scaledDurationMs(rightSpanMs, clip.playbackSpeed, clip.speedRamp)
            val left = clip.copy(
                durationMs = leftDurationMs,
                trimStartMs = currentStart,
                trimEndMs = splitSourceMs,
                audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, leftDurationMs),
                audioFadeOutMs = 0L,
            )
            val right = clip.copy(
                id = newClipId,
                startTimeMs = splitPositionMs,
                durationMs = rightDurationMs,
                trimStartMs = splitSourceMs,
                trimEndMs = currentEnd,
                audioFadeInMs = 0L,
                audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, rightDurationMs),
            )
            buildList(clips.size + 1) {
                clips.forEachIndexed { i, existing -> if (i == index) { add(left); add(right) } else add(existing) }
            }
        }
    }

    fun removeClip(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, clipIndex ->
            clips.toMutableList().apply { removeAt(clipIndex) }
        }

    fun setVolume(project: Project, clipId: String, volume: Float): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val clamped = TimelineSanitizer.sanitizeVolume(volume)
            val nextMuted = if (clamped > 0f) false else clip.muted
            if (clip.isStillImage || (clip.volume == clamped && clip.muted == nextMuted)) return@modifyClipTrack null
            clips.toMutableList().apply {
                set(clipIndex, clip.copy(volume = clamped, muted = nextMuted, volumeBeforeMute = if (clamped > 0f) clamped else clip.volumeBeforeMute))
            }
        }

    fun toggleMute(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.AUDIO) { clips, index ->
            val clip = clips[index]
            val next = if (!clip.muted) {
                clip.copy(muted = true, volumeBeforeMute = TimelineSanitizer.sanitizeVolume(clip.volume), volume = 0f)
            } else {
                clip.copy(muted = false, volume = restoreVolume(clip.volumeBeforeMute))
            }
            if (next == clip) null else clips.toMutableList().apply { set(index, next) }
        }

    fun setAudioMix(project: Project, clipId: String, volume: Float, audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST, fadeInMs: Long = 0L, fadeOutMs: Long = 0L, audioEnhance: AudioEnhanceConfig? = null): Project {
        val clampedVolume = TimelineSanitizer.sanitizeVolume(volume)
        val clampedBoost = if (clampedVolume < 1.0f) Clip.DEFAULT_AUDIO_BOOST else TimelineSanitizer.sanitizeAudioBoost(audioBoost)
        val resolvedEnhance = audioEnhance?.sanitized()?.takeUnless { it.isIdentity }
        var changed = false
        val updatedTracks = project.tracks.map { track ->
            if (track.type != TrackType.AUDIO) return@map track
            val updatedClips = track.clips.map { clip ->
                if (clip.id != clipId) clip else {
                    val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                    val cleanIn = TimelineSanitizer.sanitizeAudioFadeMs(fadeInMs, durMs)
                    val cleanOut = TimelineSanitizer.sanitizeAudioFadeMs(fadeOutMs, durMs)
                    val nextMuted = if (clampedVolume > 0f) false else clip.muted
                    if (clip.volume == clampedVolume && clip.muted == nextMuted && clip.audioBoost == clampedBoost && clip.audioFadeInMs == cleanIn && clip.audioFadeOutMs == cleanOut && clip.audioEnhance == resolvedEnhance) clip
                    else {
                        changed = true
                        clip.copy(volume = clampedVolume, muted = nextMuted, volumeBeforeMute = if (clampedVolume > 0f) clampedVolume else clip.volumeBeforeMute, audioBoost = clampedBoost, audioFadeInMs = cleanIn, audioFadeOutMs = cleanOut, audioEnhance = resolvedEnhance)
                    }
                }
            }
            if (updatedClips == track.clips) track else track.copy(clips = updatedClips)
        }
        return if (changed) project.copy(tracks = updatedTracks) else project
    }

    fun applyMixToAll(project: Project, volume: Float, audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST, fadeInMs: Long = 0L, fadeOutMs: Long = 0L, audioEnhance: AudioEnhanceConfig? = null): Project {
        val safeVolume = TimelineSanitizer.sanitizeVolume(volume)
        val safeBoost = if (safeVolume < 1.0f) Clip.DEFAULT_AUDIO_BOOST else TimelineSanitizer.sanitizeAudioBoost(audioBoost)
        val resolvedEnhance = audioEnhance?.sanitized()?.takeUnless { it.isIdentity }
        var changed = false
        val updatedTracks = project.tracks.map { track ->
            if (track.type != TrackType.AUDIO) return@map track
            val updatedClips = track.clips.map { clip ->
                val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                val cleanIn = TimelineSanitizer.sanitizeAudioFadeMs(fadeInMs, durMs)
                val cleanOut = TimelineSanitizer.sanitizeAudioFadeMs(fadeOutMs, durMs)
                val nextMuted = if (safeVolume > 0f) false else clip.muted
                val nextBeforeMute = if (safeVolume > 0f) safeVolume else clip.volumeBeforeMute
                if (clip.volume == safeVolume && clip.muted == nextMuted && clip.volumeBeforeMute == nextBeforeMute && clip.audioBoost == safeBoost && clip.audioFadeInMs == cleanIn && clip.audioFadeOutMs == cleanOut && clip.audioEnhance == resolvedEnhance) clip
                else {
                    changed = true
                    clip.copy(volume = safeVolume, muted = nextMuted, volumeBeforeMute = nextBeforeMute, audioBoost = safeBoost, audioFadeInMs = cleanIn, audioFadeOutMs = cleanOut, audioEnhance = resolvedEnhance)
                }
            }
            if (updatedClips == track.clips) track else track.copy(clips = updatedClips)
        }
        return if (changed) project.copy(tracks = updatedTracks) else project
    }

    fun extractFromVideoClip(project: Project, sourceClipId: String, newAudioClipId: String, audioMediaUri: String, audioDurationMs: Long, newAudioTrackId: String): Project {
        if (audioMediaUri.isBlank() || audioDurationMs <= 0L) return project
        val videoTrack = project.tracks.firstOrNull { it.type == TrackType.VIDEO } ?: return project
        val sourceClip = videoTrack.clips.firstOrNull { it.id == sourceClipId } ?: return project
        if (sourceClip.isStillImage) return project
        val mutedProject = VideoAudioSharedMute.setVideoClipVolume(project, sourceClipId, 0f)
        val preservedVolume = TimelineSanitizer.sanitizeVolume(sourceClip.volume).let { if (it <= 0f) 1.0f else it }
        val preservedSpeed = TimelineSanitizer.effectiveSpeed(sourceClip)
        val preservedRamp = sourceClip.speedRamp
        val scaledTimelineMs = SpeedRampEvaluator.scaledDurationMs(audioDurationMs, preservedSpeed, preservedRamp)
        val extractedClip = Clip(
            id = newAudioClipId, mediaUri = audioMediaUri, startTimeMs = sourceClip.startTimeMs.coerceAtLeast(0L),
            durationMs = scaledTimelineMs, sourceDurationMs = audioDurationMs, trimStartMs = 0L, trimEndMs = audioDurationMs,
            volume = preservedVolume, playbackSpeed = preservedSpeed, speedRamp = preservedRamp,
        )
        return addPositionedClip(project = mutedProject, clip = extractedClip, newTrackId = newAudioTrackId, lane = AudioLane.EXTRACTED)
    }

    private fun restoreVolume(stored: Float): Float {
        val clean = TimelineSanitizer.sanitizeVolume(stored)
        return if (clean <= 0f) 1.0f else clean
    }
}

internal object VideoAudioSharedMute {
    fun setVideoClipVolume(project: Project, clipId: String, volume: Float): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val clamped = TimelineSanitizer.sanitizeVolume(volume)
            val nextMuted = if (clamped > 0f) false else clip.muted
            if (clip.isStillImage || (clip.volume == clamped && clip.muted == nextMuted)) return@modifyClipTrack null
            clips.toMutableList().apply {
                set(clipIndex, clip.copy(volume = clamped, muted = nextMuted, volumeBeforeMute = if (clamped > 0f) clamped else clip.volumeBeforeMute))
            }
        }

    fun toggleVideoClipMute(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, index ->
            val clip = clips[index]
            if (clip.isStillImage) return@modifyClipTrack null
            val next = if (!clip.muted) clip.copy(muted = true, volumeBeforeMute = TimelineSanitizer.sanitizeVolume(clip.volume), volume = 0f)
            else {
                val clean = TimelineSanitizer.sanitizeVolume(clip.volumeBeforeMute)
                clip.copy(muted = false, volume = if (clean <= 0f) 1.0f else clean)
            }
            if (next == clip) null else clips.toMutableList().apply { set(index, next) }
        }

    fun toggleOverlayClipMute(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.OVERLAY) { clips, index ->
            val clip = clips[index]
            if (!clip.isVideo) return@modifyClipTrack null
            val next = if (!clip.muted) clip.copy(muted = true, volumeBeforeMute = TimelineSanitizer.sanitizeVolume(clip.volume), volume = 0f)
            else {
                val clean = TimelineSanitizer.sanitizeVolume(clip.volumeBeforeMute)
                clip.copy(muted = false, volume = if (clean <= 0f) 1.0f else clean)
            }
            if (next == clip) null else clips.toMutableList().apply { set(index, next) }
        }

    fun muteAllVideoClips(project: Project): Project {
        val trackIndex = project.tracks.indexOfFirst { it.type == TrackType.VIDEO }
        if (trackIndex < 0) return project
        val clips = project.tracks[trackIndex].clips
        val eligible = clips.filter { !it.isStillImage }
        if (eligible.isEmpty()) return project
        val shouldMute = eligible.any { !it.muted }
        val updated = clips.map { clip ->
            if (clip.isStillImage) clip
            else if (shouldMute) {
                if (clip.muted) clip else clip.copy(muted = true, volumeBeforeMute = TimelineSanitizer.sanitizeVolume(clip.volume), volume = 0f)
            } else {
                if (!clip.muted) clip else {
                    val clean = TimelineSanitizer.sanitizeVolume(clip.volumeBeforeMute)
                    clip.copy(muted = false, volume = if (clean <= 0f) 1.0f else clean)
                }
            }
        }
        if (updated == clips) return project
        return TrackMutations.updateTrack(project, trackIndex, updated)
    }
}
