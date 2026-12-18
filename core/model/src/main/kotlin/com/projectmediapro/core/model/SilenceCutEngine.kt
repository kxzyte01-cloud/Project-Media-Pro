package com.projectmediapro.core.model

object SilenceCutEngine {
    fun removeSilencesFromVideoClip(
        project: Project,
        clipId: String,
        silences: List<SilenceSegment>,
        protectedSpeechRangesMs: List<LongRange> = emptyList(),
        seamTransition: ClipTransition = ClipTransition.NONE,
        seamTransitionMs: Long = ClipVisualEffects.DEFAULT_MORPH_CUT_MS,
        idProvider: () -> String,
    ): Project {
        val trackIndex = project.tracks.indexOfFirst { it.type == TrackType.VIDEO }
        if (trackIndex < 0) return project
        val videoClips = project.tracks[trackIndex].clips
        val clipIndex = videoClips.indexOfFirst { it.id == clipId }
        if (clipIndex < 0) return project
        val clip = videoClips[clipIndex]
        if (!TimelineSanitizer.canTrimClip(clip)) return project
        val activeSilences = silences.filter { it.selected && it.durationMs > 0L }
        if (activeSilences.isEmpty()) return project
        val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val trimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val sourceSpanMs = (trimEnd - trimStart).coerceAtLeast(0L)
        if (sourceSpanMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return project
        val speed = TimelineSanitizer.effectiveSpeed(clip)
        val sourceSilences = activeSilences.map { seg ->
            val sStart = seg.startMs.coerceIn(0L, sourceSpanMs)
            val sEnd = seg.endMs.coerceIn(sStart, sourceSpanMs)
            seg.copy(startMs = sStart, endMs = sEnd)
        }
        val guardedSilences = if (protectedSpeechRangesMs.isEmpty()) {
            sourceSilences
        } else {
            SilenceDetector.protectSpeechIntervals(sourceSilences, protectedSpeechRangesMs)
        }
        val speechIntervals = SilenceDetector.computeSpeechIntervals(sourceSpanMs, guardedSilences).filter { (it.last - it.first) >= TimelineSanitizer.MIN_CLIP_DURATION_MS }
        if (speechIntervals.isEmpty()) return project
        if (speechIntervals.size == 1 && speechIntervals.first().first == 0L && speechIntervals.first().last == sourceSpanMs) return project
        val replacementClips = speechIntervals.mapIndexed { idx, interval ->
            val segStart = trimStart + interval.first
            val segEnd = trimStart + interval.last
            val segSourceSpan = (segEnd - segStart).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            val segDurationMs = SpeedRampEvaluator.scaledDurationMs(segSourceSpan, speed, SpeedRampPreset.NONE)
            val isFirst = idx == 0
            val isLast = idx == speechIntervals.lastIndex
            val applyInternalSeamIn = !isFirst && seamTransition != ClipTransition.NONE && seamTransitionMs > 0L
            val normalizedSeamMs = if (seamTransition == ClipTransition.MORPH_CUT) {
                seamTransitionMs.coerceIn(ClipVisualEffects.MIN_MORPH_CUT_MS, ClipVisualEffects.MAX_MORPH_CUT_MS)
            } else {
                seamTransitionMs
            }
            val baseFx = clip.visualEffects
            val rawSegFx = if (baseFx != null || applyInternalSeamIn) {
                (baseFx ?: ClipVisualEffects()).copy(
                    transitionIn = when {
                        isFirst -> baseFx?.transitionIn ?: ClipTransition.NONE
                        applyInternalSeamIn -> seamTransition
                        else -> ClipTransition.NONE
                    },
                    fadeInMs = when {
                        isFirst -> baseFx?.fadeInMs ?: 0L
                        applyInternalSeamIn -> normalizedSeamMs
                        else -> 0L
                    },
                    transitionOut = if (isLast) (baseFx?.transitionOut ?: ClipTransition.NONE) else ClipTransition.NONE,
                    fadeOutMs = if (isLast) (baseFx?.fadeOutMs ?: 0L) else 0L,
                )
            } else {
                null
            }
            val segFx = rawSegFx?.sanitized(segDurationMs)?.takeUnless { it.isIdentity }
            val segFadeIn = if (isFirst) TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, segDurationMs) else 0L
            val segFadeOut = if (isLast) TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, segDurationMs) else 0L
            val segAnim = clip.animation?.copy(
                inPreset = if (isFirst) clip.animation.inPreset else ClipInAnimation.NONE,
                outPreset = if (isLast) clip.animation.outPreset else ClipOutAnimation.NONE,
            )?.sanitized(segDurationMs)?.takeUnless { it.isIdentity }
            clip.copy(
                id = if (isFirst) clip.id else idProvider(),
                trimStartMs = segStart,
                trimEndMs = segEnd,
                durationMs = segDurationMs,
                speedRamp = SpeedRampPreset.NONE,
                audioFadeInMs = segFadeIn,
                audioFadeOutMs = segFadeOut,
                visualEffects = segFx,
                animation = segAnim,
            )
        }
        val updatedClips = buildList(videoClips.size - 1 + replacementClips.size) {
            addAll(videoClips.subList(0, clipIndex))
            addAll(replacementClips)
            addAll(videoClips.subList(clipIndex + 1, videoClips.size))
        }
        return TrackMutations.updateTrack(project, trackIndex, updatedClips)
    }
}
