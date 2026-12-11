package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class CrimsonDomeRainTemplate : BaseLyricTemplate() {

    /* ---- Layer 1: atmosphere ---- */
    private var domeGrad: RadialGradient? = null
    private var rimGrad: RadialGradient? = null
    private val gradM = Matrix()
    private val atmoP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimP = Paint()
    private var glowCx = 0f
    private var glowCy = 0f
    private var glowR = 1f
    private var glowScaleLive = 1f
    private var glowAlphaLive = 0.4f

    /* ---- Layer 2: 3-row lockup ---- */
    private val lock = OffscreenLayer()
    private var speckle: Bitmap? = null
    private var bmpW = 0
    private var bmpH = 0
    private val blackWide = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val condHero = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val row0P = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = blackWide
        textScaleX = 1.16f
        letterSpacing = -0.02f
    }
    private val row1P = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condHero
        textScaleX = 0.74f
        letterSpacing = -0.015f
    }
    private val row1FillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condHero
        textScaleX = 0.74f
        letterSpacing = -0.015f
    }
    private val glowWideP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = blackWide
        textScaleX = 1.16f
        letterSpacing = -0.02f
    }
    private val glowTightP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = blackWide
        textScaleX = 1.16f
        letterSpacing = -0.02f
    }
    private val heroGlowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condHero
        textScaleX = 0.74f
        letterSpacing = -0.015f
    }
    private val speckleP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private var row0Grad: LinearGradient? = null
    private var row2Grad: LinearGradient? = null
    private val rowRect = RectF()

    private val rowText = arrayOf("", "", "")
    private val rowSize = FloatArray(3)
    private val rowY = FloatArray(3)
    private val slotStart = LongArray(3)
    private val slotEnd = LongArray(3)
    private val popS = FloatArray(3)
    private val redRows = intArrayOf(0, 2)
    private var heroIdx = 0
    private var heroWordStart = 0L
    private var heroWordDur = 0f
    private var echoRow2 = false

    /* ---- Layer 3: 28x20 fisheye mesh ---- */
    private val mesh = MeshGrid(28, 20)
    private val meshP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val meshRedP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    1f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    }

    /* ---- Layer 5: rain ---- */
    private val beadX = FloatArray(110)
    private val beadY = FloatArray(110)
    private val beadR = FloatArray(110)
    private val dropBX = FloatArray(48)
    private val dropSpeed = FloatArray(48)
    private val dropR = FloatArray(48)
    private val dropPhase = FloatArray(48)
    private val dropFreq = FloatArray(48)
    private val dropOff = FloatArray(48)
    private val rainP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rainStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val oval = RectF()
    private val arcRect = RectF()

    override fun onSize(w: Int, h: Int) {
        glowCx = w * 0.5f
        glowCy = h * 0.5f
        glowR = max(1f, 0.68f * min(w, h))
        domeGrad = RadialGradient(
            glowCx, glowCy, glowR,
            intArrayOf(0xFFFF1E1E.toInt(), 0xFFA80A0A.toInt(), 0xFF3A0406.toInt(), 0x00000000),
            floatArrayOf(0f, 0.32f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        rimGrad = RadialGradient(
            glowCx, glowCy, glowR * 1.15f,
            intArrayOf(0x00000000, 0x00000000, 0x59000000),
            floatArrayOf(0f, 0.72f / 1.15f, 1f),
            Shader.TileMode.CLAMP,
        )
        atmoP.shader = domeGrad
        rimP.shader = rimGrad

        bmpW = max(2, (w * 0.88f).toInt())
        bmpH = max(2, (h * 0.58f).toInt())
        lock.ensure(bmpW, bmpH)
        speckle?.let { if (!it.isRecycled) it.recycle() }
        speckle = Textures.speckleTile(96, 404L, 0xFF240202.toInt(), 0.9f)
        row0Grad = LinearGradient(
            0f, 0f, 0f, max(1f, bmpH * 0.185f),
            0xFFFF3030.toInt(), 0xFFD40E12.toInt(),
            Shader.TileMode.CLAMP,
        )
        row2Grad = LinearGradient(
            0f, bmpH * 0.72f, 0f, max(bmpH * 0.72f + 1f, bmpH * 0.95f),
            0xFFCC0C10.toInt(), 0xFFFF2A2A.toInt(),
            Shader.TileMode.CLAMP,
        )
        val bloomBase = max(4f, bmpH * 0.285f)
        glowWideP.maskFilter = BlurMaskFilter(max(1f, bloomBase * 0.22f), BlurMaskFilter.Blur.NORMAL)
        glowTightP.maskFilter = BlurMaskFilter(max(1f, bloomBase * 0.09f), BlurMaskFilter.Blur.NORMAL)
        heroGlowP.maskFilter = BlurMaskFilter(max(1f, bloomBase * 0.14f), BlurMaskFilter.Blur.NORMAL)

        val r = SeededRand(1234L)
        for (i in 0 until 110) {
            val ang = r.range(0f, 6.283f)
            val rad = glowR * (0.30f + 0.65f * sqrt(r.next()))
            beadX[i] = glowCx + cos(ang) * rad * 1.15f
            beadY[i] = glowCy + sin(ang) * rad
            beadR[i] = r.range(1.2f, 3.5f) * u
        }
        for (i in 0 until 48) {
            dropBX[i] = r.range(0f, w.toFloat())
            dropSpeed[i] = r.range(h * 0.10f, h * 0.32f)
            dropR[i] = r.range(2.2f, 5.2f) * u
            dropPhase[i] = r.range(0f, 6.283f)
            dropFreq[i] = r.range(0.010f, 0.030f) / max(0.25f, u)
            dropOff[i] = r.range(0f, h * 2f)
        }
        if (heroWordDur > 0f) fitRows()
    }

    private fun buildLayout(line: CaptionLine) {
        val ws = line.words
        val n = ws.size
        heroIdx = 0
        for (i in 0 until n) {
            if (ws[i].text.length > ws[heroIdx].text.length) heroIdx = i
        }
        heroWordStart = ws[heroIdx].startMs
        heroWordDur = SyncMath.wordDur(ws[heroIdx])
        echoRow2 = false
        when {
            n == 1 -> {
                val up = ws[0].text.uppercase(Locale.ROOT)
                rowText[0] = ""
                rowText[1] = up
                rowText[2] = up
                echoRow2 = true
                slotStart[0] = ws[0].startMs
                slotEnd[0] = ws[0].endMs
                slotStart[1] = ws[0].startMs
                slotEnd[1] = ws[0].endMs
                slotStart[2] = ws[0].startMs + (0.18f * SyncMath.wordDur(ws[0])).toLong()
                slotEnd[2] = ws[0].endMs
            }
            n == 2 -> {
                val up0 = ws[0].text.uppercase(Locale.ROOT)
                val up1 = ws[1].text.uppercase(Locale.ROOT)
                rowText[0] = up0
                rowText[1] = up1
                rowText[2] = up1
                echoRow2 = true
                slotStart[0] = ws[0].startMs
                slotEnd[0] = ws[0].endMs
                slotStart[1] = ws[1].startMs
                slotEnd[1] = ws[1].endMs
                slotStart[2] = ws[1].startMs + (0.18f * SyncMath.wordDur(ws[1])).toLong()
                slotEnd[2] = ws[1].endMs
            }
            else -> {
                val top = StringBuilder()
                val bottom = StringBuilder()
                for (i in 0 until heroIdx) {
                    if (i > 0) top.append(' ')
                    top.append(ws[i].text.uppercase(Locale.ROOT))
                }
                for (i in heroIdx + 1 until n) {
                    if (bottom.isNotEmpty()) bottom.append(' ')
                    bottom.append(ws[i].text.uppercase(Locale.ROOT))
                }
                rowText[0] = top.toString()
                rowText[1] = ws[heroIdx].text.uppercase(Locale.ROOT)
                if (bottom.isEmpty() && n <= 4) {
                    rowText[2] = rowText[1]
                    echoRow2 = true
                } else {
                    rowText[2] = bottom.toString()
                }
                slotStart[0] = ws[0].startMs
                slotEnd[0] = ws[max(0, heroIdx - 1)].endMs
                slotStart[1] = ws[heroIdx].startMs
                slotEnd[1] = ws[heroIdx].endMs
                if (echoRow2) {
                    slotStart[2] = ws[n - 1].startMs + (0.18f * SyncMath.wordDur(ws[n - 1])).toLong()
                    slotEnd[2] = ws[n - 1].endMs
                } else {
                    slotStart[2] = ws[min(n - 1, heroIdx + 1)].startMs
                    slotEnd[2] = ws[n - 1].endMs
                }
            }
        }
        fitRows()
    }

    private fun fitRows() {
        if (bmpW == 0) return
        rowSize[0] = TextFit.fit(row0P, rowText[0], bmpW * 0.94f, bmpH * 0.185f)
        rowSize[1] = TextFit.fit(row1P, rowText[1], bmpW * 0.94f, bmpH * 0.285f)
        rowSize[2] = TextFit.fit(row0P, rowText[2], bmpW * 0.94f, bmpH * 0.185f)
        rowY[0] = bmpH * 0.20f
        rowY[1] = bmpH * 0.56f
        rowY[2] = bmpH * 0.90f
    }

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        line: CaptionLine?,
        rainEnabled: Boolean,
        playbackSpeed: Float = 1f,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val es = SyncMath.effSec(positionMs, sp)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (lineChanged(line)) buildLayout(line)

        var lockEnergy = 0f
        for (s in 0 until 3) {
            popS[s] = 0f
            if (rowText[s].isEmpty()) continue
            val slotDur = max(60f, (slotEnd[s] - slotStart[s]).toFloat())
            val popWindow = (slotDur * pacingMode.entryFraction).coerceIn(35f / sp, 220f / sp)
            popS[s] = SyncMath.clamp01((positionMs - slotStart[s]) / popWindow)
            if (s == 1) lockEnergy = SyncMath.clamp01((positionMs - slotStart[1]) / slotDur)
        }
        val slamWindow = (heroWordDur * 0.45f).coerceIn(60f / sp, 280f / sp)
        val slam = SyncMath.slam(positionMs, heroWordStart, slamWindow)

        /* ---- Layer 1: nocturnal crimson dome atmosphere ---- */
        glowScaleLive = (1f + 0.14f * max(beat, lockEnergy)) * (1f + 0.025f * sin(es * 1.8f))
        glowAlphaLive = min(0.58f, 0.30f + 0.28f * max(beat, slam))
        gradM.reset()
        gradM.postTranslate(-glowCx, -glowCy)
        gradM.postScale(glowScaleLive, glowScaleLive)
        gradM.postTranslate(glowCx, glowCy)
        domeGrad?.setLocalMatrix(gradM)
        atmoP.alpha = (255 * glowAlphaLive * fade).toInt()
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), atmoP)

        /* ---- Layer 2: 3-row dual-typography lockup ---- */
        val lc = lock.ensure(bmpW, bmpH)
        lock.clear()
        for (s in redRows) {
            if (rowText[s].isEmpty() || positionMs < slotStart[s]) continue
            val a = SyncMath.easeOutCubic(popS[s]) * (if (s == 2 && echoRow2) 0.74f else 1f)
            val scale = SyncMath.popScale(popS[s])
            row0P.textSize = rowSize[s]
            glowWideP.textSize = rowSize[s]
            glowTightP.textSize = rowSize[s]
            val tw = row0P.measureText(rowText[s])
            lc.save()
            lc.translate(bmpW * 0.5f, rowY[s])
            lc.scale(scale, scale)
            glowWideP.color = alphaOf(0xFFFF1414.toInt(), 0.32f * a * pacingMode.bloomMul)
            lc.drawText(rowText[s], -tw * 0.5f, 0f, glowWideP)
            glowTightP.color = alphaOf(0xFFFF3A2A.toInt(), 0.48f * a * pacingMode.bloomMul)
            lc.drawText(rowText[s], -tw * 0.5f, 0f, glowTightP)
            row0P.shader = if (s == 0) row0Grad else row2Grad
            row0P.color = alphaOf(Color.WHITE, a)
            lc.drawText(rowText[s], -tw * 0.5f, 0f, row0P)
            row0P.shader = null
            lc.restore()
        }

        speckleP.alpha = 130
        speckle?.let {
            if (!it.isRecycled) {
                rowRect.set(0f, 0f, bmpW.toFloat(), rowY[0] + rowSize[0] * 0.3f)
                lc.drawBitmap(it, null, rowRect, speckleP)
                rowRect.set(0f, rowY[2] - rowSize[2], bmpW.toFloat(), bmpH.toFloat())
                lc.drawBitmap(it, null, rowRect, speckleP)
            }
        }

        if (rowText[1].isNotEmpty() && positionMs >= slotStart[1]) {
            val a = SyncMath.easeOutCubic(popS[1])
            val scale = SyncMath.popScale(popS[1])
            row1P.textSize = rowSize[1]
            row1FillP.textSize = rowSize[1]
            heroGlowP.textSize = rowSize[1]
            val tw = row1P.measureText(rowText[1])
            lc.save()
            lc.translate(bmpW * 0.5f, rowY[1])
            lc.scale(scale, scale)
            heroGlowP.color = alphaOf(0xFFFFE4E4.toInt(), 0.40f * a * pacingMode.bloomMul)
            heroGlowP.style = Paint.Style.STROKE
            heroGlowP.strokeWidth = max(2.5f, rowSize[1] * 0.048f)
            lc.drawText(rowText[1], -tw * 0.5f, 0f, heroGlowP)
            row1FillP.color = alphaOf(Color.WHITE, 0.10f * a)
            lc.drawText(rowText[1], -tw * 0.5f, 0f, row1FillP)
            row1P.style = Paint.Style.STROKE
            row1P.strokeWidth = max(2.5f, rowSize[1] * 0.048f)
            row1P.color = alphaOf(Color.WHITE, a)
            lc.drawText(rowText[1], -tw * 0.5f, 0f, row1P)
            lc.restore()
        }

        /* ---- Layer 3: true CC-Sphere fisheye mesh + chromatic edge split + camera ---- */
        val swayX = 3f * u * sin(es * 0.9f)
        val swayY = 2f * u * cos(es * 1.1f)
        val push = when (pacingMode) {
            LyricsPacingMode.MELODIC -> 0.035f
            LyricsPacingMode.SPEECH -> 0.055f
            else -> 0.085f
        }
        val shake = if (pacingMode == LyricsPacingMode.FAST) 2f * u * slam else 0f
        val cx = vw * 0.5f + swayX + shake * sin(es * 57f)
        val cy = vh * 0.5f + swayY + shake * cos(es * 49f)
        val camScale = 1f + push * slam
        val domeStrength = 0.56f
        val norm = sin((Math.PI.toFloat() / 2f) * domeStrength)
        val halfW = bmpW * 0.52f * camScale
        val halfH = bmpH * 0.54f * camScale
        var k = 0
        for (j in 0..20) {
            for (i in 0..28) {
                val uu = mesh.uv[k]
                val vv = mesh.uv[k + 1]
                val r = sqrt(uu * uu + vv * vv)
                val rEff = min(r, 1.38f)
                val theta = rEff * (Math.PI.toFloat() / 2f) * domeStrength
                val scale = if (rEff > 0.0001f) sin(theta) / (rEff * norm) else 1f
                val xd = uu * scale * (1f + 0.16f * (1f - vv * vv))
                val yd = vv * scale * (1f + 0.22f * (1f - uu * uu))
                mesh.verts[k] = cx + xd * halfW
                mesh.verts[k + 1] = cy + yd * halfH
                mesh.aux[k] = cx + (mesh.verts[k] - cx) * 1.012f
                mesh.aux[k + 1] = cy + (mesh.verts[k + 1] - cy) * 1.012f
                k += 2
            }
        }
        val lockBmp = lock.bitmap ?: return false
        meshP.alpha = (255 * fade).toInt()
        if (beat > 0.35f || slam > 0.05f) {
            meshRedP.alpha = (255 * 0.28f * fade).toInt()
            canvas.drawBitmapMesh(lockBmp, 28, 20, mesh.aux, 0, null, 0, meshRedP)
        }
        canvas.drawBitmapMesh(lockBmp, 28, 20, mesh.verts, 0, null, 0, meshP)

        /* ---- Layer 4: glass rim vignette ---- */
        rimP.alpha = (255 * fade).toInt()
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), rimP)

        /* ---- Layer 5: photorealistic backlit rain-on-glass ---- */
        if (rainEnabled) {
            for (i in 0 until 110) {
                val e = glowEnvelopeAt(beadX[i], beadY[i])
                if (e < 0.04f) continue
                val pulse = 0.85f + 0.15f * sin(es * 0.7f + i)
                val rr = beadR[i] * pulse
                rainStroke.color = alphaOf(0xFF0A0000.toInt(), 0.55f * e * fade)
                rainStroke.strokeWidth = max(1f, rr * 0.3f)
                canvas.drawCircle(beadX[i], beadY[i], rr, rainStroke)
                rainP.color = alphaOf(0xFFFF2A2A.toInt(), 0.12f * e * fade)
                canvas.drawCircle(beadX[i], beadY[i], rr * 0.8f, rainP)
                rainP.color = alphaOf(0xFFFFE8E8.toInt(), 0.7f * e * fade)
                canvas.drawCircle(beadX[i] - rr * 0.3f, beadY[i] - rr * 0.3f, max(0.8f, rr * 0.22f), rainP)
            }
            val cycle = vh + 160f * u
            for (i in 0 until 48) {
                val rawY = ((es * dropSpeed[i] + dropOff[i]) % cycle + cycle) % cycle
                val y = rawY - 80f * u
                val r = dropR[i]
                fun xAt(yy: Float): Float = dropBX[i] + sin(yy * dropFreq[i] + dropPhase[i]) * 4.5f * u
                val x = xAt(y)
                val e = glowEnvelopeAt(x, y)
                if (e < 0.03f) continue
                val trailLen = r * 14f
                var py = y - trailLen
                var px = xAt(py)
                rainStroke.strokeWidth = 0.24f * r
                for (sgm in 1..6) {
                    val ny = y - trailLen * (1f - sgm / 6f)
                    val nx = xAt(ny)
                    val ta = 0.62f * (sgm / 6f) * e * fade
                    rainStroke.color = alphaOf(lerpColor(0xFFFF2424.toInt(), 0xFFFFDADA.toInt(), e), ta)
                    canvas.drawLine(px, py, nx, ny, rainStroke)
                    px = nx
                    py = ny
                }
                val rx = r * 0.85f
                val ry = r * 1.18f
                rainP.color = alphaOf(0xFF0A0000.toInt(), 0.35f * e * fade)
                oval.set(x - rx, y - ry + 1.5f * u, x + rx, y + ry + 1.5f * u)
                canvas.drawOval(oval, rainP)

                oval.set(x - rx, y - ry, x + rx, y + ry)
                rainP.color = alphaOf(0xFFFF2A2A.toInt(), 0.14f * e * fade)
                canvas.drawOval(oval, rainP)

                rainStroke.color = alphaOf(0xFF0A0000.toInt(), 0.72f * e * fade)
                rainStroke.strokeWidth = 0.24f * r
                canvas.drawOval(oval, rainStroke)

                arcRect.set(x - rx * 0.62f, y - ry * 0.1f, x + rx * 0.62f, y + ry * 0.92f)
                rainStroke.color = alphaOf(lerpColor(0xFFFF2424.toInt(), 0xFFFFDADA.toInt(), e), 0.85f * e * fade)
                rainStroke.strokeWidth = 0.36f * r
                canvas.drawArc(arcRect, 30f, 120f, false, rainStroke)

                rainP.color = alphaOf(Color.WHITE, 0.82f * e * fade)
                oval.set(
                    x - rx * 0.30f - rx * 0.16f, y - ry * 0.34f - ry * 0.12f,
                    x - rx * 0.30f + rx * 0.16f, y - ry * 0.34f + ry * 0.12f,
                )
                canvas.drawOval(oval, rainP)
            }
        }
        return true
    }

    fun glowEnvelopeAt(x: Float, y: Float): Float {
        val dx = x - glowCx
        val dy = y - glowCy
        val d = sqrt(dx * dx + dy * dy) / max(1f, glowR * glowScaleLive)
        val e = SyncMath.clamp01(1f - d)
        return e * e * (glowAlphaLive / 0.58f)
    }

    override fun release() {
        lock.release()
        atmoP.shader = null
        rimP.shader = null
        row0P.shader = null
        speckle?.let { if (!it.isRecycled) it.recycle() }
        speckle = null
        domeGrad = null
        rimGrad = null
        row0Grad = null
        row2Grad = null
        resetBaseState()
    }
}
