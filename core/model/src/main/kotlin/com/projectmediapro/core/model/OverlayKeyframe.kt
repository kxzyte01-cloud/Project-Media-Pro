package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Serializable
enum class KeyframeEasing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    CUBIC_BEZIER,
}

enum class KeyframePresetId {
    NONE,
    FADE_IN_OUT,
    ZOOM_IN,
    SLIDE_UP,
    POP_SPIN,
    KEN_BURNS_ZOOM_IN,
    KEN_BURNS_ZOOM_OUT,
    KEN_BURNS_PAN_LEFT,
    KEN_BURNS_PAN_RIGHT,
    DRAMATIC_PUSH_IN,
    FLOATING_DRIFT,
}

@Serializable
data class OverlayKeyframe(
    val timeFraction: Float = 0f,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val scale: Float = DEFAULT_SCALE,
    val rotationDegrees: Float = 0f,
    val opacity: Float = DEFAULT_OPACITY,
    val easing: KeyframeEasing = KeyframeEasing.EASE_IN_OUT,
    val bezierX1: Float = 0.25f,
    val bezierY1: Float = 0.1f,
    val bezierX2: Float = 0.25f,
    val bezierY2: Float = 1.0f,
    val timeOffsetMs: Long = 0L,
) {
    fun sanitized(
        defaultCenterX: Float = 0.5f,
        defaultCenterY: Float = 0.5f,
    ): OverlayKeyframe {
        val safeDefaultX = sanitizeCoordinate(defaultCenterX, 0.5f)
        val safeDefaultY = sanitizeCoordinate(defaultCenterY, 0.5f)
        return OverlayKeyframe(
            timeFraction = sanitizeFinite(timeFraction, 0f).coerceIn(0f, 1f),
            centerX = sanitizeFinite(centerX, safeDefaultX).coerceIn(0f, 1f),
            centerY = sanitizeFinite(centerY, safeDefaultY).coerceIn(0f, 1f),
            scale = sanitizeFinite(scale, DEFAULT_SCALE).coerceIn(MIN_SCALE, MAX_SCALE),
            rotationDegrees = sanitizeFinite(rotationDegrees, 0f).coerceIn(MIN_ROTATION_DEG, MAX_ROTATION_DEG),
            opacity = sanitizeFinite(opacity, DEFAULT_OPACITY).coerceIn(0f, 1f),
            easing = easing,
            bezierX1 = sanitizeFinite(bezierX1, 0.25f).coerceIn(0f, 1f),
            bezierY1 = sanitizeFinite(bezierY1, 0.1f).coerceIn(-2f, 2f),
            bezierX2 = sanitizeFinite(bezierX2, 0.25f).coerceIn(0f, 1f),
            bezierY2 = sanitizeFinite(bezierY2, 1.0f).coerceIn(-2f, 2f),
            timeOffsetMs = timeOffsetMs.coerceAtLeast(0L),
        )
    }

    companion object {
        const val MIN_SCALE: Float = 0.25f
        const val DEFAULT_SCALE: Float = 1.0f
        const val MAX_SCALE: Float = 2.5f
        const val MIN_ROTATION_DEG: Float = -180f
        const val MAX_ROTATION_DEG: Float = 180f
        const val DEFAULT_OPACITY: Float = 1.0f
        const val MAX_KEYFRAMES_PER_CLIP: Int = 12

        fun sanitizeFinite(value: Float, fallback: Float): Float =
            if (value.isNaN() || value.isInfinite()) fallback else value

        fun sanitizeCoordinate(value: Float, fallback: Float = 0.5f): Float =
            sanitizeFinite(value, fallback).coerceIn(0f, 1f)
    }
}

data class ResolvedOverlayTransform(
    val centerX: Float,
    val centerY: Float,
    val scale: Float,
    val rotationDegrees: Float,
    val opacity: Float,
)

object KeyframeInterpolator {

    fun sanitizeList(
        keyframes: List<OverlayKeyframe>,
        defaultCenterX: Float = 0.5f,
        defaultCenterY: Float = 0.5f,
    ): List<OverlayKeyframe> {
        if (keyframes.isEmpty()) return emptyList()
        val safeX = OverlayKeyframe.sanitizeCoordinate(defaultCenterX, 0.5f)
        val safeY = OverlayKeyframe.sanitizeCoordinate(defaultCenterY, 0.5f)
        return keyframes
            .map { it.sanitized(safeX, safeY) }
            .sortedBy { it.timeFraction }
            .take(OverlayKeyframe.MAX_KEYFRAMES_PER_CLIP)
    }

    fun evaluateAtTime(
        baseCenterX: Float,
        baseCenterY: Float,
        keyframes: List<OverlayKeyframe>,
        elapsedTime: Long,
        totalDuration: Long,
    ): ResolvedOverlayTransform {
        val normalized = if (totalDuration > 0L && keyframes.any { it.timeOffsetMs > 0L && it.timeFraction == 0f }) {
            val durF = totalDuration.toFloat()
            keyframes.map { kf ->
                if (kf.timeOffsetMs > 0L && kf.timeFraction == 0f) {
                    kf.copy(timeFraction = (kf.timeOffsetMs.toFloat() / durF).coerceIn(0f, 1f))
                } else {
                    kf
                }
            }
        } else {
            keyframes
        }
        return evaluate(baseCenterX, baseCenterY, normalized, progressFor(elapsedTime, totalDuration))
    }

    fun evaluateSanitizedAtTime(
        baseCenterX: Float,
        baseCenterY: Float,
        sanitizedKeyframes: List<OverlayKeyframe>,
        elapsedTime: Long,
        totalDuration: Long,
    ): ResolvedOverlayTransform = evaluateSanitized(baseCenterX, baseCenterY, sanitizedKeyframes, progressFor(elapsedTime, totalDuration))

    fun evaluate(
        baseCenterX: Float,
        baseCenterY: Float,
        keyframes: List<OverlayKeyframe>,
        progress: Float,
    ): ResolvedOverlayTransform {
        val safeBaseX = OverlayKeyframe.sanitizeCoordinate(baseCenterX, 0.5f)
        val safeBaseY = OverlayKeyframe.sanitizeCoordinate(baseCenterY, 0.5f)
        if (keyframes.isEmpty()) return staticTransform(safeBaseX, safeBaseY)
        return evaluateSanitized(safeBaseX, safeBaseY, sanitizeList(keyframes, safeBaseX, safeBaseY), progress)
    }

    fun applyEasing(t: Float, frame: OverlayKeyframe): Float {
        val x = OverlayKeyframe.sanitizeFinite(t, 0f).coerceIn(0f, 1f)
        return when (frame.easing) {
            KeyframeEasing.CUBIC_BEZIER -> MotionCurves.cubicBezier(x, frame.bezierX1, frame.bezierY1, frame.bezierX2, frame.bezierY2)
            else -> applyEasing(x, frame.easing)
        }
    }

    fun evaluateSanitized(
        baseCenterX: Float,
        baseCenterY: Float,
        sanitizedKeyframes: List<OverlayKeyframe>,
        progress: Float,
    ): ResolvedOverlayTransform {
        if (sanitizedKeyframes.isEmpty()) {
            return staticTransform(
                OverlayKeyframe.sanitizeCoordinate(baseCenterX, 0.5f),
                OverlayKeyframe.sanitizeCoordinate(baseCenterY, 0.5f),
            )
        }
        val t = OverlayKeyframe.sanitizeFinite(progress, 0f).coerceIn(0f, 1f)
        val first = sanitizedKeyframes.first()
        if (sanitizedKeyframes.size == 1 || t <= first.timeFraction) return first.toResolved()
        val last = sanitizedKeyframes.last()
        if (t >= last.timeFraction) return last.toResolved()
        var prev = first
        for (i in 1 until sanitizedKeyframes.size) {
            val next = sanitizedKeyframes[i]
            if (t <= next.timeFraction) {
                val span = next.timeFraction - prev.timeFraction
                if (span <= 0.0001f) return next.toResolved()
                val rawAlpha = ((t - prev.timeFraction) / span).coerceIn(0f, 1f)
                val eased = applyEasing(rawAlpha, next)
                return ResolvedOverlayTransform(
                    centerX = lerp(prev.centerX, next.centerX, eased).coerceIn(0f, 1f),
                    centerY = lerp(prev.centerY, next.centerY, eased).coerceIn(0f, 1f),
                    scale = lerp(prev.scale, next.scale, eased).coerceIn(OverlayKeyframe.MIN_SCALE, OverlayKeyframe.MAX_SCALE),
                    rotationDegrees = lerp(prev.rotationDegrees, next.rotationDegrees, eased).coerceIn(OverlayKeyframe.MIN_ROTATION_DEG, OverlayKeyframe.MAX_ROTATION_DEG),
                    opacity = lerp(prev.opacity, next.opacity, eased).coerceIn(0f, 1f),
                )
            }
            prev = next
        }
        return last.toResolved()
    }

    fun applyEasing(t: Float, easing: KeyframeEasing): Float {
        val x = OverlayKeyframe.sanitizeFinite(t, 0f).coerceIn(0f, 1f)
        return when (easing) {
            KeyframeEasing.LINEAR -> x
            KeyframeEasing.EASE_IN -> MotionCurves.easeInCubic(x)
            KeyframeEasing.EASE_OUT -> MotionCurves.easeOutCubic(x)
            KeyframeEasing.CUBIC_BEZIER -> MotionCurves.cubicBezier(x, 0.16f, 1.0f, 0.3f, 1.0f)
            KeyframeEasing.EASE_IN_OUT -> MotionCurves.smoothstep(x)
        }
    }

    private fun progressFor(elapsedTime: Long, totalDuration: Long): Float =
        (elapsedTime.toFloat() / totalDuration.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)

    private fun staticTransform(centerX: Float, centerY: Float) = ResolvedOverlayTransform(
        centerX = centerX,
        centerY = centerY,
        scale = OverlayKeyframe.DEFAULT_SCALE,
        rotationDegrees = 0f,
        opacity = OverlayKeyframe.DEFAULT_OPACITY,
    )

    private fun OverlayKeyframe.toResolved() = ResolvedOverlayTransform(
        centerX = centerX,
        centerY = centerY,
        scale = scale,
        rotationDegrees = rotationDegrees,
        opacity = opacity,
    )

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

object KeyframePresets {

    fun build(preset: KeyframePresetId, centerX: Float = 0.5f, centerY: Float = 0.5f): List<OverlayKeyframe> {
        val x = OverlayKeyframe.sanitizeCoordinate(centerX, 0.5f)
        val y = OverlayKeyframe.sanitizeCoordinate(centerY, 0.5f)
        return when (preset) {
            KeyframePresetId.NONE -> emptyList()
            KeyframePresetId.FADE_IN_OUT -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, opacity = 0f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.18f, centerX = x, centerY = y, opacity = 1f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.82f, centerX = x, centerY = y, opacity = 1f, easing = KeyframeEasing.LINEAR),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, opacity = 0f, easing = KeyframeEasing.EASE_IN),
            )
            KeyframePresetId.ZOOM_IN -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, scale = 0.65f, opacity = 0f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.25f, centerX = x, centerY = y, scale = 1.0f, opacity = 1f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, scale = 1.08f, opacity = 1f, easing = KeyframeEasing.LINEAR),
            )
            KeyframePresetId.SLIDE_UP -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = (y + 0.14f).coerceIn(0f, 1f), opacity = 0f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.25f, centerX = x, centerY = y, opacity = 1f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, opacity = 1f, easing = KeyframeEasing.LINEAR),
            )
            KeyframePresetId.POP_SPIN -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, scale = 0.45f, rotationDegrees = -14f, opacity = 0f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.22f, centerX = x, centerY = y, scale = 1.06f, rotationDegrees = 2f, opacity = 1f, easing = KeyframeEasing.EASE_OUT),
                OverlayKeyframe(timeFraction = 0.36f, centerX = x, centerY = y, scale = 1.0f, rotationDegrees = 0f, opacity = 1f, easing = KeyframeEasing.EASE_IN_OUT),
            )
            KeyframePresetId.KEN_BURNS_ZOOM_IN -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, scale = 1.0f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, scale = 1.22f, easing = KeyframeEasing.EASE_IN_OUT),
            )
            KeyframePresetId.KEN_BURNS_ZOOM_OUT -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, scale = 1.22f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, scale = 1.0f, easing = KeyframeEasing.EASE_IN_OUT),
            )
            KeyframePresetId.KEN_BURNS_PAN_LEFT -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = 0.57f, centerY = y, scale = 1.16f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = 0.43f, centerY = y, scale = 1.16f, easing = KeyframeEasing.EASE_IN_OUT),
            )
            KeyframePresetId.KEN_BURNS_PAN_RIGHT -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = 0.43f, centerY = y, scale = 1.16f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = 0.57f, centerY = y, scale = 1.16f, easing = KeyframeEasing.EASE_IN_OUT),
            )
            KeyframePresetId.DRAMATIC_PUSH_IN -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = x, centerY = y, scale = 1.0f, easing = KeyframeEasing.EASE_IN),
                OverlayKeyframe(timeFraction = 1f, centerX = x, centerY = y, scale = 1.38f, easing = KeyframeEasing.EASE_OUT),
            )
            KeyframePresetId.FLOATING_DRIFT -> listOf(
                OverlayKeyframe(timeFraction = 0f, centerX = (x - 0.03f).coerceIn(0f, 1f), centerY = (y + 0.02f).coerceIn(0f, 1f), scale = 1.08f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 0.5f, centerX = (x + 0.03f).coerceIn(0f, 1f), centerY = (y - 0.02f).coerceIn(0f, 1f), scale = 1.12f, easing = KeyframeEasing.EASE_IN_OUT),
                OverlayKeyframe(timeFraction = 1f, centerX = (x - 0.02f).coerceIn(0f, 1f), centerY = (y + 0.01f).coerceIn(0f, 1f), scale = 1.08f, easing = KeyframeEasing.EASE_IN_OUT),
            )
        }
    }

    fun matchingPreset(
        keyframes: List<OverlayKeyframe>,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
    ): KeyframePresetId = KeyframePresetId.entries.firstOrNull { preset ->
        preset != KeyframePresetId.NONE && build(preset, centerX, centerY) == keyframes
    } ?: KeyframePresetId.NONE
}

object VideoKeyframeCoverage {
    data class ClampedTransform(
        val scale: Float,
        val translationX: Float,
        val translationY: Float,
    )

    fun clamp(
        scale: Float,
        rotationDegrees: Float,
        translationX: Float,
        translationY: Float,
    ): ClampedTransform {
        val safeScale = OverlayKeyframe.sanitizeFinite(scale, OverlayKeyframe.DEFAULT_SCALE)
        val safeRotation = OverlayKeyframe.sanitizeFinite(rotationDegrees, 0f)
            .coerceIn(OverlayKeyframe.MIN_ROTATION_DEG, OverlayKeyframe.MAX_ROTATION_DEG)
        val safeTx = OverlayKeyframe.sanitizeFinite(translationX, 0f)
        val safeTy = OverlayKeyframe.sanitizeFinite(translationY, 0f)
        val radians = safeRotation * (PI.toFloat() / 180f)
        val cover = (abs(cos(radians)) + abs(sin(radians))).coerceAtLeast(1f)
        val effectiveScale = maxOf(safeScale, cover).coerceAtMost(OverlayKeyframe.MAX_SCALE)
        val maxTranslation = (effectiveScale / cover - 1f).coerceAtLeast(0f)
        return ClampedTransform(
            scale = effectiveScale,
            translationX = safeTx.coerceIn(-maxTranslation, maxTranslation),
            translationY = safeTy.coerceIn(-maxTranslation, maxTranslation),
        )
    }
}
