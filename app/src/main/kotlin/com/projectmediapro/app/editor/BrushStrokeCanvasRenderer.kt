package com.projectmediapro.app.editor

import android.graphics.BlurMaskFilter
import android.os.Build
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.projectmediapro.core.model.BrushStrokeConfig
import com.projectmediapro.core.model.BrushStrokeEvaluator
import com.projectmediapro.core.model.BrushStrokePath
import com.projectmediapro.core.model.BrushStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared `android.graphics.Canvas` renderer for Smooth Brush / Ink Strokes, used identically by:
 * - Live editor preview (`EditorPreviewStage`)
 * - Interactive drawing sheet (`EditorBrushStrokeSheet`)
 * - Media3 video export (`ExportOverlayCompositor`)
 *
 * Each caller owns its own renderer instance so preview and export threads never contend on
 * reusable `Path` / `Paint` buffers.
 */
class BrushStrokeCanvasRenderer {

    private val ribbonPath = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val compatHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var cachedBlurRadius: Float = -1f

    // Per-instance LRU cache bounded by both entry count and total modeled point budget (~1 MB max).
    private var cachedPointCount: Int = 0
    private val modeledCache = LinkedHashMap<BrushStrokePath, List<ModeledInkPoint>>(32, 0.75f, true)

    private fun getOrModelCached(stroke: BrushStrokePath): List<ModeledInkPoint> {
        modeledCache[stroke]?.let { return it }
        val modeled = NativeInkStrokeModeler.modelStroke(stroke.points, stroke.smoothing)
        modeledCache[stroke] = modeled
        cachedPointCount += modeled.size
        val iter = modeledCache.entries.iterator()
        while ((modeledCache.size > MAX_CACHED_STROKES || cachedPointCount > MAX_CACHED_POINTS) && iter.hasNext()) {
            val eldest = iter.next()
            if (eldest.key == stroke && modeledCache.size == 1) break
            cachedPointCount = (cachedPointCount - eldest.value.size).coerceAtLeast(0)
            iter.remove()
        }
        return modeled
    }

    /**
     * Draws an in-progress live stroke without polluting [modeledCache], avoiding LRU thrash
     * on every pointer move event during interactive drawing.
     */
    fun drawActiveStroke(
        canvas: Canvas,
        stroke: BrushStrokePath,
        widthPx: Float,
        heightPx: Float,
        opacity: Float = 1f,
    ) {
        if (!(widthPx > 1f) || !(heightPx > 1f) || !(opacity > 0.005f)) return
        val clean = stroke.sanitized()
        if (clean.points.isEmpty()) return
        val modeled = NativeInkStrokeModeler.modelStroke(clean.points, clean.smoothing)
        val minDim = min(widthPx, heightPx)
        drawSingleStroke(
            canvas = canvas,
            stroke = clean,
            modeled = modeled,
            widthPx = widthPx,
            heightPx = heightPx,
            minDim = minDim,
            progress = 1f,
            layerOpacity = opacity,
        )
    }

    fun drawBrushConfig(
        canvas: Canvas,
        config: BrushStrokeConfig,
        widthPx: Float,
        heightPx: Float,
        elapsedMs: Long,
        durationMs: Long,
        opacity: Float = 1f,
    ) {
        if (!(widthPx > 1f) || !(heightPx > 1f) || !(opacity > 0.005f)) return
        val clean = config.sanitized()
        if (clean.isEmpty) return

        val globalProgress = BrushStrokeEvaluator.drawProgress(clean, elapsedMs, durationMs)
        if (globalProgress <= 0.001f) return

        val strokeList = clean.strokes
        val modeledList = ArrayList<List<ModeledInkPoint>>(strokeList.size)
        val lengths = FloatArray(strokeList.size)
        var totalArcLen = 0f
        for (i in strokeList.indices) {
            val st = strokeList[i]
            val pts = getOrModelCached(st)
            modeledList.add(pts)
            val len = polylineLengthPx(pts, widthPx, heightPx)
            lengths[i] = max(len, 1f)
            totalArcLen += lengths[i]
        }

        val targetLen = globalProgress * totalArcLen
        var consumed = 0f
        val minDim = min(widthPx, heightPx)

        for (i in strokeList.indices) {
            if (consumed >= targetLen && globalProgress < 0.999f) break
            val strokeLen = lengths[i]
            val strokeProgress = if (globalProgress >= 0.999f) {
                1f
            } else {
                ((targetLen - consumed) / strokeLen).coerceIn(0f, 1f)
            }
            consumed += strokeLen
            if (strokeProgress <= 0.001f) continue

            drawSingleStroke(
                canvas = canvas,
                stroke = strokeList[i],
                modeled = modeledList[i],
                widthPx = widthPx,
                heightPx = heightPx,
                minDim = minDim,
                progress = strokeProgress,
                layerOpacity = opacity,
            )
        }
    }

    private fun drawSingleStroke(
        canvas: Canvas,
        stroke: BrushStrokePath,
        modeled: List<ModeledInkPoint>,
        widthPx: Float,
        heightPx: Float,
        minDim: Float,
        progress: Float,
        layerOpacity: Float,
    ) {
        if (modeled.isEmpty()) return
        val maxRadius = (minDim * 0.08f).coerceAtLeast(0.5f)
        val minRadius = min(1.5f, maxRadius)
        val baseRadius = (stroke.sizeFraction * minDim * 0.5f).coerceIn(minRadius, maxRadius)
        val baseColor = stroke.colorArgb.toInt()
        val combinedAlpha = (stroke.opacity * layerOpacity).coerceIn(0f, 1f)

        // Single-point dot
        if (modeled.size == 1) {
            val cx = modeled[0].x * widthPx
            val cy = modeled[0].y * heightPx
            renderRibbonOrDot(canvas, null, cx, cy, baseRadius, stroke.style, baseColor, combinedAlpha)
            return
        }

        // Precompute screen positions & cumulative arc length
        val n = modeled.size
        val px = FloatArray(n)
        val py = FloatArray(n)
        val arc = FloatArray(n)
        for (i in 0 until n) {
            px[i] = modeled[i].x * widthPx
            py[i] = modeled[i].y * heightPx
            if (i > 0) {
                arc[i] = arc[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
            }
        }
        val totalLen = arc[n - 1]
        if (totalLen < 0.5f) {
            renderRibbonOrDot(canvas, null, px[0], py[0], baseRadius, stroke.style, baseColor, combinedAlpha)
            return
        }

        val targetArc = totalLen * progress.coerceIn(0f, 1f)
        var lastIdx = 0
        while (lastIdx < n - 1 && arc[lastIdx + 1] <= targetArc) {
            lastIdx++
        }
        val hasPartialTip = lastIdx < n - 1 && progress < 0.999f && (arc[lastIdx + 1] - arc[lastIdx]) > 1e-4f
        val count = if (hasPartialTip) lastIdx + 2 else lastIdx + 1
        if (count < 2) {
            renderRibbonOrDot(canvas, null, px[0], py[0], baseRadius, stroke.style, baseColor, combinedAlpha)
            return
        }

        val tipU = if (hasPartialTip) {
            ((targetArc - arc[lastIdx]) / (arc[lastIdx + 1] - arc[lastIdx])).coerceIn(0f, 1f)
        } else {
            0f
        }

        val rx = FloatArray(count)
        val ry = FloatArray(count)
        val rw = FloatArray(count)
        val nx = FloatArray(count)
        val ny = FloatArray(count)

        val chiselAngle = (38.0 * PI / 180.0).toFloat()
        val nibUx = cos(chiselAngle)
        val nibUy = sin(chiselAngle)
        val taperIn = min(baseRadius * 3.5f, totalLen * 0.22f).coerceAtLeast(1f)
        val taperOut = min(baseRadius * 4.5f, totalLen * 0.24f).coerceAtLeast(1f)

        for (i in 0 until count) {
            val isTip = hasPartialTip && i == count - 1
            val x = if (isTip) px[lastIdx] + (px[lastIdx + 1] - px[lastIdx]) * tipU else px[i]
            val y = if (isTip) py[lastIdx] + (py[lastIdx + 1] - py[lastIdx]) * tipU else py[i]
            val p = if (isTip) {
                modeled[lastIdx].pressure + (modeled[lastIdx + 1].pressure - modeled[lastIdx].pressure) * tipU
            } else {
                modeled[i].pressure
            }
            val speedNorm = if (isTip) {
                hypot(modeled[lastIdx].vx, modeled[lastIdx].vy)
            } else {
                hypot(modeled[i].vx, modeled[i].vy)
            }
            val sAt = if (isTip) targetArc else arc[i]

            rx[i] = x
            ry[i] = y

            val prevX = if (i == 0) x else rx[i - 1]
            val prevY = if (i == 0) y else ry[i - 1]
            val nextX = if (isTip) x else if (i + 1 < count) {
                if (hasPartialTip && i + 1 == count - 1) px[lastIdx] + (px[lastIdx + 1] - px[lastIdx]) * tipU else px[i + 1]
            } else x
            val nextY = if (isTip) y else if (i + 1 < count) {
                if (hasPartialTip && i + 1 == count - 1) py[lastIdx] + (py[lastIdx + 1] - py[lastIdx]) * tipU else py[i + 1]
            } else y

            var tx = nextX - prevX
            var ty = nextY - prevY
            val tLen = hypot(tx, ty)
            val normX: Float
            val normY: Float
            if (tLen > 1e-4f) {
                tx /= tLen
                ty /= tLen
                normX = -ty
                normY = tx
            } else if (i > 0) {
                normX = nx[i - 1]
                normY = ny[i - 1]
            } else {
                normX = 0f
                normY = 1f
            }
            nx[i] = normX
            ny[i] = normY

            val speedFactor = (speedNorm / 1.8f).coerceIn(0f, 1f)
            var halfW = when (stroke.style) {
                BrushStyle.MARKER -> baseRadius * (0.85f + 0.30f * p) * (1f - 0.16f * speedFactor)
                BrushStyle.CALLIGRAPHY -> {
                    val chiselProj = abs(normX * nibUx + normY * nibUy)
                    baseRadius * (0.24f + 0.76f * chiselProj) * (0.78f + 0.44f * p)
                }
                BrushStyle.HIGHLIGHTER -> baseRadius * 1.45f
                BrushStyle.NEON_GLOW -> baseRadius * (0.90f + 0.20f * p)
            }

            if (stroke.style != BrushStyle.HIGHLIGHTER) {
                val tIn = smoothstep((sAt / taperIn).coerceIn(0f, 1f))
                val tOut = if (progress >= 0.995f) smoothstep(((totalLen - sAt) / taperOut).coerceIn(0f, 1f)) else 1f
                val taper = 0.18f + 0.82f * (tIn * tOut)
                halfW *= taper
            }
            rw[i] = max(0.8f, halfW)
        }

        // Build closed ribbon polygon: left edge forward, right edge backward
        ribbonPath.reset()
        ribbonPath.moveTo(rx[0] + nx[0] * rw[0], ry[0] + ny[0] * rw[0])
        for (i in 1 until count) {
            ribbonPath.lineTo(rx[i] + nx[i] * rw[i], ry[i] + ny[i] * rw[i])
        }
        // Round end-cap tip for Marker / Neon
        if (stroke.style == BrushStyle.MARKER || stroke.style == BrushStyle.NEON_GLOW) {
            val endTx = -ny[count - 1]
            val endTy = nx[count - 1]
            ribbonPath.lineTo(rx[count - 1] + endTx * rw[count - 1] * 0.7f, ry[count - 1] + endTy * rw[count - 1] * 0.7f)
        }
        for (i in count - 1 downTo 0) {
            ribbonPath.lineTo(rx[i] - nx[i] * rw[i], ry[i] - ny[i] * rw[i])
        }
        if (stroke.style == BrushStyle.MARKER || stroke.style == BrushStyle.NEON_GLOW) {
            val startTx = -ny[0]
            val startTy = nx[0]
            ribbonPath.lineTo(rx[0] - startTx * rw[0] * 0.7f, ry[0] - startTy * rw[0] * 0.7f)
        }
        ribbonPath.close()

        renderRibbonOrDot(canvas, ribbonPath, rx[0], ry[0], baseRadius, stroke.style, baseColor, combinedAlpha)
    }

    private fun renderRibbonOrDot(
        canvas: Canvas,
        path: Path?,
        cx: Float,
        cy: Float,
        radius: Float,
        style: BrushStyle,
        baseColor: Int,
        combinedAlpha: Float,
    ) {
        val rgb = baseColor and 0x00FFFFFF
        when (style) {
            BrushStyle.MARKER, BrushStyle.CALLIGRAPHY -> {
                val a = (Color.alpha(baseColor) * combinedAlpha).roundToInt().coerceIn(0, 255)
                fillPaint.color = (a shl 24) or rgb
                if (path != null) canvas.drawPath(path, fillPaint) else canvas.drawCircle(cx, cy, radius, fillPaint)
            }
            BrushStyle.HIGHLIGHTER -> {
                val a = (255f * 0.36f * combinedAlpha).roundToInt().coerceIn(0, 255)
                fillPaint.color = (a shl 24) or rgb
                if (path != null) canvas.drawPath(path, fillPaint) else canvas.drawCircle(cx, cy, radius * 1.4f, fillPaint)
            }
            BrushStyle.NEON_GLOW -> {
                // Pass 1: wide outer neon halo (API 26-27 HWUI skips BlurMaskFilter on drawPath,
                // so fall back to concentric soft-alpha stroke passes for preview/export parity).
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val blurRadius = (radius * 1.6f).coerceIn(4f, 36f)
                    if (abs(blurRadius - cachedBlurRadius) > 0.5f) {
                        glowPaint.maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
                        cachedBlurRadius = blurRadius
                    }
                    val haloAlpha = (255f * 0.45f * combinedAlpha).roundToInt().coerceIn(0, 255)
                    glowPaint.color = (haloAlpha shl 24) or rgb
                    if (path != null) canvas.drawPath(path, glowPaint) else canvas.drawCircle(cx, cy, radius * 1.8f, glowPaint)
                } else {
                    val outerAlpha = (255f * 0.18f * combinedAlpha).roundToInt().coerceIn(0, 255)
                    compatHaloPaint.color = (outerAlpha shl 24) or rgb
                    compatHaloPaint.strokeWidth = (radius * 2.4f).coerceAtLeast(4f)
                    if (path != null) canvas.drawPath(path, compatHaloPaint) else canvas.drawCircle(cx, cy, radius * 2.0f, fillPaint.apply { color = compatHaloPaint.color })
                    val innerAlpha = (255f * 0.30f * combinedAlpha).roundToInt().coerceIn(0, 255)
                    compatHaloPaint.color = (innerAlpha shl 24) or rgb
                    compatHaloPaint.strokeWidth = (radius * 1.3f).coerceAtLeast(2f)
                    if (path != null) canvas.drawPath(path, compatHaloPaint) else canvas.drawCircle(cx, cy, radius * 1.45f, fillPaint.apply { color = compatHaloPaint.color })
                }

                // Pass 2: saturated mid-body
                val midAlpha = (255f * 0.85f * combinedAlpha).roundToInt().coerceIn(0, 255)
                fillPaint.color = (midAlpha shl 24) or rgb
                if (path != null) canvas.drawPath(path, fillPaint) else canvas.drawCircle(cx, cy, radius, fillPaint)

                // Pass 3: crisp white-hot inner core
                val coreAlpha = (255f * 0.70f * combinedAlpha).roundToInt().coerceIn(0, 255)
                fillPaint.color = Color.argb(coreAlpha, 255, 255, 255)
                if (path != null) canvas.drawPath(path, fillPaint) else canvas.drawCircle(cx, cy, radius * 0.55f, fillPaint)
            }
        }
    }

    private fun polylineLengthPx(pts: List<ModeledInkPoint>, w: Float, h: Float): Float {
        if (pts.size < 2) return 0f
        var acc = 0f
        for (i in 1 until pts.size) {
            acc += hypot((pts[i].x - pts[i - 1].x) * w, (pts[i].y - pts[i - 1].y) * h)
        }
        return acc
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

    companion object {
        private const val MAX_CACHED_STROKES = 48
        private const val MAX_CACHED_POINTS = 32_768
    }
}
