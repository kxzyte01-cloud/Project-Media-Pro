package com.projectmediapro.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * A user-defined timeline sub-range (`startMs..endMs`) queued for multi-range batch export.
 */
data class ExportTimelineRange(
    val id: String,
    val label: String,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Pure-JVM deterministic slicer that extracts a standalone sub-timeline [Project] for `[startMs, endMs)`
 * while preserving video trims, speed ramps, transitions at intact boundaries, positioned audio/overlay/text
 * tracks, keyframes, beat markers, and News Studio overlays.
 */
object TimelineRangeSlicer {

    const val MIN_RANGE_DURATION_MS: Long = 200L

    fun sanitizeRanges(
        ranges: List<ExportTimelineRange>,
        totalDurationMs: Long,
    ): List<ExportTimelineRange> {
        if (totalDurationMs < MIN_RANGE_DURATION_MS) return emptyList()
        return ranges.mapNotNull { range ->
            val clampedStart = range.startMs.coerceIn(0L, totalDurationMs)
            val clampedEnd = range.endMs.coerceIn(0L, totalDurationMs)
            if (clampedEnd - clampedStart < MIN_RANGE_DURATION_MS) {
                null
            } else {
                range.copy(
                    label = range.label.trim().ifBlank { "Clip" },
                    startMs = clampedStart,
                    endMs = clampedEnd,
                )
            }
        }
    }

    fun sliceProject(
        project: Project,
        startMs: Long,
        endMs: Long,
    ): Project {
        val safeStartMs = startMs.coerceAtLeast(0L)
        val safeEndMs = endMs.coerceAtLeast(safeStartMs)
        val rangeDurMs = safeEndMs - safeStartMs
        if (rangeDurMs <= 0L) {
            return project.copy(
                durationMs = 0L,
                tracks = project.tracks.map { it.copy(clips = emptyList()) },
                beatMarkers = emptyList(),
                newsOverlays = emptyList(),
            )
        }

        val slicedTracks = project.tracks.map { track ->
            when (track.type) {
                TrackType.VIDEO -> track.copy(clips = sliceVideoTrack(track.clips, safeStartMs, safeEndMs))
                TrackType.AUDIO,
                TrackType.OVERLAY,
                TrackType.TEXT,
                -> track.copy(clips = slicePositionedTrack(track.clips, safeStartMs, safeEndMs))
            }
        }

        val slicedBeats = project.beatMarkers.mapNotNull { marker ->
            if (marker.timeMs >= safeStartMs && marker.timeMs < safeEndMs) {
                marker.copy(timeMs = (marker.timeMs - safeStartMs).coerceAtLeast(0L))
            } else {
                null
            }
        }

        val slicedNews = project.newsOverlays.mapNotNull { item ->
            val itemStart = item.startTimeMs.coerceAtLeast(0L)
            val itemEnd = item.endTimeMs
            val overlapStart = max(itemStart, safeStartMs)
            val overlapEnd = min(itemEnd, safeEndMs)
            val overlapDur = overlapEnd - overlapStart
            if (overlapDur < NewsOverlayItem.MIN_DURATION_MS) {
                null
            } else {
                item.copy(
                    startTimeMs = (overlapStart - safeStartMs).coerceAtLeast(0L),
                    durationMs = overlapDur,
                )
            }
        }

        return project.copy(
            durationMs = rangeDurMs,
            tracks = slicedTracks,
            beatMarkers = slicedBeats,
            newsOverlays = slicedNews,
        )
    }

    private fun sliceVideoTrack(
        clips: List<Clip>,
        rangeStartMs: Long,
        rangeEndMs: Long,
    ): List<Clip> {
        val result = ArrayList<Clip>(clips.size)
        var cursorMs = 0L
        for (clip in clips) {
            val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip)
            if (clipDurMs <= 0L) continue
            val clipStartMs = cursorMs
            val clipEndMs = TimelineSanitizer.saturatingAdd(cursorMs, clipDurMs)
            cursorMs = clipEndMs

            val overlapStart = max(clipStartMs, rangeStartMs)
            val overlapEnd = min(clipEndMs, rangeEndMs)
            val overlapDur = overlapEnd - overlapStart
            if (overlapDur <= 0L) continue

            val localStartMs = overlapStart - clipStartMs
            val localEndMs = overlapEnd - clipStartMs
            val clippedStart = overlapStart > clipStartMs
            val clippedEnd = overlapEnd < clipEndMs

            result.add(
                sliceClipSpan(
                    clip = clip,
                    clipDurMs = clipDurMs,
                    localStartMs = localStartMs,
                    localEndMs = localEndMs,
                    newStartTimeMs = (overlapStart - rangeStartMs).coerceAtLeast(0L),
                    clippedStart = clippedStart,
                    clippedEnd = clippedEnd,
                ),
            )
        }
        return result
    }

    private fun slicePositionedTrack(
        clips: List<Clip>,
        rangeStartMs: Long,
        rangeEndMs: Long,
    ): List<Clip> {
        val result = ArrayList<Clip>(clips.size)
        for (clip in clips) {
            val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip)
            if (clipDurMs <= 0L) continue
            val clipStartMs = clip.startTimeMs.coerceAtLeast(0L)
            val clipEndMs = TimelineSanitizer.saturatingAdd(clipStartMs, clipDurMs)

            val overlapStart = max(clipStartMs, rangeStartMs)
            val overlapEnd = min(clipEndMs, rangeEndMs)
            val overlapDur = overlapEnd - overlapStart
            if (overlapDur <= 0L) continue

            val localStartMs = overlapStart - clipStartMs
            val localEndMs = overlapEnd - clipStartMs
            val clippedStart = overlapStart > clipStartMs
            val clippedEnd = overlapEnd < clipEndMs

            result.add(
                sliceClipSpan(
                    clip = clip,
                    clipDurMs = clipDurMs,
                    localStartMs = localStartMs,
                    localEndMs = localEndMs,
                    newStartTimeMs = (overlapStart - rangeStartMs).coerceAtLeast(0L),
                    clippedStart = clippedStart,
                    clippedEnd = clippedEnd,
                ),
            )
        }
        return result
    }

    private fun sliceClipSpan(
        clip: Clip,
        clipDurMs: Long,
        localStartMs: Long,
        localEndMs: Long,
        newStartTimeMs: Long,
        clippedStart: Boolean,
        clippedEnd: Boolean,
    ): Clip {
        val overlapDurMs = (localEndMs - localStartMs).coerceAtLeast(1L)
        val slicedEffects = clip.visualEffects?.let { fx ->
            val cleanIn = if (clippedStart) ClipTransition.NONE else fx.transitionIn
            val cleanInMs = if (clippedStart) 0L else fx.fadeInMs.coerceAtMost(overlapDurMs / 2L)
            val cleanOut = if (clippedEnd) ClipTransition.NONE else fx.transitionOut
            val cleanOutMs = if (clippedEnd) 0L else fx.fadeOutMs.coerceAtMost(overlapDurMs / 2L)
            fx.copy(
                transitionIn = cleanIn,
                fadeInMs = cleanInMs,
                transitionOut = cleanOut,
                fadeOutMs = cleanOutMs,
            )
        }
        val slicedKeyframes = if (clip.keyframes.isEmpty()) {
            emptyList()
        } else {
            val interior = clip.keyframes.mapNotNull { kf ->
                val absMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                    (kf.timeFraction * clipDurMs.toFloat()).toLong()
                } else {
                    kf.timeOffsetMs
                }
                val shifted = absMs - localStartMs
                if (shifted in 0L..overlapDurMs) {
                    kf.copy(
                        timeOffsetMs = shifted,
                        timeFraction = (shifted.toFloat() / overlapDurMs.toFloat()).coerceIn(0f, 1f),
                    )
                } else {
                    null
                }
            }.toMutableList()
            val hasBefore = clip.keyframes.any { kf ->
                val absMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                    (kf.timeFraction * clipDurMs.toFloat()).toLong()
                } else {
                    kf.timeOffsetMs
                }
                absMs < localStartMs
            }
            val hasAfter = clip.keyframes.any { kf ->
                val absMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                    (kf.timeFraction * clipDurMs.toFloat()).toLong()
                } else {
                    kf.timeOffsetMs
                }
                absMs > localEndMs
            }
            if (hasBefore && interior.none { it.timeOffsetMs == 0L }) {
                val startEval = KeyframeInterpolator.evaluateAtTime(
                    baseCenterX = clip.overlayCenterX,
                    baseCenterY = clip.overlayCenterY,
                    keyframes = clip.keyframes,
                    elapsedTime = localStartMs,
                    totalDuration = clipDurMs,
                )
                interior.add(
                    0,
                    OverlayKeyframe(
                        timeOffsetMs = 0L,
                        timeFraction = 0f,
                        centerX = startEval.centerX,
                        centerY = startEval.centerY,
                        scale = startEval.scale,
                        rotationDegrees = startEval.rotationDegrees,
                        opacity = startEval.opacity,
                    ),
                )
            }
            if (hasAfter && interior.none { it.timeOffsetMs == overlapDurMs }) {
                val endEval = KeyframeInterpolator.evaluateAtTime(
                    baseCenterX = clip.overlayCenterX,
                    baseCenterY = clip.overlayCenterY,
                    keyframes = clip.keyframes,
                    elapsedTime = localEndMs,
                    totalDuration = clipDurMs,
                )
                interior.add(
                    OverlayKeyframe(
                        timeOffsetMs = overlapDurMs,
                        timeFraction = 1f,
                        centerX = endEval.centerX,
                        centerY = endEval.centerY,
                        scale = endEval.scale,
                        rotationDegrees = endEval.rotationDegrees,
                        opacity = endEval.opacity,
                    ),
                )
            }
            interior.sortedBy { it.timeOffsetMs }
        }
        val slicedAudioEnhance = clip.audioEnhance?.let { enhance ->
            val sweep = enhance.muffledSweep
            if (sweep != null && sweep.isActive && sweep.mode != MuffledSweepMode.FULL && (localStartMs > 0L || clippedEnd)) {
                val shiftedStart = (sweep.startMs - localStartMs).coerceIn(0L, overlapDurMs)
                val shiftedEnd = (sweep.endMs - localStartMs).coerceIn(shiftedStart, overlapDurMs)
                val updatedSweep = if (shiftedEnd <= shiftedStart) {
                    sweep.copy(mode = MuffledSweepMode.OFF, startMs = 0L, endMs = 0L)
                } else {
                    sweep.copy(startMs = shiftedStart, endMs = shiftedEnd)
                }
                enhance.copy(muffledSweep = updatedSweep)
            } else {
                enhance
            }
        }

        val slicedAnimation = clip.animation?.let { anim ->
            anim.copy(
                inPreset = if (clippedStart) ClipInAnimation.NONE else anim.inPreset,
                outPreset = if (clippedEnd) ClipOutAnimation.NONE else anim.outPreset,
            ).sanitized(overlapDurMs).takeUnless { it.isIdentity }
        }

        if (clip.isStillImage || clip.mediaUri.isBlank()) {
            return clip.copy(
                startTimeMs = newStartTimeMs,
                durationMs = overlapDurMs,
                visualEffects = slicedEffects,
                animation = slicedAnimation,
                keyframes = slicedKeyframes,
                audioEnhance = slicedAudioEnhance,
                audioFadeInMs = if (clippedStart) 0L else clip.audioFadeInMs.coerceAtMost(overlapDurMs / 2L),
                audioFadeOutMs = if (clippedEnd) 0L else clip.audioFadeOutMs.coerceAtMost(overlapDurMs / 2L),
            )
        }

        val origTrimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val origTrimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val safeTrimStart = origTrimStart.coerceAtMost((origTrimEnd - 1L).coerceAtLeast(0L))
        val safeTrimEnd = origTrimEnd.coerceAtLeast(safeTrimStart + 1L)
        val sourceSpanMs = (safeTrimEnd - safeTrimStart).coerceAtLeast(1L)
        val speed = TimelineSanitizer.sanitizeSpeed(clip.playbackSpeed)

        val srcOffsetStart = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = localStartMs.coerceIn(0L, clipDurMs),
            sourceSpanMs = sourceSpanMs,
            baseSpeed = speed,
            preset = clip.speedRamp,
        )
        val srcOffsetEnd = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
            timelineOffsetMs = localEndMs.coerceIn(0L, clipDurMs),
            sourceSpanMs = sourceSpanMs,
            baseSpeed = speed,
            preset = clip.speedRamp,
        )
        val newTrimStart = (safeTrimStart + srcOffsetStart).coerceIn(safeTrimStart, safeTrimEnd - 1L)
        val newTrimEnd = (safeTrimStart + srcOffsetEnd).coerceIn(newTrimStart + 1L, safeTrimEnd)
        val flattenRamp = clip.speedRamp != SpeedRampPreset.NONE && (clippedStart || clippedEnd)
        val effectiveSpeed = if (flattenRamp) {
            ((newTrimEnd - newTrimStart).toFloat() / overlapDurMs.toFloat())
                .coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
        } else {
            clip.playbackSpeed
        }

        return clip.copy(
            startTimeMs = newStartTimeMs,
            durationMs = overlapDurMs,
            trimStartMs = newTrimStart,
            trimEndMs = newTrimEnd,
            playbackSpeed = effectiveSpeed,
            speedRamp = if (flattenRamp) SpeedRampPreset.NONE else clip.speedRamp,
            visualEffects = slicedEffects,
            animation = slicedAnimation,
            keyframes = slicedKeyframes,
            audioEnhance = slicedAudioEnhance,
            audioFadeInMs = if (clippedStart) 0L else clip.audioFadeInMs.coerceAtMost(overlapDurMs / 2L),
            audioFadeOutMs = if (clippedEnd) 0L else clip.audioFadeOutMs.coerceAtMost(overlapDurMs / 2L),
        )
    }
}
