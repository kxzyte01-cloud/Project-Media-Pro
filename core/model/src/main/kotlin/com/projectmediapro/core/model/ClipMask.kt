package com.projectmediapro.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** Analytic shape mask primitives shared 1:1 between CPU (Canvas/Compose) and GLES 2.0 shader. */
@Serializable
enum class ClipMaskShape {
    NONE,
    CIRCLE,
    ROUNDED_RECT,
    LINEAR_SPLIT,
    DIAMOND,
    HEART,
}

/** How multiple stacked mask layers combine on the same clip. */
@Serializable
enum class ClipMaskCombineMode {
    INTERSECT,
    UNION,
}

/**
 * Single shape mask layer in normalized screen coordinates:
 * centerX in [0..1] (left -> right), centerY in [0..1] (top -> bottom).
 */
@Serializable
data class ClipMaskLayer(
    val shape: ClipMaskShape = ClipMaskShape.CIRCLE,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val widthFraction: Float = 0.65f,
    val heightFraction: Float = 0.65f,
    val rotationDegrees: Float = 0f,
    val cornerRadius: Float = 0.20f,
    val feather: Float = 0.04f,
    val inverted: Boolean = false,
) {
    fun sanitized(): ClipMaskLayer = ClipMaskLayer(
        shape = shape,
        centerX = cleanFinite(centerX, 0.5f).coerceIn(0f, 1f),
        centerY = cleanFinite(centerY, 0.5f).coerceIn(0f, 1f),
        widthFraction = cleanFinite(widthFraction, 0.65f).coerceIn(MIN_SIZE_FRACTION, MAX_SIZE_FRACTION),
        heightFraction = cleanFinite(heightFraction, 0.65f).coerceIn(MIN_SIZE_FRACTION, MAX_SIZE_FRACTION),
        rotationDegrees = cleanFinite(rotationDegrees, 0f).coerceIn(-180f, 180f),
        cornerRadius = cleanFinite(cornerRadius, 0.20f).coerceIn(0f, MAX_CORNER_RADIUS),
        feather = cleanFinite(feather, 0.04f).coerceIn(0f, MAX_FEATHER),
        inverted = inverted,
    )

    companion object {
        const val MIN_SIZE_FRACTION: Float = 0.05f
        const val MAX_SIZE_FRACTION: Float = 1.50f
        const val MAX_CORNER_RADIUS: Float = 0.50f
        const val MAX_FEATHER: Float = 0.40f

        private fun cleanFinite(value: Float, fallback: Float): Float =
            if (value.isNaN() || value.isInfinite()) fallback else value
    }
}

/**
 * Stack of up to [MAX_MASKS_PER_CLIP] shape mask layers on a video or overlay clip.
 * All fields have schema-v1 safe defaults.
 */
@Serializable
data class ClipMaskStack(
    val layers: List<ClipMaskLayer> = emptyList(),
    val combineMode: ClipMaskCombineMode = ClipMaskCombineMode.INTERSECT,
) {
    val isIdentity: Boolean
        get() = layers.isEmpty() || layers.all { it.shape == ClipMaskShape.NONE }

    fun sanitized(): ClipMaskStack {
        val clean = layers
            .asSequence()
            .filter { it.shape != ClipMaskShape.NONE }
            .take(MAX_MASKS_PER_CLIP)
            .map { it.sanitized() }
            .toList()
        return ClipMaskStack(
            layers = clean,
            combineMode = combineMode,
        )
    }

    companion object {
        const val MAX_MASKS_PER_CLIP: Int = 3
    }
}

/**
 * Deterministic CPU reference evaluator for [ClipMaskStack].
 * Uses the exact same signed-distance-field formulas as ShapeMaskGlEffect so
 * Video GLES, Still-Image preview, and Overlay Canvas/Export match 1:1.
 */
object ClipMaskEvaluator {

    /**
     * Evaluates mask opacity in `[0f, 1f]` at normalized screen point `(u, v)` where
     * `u in [0..1]` left-to-right, `v in [0..1]` top-to-bottom, and `aspect = width / height`.
     */
    fun evaluateAlpha(
        stack: ClipMaskStack?,
        u: Float,
        v: Float,
        aspect: Float = 1f,
    ): Float {
        if (stack == null || stack.isIdentity) return 1f
        val safe = stack.sanitized()
        if (safe.layers.isEmpty()) return 1f
        val safeAspect = if (aspect.isFinite() && aspect > 0.01f) aspect else 1f
        var acc = if (safe.combineMode == ClipMaskCombineMode.INTERSECT) 1f else 0f
        for (layer in safe.layers) {
            val a = evaluateLayerAlpha(layer, u, v, safeAspect)
            acc = if (safe.combineMode == ClipMaskCombineMode.INTERSECT) {
                acc * a
            } else {
                max(acc, a)
            }
        }
        return acc.coerceIn(0f, 1f)
    }

    fun evaluateLayerAlpha(
        layer: ClipMaskLayer,
        u: Float,
        v: Float,
        aspect: Float = 1f,
    ): Float {
        if (layer.shape == ClipMaskShape.NONE) return 1f
        val safe = layer.sanitized()
        val safeAspect = if (aspect.isFinite() && aspect > 0.01f) aspect else 1f
        val dx = (u - safe.centerX) * safeAspect
        val dy = v - safe.centerY
        val rad = safe.rotationDegrees.toDouble() * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        // Inverse rotate into layer local frame (+rot = clockwise on screen)
        val lx = dx * c + dy * s
        val ly = -dx * s + dy * c

        val hx = (safe.widthFraction * 0.5f * safeAspect).coerceAtLeast(0.005f)
        val hy = (safe.heightFraction * 0.5f).coerceAtLeast(0.005f)

        val sd: Float = when (safe.shape) {
            ClipMaskShape.NONE -> -1f
            ClipMaskShape.CIRCLE -> {
                // Normalized ellipse SDF scaled back to height units
                val nx = lx / hx
                val ny = ly / hy
                (hypot(nx, ny) - 1f) * min(hx, hy)
            }
            ClipMaskShape.ROUNDED_RECT -> {
                val r = safe.cornerRadius * min(hx, hy) * 2f
                val qx = abs(lx) - (hx - r).coerceAtLeast(0f)
                val qy = abs(ly) - (hy - r).coerceAtLeast(0f)
                val outDist = hypot(max(qx, 0f), max(qy, 0f))
                val inDist = min(max(qx, qy), 0f)
                outDist + inDist - r
            }
            ClipMaskShape.LINEAR_SPLIT -> {
                // Keeps the left/top half (ly <= 0 is inside; rotationDegrees spins the split line)
                ly
            }
            ClipMaskShape.DIAMOND -> {
                val nx = abs(lx) / hx
                val ny = abs(ly) / hy
                (nx + ny - 1f) * min(hx, hy) * 0.70710677f
            }
            ClipMaskShape.HEART -> {
                // Upright heart in screen space (+Y down -> invert Y for classic heart math)
                val px = abs(lx / hx) * 1.15f
                val py = (-ly / hy) * 1.15f + 0.55f
                heartSdf(px, py) * min(hx, hy)
            }
        }

        val halfFeather = max(safe.feather * 0.5f, 0.002f)
        val rawAlpha = 1f - smoothstep(-halfFeather, halfFeather, sd)
        return (if (safe.inverted) 1f - rawAlpha else rawAlpha).coerceIn(0f, 1f)
    }

    /** Inigo Quilez analytic 2D heart SDF (px >= 0, upright +Y). */
    private fun heartSdf(px: Float, py: Float): Float {
        if (py + px > 1f) {
            val dx = px - 0.25f
            val dy = py - 0.75f
            return sqrt(dx * dx + dy * dy) - 0.35355338f
        }
        val d1x = px
        val d1y = py - 1f
        val d1 = d1x * d1x + d1y * d1y
        val m = 0.5f * max(px + py, 0f)
        val d2x = px - m
        val d2y = py - m
        val d2 = d2x * d2x + d2y * d2y
        val dist = sqrt(min(d1, d2))
        return if (px - py < 0f) -dist else dist
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val denom = (edge1 - edge0).coerceAtLeast(1e-6f)
        val t = ((x - edge0) / denom).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
