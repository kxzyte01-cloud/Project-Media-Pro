package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.RainGlassLayer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Lightweight, zero-allocation 60 FPS procedural Raindrop-on-Glass renderer:
 * - When a caption line is active at [positionMs], rain merges strictly onto the active caption's
 *   rounded glass band (either [RainGlassLayer.BEHIND_LYRICS] or [RainGlassLayer.OVER_LYRICS]).
 * - When no caption line is active at [positionMs], rain renders smoothly over the full video frame.
 *
 * Shared 1:1 between live preview ([LiveCaptionPreviewOverlay]) and export ([Media3VideoExporter]),
 * eliminating the 17-tap full-screen GL shader lag and preventing captions from ever disappearing.
 */
class CaptionRainGlassRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()
    private val bandRect = RectF()
    private val dropRect = RectF()

    fun hasActiveCaptionAt(doc: CaptionDocument?, positionMs: Long): Boolean {
        if (positionMs < 0L) return false
        val lines = doc?.lines ?: return false
        if (lines.isEmpty()) return false
        val localUs = positionMs * 1_000L - doc.globalOffsetUs
        return lines.any { localUs >= it.startTimeUs && localUs < it.endTimeUs }
    }

    /**
     * Draws Raindrop Glass for the requested [layer] pass.
     * - If a caption is active: draws strictly on the caption band for the matching [config.layer].
     * - If no caption is active: draws over the full screen once (on the [RainGlassLayer.OVER_LYRICS] pass
     *   when config.layer == OVER_LYRICS, or BEHIND_LYRICS pass when config.layer == BEHIND_LYRICS).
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
        if (config == null || !config.enabled || config.layer != layer) return false
        if (widthPx <= 0 || heightPx <= 0) return false

        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        val unit = min(w, h)
        val safe = config.sanitized()
        val density = safe.density.coerceIn(0.05f, 1.0f)
        val dropSize = safe.dropSize.coerceIn(0.5f, 1.8f)
        val fallSpeed = safe.fallSpeed.coerceIn(0.1f, 2.0f)
        val refraction = safe.refraction.coerceIn(0.1f, 1.5f)
        val fogBlur = safe.fogBlur.coerceIn(0f, 1f)
        val gloss = safe.gloss.coerceIn(0f, 1.5f)

        val captionActive = hasActiveCaptionAt(doc, positionMs)
        val left: Float
        val top: Float
        val right: Float
        val bottom: Float
        val cornerR: Float

        if (captionActive && doc != null) {
            // Scoped & merged strictly with the active caption band
            val style = doc.style
            val yCenter = h * style.yFraction.coerceIn(0.10f, 0.92f)
            val fontScale = style.fontSizeScale.coerceIn(0.5f, 2.2f)
            val bandHalfH = (unit * 0.088f * fontScale).coerceIn(unit * 0.055f, h * 0.22f)
            val bandMarginX = w * 0.07f
            top = (yCenter - bandHalfH).coerceAtLeast(unit * 0.02f)
            bottom = (yCenter + bandHalfH).coerceAtMost(h - unit * 0.02f)
            left = bandMarginX
            right = w - bandMarginX
            cornerR = (bottom - top) * 0.28f
        } else {
            // No caption on screen -> gentle full-screen raindrop glass
            left = 0f
            top = 0f
            right = w
            bottom = h
            cornerR = 0f
        }

        bandRect.set(left, top, right, bottom)
        canvas.save()
        if (cornerR > 0f) {
            clipPath.reset()
            clipPath.addRoundRect(bandRect, cornerR, cornerR, Path.Direction.CW)
            canvas.clipPath(clipPath)
        } else {
            canvas.clipRect(bandRect)
        }

        val timeSec = (positionMs.coerceAtLeast(0L) / 1_000f) % 120f
        val bandW = (right - left).coerceAtLeast(1f)
        val bandH = (bottom - top).coerceAtLeast(1f)

        // 1. Soft frosted glass mist
        if (fogBlur > 0.01f) {
            val mistAlpha = when {
                !captionActive -> (fogBlur * 0.16f * 255f).toInt().coerceIn(0, 60)
                layer == RainGlassLayer.BEHIND_LYRICS -> (fogBlur * 0.42f * 255f).toInt().coerceIn(0, 140)
                else -> (fogBlur * 0.14f * 255f).toInt().coerceIn(0, 52)
            }
            fillPaint.color = Color.argb(mistAlpha, 195, 222, 248)
            if (cornerR > 0f) {
                canvas.drawRoundRect(bandRect, cornerR, cornerR, fillPaint)
                strokePaint.strokeWidth = (unit * 0.004f).coerceAtLeast(1.5f)
                strokePaint.color = Color.argb((fogBlur * 0.34f * 255f).toInt().coerceIn(0, 110), 235, 246, 255)
                canvas.drawRoundRect(bandRect, cornerR, cornerR, strokePaint)
            } else {
                canvas.drawRect(bandRect, fillPaint)
            }
        }

        // 2. Micro-condensation beads
        val microCount = if (captionActive) {
            (18 + (density * 28f).toInt()).coerceIn(10, 48)
        } else {
            (28 + (density * 44f).toInt()).coerceIn(16, 72)
        }
        for (i in 0 until microCount) {
            val hx = hash01(i * 19.37f + 1.13f)
            val hy = hash01(i * 43.11f + 7.71f)
            val hr = hash01(i * 11.89f + 3.07f)
            val cx = left + hx * bandW
            val cy = top + hy * bandH
            val rad = (unit * (0.0045f + 0.007f * hr) * dropSize).coerceIn(1.5f, (bandH * 0.14f).coerceAtLeast(1.5f))

            fillPaint.color = Color.argb((0.18f * refraction * 255f).toInt().coerceIn(18, 70), 10, 20, 35)
            canvas.drawCircle(cx, cy + rad * 0.15f, rad * 1.05f, fillPaint)

            fillPaint.color = Color.argb((0.26f * gloss * 255f).toInt().coerceIn(24, 120), 235, 248, 255)
            canvas.drawCircle(cx - rad * 0.25f, cy - rad * 0.25f, rad * 0.42f, fillPaint)
        }

        // 3. Animated sliding teardrops with wiped trails, meniscus rim, specular & caustic glow
        val dropCount = if (captionActive) {
            (6 + (density * 14f).toInt()).coerceIn(5, 22)
        } else {
            (10 + (density * 20f).toInt()).coerceIn(8, 32)
        }
        val speedScale = if (captionActive) 0.28f else 0.14f
        for (i in 0 until dropCount) {
            val seed = i * 31.73f + 5.29f
            val baseX = hash01(seed)
            val speedVar = 0.55f + 0.85f * hash01(seed + 13.7f)
            val sizeVar = 0.72f + 0.65f * hash01(seed + 29.3f)
            val phase = hash01(seed + 47.1f)

            val rawY = (phase + timeSec * fallSpeed * speedVar * speedScale) % 1.35f - 0.15f
            val stickSlip = 0.025f * sin(rawY * 14f + seed)
            val cy = top + (rawY + stickSlip) * bandH
            val wiggle = sin(rawY * 9.5f + seed) * unit * 0.012f
            val cx = left + baseX * bandW + wiggle

            val rx = (unit * 0.013f * dropSize * sizeVar).coerceIn(3f, (bandH * 0.20f).coerceAtLeast(3f))
            val ry = rx * 1.38f

            val trailLen = (ry * 3.8f).coerceAtMost(bandH * 0.45f)
            strokePaint.strokeWidth = (rx * 0.65f).coerceAtLeast(1.5f)
            strokePaint.color = Color.argb((0.18f * gloss * 255f).toInt().coerceIn(14, 72), 220, 240, 255)
            canvas.drawLine(cx - wiggle * 0.3f, (cy - trailLen).coerceAtLeast(top), cx, cy - ry * 0.6f, strokePaint)

            dropRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            val bodyAlpha = if (layer == RainGlassLayer.OVER_LYRICS) {
                (0.24f * refraction * 255f).toInt().coerceIn(22, 95)
            } else {
                (0.32f * refraction * 255f).toInt().coerceIn(28, 115)
            }
            fillPaint.color = Color.argb(bodyAlpha, 185, 224, 255)
            canvas.drawOval(dropRect, fillPaint)

            strokePaint.strokeWidth = (rx * 0.20f).coerceAtLeast(1.2f)
            strokePaint.color = Color.argb((0.36f * refraction * 255f).toInt().coerceIn(28, 125), 12, 24, 42)
            canvas.drawOval(dropRect, strokePaint)

            val causticAlpha = (0.48f * gloss * 255f).toInt().coerceIn(30, 175)
            fillPaint.color = Color.argb(causticAlpha, 225, 245, 255)
            dropRect.set(cx - rx * 0.52f, cy + ry * 0.22f, cx + rx * 0.52f, cy + ry * 0.72f)
            canvas.drawOval(dropRect, fillPaint)

            val specAlpha = (0.78f * gloss * 255f).toInt().coerceIn(45, 235)
            fillPaint.color = Color.argb(specAlpha, 255, 255, 255)
            canvas.drawCircle(cx - rx * 0.30f, cy - ry * 0.32f, (rx * 0.28f).coerceAtLeast(1.2f), fillPaint)
        }

        canvas.restore()
        return true
    }

    private fun hash01(x: Float): Float {
        val v = sin(x * 12.9898f) * 43758.547f
        return abs(v - v.toInt())
    }
}
