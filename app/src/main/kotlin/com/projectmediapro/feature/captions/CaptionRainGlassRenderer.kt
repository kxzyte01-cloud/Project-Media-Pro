package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.RainGlassLayer
import com.projectmediapro.core.model.RainGlassPreset
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Lightweight, zero-allocation foreground glass glint pass for [RainGlassLayer.OVER_LYRICS].
 *
 * Full-frame optical refraction, condensation fog blur, and wiped wet trails are rendered on the
 * GPU by [com.projectmediapro.app.playback.effects.RainGlassGlEffect] for both live preview and
 * export. When the user selects [RainGlassLayer.OVER_LYRICS], this renderer adds subtle specular
 * glints and micro-droplet highlights across the active caption band so lyrics sit cleanly behind
 * wet glass without losing legibility.
 */
class CaptionRainGlassRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()
    private val bandRect = RectF()

    fun hasActiveCaptionAt(doc: CaptionDocument?, positionMs: Long): Boolean {
        if (positionMs < 0L) return false
        val lines = doc?.lines ?: return false
        if (lines.isEmpty()) return false
        val localUs = positionMs * 1_000L - doc.globalOffsetUs
        return lines.any { localUs >= it.startTimeUs && localUs < it.endTimeUs }
    }

    /**
     * Draws subtle foreground wet-glass specular glints over active captions when
     * [RainGlassLayer.OVER_LYRICS] is selected. Returns `false` for [RainGlassLayer.BEHIND_LYRICS]
     * or when no caption is active (handled 100% by the GPU `RainGlassGlEffect`).
     */
    fun drawForActiveCaption(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        doc: CaptionDocument?,
        config: RainGlassConfig?,
        layer: RainGlassLayer,
    ): Boolean {
        if (layer != RainGlassLayer.OVER_LYRICS) return false
        if (config == null || !config.enabled || config.layer != RainGlassLayer.OVER_LYRICS) return false
        if (widthPx <= 0 || heightPx <= 0) return false
        if (doc == null || !hasActiveCaptionAt(doc, positionMs)) return false

        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        val unit = min(w, h)
        val safe = config.sanitized()
        val density = safe.density.coerceIn(0.05f, 1.0f)
        val dropSize = safe.dropSize.coerceIn(0.5f, 2.0f)
        val fallSpeed = safe.fallSpeed.coerceIn(0f, 2.5f)
        val gloss = safe.gloss.coerceIn(0f, 1.5f)
        if (gloss <= 0.005f) return false
        val windSlant = when (safe.preset) {
            RainGlassPreset.HEAVY_STORM -> 0.26f
            RainGlassPreset.MIDNIGHT_RAIN -> 0.06f
            RainGlassPreset.SOFT_MIST, RainGlassPreset.CLEAR_DROPS -> 0f
        }

        val style = doc.style
        val yCenter = h * style.yFraction.coerceIn(0.10f, 0.92f)
        val fontScale = style.fontSizeScale.coerceIn(0.5f, 2.2f)
        val bandHalfH = (unit * 0.088f * fontScale).coerceIn(unit * 0.055f, h * 0.22f)
        val bandMarginX = w * 0.07f
        val top = (yCenter - bandHalfH).coerceAtLeast(unit * 0.02f)
        val bottom = (yCenter + bandHalfH).coerceAtMost(h - unit * 0.02f)
        val left = bandMarginX
        val right = w - bandMarginX
        val cornerR = (bottom - top) * 0.28f

        bandRect.set(left, top, right, bottom)
        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(bandRect, cornerR, cornerR, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val timeSec = (positionMs.coerceAtLeast(0L) / 1_000f) % 120f
        val bandW = (right - left).coerceAtLeast(1f)
        val bandH = (bottom - top).coerceAtLeast(1f)

        // Subtle foreground specular beads & glints so lyrics remain crisp and readable
        val beadCount = (10 + (density * 18f).toInt()).coerceIn(8, 30)
        for (i in 0 until beadCount) {
            val seed = i * 29.17f + 3.41f
            val baseX = hash01(seed)
            val speedVar = 0.55f + 0.85f * hash01(seed + 13.7f)
            val sizeVar = 0.65f + 0.60f * hash01(seed + 29.3f)
            val phase = hash01(seed + 47.1f)

            val rawY = (phase + timeSec * fallSpeed * speedVar * 0.22f) % 1.30f - 0.15f
            val cy = top + rawY * bandH
            val driftX = (rawY - 0.5f) * bandH * windSlant + sin(rawY * 8.5f + seed) * unit * 0.008f
            val cx = left + baseX * bandW + driftX
            val rad = (unit * 0.0065f * dropSize * sizeVar).coerceIn(1.8f, (bandH * 0.10f).coerceAtLeast(1.8f))

            strokePaint.strokeWidth = (rad * 0.28f).coerceAtLeast(1.0f)
            strokePaint.color = Color.argb((0.18f * gloss * 255f).toInt().coerceIn(0, 64), 225, 242, 255)
            canvas.drawCircle(cx, cy, rad, strokePaint)

            fillPaint.color = Color.argb((0.52f * gloss * 255f).toInt().coerceIn(0, 170), 255, 255, 255)
            canvas.drawCircle(cx - rad * 0.28f, cy - rad * 0.28f, (rad * 0.34f).coerceAtLeast(1.0f), fillPaint)
        }

        canvas.restore()
        return true
    }

    private fun hash01(x: Float): Float {
        val v = sin(x * 12.9898f) * 43758.547f
        return abs(v - v.toInt())
    }
}
