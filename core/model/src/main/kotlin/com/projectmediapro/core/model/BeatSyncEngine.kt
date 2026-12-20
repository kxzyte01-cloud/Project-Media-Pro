package com.projectmediapro.core.model

import kotlin.math.roundToLong

object BeatSyncEngine {
    const val DEFAULT_MAGNETIC_WINDOW_MS: Long = 180L
    private const val DEDUP_WINDOW_MS: Long = 120L

    fun addMarker(project: Project, marker: BeatMarker): Project {
        val safe = marker.sanitized()
        val existingIndex = project.beatMarkers.indexOfFirst { kotlin.math.abs(it.timeMs - safe.timeMs) <= DEDUP_WINDOW_MS }
        val updated = if (existingIndex >= 0) {
            val existing = project.beatMarkers[existingIndex]
            val merged = existing.copy(effect = if (safe.effect != BeatEffectKind.NONE) safe.effect else existing.effect, durationMs = safe.durationMs, intensity = safe.intensity, strength = safe.strength)
            project.beatMarkers.toMutableList().apply { set(existingIndex, merged) }
        } else {
            (project.beatMarkers + safe).sortedBy { it.timeMs }
        }
        return project.copy(beatMarkers = updated)
    }

    fun replaceMarkers(project: Project, markers: List<BeatMarker>): Project =
        project.copy(beatMarkers = markers.map { it.sanitized() }.sortedBy { it.timeMs })

    fun removeMarker(project: Project, markerId: String): Project {
        val filtered = project.beatMarkers.filterNot { it.id == markerId }
        return if (filtered.size == project.beatMarkers.size) project else project.copy(beatMarkers = filtered)
    }

    fun clearMarkers(project: Project): Project =
        if (project.beatMarkers.isEmpty()) project else project.copy(beatMarkers = emptyList())

    fun setSoundReactiveEnabled(project: Project, enabled: Boolean): Project =
        if (project.soundReactiveEnabled == enabled) project else project.copy(soundReactiveEnabled = enabled)

    fun boundaryAlignmentDeviationMs(project: Project, boundaryMs: Long, windowMs: Long = DEFAULT_MAGNETIC_WINDOW_MS): Long? {
        if (project.beatMarkers.isEmpty()) return null
        val nearest = project.beatMarkers.minByOrNull { kotlin.math.abs(it.timeMs - boundaryMs) } ?: return null
        val deviation = nearest.timeMs - boundaryMs
        return if (kotlin.math.abs(deviation) <= windowMs) deviation else null
    }

    fun autoSplitOnBeats(project: Project, idProvider: () -> String): Project {
        if (project.beatMarkers.isEmpty()) return project
        var working = project
        val sortedTimes = project.beatMarkers.map { it.timeMs }.distinct().sorted()
        for (beatMs in sortedTimes) {
            val clips = working.videoClips()
            var cursorMs = 0L
            var splitPerformed = false
            var i = 0
            while (i < clips.size && !splitPerformed) {
                val clip = clips[i]
                val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip)
                val clipEndMs = cursorMs + clipDurMs
                if (beatMs > cursorMs && beatMs < clipEndMs && !clip.isStillImage) {
                    val offsetTimelineMs = beatMs - cursorMs
                    val sourceOffsetMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(offsetTimelineMs, TimelineSanitizer.effectiveSourceSpanMs(clip), clip.playbackSpeed, clip.speedRamp)
                    val candidate = VideoTrackEngine.splitClip(working, clip.id, sourceOffsetMs, idProvider())
                    if (candidate != working) { working = candidate; splitPerformed = true }
                }
                cursorMs = clipEndMs
                i++
            }
        }
        return working
    }

    fun snapCutsToBeats(project: Project, windowMs: Long = DEFAULT_MAGNETIC_WINDOW_MS): Project {
        val window = windowMs.coerceIn(20L, 1_000L)
        val trackIndex = project.tracks.indexOfFirst { it.type == TrackType.VIDEO }
        if (trackIndex < 0 || project.beatMarkers.isEmpty()) return project
        val clips = project.tracks[trackIndex].clips
        if (clips.isEmpty()) return project
        val beatTimes = project.beatMarkers.map { it.timeMs }.distinct().sorted()
        if (beatTimes.isEmpty()) return project
        val adjusted = clips.toMutableList()
        var changed = false
        var cursorMs = 0L
        for (clipIndex in 0 until adjusted.lastIndex) {
            val clip = adjusted[clipIndex]
            val boundaryMs = cursorMs + TimelineSanitizer.effectiveDurationMs(clip)
            val deviation = nearestBeatDeviation(beatTimes, boundaryMs, window)
            if (deviation != null && deviation != 0L) {
                val nextClip = adjusted[clipIndex + 1]
                if (!clip.isStillImage && !nextClip.isStillImage) {
                    if (deviation > 0L) {
                        val prevResult = adjustClipEnd(clip, extendMs = deviation)
                        val nextResult = if (prevResult != null) adjustClipStart(nextClip, trimMs = deviation) else null
                        if (prevResult != null && nextResult != null && TimelineSanitizer.effectiveDurationMs(nextResult) >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                            adjusted[clipIndex] = prevResult; adjusted[clipIndex + 1] = nextResult; changed = true
                        }
                    } else {
                        val shrinkMs = -deviation
                        val prevResult = adjustClipEnd(clip, extendMs = -shrinkMs)
                        val nextResult = if (prevResult != null) adjustClipStart(nextClip, trimMs = -shrinkMs) else null
                        if (prevResult != null && nextResult != null && TimelineSanitizer.effectiveDurationMs(prevResult) >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                            adjusted[clipIndex] = prevResult; adjusted[clipIndex + 1] = nextResult; changed = true
                        }
                    }
                }
            }
            cursorMs += TimelineSanitizer.effectiveDurationMs(adjusted[clipIndex])
        }
        val lastIdx = adjusted.lastIndex
        val lastClip = adjusted[lastIdx]
        cursorMs += TimelineSanitizer.effectiveDurationMs(lastClip)
        if (!lastClip.isStillImage) {
            val endDeviation = nearestBeatDeviation(beatTimes, cursorMs, window)
            if (endDeviation != null && endDeviation != 0L) {
                val snappedLast = adjustClipEnd(lastClip, extendMs = endDeviation)
                if (snappedLast != null && TimelineSanitizer.effectiveDurationMs(snappedLast) >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                    adjusted[lastIdx] = snappedLast
                    changed = true
                }
            }
        }
        if (!changed) return project
        return TrackMutations.updateTrack(project, trackIndex, adjusted)
    }

    private fun nearestBeatDeviation(beatTimes: List<Long>, boundaryMs: Long, windowMs: Long): Long? {
        var best: Long? = null
        var bestAbs = Long.MAX_VALUE
        for (beat in beatTimes) {
            val d = beat - boundaryMs
            if (d == Long.MIN_VALUE) continue
            val a = if (d < 0L) -d else d
            if (a <= windowMs && a < bestAbs) { best = d; bestAbs = a }
        }
        return best
    }

    private fun sourceSpanDeltaForTimelineDelta(clip: Clip, currentSpanMs: Long, deltaTimelineMs: Long): Long? {
        if (currentSpanMs <= 0L || deltaTimelineMs == 0L) return null
        val currentTimelineMs = SpeedRampEvaluator.scaledDurationMs(currentSpanMs, clip.playbackSpeed, clip.speedRamp)
        val targetTimelineMs = currentTimelineMs + deltaTimelineMs
        if (targetTimelineMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        val targetSpanMs = if (clip.speedRamp == SpeedRampPreset.NONE) {
            val safeSpeed = TimelineSanitizer.sanitizeSpeed(clip.playbackSpeed)
            (targetTimelineMs.toDouble() * safeSpeed.toDouble()).roundToLong()
        } else {
            val speeds = SpeedRampEvaluator.segmentSpeeds(clip.speedRamp)
            var inverseSpeedSum = 0.0
            for (s in speeds) {
                inverseSpeedSum += 1.0 / s.coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED).toDouble()
            }
            val durationPerSourceMs = inverseSpeedSum / speeds.size.toDouble()
            (targetTimelineMs.toDouble() / durationPerSourceMs).roundToLong()
        }
        return targetSpanMs - currentSpanMs
    }

    private fun adjustClipEnd(clip: Clip, extendMs: Long): Clip? {
        if (extendMs == 0L) return null
        val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
        val currentEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val currentStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val currentSpanMs = currentEnd - currentStart
        val signedDeltaSourceMs = sourceSpanDeltaForTimelineDelta(clip, currentSpanMs, extendMs) ?: return null
        val newEnd = currentEnd + signedDeltaSourceMs
        if (extendMs > 0L && (newEnd > sourceDurationMs || newEnd <= currentEnd)) return null
        if (extendMs < 0L && newEnd >= currentEnd) return null
        if (newEnd <= currentStart || newEnd - currentStart < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        val newTimelineMs = SpeedRampEvaluator.scaledDurationMs(newEnd - currentStart, clip.playbackSpeed, clip.speedRamp)
        if (newTimelineMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        return clip.copy(durationMs = newTimelineMs, trimEndMs = newEnd, sourceDurationMs = sourceDurationMs, visualEffects = clip.visualEffects?.sanitized(newTimelineMs)?.takeUnless { it.isIdentity })
    }

    private fun adjustClipStart(clip: Clip, trimMs: Long): Clip? {
        if (trimMs == 0L) return null
        val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
        val currentStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val currentEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val currentSpanMs = currentEnd - currentStart
        val signedDeltaSpanMs = sourceSpanDeltaForTimelineDelta(clip, currentSpanMs, -trimMs) ?: return null
        val newStart = currentStart - signedDeltaSpanMs
        if (trimMs < 0L && (newStart < 0L || newStart >= currentStart)) return null
        if (trimMs > 0L && newStart <= currentStart) return null
        if (newStart >= currentEnd || currentEnd - newStart < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        val newTimelineMs = SpeedRampEvaluator.scaledDurationMs(currentEnd - newStart, clip.playbackSpeed, clip.speedRamp)
        if (newTimelineMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        return clip.copy(durationMs = newTimelineMs, trimStartMs = newStart, sourceDurationMs = sourceDurationMs, visualEffects = clip.visualEffects?.sanitized(newTimelineMs)?.takeUnless { it.isIdentity })
    }
}
