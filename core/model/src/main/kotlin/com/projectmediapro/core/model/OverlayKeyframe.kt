package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class KeyframeEasing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    CUBIC_BEZIER,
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
        val totalRational = RationalTime.fromMilliseconds(totalDuration.coerceAtLeast(1L))
        val normalized = if (totalDuration > 0L && keyframes.any { it.timeOffsetMs > 0L }) {
            keyframes.map { kf ->
                if (kf.timeOffsetMs > 0L) {
                    val clampedMs = kf.timeOffsetMs.coerceIn(0L, totalDuration)
                    val frac = RationalTime.fromMilliseconds(clampedMs).toFractionOf(totalRational).coerceIn(0f, 1f)
                    kf.copy(timeFraction = frac)
                } else {
                    kf
                }
            }
        } else {
            keyframes
        }
        val progress = if (totalDuration <= 0L) {
            0f
        } else {
            RationalTime.fromMilliseconds(elapsedTime.coerceIn(0L, totalDuration))
                .toFractionOf(totalRational)
                .coerceIn(0f, 1f)
        }
        return evaluate(baseCenterX, baseCenterY, normalized, progress)
    }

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

