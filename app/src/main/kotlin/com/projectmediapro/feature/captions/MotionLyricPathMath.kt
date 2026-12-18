package com.projectmediapro.feature.captions

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure-Kotlin, zero-allocation curved baseline & spline path evaluator for Motion Lyrics.
 *
 * Inspired by arc-length reparameterization in `tinyspline` (MIT) and cubic Bézier / spline
 * evaluation in `libgdx` (Apache-2.0). Maps a normalized horizontal position `uNorm in [0, 1]`
 * along a line of width [lineWidthPx] into `(xOffset, yOffset, tangentDeg)` written directly
 * into a reusable [PathSample] so 60 fps Canvas drawing allocates zero objects per frame.
 */
object MotionLyricPathMath {

    const val MODE_NONE = "NONE"
    const val MODE_ARC_UP = "ARC_UP"
    const val MODE_ARC_DOWN = "ARC_DOWN"
    const val MODE_WAVE = "WAVE"
    const val MODE_S_CURVE = "S_CURVE"

    private const val MAX_TANGENT_DEG = 60f
    private const val TWO_PI = (2.0 * PI).toFloat()
    private const val BEZIER_STEPS = 24

    /** Reusable output holder to avoid per-frame allocations inside Canvas draw loops. */
    class PathSample(
        var xOffset: Float = 0f,
        var yOffset: Float = 0f,
        var tangentDeg: Float = 0f,
    ) {
        fun reset() {
            xOffset = 0f
            yOffset = 0f
            tangentDeg = 0f
        }
    }

    fun isActiveMode(normalizedMode: String): Boolean =
        normalizedMode == MODE_ARC_UP ||
            normalizedMode == MODE_ARC_DOWN ||
            normalizedMode == MODE_WAVE ||
            normalizedMode == MODE_S_CURVE

    /**
     * Evaluates the curve displacement and tangent angle at normalized horizontal coordinate
     * [uNorm] (`0f` = left edge of line, `1f` = right edge of line) for a line of [lineWidthPx].
     */
    fun sample(
        normalizedMode: String,
        uNorm: Float,
        lineWidthPx: Float,
        curvature: Float,
        waveCycles: Float,
        phaseSpeed: Float,
        effSec: Float,
        followTangent: Boolean,
        out: PathSample,
    ) {
        out.reset()
        if (!isActiveMode(normalizedMode)) return
        if (!lineWidthPx.isFinite() || lineWidthPx <= 1f) return
        val safeCurv = if (curvature.isFinite()) curvature.coerceIn(0f, 1f) else 0f
        if (safeCurv <= 0.001f) return
        val u = if (uNorm.isFinite()) uNorm.coerceIn(0f, 1f) else 0.5f

        when (normalizedMode) {
            MODE_ARC_UP -> evalArc(u, lineWidthPx, safeCurv, upward = true, followTangent = followTangent, out = out)
            MODE_ARC_DOWN -> evalArc(u, lineWidthPx, safeCurv, upward = false, followTangent = followTangent, out = out)
            MODE_WAVE -> evalWave(u, lineWidthPx, safeCurv, waveCycles, phaseSpeed, effSec, followTangent, out)
            MODE_S_CURVE -> evalSCurve(u, lineWidthPx, safeCurv, followTangent, out)
        }
    }

    /**
     * Circular-arc approximation via centered parabolic sagitta:
     * `y(u) = +/- sagitta * (4 * (u - 0.5)^2 - 1)` so endpoints sit at `y = 0` and center rises
     * (for `ARC_UP`, negative Y in Android Canvas) or dips (`ARC_DOWN`, positive Y).
     */
    private fun evalArc(
        u: Float,
        lineWidthPx: Float,
        curvature: Float,
        upward: Boolean,
        followTangent: Boolean,
        out: PathSample,
    ) {
        val sagitta = lineWidthPx * 0.22f * curvature
        val centered = u - 0.5f // [-0.5, 0.5]
        val sign = if (upward) 1f else -1f
        // At u = 0.5 -> y = -sagitta (upward) or +sagitta (downward); at u = 0 or 1 -> y = 0.
        out.xOffset = 0f
        out.yOffset = sign * sagitta * (4f * centered * centered - 1f)
        if (followTangent) {
            // dy/dx = (dy/du) / lineWidthPx = sign * sagitta * 8 * centered / lineWidthPx
            val dyDx = (sign * sagitta * 8f * centered) / lineWidthPx
            out.tangentDeg = toClampedDeg(dyDx)
        }
    }

    private fun evalWave(
        u: Float,
        lineWidthPx: Float,
        curvature: Float,
        waveCycles: Float,
        phaseSpeed: Float,
        effSec: Float,
        followTangent: Boolean,
        out: PathSample,
    ) {
        val cycles = if (waveCycles.isFinite()) waveCycles.coerceIn(0.5f, 4.0f) else 1.25f
        val speed = if (phaseSpeed.isFinite()) phaseSpeed.coerceIn(-4f, 4f) else 0f
        val sec = if (effSec.isFinite()) effSec else 0f
        val amp = lineWidthPx * 0.10f * curvature
        val phase = TWO_PI * (u * cycles - speed * sec)
        out.xOffset = 0f
        out.yOffset = -amp * sin(phase)
        if (followTangent) {
            val dyDu = -amp * cos(phase) * (TWO_PI * cycles)
            out.tangentDeg = toClampedDeg(dyDu / lineWidthPx)
        }
    }

    /**
     * Arc-length reparameterized cubic Bézier S-curve across `[0, lineWidthPx]`:
     * P0 = (0, 0), P1 = (0.33 * W, -A), P2 = (0.67 * W, +A), P3 = (W, 0).
     * Walks [BEZIER_STEPS] segments with zero heap allocations to find parameter `t` matching
     * target arc-length fraction `u`, giving equidistant visual spacing along the curve.
     */
    private fun evalSCurve(
        u: Float,
        lineWidthPx: Float,
        curvature: Float,
        followTangent: Boolean,
        out: PathSample,
    ) {
        val amp = lineWidthPx * 0.24f * curvature
        val p1x = lineWidthPx * 0.33f
        val p1y = -amp
        val p2x = lineWidthPx * 0.67f
        val p2y = amp
        val p3x = lineWidthPx

        // Pass 1: total arc length (zero allocations).
        var totalLen = 0f
        var prevX = 0f
        var prevY = 0f
        for (s in 1..BEZIER_STEPS) {
            val t = s.toFloat() / BEZIER_STEPS
            val x = cubicBezier(t, 0f, p1x, p2x, p3x)
            val y = cubicBezier(t, 0f, p1y, p2y, 0f)
            totalLen += hypot(x - prevX, y - prevY)
            prevX = x
            prevY = y
        }

        // Pass 2: locate parameter t matching target arc length u * totalLen.
        val targetLen = u * totalLen
        var tMatched = u
        if (totalLen > 1e-4f) {
            var acc = 0f
            prevX = 0f
            prevY = 0f
            for (s in 1..BEZIER_STEPS) {
                val t = s.toFloat() / BEZIER_STEPS
                val x = cubicBezier(t, 0f, p1x, p2x, p3x)
                val y = cubicBezier(t, 0f, p1y, p2y, 0f)
                val segLen = hypot(x - prevX, y - prevY)
                if (acc + segLen >= targetLen || s == BEZIER_STEPS) {
                    val frac = if (segLen > 1e-5f) ((targetLen - acc) / segLen).coerceIn(0f, 1f) else 0f
                    val tPrev = (s - 1).toFloat() / BEZIER_STEPS
                    tMatched = tPrev + (t - tPrev) * frac
                    break
                }
                acc += segLen
                prevX = x
                prevY = y
            }
        }

        val bx = cubicBezier(tMatched, 0f, p1x, p2x, p3x)
        val by = cubicBezier(tMatched, 0f, p1y, p2y, 0f)
        // Return xOffset relative to flat linear position u * lineWidthPx.
        out.xOffset = bx - u * lineWidthPx
        out.yOffset = by
        if (followTangent) {
            val dxDt = cubicBezierDeriv(tMatched, 0f, p1x, p2x, p3x)
            val dyDt = cubicBezierDeriv(tMatched, 0f, p1y, p2y, 0f)
            if (dxDt > 1e-4f) {
                out.tangentDeg = toClampedDeg(dyDt / dxDt)
            }
        }
    }

    private fun cubicBezier(t: Float, p0: Float, p1: Float, p2: Float, p3: Float): Float {
        val inv = 1f - t
        val inv2 = inv * inv
        val t2 = t * t
        return inv2 * inv * p0 + 3f * inv2 * t * p1 + 3f * inv * t2 * p2 + t2 * t * p3
    }

    private fun cubicBezierDeriv(t: Float, p0: Float, p1: Float, p2: Float, p3: Float): Float {
        val inv = 1f - t
        return 3f * inv * inv * (p1 - p0) + 6f * inv * t * (p2 - p1) + 3f * t * t * (p3 - p2)
    }

    private fun toClampedDeg(slope: Float): Float {
        if (!slope.isFinite()) return 0f
        val deg = Math.toDegrees(atan2(slope.toDouble(), 1.0)).toFloat()
        return deg.coerceIn(-MAX_TANGENT_DEG, MAX_TANGENT_DEG)
    }
}
