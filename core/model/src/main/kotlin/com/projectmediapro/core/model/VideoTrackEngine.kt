package com.projectmediapro.core.model

object VideoTrackEngine {
    fun appendClip(project: Project, clip: Clip, newTrackId: String): Project =
        TrackMutations.appendClip(project, clip, newTrackId, TrackType.VIDEO)

    fun splitAtPlayhead(project: Project, timelinePositionMs: Long, newClipId: String, targetClipId: String? = null): Project {
        val clip = resolveClipAtPlayhead(project, timelinePositionMs, targetClipId) ?: return project
        if (!TimelineSanitizer.canSplitClip(clip)) return project
        val deltaTimelineMs = (timelinePositionMs - clip.startTimeMs).coerceAtLeast(0L)
        val sourceOffsetMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = deltaTimelineMs,
            sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip),
            baseSpeed = clip.playbackSpeed,
            preset = clip.speedRamp,
        )
        return splitClip(project, clip.id, sourceOffsetMs, newClipId)
    }

    fun trimLeftToPlayhead(project: Project, timelinePositionMs: Long, targetClipId: String? = null): Project {
        val clip = resolveClipAtPlayhead(project, timelinePositionMs, targetClipId) ?: return project
        if (!TimelineSanitizer.canTrimClip(clip)) return project
        val deltaTimelineMs = timelinePositionMs - clip.startTimeMs
        if (deltaTimelineMs <= 0L) return project
        val currentStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val currentEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val sourceSpanMs = (currentEnd - currentStart).coerceAtLeast(0L)
        val sourceDeltaMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = deltaTimelineMs,
            sourceSpanMs = sourceSpanMs,
            baseSpeed = clip.playbackSpeed,
            preset = clip.speedRamp,
        )
        val newStart = currentStart + sourceDeltaMs
        if (currentEnd - newStart < TimelineSanitizer.MIN_CLIP_DURATION_MS) return project
        return trimClip(project, clip.id, newStart, currentEnd)
    }

    fun trimRightToPlayhead(project: Project, timelinePositionMs: Long, targetClipId: String? = null): Project {
        val clip = resolveClipAtPlayhead(project, timelinePositionMs, targetClipId) ?: return project
        if (!TimelineSanitizer.canTrimClip(clip)) return project
        val deltaTimelineMs = timelinePositionMs - clip.startTimeMs
        if (deltaTimelineMs <= 0L) return project
        val currentStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val currentEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val sourceSpanMs = (currentEnd - currentStart).coerceAtLeast(0L)
        val sourceDeltaMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = deltaTimelineMs,
            sourceSpanMs = sourceSpanMs,
            baseSpeed = clip.playbackSpeed,
            preset = clip.speedRamp,
        )
        val newEnd = currentStart + sourceDeltaMs
        if (newEnd >= currentEnd || newEnd - currentStart < TimelineSanitizer.MIN_CLIP_DURATION_MS) return project
        return trimClip(project, clip.id, currentStart, newEnd)
    }

    fun setStillImageDuration(project: Project, clipId: String, durationMs: Long): Project {
        if (durationMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return project
        val clampedMs = durationMs.coerceIn(
            TimelineSanitizer.MIN_CLIP_DURATION_MS,
            TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS,
        )
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (!clip.isStillImage) return@modifyClipTrack null
            if (TimelineSanitizer.effectiveDurationMs(clip) == clampedMs &&
                clip.trimStartMs == 0L &&
                clip.trimEndMs == clampedMs &&
                clip.sourceDurationMs == clampedMs
            ) {
                return@modifyClipTrack null
            }
            val updatedEffects = clip.visualEffects?.sanitized(clampedMs)?.takeUnless { it.isIdentity }
            clips.toMutableList().apply {
                set(
                    clipIndex,
                    clip.copy(
                        durationMs = clampedMs,
                        trimStartMs = 0L,
                        trimEndMs = clampedMs,
                        sourceDurationMs = clampedMs,
                        visualEffects = updatedEffects,
                    ),
                )
            }
        }
    }

    fun trimClip(project: Project, clipId: String, newStartMs: Long, newEndMs: Long): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.isStillImage) {
                val desiredMs = (newEndMs - newStartMs)
                if (newStartMs < 0L || desiredMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                    return@modifyClipTrack null
                }
                val clampedMs = desiredMs.coerceIn(
                    TimelineSanitizer.MIN_CLIP_DURATION_MS,
                    TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS,
                )
                val updatedEffects = clip.visualEffects?.sanitized(clampedMs)?.takeUnless { it.isIdentity }
                return@modifyClipTrack clips.toMutableList().apply {
                    set(
                        clipIndex,
                        clip.copy(
                            durationMs = clampedMs,
                            trimStartMs = 0L,
                            trimEndMs = clampedMs,
                            sourceDurationMs = clampedMs,
                            visualEffects = updatedEffects,
                        ),
                    )
                }
            }
            val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
            if (newStartMs < 0L || newEndMs <= newStartMs || newEndMs > sourceDurationMs || newEndMs - newStartMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                return@modifyClipTrack null
            }
            val oldStartMs = TimelineSanitizer.effectiveTrimStartMs(clip)
            val oldTimelineDurMs = TimelineSanitizer.effectiveDurationMs(clip)
            val oldSourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip)
            val timelineDurationMs = SpeedRampEvaluator.scaledDurationMs(newEndMs - newStartMs, clip.playbackSpeed, clip.speedRamp)
            val updatedKeyframes = if (clip.keyframes.isEmpty()) {
                emptyList()
            } else {
                val startDeltaSourceMs = newStartMs - oldStartMs
                val startDeltaTimelineMs = if (startDeltaSourceMs >= 0L) {
                    SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(startDeltaSourceMs, oldSourceSpanMs, clip.playbackSpeed, clip.speedRamp)
                } else {
                    -SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(-startDeltaSourceMs, newEndMs - newStartMs, clip.playbackSpeed, clip.speedRamp)
                }
                clip.keyframes.mapNotNull { kf ->
                    val absMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                        (kf.timeFraction * oldTimelineDurMs.toFloat()).toLong()
                    } else {
                        kf.timeOffsetMs
                    }
                    val shifted = absMs - startDeltaTimelineMs
                    if (shifted in 0L..timelineDurationMs) {
                        kf.copy(
                            timeOffsetMs = shifted,
                            timeFraction = if (timelineDurationMs > 0L) (shifted.toFloat() / timelineDurationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                        )
                    } else {
                        null
                    }
                }
            }
            val updatedEffects = clip.visualEffects?.sanitized(timelineDurationMs)?.takeUnless { it.isIdentity }
            val updatedAnimation = clip.animation?.sanitized(timelineDurationMs)?.takeUnless { it.isIdentity }
            val safeFadeIn = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, timelineDurationMs)
            val safeFadeOut = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, timelineDurationMs)
            clips.toMutableList().apply {
                set(clipIndex, clip.copy(durationMs = timelineDurationMs, trimStartMs = newStartMs, trimEndMs = newEndMs, sourceDurationMs = sourceDurationMs, audioFadeInMs = safeFadeIn, audioFadeOutMs = safeFadeOut, visualEffects = updatedEffects, animation = updatedAnimation, keyframes = updatedKeyframes))
            }
        }

    fun splitClip(project: Project, clipId: String, offsetMs: Long, newClipId: String): Project {
        if (newClipId.isBlank() || newClipId == clipId) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (clip.isStillImage) return@modifyClipTrack null
            val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
            val currentStartMs = TimelineSanitizer.effectiveTrimStartMs(clip)
            val currentEndMs = TimelineSanitizer.effectiveTrimEndMs(clip)
            val currentDurationMs = currentEndMs - currentStartMs
            val secondSourceDurationMs = currentDurationMs - offsetMs
            if (offsetMs < TimelineSanitizer.MIN_CLIP_DURATION_MS || secondSourceDurationMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                return@modifyClipTrack null
            }
            val splitPointMs = TimelineSanitizer.saturatingAdd(currentStartMs, offsetMs)
            val flattenRamp = clip.speedRamp != SpeedRampPreset.NONE
            val splitTimelineOffsetMsPre = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = offsetMs,
                sourceSpanMs = currentDurationMs,
                baseSpeed = clip.playbackSpeed,
                preset = clip.speedRamp,
            )
            val totalTimelineDurMs = TimelineSanitizer.effectiveDurationMs(clip)
            val firstDurationMs = if (flattenRamp) {
                splitTimelineOffsetMsPre.coerceAtLeast(1L)
            } else {
                SpeedRampEvaluator.scaledDurationMs(offsetMs, clip.playbackSpeed, SpeedRampPreset.NONE)
            }
            val secondDurationMs = if (flattenRamp) {
                (totalTimelineDurMs - splitTimelineOffsetMsPre).coerceAtLeast(1L)
            } else {
                SpeedRampEvaluator.scaledDurationMs(secondSourceDurationMs, clip.playbackSpeed, SpeedRampPreset.NONE)
            }
            val firstSpeed = if (flattenRamp) {
                (offsetMs.toFloat() / firstDurationMs.toFloat()).coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
            } else {
                clip.playbackSpeed
            }
            val secondSpeed = if (flattenRamp) {
                (secondSourceDurationMs.toFloat() / secondDurationMs.toFloat()).coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
            } else {
                clip.playbackSpeed
            }
            val firstFx = clip.visualEffects?.copy(transitionOut = ClipTransition.NONE, fadeOutMs = 0L)?.sanitized(firstDurationMs)?.takeUnless { it.isIdentity }
            val secondFx = clip.visualEffects?.copy(transitionIn = ClipTransition.NONE, fadeInMs = 0L)?.sanitized(secondDurationMs)?.takeUnless { it.isIdentity }
            val firstAnim = clip.animation?.copy(outPreset = ClipOutAnimation.NONE)?.sanitized(firstDurationMs)?.takeUnless { it.isIdentity }
            val secondAnim = clip.animation?.copy(inPreset = ClipInAnimation.NONE)?.sanitized(secondDurationMs)?.takeUnless { it.isIdentity }
            // Rebase clip-relative keyframes into each half exactly like TimelineRangeSlicer.sliceClipSpan:
            // the first part keeps keyframes before the split point, the second part shifts past it.
            // Keyframes are TIMELINE units (KeyframeInterpolator resolves elapsedTime against
            // effectiveDurationMs), so fractions resolve against the clip's timeline duration and
            // the SOURCE-unit split offset is converted to the timeline domain before comparing —
            // mixing the source span with timeline halves diverged from every later evaluator.
            val splitTimelineOffsetMs = splitTimelineOffsetMsPre
            fun kfAbsTimelineMs(kf: OverlayKeyframe): Long =
                if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) (kf.timeFraction * totalTimelineDurMs.toFloat()).toLong() else kf.timeOffsetMs
            val firstKeyframes = clip.keyframes.mapNotNull { kf ->
                val abs = kfAbsTimelineMs(kf)
                if (abs < splitTimelineOffsetMs) {
                    kf.copy(
                        timeOffsetMs = abs,
                        timeFraction = if (firstDurationMs > 0L) (abs.toFloat() / firstDurationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                    )
                } else {
                    null
                }
            }
            val secondKeyframes = clip.keyframes.mapNotNull { kf ->
                val abs = kfAbsTimelineMs(kf)
                val shifted = abs - splitTimelineOffsetMs
                if (shifted >= 0L) {
                    kf.copy(
                        timeOffsetMs = shifted,
                        timeFraction = if (secondDurationMs > 0L) (shifted.toFloat() / secondDurationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                    )
                } else {
                    null
                }
            }
            val firstPart = clip.copy(
                durationMs = firstDurationMs,
                trimStartMs = currentStartMs,
                trimEndMs = splitPointMs,
                sourceDurationMs = sourceDurationMs,
                playbackSpeed = firstSpeed,
                speedRamp = if (flattenRamp) SpeedRampPreset.NONE else clip.speedRamp,
                audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, firstDurationMs),
                audioFadeOutMs = 0L,
                visualEffects = firstFx,
                animation = firstAnim,
                keyframes = firstKeyframes,
            )
            val secondPart = clip.copy(
                id = newClipId,
                durationMs = secondDurationMs,
                trimStartMs = splitPointMs,
                trimEndMs = currentEndMs,
                sourceDurationMs = sourceDurationMs,
                playbackSpeed = secondSpeed,
                speedRamp = if (flattenRamp) SpeedRampPreset.NONE else clip.speedRamp,
                audioFadeInMs = 0L,
                audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, secondDurationMs),
                visualEffects = secondFx,
                animation = secondAnim,
                keyframes = secondKeyframes,
            )
            buildList(clips.size + 1) {
                clips.forEachIndexed { index, existing ->
                    if (index == clipIndex) { add(firstPart); add(secondPart) } else add(existing)
                }
            }
        }
    }

    fun moveClip(project: Project, clipId: String, delta: Int): Project {
        if (delta != -1 && delta != 1) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val targetIndex = clipIndex + delta
            if (targetIndex !in clips.indices) return@modifyClipTrack null
            clips.toMutableList().apply { val moved = removeAt(clipIndex); add(targetIndex, moved) }
        }
    }

    fun duplicateClip(project: Project, clipId: String, newClipId: String): Project {
        if (newClipId.isBlank() || newClipId == clipId) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val duplicate = clips[clipIndex].copy(id = newClipId)
            buildList(clips.size + 1) {
                clips.forEachIndexed { index, existing -> add(existing); if (index == clipIndex) add(duplicate) }
            }
        }
    }

    fun removeClip(project: Project, clipId: String): Project =
        TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            clips.toMutableList().apply { removeAt(clipIndex) }
        }

    fun replaceClipMedia(
        project: Project,
        clipId: String,
        newMediaUri: String,
        newDurationMs: Long,
        isStillImage: Boolean = false,
        newDisplayName: String = "",
    ): Project {
        if (newMediaUri.isBlank() || newDurationMs <= 0L) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            if (isStillImage) {
                val clampedDurationMs = newDurationMs.coerceIn(
                    TimelineSanitizer.MIN_CLIP_DURATION_MS,
                    TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS,
                )
                val nextEffects = clip.visualEffects?.sanitized(clampedDurationMs)?.takeUnless { it.isIdentity }
                return@modifyClipTrack clips.toMutableList().apply {
                    set(
                        clipIndex,
                        clip.copy(
                            mediaUri = newMediaUri,
                            durationMs = clampedDurationMs,
                            trimStartMs = 0L,
                            trimEndMs = clampedDurationMs,
                            sourceDurationMs = clampedDurationMs,
                            playbackSpeed = Clip.DEFAULT_PLAYBACK_SPEED,
                            speedRamp = SpeedRampPreset.NONE,
                            volume = 0f,
                            visualEffects = nextEffects,
                            isStillImage = true,
                            isVideo = false,
                            displayName = newDisplayName,
                        ),
                    )
                }
            }
            val oldStartMs = TimelineSanitizer.effectiveTrimStartMs(clip)
            val oldEndMs = TimelineSanitizer.effectiveTrimEndMs(clip)
            val (nextTrimStart, nextTrimEnd) = if (!clip.isStillImage && oldStartMs + TimelineSanitizer.MIN_CLIP_DURATION_MS <= newDurationMs && oldEndMs > oldStartMs) {
                oldStartMs to oldEndMs.coerceAtMost(newDurationMs).coerceAtLeast(oldStartMs + TimelineSanitizer.MIN_CLIP_DURATION_MS)
            } else {
                0L to newDurationMs
            }
            val nextSpan = (nextTrimEnd - nextTrimStart).coerceAtLeast(1L)
            val nextDuration = SpeedRampEvaluator.scaledDurationMs(nextSpan, clip.playbackSpeed, clip.speedRamp)
            val nextEffects = clip.visualEffects?.sanitized(nextDuration)?.takeUnless { it.isIdentity }
            val nextAnimation = clip.animation?.sanitized(nextDuration)?.takeUnless { it.isIdentity }
            val nextFadeIn = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, nextDuration)
            val nextFadeOut = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, nextDuration)
            clips.toMutableList().apply {
                set(
                    clipIndex,
                    clip.copy(
                        mediaUri = newMediaUri,
                        durationMs = nextDuration,
                        trimStartMs = nextTrimStart,
                        trimEndMs = nextTrimEnd,
                        sourceDurationMs = newDurationMs,
                        volume = if (clip.isStillImage) 1.0f else clip.volume,
                        audioFadeInMs = nextFadeIn,
                        audioFadeOutMs = nextFadeOut,
                        visualEffects = nextEffects,
                        animation = nextAnimation,
                        isStillImage = false,
                        isVideo = true,
                        displayName = newDisplayName,
                    ),
                )
            }
        }
    }

    fun insertFreezeFrame(project: Project, sourceClipId: String, newClipId: String, imageMediaUri: String, durationMs: Long = TimelineSanitizer.DEFAULT_FREEZE_DURATION_MS): Project {
        if (newClipId.isBlank() || newClipId == sourceClipId || imageMediaUri.isBlank()) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        val clampedDurationMs = durationMs.coerceIn(TimelineSanitizer.MIN_CLIP_DURATION_MS, TimelineSanitizer.MAX_FREEZE_DURATION_MS)
        return TrackMutations.modifyClipTrack(project, sourceClipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val source = clips[clipIndex]
            val freezeClip = Clip(
                id = newClipId, mediaUri = imageMediaUri, startTimeMs = 0L, durationMs = clampedDurationMs,
                trimStartMs = 0L, trimEndMs = clampedDurationMs, sourceDurationMs = clampedDurationMs, volume = 0f,
                visualEffects = source.visualEffects?.sanitized(clampedDurationMs)?.takeUnless { it.isIdentity },
                rotationDegrees = TimelineSanitizer.normalizeRotationDegrees(source.rotationDegrees),
                flipHorizontal = source.flipHorizontal, flipVertical = source.flipVertical,
                crop = source.crop?.sanitized()?.takeUnless { it.isIdentity }, isStillImage = true,
                mask = source.mask?.sanitized()?.takeUnless { it.isIdentity },
            )
            buildList(clips.size + 1) {
                clips.forEachIndexed { index, existing -> add(existing); if (index == clipIndex) add(freezeClip) }
            }
        }
    }

    fun copyClipFromPlayhead(project: Project, clipId: String, playheadMs: Long, newClipId: String): Project =
        copyPlayheadSlice(project, clipId, playheadMs, newClipId, fromPlayhead = true)

    fun copyClipTillPlayhead(project: Project, clipId: String, playheadMs: Long, newClipId: String): Project =
        copyPlayheadSlice(project, clipId, playheadMs, newClipId, fromPlayhead = false)

    fun applyVisualEffectsToAll(project: Project, effects: ClipVisualEffects): Project {
        var changed = false
        val updatedTracks = project.tracks.map { track ->
            if (track.type != TrackType.VIDEO) return@map track
            val updatedClips = track.clips.map { clip ->
                val sanitized = effects.sanitized(TimelineSanitizer.effectiveDurationMs(clip))
                val normalized = sanitized.takeUnless { it.isIdentity }
                if (clip.visualEffects != normalized) { changed = true; clip.copy(visualEffects = normalized) } else clip
            }
            if (updatedClips == track.clips) track else track.copy(clips = updatedClips)
        }
        return if (changed) project.copy(tracks = updatedTracks) else project
    }

    private fun copyPlayheadSlice(project: Project, clipId: String, playheadMs: Long, newClipId: String, fromPlayhead: Boolean): Project {
        if (playheadMs < 0L || newClipId.isBlank() || newClipId == clipId) return project
        if (project.tracks.any { track -> track.clips.any { it.id == newClipId } }) return project
        return TrackMutations.modifyClipTrack(project, clipId, requiredTrackType = TrackType.VIDEO) { clips, clipIndex ->
            val clip = clips[clipIndex]
            val clipDurationMs = TimelineSanitizer.effectiveDurationMs(clip)
            val offsetInClipMs = playheadMs - clip.startTimeMs
            if (offsetInClipMs <= 0L || offsetInClipMs >= clipDurationMs) return@modifyClipTrack null
            val copied = if (clip.isStillImage) {
                val nextDurationMs = if (fromPlayhead) clipDurationMs - offsetInClipMs else offsetInClipMs
                if (nextDurationMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return@modifyClipTrack null
                clip.copy(
                    id = newClipId,
                    durationMs = nextDurationMs,
                    trimStartMs = 0L,
                    trimEndMs = nextDurationMs,
                    sourceDurationMs = nextDurationMs,
                    visualEffects = clip.visualEffects?.sanitized(nextDurationMs)?.takeUnless { it.isIdentity },
                )
            } else {
                val speed = TimelineSanitizer.effectiveSpeed(clip)
                val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
                val currentStartMs = TimelineSanitizer.effectiveTrimStartMs(clip).coerceAtMost(sourceDurationMs)
                val currentEndMs = TimelineSanitizer.effectiveTrimEndMs(clip).coerceAtLeast(currentStartMs)
                if (currentEndMs <= currentStartMs) return@modifyClipTrack null
                val sourceOffsetMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(offsetInClipMs, TimelineSanitizer.effectiveSourceSpanMs(clip), clip.playbackSpeed, clip.speedRamp).coerceAtLeast(0L)
                val cutSourceMs = TimelineSanitizer.saturatingAdd(currentStartMs, sourceOffsetMs).coerceIn(currentStartMs, currentEndMs)
                val (nextStartMs, nextEndMs) = if (fromPlayhead) cutSourceMs to currentEndMs else currentStartMs to cutSourceMs
                val nextSpanMs = nextEndMs - nextStartMs
                if (nextSpanMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return@modifyClipTrack null
                val nextDurationMs = SpeedRampEvaluator.scaledDurationMs(nextSpanMs, speed, clip.speedRamp)
                if (nextDurationMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return@modifyClipTrack null
                clip.copy(id = newClipId, durationMs = nextDurationMs, trimStartMs = nextStartMs, trimEndMs = nextEndMs, sourceDurationMs = sourceDurationMs, audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, nextDurationMs), audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, nextDurationMs), visualEffects = clip.visualEffects?.sanitized(nextDurationMs)?.takeUnless { it.isIdentity }, animation = clip.animation?.sanitized(nextDurationMs)?.takeUnless { it.isIdentity })
            }
            buildList(clips.size + 1) {
                clips.forEachIndexed { index, existing -> add(existing); if (index == clipIndex) add(copied) }
            }
        }
    }

    private fun resolveClipAtPlayhead(project: Project, timelinePositionMs: Long, targetClipId: String?): Clip? {
        if (timelinePositionMs < 0L) return null
        val clips = project.videoClips()
        if (clips.isEmpty()) return null
        if (targetClipId != null) {
            val preferred = clips.firstOrNull { it.id == targetClipId }
            if (preferred != null) {
                val endMs = TimelineSanitizer.saturatingAdd(preferred.startTimeMs, TimelineSanitizer.effectiveDurationMs(preferred))
                if (timelinePositionMs in preferred.startTimeMs..endMs) return preferred
            }
        }
        return clips.firstOrNull { clip ->
            val endMs = TimelineSanitizer.saturatingAdd(clip.startTimeMs, TimelineSanitizer.effectiveDurationMs(clip))
            timelinePositionMs >= clip.startTimeMs && timelinePositionMs < endMs
        }
    }
}
