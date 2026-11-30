package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rain-on-Glass convex-lens refraction engine (reference reel Video-32753.mp4).
 *
 * Works identically on API 26–36 with plain Canvas + reusable offscreen bitmaps and
 * small per-droplet IntArray lens patches — no AGSL/RuntimeShader, no full-frame CPU
 * pixel loops, no per-frame allocations, and identical output in the live Compose
 * preview and the Media3 BitmapOverlay export path.
 */
object RainGlassRefractionEngine {

    private const val MAX_SCENE_W = 1024
    private const val MAX_SCENE_H = 640
    private const val PATCH_W = 64
    private const val PATCH_H = 128
    private const val PATCH_PIXELS = PATCH_W * PATCH_H
    private const val MAX_HERO_RADIUS = 26f
    private const val MIN_HERO_RADIUS = 3f
    private const val TWO_PI_F = 6.2831853f

    class Scene internal constructor() {
        internal var bitmap: Bitmap? = null
        internal var canvas: Canvas? = null

        var widthPx: Int = 0
            internal set
        var heightPx: Int = 0
            internal set
        var scale: Float = 1f
            internal set

        val drawCanvas: Canvas?
            get() = canvas
    }

    private class RainScratch {
        val scene = Scene()
        val srcPixels = IntArray(PATCH_PIXELS)
        val dstPixels = IntArray(PATCH_PIXELS)
        var patchBitmap: Bitmap? = null
        val srcRect = Rect()
        val dstRect = RectF()
        val ovalRect = RectF()
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
    }

    private val scratchLocal = object : ThreadLocal<RainScratch>() {
        override fun initialValue(): RainScratch = RainScratch()
    }

    fun acquireScene(widthPx: Float, heightPx: Float): Scene? {
        if (widthPx < 4f || heightPx < 4f) return null
        val scratch = scratchLocal.get() ?: return null
        val scale = min(1f, min(MAX_SCENE_W / widthPx, MAX_SCENE_H / heightPx))
        val needW = ceil(widthPx * scale).toInt().coerceIn(4, MAX_SCENE_W)
        val needH = ceil(heightPx * scale).toInt().coerceIn(4, MAX_SCENE_H)
        var bmp = scratch.scene.bitmap
        if (bmp == null || bmp.isRecycled || bmp.width < needW || bmp.height < needH) {
            bmp?.let { if (!it.isRecycled) it.recycle() }
            val allocW = max(needW, scratch.scene.bitmap?.width ?: 0).coerceAtMost(MAX_SCENE_W)
            val allocH = max(needH, scratch.scene.bitmap?.height ?: 0).coerceAtMost(MAX_SCENE_H)
            val created = Bitmap.createBitmap(max(allocW, needW), max(allocH, needH), Bitmap.Config.ARGB_8888)
            scratch.scene.bitmap = created
            scratch.scene.canvas = Canvas(created)
            bmp = created
        }
        val canvas = scratch.scene.canvas ?: Canvas(bmp).also { scratch.scene.canvas = it }
        scratch.scene.widthPx = needW
        scratch.scene.heightPx = needH
        scratch.scene.scale = needW.toFloat() / widthPx
        canvas.save()
        canvas.clipRect(0f, 0f, needW.toFloat(), needH.toFloat())
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.restore()
        return scratch.scene
    }

    fun composite(
        canvas: Canvas,
        scene: Scene,
        dstLeft: Float,
        dstTop: Float,
        dstWidth: Float,
        dstHeight: Float,
        fontPxInScene: Float,
        seed: Int,
        timeUs: Long,
        alpha: Float,
        darkScene: Boolean,
    ) {
        val bmp = scene.bitmap ?: return
        if (bmp.isRecycled || scene.widthPx < 4 || scene.heightPx < 4) return
        val scratch = scratchLocal.get() ?: return
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        scratch.srcRect.set(0, 0, scene.widthPx, scene.heightPx)
        scratch.dstRect.set(dstLeft, dstTop, dstLeft + dstWidth, dstTop + dstHeight)
        scratch.basePaint.alpha = (255 * a).toInt().coerceIn(0, 255)
        canvas.drawBitmap(bmp, scratch.srcRect, scratch.dstRect, scratch.basePaint)
        renderDrops(
            canvas = canvas,
            scratch = scratch,
            source = bmp,
            srcW = scene.widthPx,
            srcH = scene.heightPx,
            dstLeft = dstLeft,
            dstTop = dstTop,
            dstWidth = dstWidth,
            dstHeight = dstHeight,
            fontPx = fontPxInScene,
            seed = seed,
            timeUs = timeUs,
            alpha = a,
            darkScene = darkScene,
        )
    }

    fun compositeBitmap(
        canvas: Canvas,
        source: Bitmap,
        sourceWidth: Int,
        sourceHeight: Int,
        dstLeft: Float,
        dstTop: Float,
        dstWidth: Float,
        dstHeight: Float,
        fontPxInSource: Float,
        seed: Int,
        timeUs: Long,
        alpha: Float,
        darkScene: Boolean,
    ) {
        if (source.isRecycled || sourceWidth < 4 || sourceHeight < 4) return
        val scratch = scratchLocal.get() ?: return
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        renderDrops(
            canvas = canvas,
            scratch = scratch,
            source = source,
            srcW = sourceWidth,
            srcH = sourceHeight,
            dstLeft = dstLeft,
            dstTop = dstTop,
            dstWidth = dstWidth,
            dstHeight = dstHeight,
            fontPx = fontPxInSource,
            seed = seed,
            timeUs = timeUs,
            alpha = a,
            darkScene = darkScene,
        )
    }

    private fun renderDrops(
        canvas: Canvas,
        scratch: RainScratch,
        source: Bitmap,
        srcW: Int,
        srcH: Int,
        dstLeft: Float,
        dstTop: Float,
        dstWidth: Float,
        dstHeight: Float,
        fontPx: Float,
        seed: Int,
        timeUs: Long,
        alpha: Float,
        darkScene: Boolean,
    ) {
        ensurePatchBitmap(scratch)
        val boundsW = srcW.toFloat()
        val boundsH = srcH.toFloat()
        val mapX = dstWidth / boundsW
        val mapY = dstHeight / boundsH
        val safeFont = max(8f, fontPx)
        val heroCount = (boundsW / max(24f, safeFont * 1.5f)).toInt().coerceIn(4, 10)
        val baseRadius = max(boundsH * 0.020f, safeFont * 0.095f).coerceIn(MIN_HERO_RADIUS, MAX_HERO_RADIUS)
        for (i in 0 until heroCount) {
            val h = mix(seed, i)
            val laneFraction = 0.06f + 0.88f * unitRand(h, 1)
            val radiusVar = 0.62f + 0.75f * unitRand(h, 2)
            val rx = (baseRadius * radiusVar).coerceIn(MIN_HERO_RADIUS, MAX_HERO_RADIUS)
            val ry = rx * 1.16f
            val periodUs = 6_000_000L + (h % 5L) * 1_100_000L
            val phase = unitRand(h, 3)
            val rawProgress = ((timeUs % periodUs).toFloat() / periodUs.toFloat() + phase) % 1f
            val progress = stickSlip(rawProgress, h)
            val travel = boundsH + ry * 4f
            val cy = -ry * 2f + progress * travel
            val meander = sin(progress * TWO_PI_F * 1.3f + phase * 6f) * rx * 0.35f
            val cx = boundsW * laneFraction + meander
            val envelope = when {
                progress < 0.08f -> progress / 0.08f
                progress > 0.90f -> ((1f - progress) / 0.10f).coerceIn(0f, 1f)
                else -> 1f
            }
            val dropAlpha = alpha * envelope
            if (dropAlpha <= 0.02f) continue
            if (radiusVar > 1.02f && cy > ry * 0.5f) {
                drawWetTrail(
                    canvas = canvas,
                    scratch = scratch,
                    source = source,
                    srcW = srcW,
                    srcH = srcH,
                    cx = cx,
                    cy = cy,
                    rx = rx,
                    mapX = mapX,
                    mapY = mapY,
                    dstLeft = dstLeft,
                    dstTop = dstTop,
                    alpha = dropAlpha,
                    seed = h,
                    darkScene = darkScene,
                )
            }
            drawLensDrop(
                canvas = canvas,
                scratch = scratch,
                source = source,
                srcW = srcW,
                srcH = srcH,
                cx = cx,
                cy = cy,
                rx = rx,
                ry = ry,
                mapX = mapX,
                mapY = mapY,
                dstLeft = dstLeft,
                dstTop = dstTop,
                alpha = dropAlpha,
                darkScene = darkScene,
                fullOverlays = true,
            )
        }
        val microCount = (heroCount - 2).coerceIn(4, 8)
        val timeSec = timeUs / 1_000_000f
        for (g in 0 until microCount) {
            val h = mix(seed + 977, g)
            val mx = boundsW * (0.05f + 0.90f * unitRand(h, 4))
            val my = boundsH * (0.10f + 0.80f * unitRand(h, 5))
            val mr = (safeFont * (0.028f + 0.022f * unitRand(h, 6))).coerceIn(1.2f, 7f)
            val shimmer = 0.62f + 0.38f * ((sin(timeSec * 2.1f + g * 1.7f) + 1f) * 0.5f)
            drawLensDrop(
                canvas = canvas,
                scratch = scratch,
                source = source,
                srcW = srcW,
                srcH = srcH,
                cx = mx,
                cy = my,
                rx = mr,
                ry = mr * 1.10f,
                mapX = mapX,
                mapY = mapY,
                dstLeft = dstLeft,
                dstTop = dstTop,
                alpha = alpha * shimmer * 0.9f,
                darkScene = darkScene,
                fullOverlays = mr >= 3f,
            )
        }
    }

    /**
     * Core convex water lens: preserves refracted typography alpha so strokes visibly bulge
     * inside each drop while empty glass area stays crystal-clear translucent (never opaque black).
     */
    private fun drawLensDrop(
        canvas: Canvas,
        scratch: RainScratch,
        source: Bitmap,
        srcW: Int,
        srcH: Int,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        mapX: Float,
        mapY: Float,
        dstLeft: Float,
        dstTop: Float,
        alpha: Float,
        darkScene: Boolean,
        fullOverlays: Boolean,
    ) {
        val pad = 2
        var left = floor(cx - rx).toInt() - pad
        var top = floor(cy - ry).toInt() - pad
        var w = ceil(rx * 2f).toInt() + pad * 2 + 1
        var h = ceil(ry * 2f).toInt() + pad * 2 + 1
        if (left < 0) { w += left; left = 0 }
        if (top < 0) { h += top; top = 0 }
        if (left + w > srcW) w = srcW - left
        if (top + h > srcH) h = srcH - top
        if (w < 3 || h < 3 || w > PATCH_W || h > PATCH_H) return
        val patch = scratch.patchBitmap ?: return
        source.getPixels(scratch.srcPixels, 0, w, left, top, w, h)
        val strength = rx * 0.62f
        val gravityBias = ry * 0.10f
        val disperse = fullOverlays && rx >= 4f
        val src = scratch.srcPixels
        val dst = scratch.dstPixels
        val glassTintR = if (darkScene) 210 else 235
        val glassTintG = if (darkScene) 222 else 242
        val glassTintB = if (darkScene) 232 else 248
        val glassMinAlpha = if (darkScene) 32 else 26
        var idx = 0
        for (y in 0 until h) {
            val py = top + y - cy
            val nyRaw = py / ry
            val ny = nyRaw / (if (nyRaw > 0f) 1.10f else 0.90f)
            for (x in 0 until w) {
                val px = left + x - cx
                val nx = (px / rx) * (1f + 0.05f * nyRaw)
                val d2 = nx * nx + ny * ny
                if (d2 >= 1f) {
                    dst[idx] = 0
                    idx++
                    continue
                }
                val nz = sqrt(1f - d2)
                val k = strength * (1f - nz * 0.55f)
                val dispX = -nx * k
                val dispY = -ny * k + gravityBias * (1f - nz)
                var sx = (x + dispX).toInt().coerceIn(0, w - 1)
                var sy = (y + dispY).toInt().coerceIn(0, h - 1)
                val center = src[sy * w + sx]
                val srcA = (center ushr 24) and 0xFF
                val coverage = ((1f - d2) / 0.10f).coerceIn(0f, 1f)
                if (srcA < 8) {
                    val outA = (glassMinAlpha * coverage * alpha).toInt().coerceIn(0, 255)
                    dst[idx] = (outA shl 24) or (glassTintR shl 16) or (glassTintG shl 8) or glassTintB
                    idx++
                    continue
                }
                var r = (center ushr 16) and 0xFF
                var g = (center ushr 8) and 0xFF
                var b = center and 0xFF
                if (disperse && d2 > 0.50f) {
                    val kr = k * 1.07f
                    val kb = k * 0.93f
                    sx = (x - nx * kr).toInt().coerceIn(0, w - 1)
                    sy = (y - ny * kr + gravityBias * (1f - nz)).toInt().coerceIn(0, h - 1)
                    val redSample = src[sy * w + sx]
                    if (((redSample ushr 24) and 0xFF) >= 8) {
                        r = (redSample ushr 16) and 0xFF
                    }
                    sx = (x - nx * kb).toInt().coerceIn(0, w - 1)
                    sy = (y - ny * kb + gravityBias * (1f - nz)).toInt().coerceIn(0, h - 1)
                    val blueSample = src[sy * w + sx]
                    if (((blueSample ushr 24) and 0xFF) >= 8) {
                        b = blueSample and 0xFF
                    }
                }
                r = (r * 1.05f + if (darkScene) 6f else 3f).toInt().coerceIn(0, 255)
                g = (g * 1.05f + 5f).toInt().coerceIn(0, 255)
                b = (b * 1.06f + if (darkScene) 10f else 6f).toInt().coerceIn(0, 255)
                val a = (max(srcA, glassMinAlpha) * coverage * alpha).toInt().coerceIn(0, 255)
                dst[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
                idx++
            }
        }
        patch.setPixels(dst, 0, w, 0, 0, w, h)
        scratch.srcRect.set(0, 0, w, h)
        scratch.dstRect.set(
            dstLeft + left * mapX,
            dstTop + top * mapY,
            dstLeft + (left + w) * mapX,
            dstTop + (top + h) * mapY,
        )
        canvas.drawBitmap(patch, scratch.srcRect, scratch.dstRect, scratch.lensPaint)
        if (!fullOverlays) return
        val dcx = dstLeft + cx * mapX
        val dcy = dstTop + cy * mapY
        val drx = rx * mapX
        val dry = ry * mapY
        for (s in 0 until 3) {
            val grow = 1.04f + s * 0.07f
            val off = drx * (0.10f + s * 0.05f)
            scratch.ovalRect.set(
                dcx - drx * grow + off,
                dcy - dry * grow + off * 1.2f,
                dcx + drx * grow + off,
                dcy + dry * grow + off * 1.2f,
            )
            scratch.shadowPaint.color = applyAlpha(if (darkScene) 0x66000000 else 0x4D1B2A33, alpha * (0.30f - s * 0.08f))
            canvas.drawOval(scratch.ovalRect, scratch.shadowPaint)
        }
        scratch.ovalRect.set(dcx - drx * 0.94f, dcy - dry * 0.94f, dcx + drx * 0.94f, dcy + dry * 0.94f)
        scratch.rimPaint.strokeWidth = max(0.8f, drx * 0.16f)
        scratch.rimPaint.color = applyAlpha(if (darkScene) 0xB30A1418.toInt() else 0x99223038.toInt(), alpha * 0.72f)
        canvas.drawArc(scratch.ovalRect, -20f, 150f, false, scratch.rimPaint)
        scratch.ovalRect.set(dcx - drx * 0.72f, dcy - dry * 0.70f, dcx + drx * 0.72f, dcy + dry * 0.74f)
        scratch.rimPaint.strokeWidth = max(0.7f, drx * 0.13f)
        scratch.rimPaint.color = applyAlpha(0x59FFB3A7, alpha * 0.55f)
        canvas.drawArc(scratch.ovalRect, 70f, 55f, false, scratch.rimPaint)
        scratch.rimPaint.color = applyAlpha(0x59A7C4FF, alpha * 0.50f)
        canvas.drawArc(scratch.ovalRect, 15f, 50f, false, scratch.rimPaint)
        scratch.ovalRect.set(dcx - drx * 0.66f, dcy - dry * 0.70f, dcx + drx * 0.30f, dcy + dry * 0.10f)
        scratch.rimPaint.strokeWidth = max(0.9f, drx * 0.24f)
        scratch.rimPaint.color = applyAlpha(0xFFFFFFFF.toInt(), alpha * 0.88f)
        canvas.drawArc(scratch.ovalRect, 168f, 108f, false, scratch.rimPaint)
        scratch.specPaint.color = applyAlpha(0xFFFFFFFF.toInt(), alpha * 0.95f)
        canvas.drawCircle(dcx - drx * 0.34f, dcy - dry * 0.44f, max(0.7f, drx * 0.17f), scratch.specPaint)
        scratch.ovalRect.set(dcx - drx * 0.55f, dcy - dry * 0.45f, dcx + drx * 0.62f, dcy + dry * 0.66f)
        scratch.rimPaint.strokeWidth = max(0.6f, drx * 0.14f)
        scratch.rimPaint.color = applyAlpha(0xFFEAF6FF.toInt(), alpha * 0.30f)
        canvas.drawArc(scratch.ovalRect, 18f, 62f, false, scratch.rimPaint)
    }

    private fun drawWetTrail(
        canvas: Canvas,
        scratch: RainScratch,
        source: Bitmap,
        srcW: Int,
        srcH: Int,
        cx: Float,
        cy: Float,
        rx: Float,
        mapX: Float,
        mapY: Float,
        dstLeft: Float,
        dstTop: Float,
        alpha: Float,
        seed: Int,
        darkScene: Boolean,
    ) {
        val trailW = max(3, ceil(rx * 0.55f).toInt()).coerceAtMost(PATCH_W)
        val trailLen = (rx * 5.5f).coerceAtMost((PATCH_H - 4).toFloat())
        var left = floor(cx - trailW * 0.5f).toInt()
        var top = floor(cy - trailLen).toInt()
        var w = trailW
        var h = ceil(trailLen).toInt() + 2
        if (left < 0) { w += left; left = 0 }
        if (top < 0) { h += top; top = 0 }
        if (left + w > srcW) w = srcW - left
        if (top + h > srcH) h = srcH - top
        if (w < 2 || h < 4 || w > PATCH_W || h > PATCH_H) return
        val patch = scratch.patchBitmap ?: return
        source.getPixels(scratch.srcPixels, 0, w, left, top, w, h)
        val src = scratch.srcPixels
        val dst = scratch.dstPixels
        val phase = (seed % 628) / 100f
        val halfW = w * 0.5f
        var idx = 0
        for (y in 0 until h) {
            val frac = y.toFloat() / h.toFloat()
            val envelope = frac * frac
            val sway = sin(y * 0.12f + phase) * 1.3f * envelope
            for (x in 0 until w) {
                val lateral = (x - halfW) / halfW
                val edge = (1f - lateral * lateral).coerceIn(0f, 1f)
                if (edge <= 0.02f) {
                    dst[idx] = 0
                    idx++
                    continue
                }
                val sx = (x + sway).toInt().coerceIn(0, w - 1)
                val sy = (y - 2f * envelope).toInt().coerceIn(0, h - 1)
                val c = src[sy * w + sx]
                val srcA = (c ushr 24) and 0xFF
                if (srcA < 8) {
                    val outA = (20f * edge * envelope * alpha).toInt().coerceIn(0, 255)
                    dst[idx] = (outA shl 24) or 0xDDEEFF
                    idx++
                    continue
                }
                val r = (((c ushr 16) and 0xFF) * 1.04f + 4f).toInt().coerceIn(0, 255)
                val g = (((c ushr 8) and 0xFF) * 1.04f + 5f).toInt().coerceIn(0, 255)
                val b = ((c and 0xFF) * 1.05f + if (darkScene) 9f else 5f).toInt().coerceIn(0, 255)
                val a = (srcA * edge * envelope * alpha * 0.48f).toInt().coerceIn(0, 255)
                dst[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
                idx++
            }
        }
        patch.setPixels(dst, 0, w, 0, 0, w, h)
        scratch.srcRect.set(0, 0, w, h)
        scratch.dstRect.set(
            dstLeft + left * mapX,
            dstTop + top * mapY,
            dstLeft + (left + w) * mapX,
            dstTop + (top + h) * mapY,
        )
        canvas.drawBitmap(patch, scratch.srcRect, scratch.dstRect, scratch.lensPaint)
        scratch.trailPaint.strokeWidth = max(0.6f, rx * mapX * 0.10f)
        scratch.trailPaint.color = applyAlpha(if (darkScene) 0xFFE8F4FF.toInt() else 0xFFFFFFFF.toInt(), alpha * 0.14f)
        val topY = dstTop + top * mapY
        val botY = dstTop + (top + h) * mapY
        val midX = dstLeft + (left + halfW) * mapX
        canvas.drawLine(midX, topY, midX + sin(phase) * rx * mapX * 0.3f, botY, scratch.trailPaint)
    }

    private fun ensurePatchBitmap(scratch: RainScratch) {
        val existing = scratch.patchBitmap
        if (existing == null || existing.isRecycled) {
            scratch.patchBitmap = Bitmap.createBitmap(PATCH_W, PATCH_H, Bitmap.Config.ARGB_8888)
        }
    }

    private fun stickSlip(progress: Float, seed: Int): Float {
        val wobble = sin(progress * TWO_PI_F * 3f + (seed % 100) / 16f) * 0.030f
        return (progress + wobble).coerceIn(0f, 1f)
    }

    private fun mix(seed: Int, index: Int): Int {
        var h = seed * 374761393 + index * 668265263 + 1013904223
        h = (h xor (h ushr 13)) * 1274126177
        return (h xor (h ushr 16)) and 0x7FFFFFFF
    }

    private fun unitRand(hash: Int, salt: Int): Float {
        val v = (hash * (31 + salt * 17) + salt * 2654435761.toInt()) and 0x7FFFFFFF
        return (v % 1000) / 1000f
    }

    private fun applyAlpha(argb: Int, alphaMultiplier: Float): Int {
        val baseAlpha = (argb ushr 24) and 0xFF
        val scaled = (baseAlpha * alphaMultiplier.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (scaled shl 24) or (argb and 0x00FFFFFF)
    }
}
