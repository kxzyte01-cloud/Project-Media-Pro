package com.projectmediapro.core.model

object ClipTransformEngine {
    fun setSpeed(
        project: Project,
        clipId: String,
        speed: Float,
        speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
        preservePitch: Boolean = true,
    ): Project {
        val safeSpeed = if (speedRamp == SpeedRampPreset.NONE) TimelineSanitizer.sanitizeSpeed(speed) else Clip.DEFAULT_PLAYBACK_SPEED
        return TrackMutations.modifyClipTrack(project = project, clipId = clipId, trackFilter = { it == TrackType.VIDEO || it == TrackType.AUDIO }) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
            val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip)
            val trimStartMs = TimelineSanitizer.effectiveTrimStartMs(clip)
            val trimEndMs = TimelineSanitizer.effectiveTrimEndMs(clip)
            val newDurationMs = SpeedRampEvaluator.scaledDurationMs(sourceSpanMs, safeSpeed, speedRamp)
            val updatedEffects = clip.visualEffects?.sanitized(newDurationMs)?.takeUnless { it.isIdentity }
            val updatedAnimation = clip.animation?.sanitized(newDurationMs)?.takeUnless { it.isIdentity }
            if (clip.playbackSpeed == safeSpeed && clip.speedRamp == speedRamp && clip.preservePitch == preservePitch && clip.durationMs == newDurationMs && clip.visualEffects == updatedEffects && clip.animation == updatedAnimation) return@modifyClipTrack null
            clips.toMutableList().apply {
                set(clipIndex, clip.copy(playbackSpeed = safeSpeed, speedRamp = speedRamp, preservePitch = preservePitch, durationMs = newDurationMs, trimStartMs = trimStartMs, trimEndMs = trimEndMs, sourceDurationMs = sourceDurationMs, visualEffects = updatedEffects, animation = updatedAnimation))
            }
        }
    }

    fun setTransform(project: Project, clipId: String, rotationDegrees: Int, flipHorizontal: Boolean, flipVertical: Boolean): Project {
        val normalizedRotation = TimelineSanitizer.normalizeRotationDegrees(rotationDegrees)
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.rotationDegrees == normalizedRotation && clip.flipHorizontal == flipHorizontal && clip.flipVertical == flipVertical) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(rotationDegrees = normalizedRotation, flipHorizontal = flipHorizontal, flipVertical = flipVertical)) }
        }
    }

    fun setCrop(project: Project, clipId: String, crop: ClipCrop?): Project {
        val normalized = crop?.sanitized()?.takeUnless { it.isIdentity }
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.crop == normalized) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(crop = normalized)) }
        }
    }

    fun setKeyframes(project: Project, clipId: String, keyframes: List<OverlayKeyframe>): Project =
        TrackMutations.modifyClipTrack(project = project, clipId = clipId, trackFilter = { it == TrackType.OVERLAY || it == TrackType.TEXT }) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val sanitized = KeyframeInterpolator.sanitizeList(keyframes, clip.overlayCenterX, clip.overlayCenterY)
            if (clip.keyframes == sanitized) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(keyframes = sanitized)) }
        }

    fun setVisualEffects(project: Project, clipId: String, effects: ClipVisualEffects): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val sanitized = effects.sanitized(TimelineSanitizer.effectiveDurationMs(clip))
            val normalized: ClipVisualEffects? = if (sanitized.isIdentity) null else sanitized
            if (clip.visualEffects == normalized) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(visualEffects = normalized)) }
        }

    fun setAnimation(project: Project, clipId: String, animation: ClipAnimationConfig?): Project =
        TrackMutations.modifyClipTrack(
            project = project,
            clipId = clipId,
            trackFilter = { it == TrackType.VIDEO || it == TrackType.OVERLAY || it == TrackType.TEXT },
        ) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val normalized = animation
                ?.sanitized(TimelineSanitizer.effectiveDurationMs(clip))
                ?.takeUnless { it.isIdentity }
            if (clip.animation == normalized) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(animation = normalized)) }
        }

    fun setMask(project: Project, clipId: String, mask: ClipMaskStack?): Project =
        TrackMutations.modifyClipTrack(
            project = project,
            clipId = clipId,
            trackFilter = { it == TrackType.VIDEO || it == TrackType.OVERLAY },
        ) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val normalized = mask?.sanitized()?.takeUnless { it.isIdentity }
            if (clip.mask == normalized) return@modifyClipTrack null
            clips.toMutableList().apply { set(clipIndex, clip.copy(mask = normalized)) }
        }

    fun applyAudioMixToAll(project: Project, trackType: TrackType, volume: Float, audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST, fadeInMs: Long = 0L, fadeOutMs: Long = 0L, audioEnhance: AudioEnhanceConfig? = null): Project {
        if (trackType == TrackType.AUDIO) return AudioTrackEngine.applyMixToAll(project, volume, audioBoost, fadeInMs, fadeOutMs, audioEnhance)
        if (trackType != TrackType.VIDEO) return project
        val safeVolume = TimelineSanitizer.sanitizeVolume(volume)
        val safeBoost = if (safeVolume < 1.0f) Clip.DEFAULT_AUDIO_BOOST else TimelineSanitizer.sanitizeAudioBoost(audioBoost)
        var changed = false
        val updatedTracks = project.tracks.map { track ->
            if (track.type != TrackType.VIDEO) return@map track
            val updatedClips = track.clips.map { clip ->
                if (clip.isStillImage) clip else {
                    val clipDurationMs = TimelineSanitizer.effectiveDurationMs(clip)
                    val safeFadeIn = TimelineSanitizer.sanitizeAudioFadeMs(fadeInMs, clipDurationMs)
                    val safeFadeOut = TimelineSanitizer.sanitizeAudioFadeMs(fadeOutMs, clipDurationMs)
                    val sanitizedEnhance = audioEnhance?.sanitized()?.copy(autoDuckMusicEnabled = false)?.takeUnless { it.isIdentity }
                    val nextMuted = if (safeVolume > 0f) false else clip.muted
                    val nextBeforeMute = if (safeVolume > 0f) safeVolume else clip.volumeBeforeMute
                    if (clip.volume == safeVolume && clip.muted == nextMuted && clip.volumeBeforeMute == nextBeforeMute && clip.audioBoost == safeBoost && clip.audioFadeInMs == safeFadeIn && clip.audioFadeOutMs == safeFadeOut && clip.audioEnhance == sanitizedEnhance) clip
                    else {
                        changed = true
                        clip.copy(volume = safeVolume, muted = nextMuted, volumeBeforeMute = nextBeforeMute, audioBoost = safeBoost, audioFadeInMs = safeFadeIn, audioFadeOutMs = safeFadeOut, audioEnhance = sanitizedEnhance)
                    }
                }
            }
            if (updatedClips == track.clips) track else track.copy(clips = updatedClips)
        }
        return if (changed) project.copy(tracks = updatedTracks) else project
    }
}
