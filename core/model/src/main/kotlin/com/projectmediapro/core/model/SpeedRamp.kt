package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import java.math.BigInteger

@Serializable
enum class SpeedRampPreset {
    NONE,
    MONTAGE,
    HERO,
    BULLET,
    FLASH_IN,
    JUMP_CUT,
}

object SpeedRampEvaluator {

    private val MONTAGE_CURVE = floatArrayOf(2.2f, 1.8f, 0.9f, 0.45f, 0.45f, 0.9f, 1.5f, 1.8f)
    private val HERO_CURVE = floatArrayOf(1.8f, 1.4f, 0.7f, 0.35f, 0.35f, 0.7f, 1.6f, 2.0f)
    private val BULLET_CURVE = floatArrayOf(1.6f, 1.2f, 0.5f, 0.30f, 0.30f, 0.5f, 1.0f, 1.3f)
    private val FLASH_IN_CURVE = floatArrayOf(2.6f, 2.0f, 1.3f, 0.95f, 0.85f, 0.85f, 0.9f, 1.0f)
    private val JUMP_CUT_CURVE = floatArrayOf(2.0f, 0.55f, 2.0f, 0.55f, 2.0f, 0.55f, 1.8f, 0.7f)

    fun segmentSpeeds(preset: SpeedRampPreset): FloatArray = when (preset) {
        SpeedRampPreset.NONE -> floatArrayOf(Clip.DEFAULT_PLAYBACK_SPEED)
        SpeedRampPreset.MONTAGE -> MONTAGE_CURVE.copyOf()
        SpeedRampPreset.HERO -> HERO_CURVE.copyOf()
        SpeedRampPreset.BULLET -> BULLET_CURVE.copyOf()
        SpeedRampPreset.FLASH_IN -> FLASH_IN_CURVE.copyOf()
        SpeedRampPreset.JUMP_CUT -> JUMP_CUT_CURVE.copyOf()
    }

    fun speedAt(
        preset: SpeedRampPreset,
        sourceTimeUs: Long,
        sourceDurationUs: Long,
    ): Float {
        if (preset == SpeedRampPreset.NONE || sourceDurationUs <= 0L) {
            return Clip.DEFAULT_PLAYBACK_SPEED
        }
        val speeds = segmentSpeeds(preset)
        val clampedUs = sourceTimeUs.coerceIn(0L, sourceDurationUs)
        val index = BigInteger.valueOf(clampedUs)
            .multiply(BigInteger.valueOf(speeds.size.toLong()))
            .divide(BigInteger.valueOf(sourceDurationUs))
            .toInt()
            .coerceIn(0, speeds.lastIndex)
        return speeds[index].coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
    }

    fun nextChangeTimeUs(
        preset: SpeedRampPreset,
        sourceTimeUs: Long,
        sourceDurationUs: Long,
    ): Long {
        if (preset == SpeedRampPreset.NONE || sourceDurationUs <= 0L) return -1L
        val speeds = segmentSpeeds(preset)
        if (speeds.size <= 1) return -1L
        val clampedUs = sourceTimeUs.coerceIn(0L, sourceDurationUs)
        val currentIndex = BigInteger.valueOf(clampedUs)
            .multiply(BigInteger.valueOf(speeds.size.toLong()))
            .divide(BigInteger.valueOf(sourceDurationUs))
            .toInt()
            .coerceIn(0, speeds.lastIndex)
        val nextIndex = currentIndex + 1
        if (nextIndex >= speeds.size) return -1L
        val nextTimeUs = BigInteger.valueOf(sourceDurationUs)
            .multiply(BigInteger.valueOf(nextIndex.toLong()))
            .divide(BigInteger.valueOf(speeds.size.toLong()))
            .toLongExactCompat()
        return if (nextTimeUs > clampedUs) nextTimeUs else -1L
    }

    fun scaledDurationMs(
        sourceSpanMs: Long,
        baseSpeed: Float,
        preset: SpeedRampPreset,
    ): Long {
        if (sourceSpanMs <= 0L) return 0L
        val sourceRational = RationalTime.fromMilliseconds(sourceSpanMs)
        if (preset == SpeedRampPreset.NONE) {
            val safeSpeed = TimelineSanitizer.sanitizeSpeed(baseSpeed)
            if (safeSpeed == Clip.DEFAULT_PLAYBACK_SPEED) return sourceSpanMs
            return (sourceRational / RationalTime.fromSpeed(safeSpeed)).toMilliseconds().coerceAtLeast(1L)
        }
        val speeds = segmentSpeeds(preset)
        val segSource = sourceRational / RationalTime.of(speeds.size.toLong())
        var total = RationalTime.ZERO
        for (s in speeds) {
            val clamped = s.coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
            total += segSource / RationalTime.fromSpeed(clamped)
        }
        return total.toMilliseconds().coerceAtLeast(1L)
    }

    fun timelineOffsetToSourceOffsetMs(
        timelineOffsetMs: Long,
        sourceSpanMs: Long,
        baseSpeed: Float,
        preset: SpeedRampPreset,
    ): Long {
        if (sourceSpanMs <= 0L || timelineOffsetMs <= 0L) return 0L
        val timelineRational = RationalTime.fromMilliseconds(timelineOffsetMs)
        if (preset == SpeedRampPreset.NONE) {
            val safeSpeed = TimelineSanitizer.sanitizeSpeed(baseSpeed)
            return (timelineRational * RationalTime.fromSpeed(safeSpeed))
                .toMilliseconds()
                .coerceIn(0L, sourceSpanMs)
        }
        val speeds = segmentSpeeds(preset)
        val segSource = RationalTime.fromMilliseconds(sourceSpanMs) / RationalTime.of(speeds.size.toLong())
        var remainingTimeline = timelineRational
        var accumulatedSource = RationalTime.ZERO
        for (s in speeds) {
            val clamped = s.coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
            val speedRational = RationalTime.fromSpeed(clamped)
            val segTimeline = segSource / speedRational
            if (remainingTimeline <= segTimeline) {
                accumulatedSource += remainingTimeline * speedRational
                return accumulatedSource.toMilliseconds().coerceIn(0L, sourceSpanMs)
            }
            remainingTimeline -= segTimeline
            accumulatedSource += segSource
        }
        return sourceSpanMs
    }

    fun sourceOffsetToTimelineOffsetMs(
        sourceOffsetMs: Long,
        sourceSpanMs: Long,
        baseSpeed: Float,
        preset: SpeedRampPreset,
    ): Long {
        if (sourceSpanMs <= 0L || sourceOffsetMs <= 0L) return 0L
        val clampedSource = sourceOffsetMs.coerceIn(0L, sourceSpanMs)
        val sourceOffsetRational = RationalTime.fromMilliseconds(clampedSource)
        if (preset == SpeedRampPreset.NONE) {
            val safeSpeed = TimelineSanitizer.sanitizeSpeed(baseSpeed)
            return (sourceOffsetRational / RationalTime.fromSpeed(safeSpeed))
                .toMilliseconds()
                .coerceAtLeast(0L)
        }
        val speeds = segmentSpeeds(preset)
        val segSource = RationalTime.fromMilliseconds(sourceSpanMs) / RationalTime.of(speeds.size.toLong())
        var remainingSource = sourceOffsetRational
        var accumulatedTimeline = RationalTime.ZERO
        for (s in speeds) {
            val clamped = s.coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
            val speedRational = RationalTime.fromSpeed(clamped)
            if (remainingSource <= segSource) {
                accumulatedTimeline += remainingSource / speedRational
                return accumulatedTimeline.toMilliseconds().coerceAtLeast(0L)
            }
            remainingSource -= segSource
            accumulatedTimeline += segSource / speedRational
        }
        return accumulatedTimeline.toMilliseconds().coerceAtLeast(0L)
    }
}
