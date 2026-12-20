package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MistyWordStackTemplate : BaseLyricTemplate() {

    private val darkInk = 0xFF2B3636.toInt()
    private val lightInk = 0xFFD0DADA.toInt()
    private val tint = 0xFF5A6B66.toInt()
    private val tf = Typeface.create("sans-serif", Typeface.NORMAL)
    private val tfMed = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val textLayer = OffscreenLayer()
    private var erosion: Bitmap? = null
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val erodeP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val wispP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tintP = Paint()
    private val rect = RectF()

    private val cameraRig = KineticCamera3D()
    private val camPose = MutableCameraPose3D()

    private class SW(
        var x: Float,
        var y: Float,
        var w: Float,
        var h: Float,
        var size: Float,
        var vertical: Boolean,
        var medium: Boolean,
        var slideX: Float,
        var slideY: Float,
    )

    private val sw = ArrayList<SW>(8)
    private var anchor = 0
    private var nWords = 0
    private var lightTone = true
    private var singleUpper = ""
    private val connectors = setOf(
        "of", "the", "a", "an", "on", "in", "my", "to", "and", "i", "i'm", "your", "out", "hand",
    )

    override fun onSize(w: Int, h: Int) {
        textLayer.ensure(w, h)
        erosion?.let { if (!it.isRecycled) it.recycle() }
        erosion = Textures.erosionStrip(max(1, w / 2), max(1, h / 8), 71L)
    }

    private fun overlaps(x: Float, y: Float, w: Float, h: Float, skip: Int): Boolean {
        for (i in 0 until sw.size) {
            if (i == skip) continue
            val o = sw[i]
            if (abs(x - o.x) < (w + o.w) * 0.5f + 2f * u && abs(y - o.y) < (h + o.h) * 0.5f + 2f * u) {
                return true
            }
        }
        return false
    }

    private fun buildLayout(line: CaptionLine) {
        sw.clear()
        nWords = min(7, line.words.size)
        lightTone = (HashRand.mix(line.startMs) and 1L) == 0L
        val gutter = 5f * u
        anchor = 0
        if (nWords == 1) {
            textP.typeface = tf
            textP.letterSpacing = 0.04f
            val up = line.words[0].text.uppercase(Locale.ROOT)
            singleUpper = up
            val size = TextFit.fit(textP, up, vw * 0.75f, vh * 0.16f)
            val w = textP.measureText(up)
            sw.add(SW(0f, 0f, w, size, size, false, false, 0f, 0f))
            return
        }
        for (i in 0 until nWords) {
            if (line.words[i].text.length > line.words[anchor].text.length) anchor = i
        }
        val anchorSize = vh * 0.14f
        val sizes = FloatArray(nWords)
        val ws = FloatArray(nWords)
        val vert = BooleanArray(nWords)
        var vertUsed = false
        for (i in 0 until nWords) {
            val t = line.words[i].text
            val conn = connectors.contains(t.lowercase(Locale.ROOT))
            sizes[i] = when {
                i == anchor -> anchorSize
                conn -> anchorSize * 0.36f
                else -> anchorSize * 0.62f
            }
            vert[i] = nWords >= 4 && conn && !vertUsed
            if (vert[i]) vertUsed = true
            // Mirror the draw-time face exactly: draw() renders the anchor AND all non-connector
            // ("medium") words with tfMed, so reserved overlap boxes must be measured with the
            // same face — otherwise drawn glyphs are wider than their reserved boxes and
            // non-connector words can visually collide in the stacked layout.
            textP.typeface = if (i == anchor || !conn) tfMed else tf
            sizes[i] = TextFit.fit(textP, t, vw * 0.5f, sizes[i])
            textP.letterSpacing = if (sizes[i] < vh * 0.06f) 0.02f else 0f
            ws[i] = textP.measureText(t)
        }
        val aw = ws[anchor]
        val ah = sizes[anchor]
        for (i in 0 until nWords) {
            if (i == anchor) {
                sw.add(SW(0f, 0f, aw, ah, sizes[i], false, true, 0f, 0f))
                continue
            }
            val w = if (vert[i]) sizes[i] else ws[i]
            val h = if (vert[i]) ws[i] else sizes[i]
            var bestX = 0f
            var bestY = -ah * 0.5f - gutter - h * 0.5f
            var bestScore = Float.MAX_VALUE
            val cand = arrayOf(
                floatArrayOf(0f, -ah * 0.5f - gutter - h * 0.5f, 0f, -1f),
                floatArrayOf(0f, ah * 0.5f + gutter + h * 0.5f, 0f, 1f),
                floatArrayOf(-aw * 0.5f - gutter - w * 0.5f, 0f, -1f, 0f),
                floatArrayOf(aw * 0.5f + gutter + w * 0.5f, 0f, 1f, 0f),
            )
            for (c in cand) {
                var x = c[0]
                var y = c[1]
                var tries = 0
                while (overlaps(x, y, w, h, -1) && tries < 8) {
                    x += c[2] * (w + gutter)
                    y += c[3] * (h + gutter)
                    tries++
                }
                if (overlaps(x, y, w, h, -1)) continue
                var minX = -aw * 0.5f
                var maxX = aw * 0.5f
                var minY = -ah * 0.5f
                var maxY = ah * 0.5f
                for (o in sw) {
                    minX = min(minX, o.x - o.w * 0.5f)
                    maxX = max(maxX, o.x + o.w * 0.5f)
                    minY = min(minY, o.y - o.h * 0.5f)
                    maxY = max(maxY, o.y + o.h * 0.5f)
                }
                minX = min(minX, x - w * 0.5f)
                maxX = max(maxX, x + w * 0.5f)
                minY = min(minY, y - h * 0.5f)
                maxY = max(maxY, y + h * 0.5f)
                val score = (maxX - minX) * (maxY - minY)
                if (score < bestScore) {
                    bestScore = score
                    bestX = x
                    bestY = y
                }
            }
            sw.add(
                SW(
                    x = bestX,
                    y = bestY,
                    w = w,
                    h = h,
                    size = sizes[i],
                    vertical = vert[i],
                    medium = !connectors.contains(line.words[i].text.lowercase(Locale.ROOT)),
                    slideX = if (bestX < 0) 12f * u else if (bestX > 0) -12f * u else 0f,
                    slideY = if (bestY < 0) 12f * u else if (bestY > 0) -12f * u else 0f,
                ),
            )
        }
    }

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        line: CaptionLine?,
        playbackSpeed: Float = 1f,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val es = SyncMath.effSec(positionMs, sp)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)

        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var latest = Long.MIN_VALUE
        var latestIdx = 0
        var revealed = 0
        for (i in 0 until nWords) {
            if (positionMs < line.words[i].startMs) continue
            revealed++
            val o = sw[i]
            minX = min(minX, o.x - o.w * 0.5f)
            maxX = max(maxX, o.x + o.w * 0.5f)
            minY = min(minY, o.y - o.h * 0.5f)
            maxY = max(maxY, o.y + o.h * 0.5f)
            if (line.words[i].startMs >= latest) {
                latest = line.words[i].startMs
                latestIdx = i
            }
        }
        if (revealed == 0) return false
        val bw = max(1f, maxX - minX)
        val bh = max(1f, maxY - minY)
        val latestW = line.words[latestIdx]
        val camT = SyncMath.damped(
            SyncMath.clamp01((positionMs - latest) / SyncMath.entryMs(SyncMath.wordDur(latestW), pacingMode, sp)),
            pacingMode.overshoot,
        )
        val targetS = min(min(vw * 0.82f / bw, vh * 0.6f / bh), 1.35f)
        val scale = SyncMath.lerp(1f, targetS, camT)
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f

        val focusX = (sw[latestIdx].x / max(1f, vw * 0.5f)).coerceIn(-1f, 1f)
        val focusY = (sw[latestIdx].y / max(1f, vh * 0.5f)).coerceIn(-1f, 1f)
        CameraRigMath.evaluateInto(
            out = camPose,
            positionMs = positionMs,
            wordStartMs = latestW.startMs,
            wordDurationMs = SyncMath.wordDur(latestW),
            wordIndex = latestIdx,
            lineSeed = line.startMs,
            beatGlow = beat,
            playbackSpeed = sp,
            pacingMode = pacingMode,
            unitPx = u,
            intensity = 0.90f,
            focusX = focusX,
            focusY = focusY,
        )

        val tc = textLayer.ensure(vw, vh)
        textLayer.clear()
        val ink = if (lightTone) lightInk else darkInk
        for (i in 0 until nWords) {
            val w = line.words[i]
            if (positionMs < w.startMs) continue
            val o = sw[i]
            val e = SyncMath.clamp01(
                (positionMs - w.startMs) / SyncMath.entryMs(SyncMath.wordDur(w), pacingMode, sp),
            )
            val slide = 1f - SyncMath.easeOutCubic(e)
            textP.typeface = if (o.medium || i == anchor) tfMed else tf
            textP.letterSpacing = if (nWords == 1) 0.04f else if (o.size < vh * 0.06f) 0.02f else 0f
            textP.textSize = o.size
            textP.color = alphaOf(ink, (if (lightTone) 0.90f else 0.88f) * SyncMath.easeOutCubic(e) * fade)
            val txt = if (nWords == 1) singleUpper else w.text
            // Three parallax depth tiers: anchor foreground, content mid-ground, vertical connectors background
            val depth = when {
                i == anchor -> 1.05f
                o.vertical -> 0.58f
                else -> 0.82f
            }
            tc.save()
            cameraRig.applyToCanvas(tc, vw, vh, camPose, depthScale = depth)
            tc.translate(vw * 0.5f, vh * 0.5f)
            tc.scale(scale, scale)
            tc.translate(-cx * camT + o.x + o.slideX * slide, -cy * camT + o.y + o.slideY * slide)
            if (o.vertical) tc.rotate(-90f)
            val drawX = -textP.measureText(txt) * 0.5f
            if (i == latestIdx) {
                cameraRig.drawWithMotionEcho(
                    tc, textP, txt, drawX, o.size * 0.34f, camPose, maxEchoes = 1, rotatedCcw90 = o.vertical,
                )
            } else {
                tc.drawText(txt, drawX, o.size * 0.34f, textP)
            }
            tc.restore()
        }

        erodeP.alpha = 56
        erosion?.let {
            if (!it.isRecycled) {
                rect.set(0f, vh * 0.5f, vw.toFloat(), vh * 0.78f)
                tc.drawBitmap(it, null, rect, erodeP)
            }
        }
        overP.alpha = 255
        textLayer.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }

        tintP.color = alphaOf(tint, 0.10f * fade)
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), tintP)
        wispP.strokeWidth = 1.2f * u
        canvas.save()
        cameraRig.applyToCanvas(canvas, vw, vh, camPose, depthScale = 1.35f)
        for (i in 0 until 11) {
            val bx = vw * HashRand.f01(line.startMs + i * 3L)
            val x = bx + sin(es * 0.2f + i * 1.3f) * 8f * u
            wispP.color = alphaOf(if (lightTone) lightInk else darkInk, 0.08f * fade)
            canvas.drawLine(x, vh * 0.3f, x + 3f * u, vh * 0.72f, wispP)
        }
        canvas.restore()
        return true
    }

    override fun release() {
        textLayer.release()
        erosion?.let { if (!it.isRecycled) it.recycle() }
        erosion = null
        resetBaseState()
    }
}
