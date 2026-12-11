package com.projectmediapro.core.model

import kotlin.math.abs
import kotlin.math.roundToLong

object TimelineSanitizer {
    const val MIN_CLIP_DURATION_MS: Long = 500L
    const val AUDIO_SPLIT_MIN_HALF_MS: Long = 100L
    const val DEFAULT_OVERLAY_DURATION_MS: Long = 5_000L
    const val DEFAULT_TEXT_DURATION_MS: Long = 4_000L
    const val DEFAULT_FREEZE_DURATION_MS: Long = 3_000L
    const val MAX_FREEZE_DURATION_MS: Long = 10_000L
    const val DEFAULT_STILL_IMAGE_DURATION_MS: Long = 5_000L
    const val MAX_STILL_IMAGE_DURATION_MS: Long = 3_600_000L

    private const val SPEED_EPSILON: Float = 0.001f

    fun saturatingAdd(a: Long, b: Long): Long {
        val safeA = a.coerceAtLeast(0L)
        val safeB = b.coerceAtLeast(0L)
        return if (safeA > Long.MAX_VALUE - safeB) Long.MAX_VALUE else safeA + safeB
    }

    fun videoDurationMs(project: Project): Long {
        var total = 0L
        for (clip in project.videoClips()) {
            total = saturatingAdd(total, effectiveDurationMs(clip))
        }
        return total
    }

    fun sanitizeVolume(volume: Float): Float =
        if (volume.isNaN() || volume.isInfinite()) 1.0f else volume.coerceIn(0f, 1f)

    fun sanitizeAudioBoost(boost: Float): Float =
        if (boost.isNaN() || boost.isInfinite()) {
            Clip.DEFAULT_AUDIO_BOOST
        } else {
            boost.coerceIn(Clip.DEFAULT_AUDIO_BOOST, Clip.MAX_AUDIO_BOOST)
        }

    fun sanitizeAudioFadeMs(fadeMs: Long, clipDurationMs: Long): Long {
        val maxFade = (clipDurationMs / 2L).coerceIn(0L, Clip.MAX_AUDIO_FADE_MS)
        return fadeMs.coerceIn(0L, maxFade)
    }

    fun sanitizeSpeed(speed: Float): Float {
        if (speed.isNaN() || speed.isInfinite() || speed <= 0f) {
            return Clip.DEFAULT_PLAYBACK_SPEED
        }
        val clamped = speed.coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
        return if (abs(clamped - Clip.DEFAULT_PLAYBACK_SPEED) < SPEED_EPSILON) {
            Clip.DEFAULT_PLAYBACK_SPEED
        } else {
            clamped
        }
    }

    fun normalizeRotationDegrees(degrees: Int): Int {
        val mod = ((degrees % 360) + 360) % 360
        return ((mod + 45) / 90 * 90) % 360
    }

    fun effectiveSpeed(clip: Clip): Float = sanitizeSpeed(clip.playbackSpeed)

    fun effectiveSourceDurationMs(clip: Clip): Long =
        if (clip.sourceDurationMs > 0L) {
            clip.sourceDurationMs
        } else {
            maxOf(clip.trimEndMs, clip.durationMs).coerceAtLeast(0L)
        }

    fun effectiveTrimStartMs(clip: Clip): Long = clip.trimStartMs.coerceAtLeast(0L)

    fun effectiveTrimEndMs(clip: Clip): Long {
        val sourceDurationMs = effectiveSourceDurationMs(clip)
        val startMs = effectiveTrimStartMs(clip).coerceAtMost(sourceDurationMs)
        return if (clip.trimEndMs > startMs) {
            clip.trimEndMs.coerceAtMost(sourceDurationMs)
        } else {
            saturatingAdd(startMs, clip.durationMs.coerceAtLeast(0L)).coerceAtMost(sourceDurationMs)
        }
    }

    fun effectiveSourceSpanMs(clip: Clip): Long =
        if (clip.trimStartMs >= 0L && clip.trimEndMs > clip.trimStartMs) {
            val clampedEnd = if (clip.sourceDurationMs > 0L) {
                clip.trimEndMs.coerceAtMost(clip.sourceDurationMs)
            } else {
                clip.trimEndMs
            }
            (clampedEnd - clip.trimStartMs).coerceAtLeast(0L)
        } else {
            clip.durationMs.coerceAtLeast(0L)
        }

    fun scaledDurationMs(sourceSpanMs: Long, speed: Float): Long {
        if (sourceSpanMs <= 0L) return 0L
        val safeSpeed = sanitizeSpeed(speed)
        if (safeSpeed == Clip.DEFAULT_PLAYBACK_SPEED) return sourceSpanMs
        return (sourceSpanMs.toDouble() / safeSpeed.toDouble()).roundToLong().coerceAtLeast(1L)
    }

    fun effectiveDurationMs(clip: Clip): Long {
        if (clip.isStillImage) return clip.durationMs.coerceAtLeast(0L)
        val sourceSpanMs = effectiveSourceSpanMs(clip)
        return SpeedRampEvaluator.scaledDurationMs(sourceSpanMs, clip.playbackSpeed, clip.speedRamp)
    }

    fun isClipTrimmed(clip: Clip): Boolean {
        val sourceDurationMs = effectiveSourceDurationMs(clip)
        val hasValidTrimRange = clip.trimStartMs >= 0L && clip.trimEndMs > clip.trimStartMs
        return hasValidTrimRange && (clip.trimStartMs > 0L || clip.trimEndMs < sourceDurationMs)
    }

    fun resolvedTrimBounds(clip: Clip): Pair<Long, Long> =
        if (isClipTrimmed(clip)) effectiveTrimStartMs(clip) to effectiveTrimEndMs(clip) else 0L to 0L

    fun canTrimClip(clip: Clip): Boolean =
        !clip.isStillImage && effectiveSourceDurationMs(clip) >= MIN_CLIP_DURATION_MS

    fun canSplitClip(clip: Clip): Boolean =
        !clip.isStillImage && effectiveSourceSpanMs(clip) >= MIN_CLIP_DURATION_MS * 2L

    fun repositionSequential(clips: List<Clip>): List<Clip> {
        var nextStartMs = 0L
        return clips.map { clip ->
            val positioned = clip.copy(startTimeMs = nextStartMs)
            nextStartMs = saturatingAdd(nextStartMs, effectiveDurationMs(clip))
            positioned
        }
    }

    fun latestClipEndMs(tracks: List<Track>): Long =
        tracks.asSequence()
            .flatMap { it.clips.asSequence() }
            .maxOfOrNull { saturatingAdd(it.startTimeMs.coerceAtLeast(0L), effectiveDurationMs(it)) }
            ?: 0L

    fun sanitizeOverlayTransform(
        centerX: Float,
        centerY: Float,
        widthFraction: Float,
        defaultCenterX: Float,
        defaultCenterY: Float,
        defaultWidthFraction: Float,
    ): Triple<Float, Float, Float> {
        val clampedX = if (centerX.isNaN() || centerX.isInfinite()) defaultCenterX else centerX.coerceIn(0f, 1f)
        val clampedY = if (centerY.isNaN() || centerY.isInfinite()) defaultCenterY else centerY.coerceIn(0f, 1f)
        val clampedWidth = if (widthFraction.isNaN() || widthFraction.isInfinite()) {
            defaultWidthFraction
        } else {
            widthFraction.coerceIn(Clip.MIN_OVERLAY_WIDTH_FRACTION, Clip.MAX_OVERLAY_WIDTH_FRACTION)
        }
        return Triple(clampedX, clampedY, clampedWidth)
    }

    fun clampTimedRange(
        totalTimelineMs: Long,
        startTimeMs: Long,
        durationMs: Long,
    ): Pair<Long, Long> {
        if (totalTimelineMs < MIN_CLIP_DURATION_MS) {
            return startTimeMs.coerceAtLeast(0L) to durationMs.coerceAtLeast(MIN_CLIP_DURATION_MS)
        }
        val maxStartMs = (totalTimelineMs - MIN_CLIP_DURATION_MS).coerceAtLeast(0L)
        val clampedStartMs = startTimeMs.coerceIn(0L, maxStartMs)
        val maxDurationMs = (totalTimelineMs - clampedStartMs).coerceAtLeast(MIN_CLIP_DURATION_MS)
        val clampedDurationMs = durationMs.coerceIn(MIN_CLIP_DURATION_MS, maxDurationMs)
        return clampedStartMs to clampedDurationMs
    }

    fun hasClipId(project: Project, clipId: String): Boolean =
        project.tracks.any { track -> track.clips.any { it.id == clipId } }
}
