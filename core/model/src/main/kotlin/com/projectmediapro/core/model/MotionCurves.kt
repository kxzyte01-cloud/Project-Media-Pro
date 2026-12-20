package com.projectmediapro.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

object MotionCurves {
    fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun easeOutCubic(t: Float): Float {
        val inv = 1f - t.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    fun easeInCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x
    }

    fun easeOutBack(t: Float, overshoot: Float = 1.70158f): Float {
        val x = t.coerceIn(0f, 1f) - 1f
        val c3 = overshoot + 1f
        return 1f + c3 * x * x * x + overshoot * x * x
    }

    fun cubicBezier(t: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        if (!t.isFinite() || !x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite()) return 0f
        val x = t.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var u = x
        var converged = false
        var i = 0
        while (i < 8 && !converged) {
            val xu = bezierAxis(u, x1, x2) - x
            if (abs(xu) < 1e-5f) {
                converged = true
            } else {
                val dxu = bezierAxisDerivative(u, x1, x2)
                if (abs(dxu) >= 1e-6f) u = (u - xu / dxu).coerceIn(0f, 1f)
            }
            i++
        }
        if (converged) return bezierAxis(u, y1, y2)
        var lo = 0f
        var hi = 1f
        var b = 0
        while (b < 24) {
            val mid = (lo + hi) / 2f
            val xm = bezierAxis(mid, x1, x2)
            if (xm < x) lo = mid else hi = mid
            b++
        }
        return bezierAxis((lo + hi) / 2f, y1, y2)
    }

    fun lyricPopIn(t: Float): Float = cubicBezier(t, 0.16f, 1.0f, 0.3f, 1.0f)

    fun spring(t: Float, damping: Float = 0.55f, frequency: Float = 3.2f): Float {
        if (!t.isFinite()) return 0f
        val x = t.coerceIn(0f, 1f)
        if (x >= 1f) return 1f
        val safeDamping = if (damping.isFinite()) damping else 0.55f
        val safeFreq = if (frequency.isFinite()) frequency else 3.2f
        val zeta = safeDamping.coerceIn(0.1f, 0.95f)
        val omega = safeFreq.coerceAtLeast(0.5f) * 2f * PI.toFloat()
        val wd = omega * sqrt(1f - zeta * zeta)
        val decay = exp(-zeta * omega * x)
        val osc = cos(wd * x) + (zeta * omega / wd) * sin(wd * x)
        val raw = 1f - decay * osc
        val endDecay = exp(-zeta * omega)
        val endOsc = cos(wd) + (zeta * omega / wd) * sin(wd)
        val endRaw = 1f - endDecay * endOsc
        return if (abs(endRaw) < 1e-4f) raw else raw / endRaw
    }

    private fun bezierAxis(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * p1 + 3f * inv * u * u * p2 + u * u * u
    }

    private fun bezierAxisDerivative(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * p1 + 6f * inv * u * (p2 - p1) + 3f * u * u * (1f - p2)
    }
}
