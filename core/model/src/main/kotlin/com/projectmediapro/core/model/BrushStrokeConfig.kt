package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class BrushStyle(val displayName: String) {
    MARKER("Marker"),
    CALLIGRAPHY("Calligraphy"),
    HIGHLIGHTER("Highlighter"),
    NEON_GLOW("Neon Glow"),
}

@Serializable
enum class BrushDrawMode(val displayName: String) {
    STATIC("Static"),
    DRAW_ON("Draw On"),
    DRAW_ON_LOOP("Loop Draw"),
}

/**
 * Single captured touch/stylus point in normalized `[0..1]` overlay canvas coordinates.
 */
@Serializable
data class BrushStrokePoint(
    val x: Float,
    val y: Float,
    val timeSec: Float = 0f,
    val pressure: Float = 0.5f,
) {
    fun sanitized(): BrushStrokePoint = copy(
        x = if (x.isFinite()) x.coerceIn(-0.5f, 1.5f) else 0.5f,
        y = if (y.isFinite()) y.coerceIn(-0.5f, 1.5f) else 0.5f,
        timeSec = if (timeSec.isFinite()) timeSec.coerceAtLeast(0f) else 0f,
        pressure = if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0.5f,
    )
}

/**
 * One freehand brush stroke with style, color, thickness, opacity, and spring stabilization.
 */
@Serializable
data class BrushStrokePath(
    val points: List<BrushStrokePoint> = emptyList(),
    val style: BrushStyle = BrushStyle.MARKER,
    val colorArgb: Long = 0xFFFF3B30L,
    val sizeFraction: Float = 0.024f,
    val opacity: Float = 1f,
    val smoothing: Float = 0.65f,
) {
    fun sanitized(): BrushStrokePath {
        val capped = points.take(MAX_POINTS_PER_STROKE).map { it.sanitized() }
        return copy(
            points = capped,
            colorArgb = colorArgb and 0xFFFFFFFFL,
            sizeFraction = if (sizeFraction.isFinite()) sizeFraction.coerceIn(0.004f, 0.12f) else 0.024f,
            opacity = if (opacity.isFinite()) opacity.coerceIn(0.05f, 1f) else 1f,
            smoothing = if (smoothing.isFinite()) smoothing.coerceIn(0f, 1f) else 0.65f,
        )
    }

    companion object {
        const val MAX_POINTS_PER_STROKE: Int = 512
    }
}

/**
 * Freehand smooth-ink drawing overlay attached to a [Clip] on [TrackType.OVERLAY].
 * Schema v1 compatible via nullable default on [Clip.brushStroke].
 */
@Serializable
data class BrushStrokeConfig(
    val strokes: List<BrushStrokePath> = emptyList(),
    val drawMode: BrushDrawMode = BrushDrawMode.DRAW_ON,
    val drawDurationFraction: Float = 0.75f,
) {
    val isEmpty: Boolean
        get() = strokes.none { it.points.isNotEmpty() }

    fun sanitized(): BrushStrokeConfig {
        val cleanStrokes = strokes
            .asSequence()
            .map { it.sanitized() }
            .filter { it.points.isNotEmpty() }
            .take(MAX_STROKES)
            .toList()
        val cleanFrac = if (drawDurationFraction.isFinite()) {
            drawDurationFraction.coerceIn(0.15f, 1f)
        } else {
            0.75f
        }
        return copy(
            strokes = cleanStrokes,
            drawDurationFraction = cleanFrac,
        )
    }

    fun defaultDisplayName(): String {
        val count = strokes.count { it.points.isNotEmpty() }
        val primaryStyle = strokes.lastOrNull()?.style?.displayName ?: "Ink"
        return if (count <= 1) "$primaryStyle Stroke" else "$primaryStyle ($count)"
    }

    companion object {
        const val MAX_STROKES: Int = 32
    }
}

object BrushStrokeEvaluator {
    /**
     * Returns overall normalized draw-on progress in `[0f, 1f]` at [elapsedMs] within [durationMs].
     */
    fun drawProgress(config: BrushStrokeConfig, elapsedMs: Long, durationMs: Long): Float {
        if (config.drawMode == BrushDrawMode.STATIC) return 1f
        val safeDur = durationMs.coerceAtLeast(1L).toFloat()
        val safeElapsed = elapsedMs.coerceAtLeast(0L).toFloat()
        val drawWindow = (safeDur * config.sanitized().drawDurationFraction).coerceAtLeast(1f)
        return when (config.drawMode) {
            BrushDrawMode.STATIC -> 1f
            BrushDrawMode.DRAW_ON -> (safeElapsed / drawWindow).coerceIn(0f, 1f)
            BrushDrawMode.DRAW_ON_LOOP -> {
                val cycleMs = drawWindow.coerceAtLeast(300f)
                ((safeElapsed % cycleMs) / cycleMs).coerceIn(0f, 1f)
            }
        }
    }
}
