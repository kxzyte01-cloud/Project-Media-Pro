package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class CrimsonCutoutDuotoneTemplate : BaseLyricTemplate() {

    private val wash = OffscreenLayer()
    private val textLayer = OffscreenLayer()
    private var subjectMask: Bitmap? = null
    private val maskM = Matrix()

    private val blackItalic = Typeface.create("sans-serif-black", Typeface.ITALIC)
    private val black = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val sansBold = Typeface.create("sans-serif", Typeface.BOLD)

    private val inkP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cutP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = black
        letterSpacing = -0.02f
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val washFillP = Paint()
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val maskP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val vignetteP = Paint()

    private val cameraRig = KineticCamera3D()
    private val camPose = MutableCameraPose3D()

    private val wx = FloatArray(24)
    private val wy = FloatArray(24)
    private val wsz = FloatArray(24)
    private val wItalic = BooleanArray(24)
    private var heroIdx = 0
    private var nWords = 0
    private var chorusLine = false
    private var heroFit = 0f
    private var heroUpper = ""

    fun setSubjectMask(mask: Bitmap?) {
        subjectMask = mask
        if (mask != null && vw > 0 && mask.width > 0 && mask.height > 0) {
            maskM.reset()
            maskM.postScale(vw.toFloat() / mask.width, vh.toFloat() / mask.height)
        }
    }

    override fun onSize(w: Int, h: Int) {
        wash.ensure(w, h)
        textLayer.ensure(w, h)
        vignetteP.shader = RadialGradient(
            w * 0.5f, h * 0.5f, max(w, h) * 0.72f,
            intArrayOf(0, 0, 0x40000000),
            floatArrayOf(0f, 0.66f, 1f),
            Shader.TileMode.CLAMP,
        )
        subjectMask?.let {
            if (it.width > 0 && it.height > 0) {
                maskM.reset()
                maskM.postScale(w.toFloat() / it.width, h.toFloat() / it.height)
            }
        }
    }

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        heroIdx = 0
        for (i in 0 until nWords) {
            if (line.words[i].text.length > line.words[heroIdx].text.length) heroIdx = i
        }
        chorusLine = nWords <= 2 && line.words[heroIdx].text.length <= 8
        val landscape = vw >= vh
        heroUpper = line.words[heroIdx].text.uppercase(Locale.ROOT)
        inkP.typeface = black
        inkP.letterSpacing = -0.02f
        heroFit = TextFit.fit(
            inkP,
            heroUpper,
            vw * 0.76f,
            if (landscape) vh * 0.30f else vh * 0.20f,
        )
        inkP.letterSpacing = -0.03f
        for (i in 0 until nWords) {
            val w = line.words[i]
            val h1 = HashRand.mix(line.startMs + i * 31L)
            if (i == heroIdx) {
                wx[i] = vw * 0.5f
                wy[i] = vh * 0.48f
                wsz[i] = vh * 0.16f
                wItalic[i] = false
            } else {
                val small = w.text.length <= 3
                wsz[i] = if (small) vh * 0.065f else vh * 0.09f
                wx[i] = vw * (0.25f + 0.5f * HashRand.f01(h1))
                wy[i] = vh * (0.28f + 0.4f * HashRand.f01(h1 + 5L))
                wItalic[i] = (h1 and 2L) == 0L
            }
            inkP.typeface = if (wItalic[i]) blackItalic else sansBold
            wsz[i] = TextFit.fit(inkP, w.text, vw * 0.6f, wsz[i])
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
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (lineChanged(line) || resized) buildLayout(line)

        var aw = 0
        for (i in 0 until nWords) if (positionMs >= line.words[i].startMs) aw = i
        val activeWord = line.words[aw]
        val hero = line.words[heroIdx]
        val heroActive = positionMs >= hero.startMs
        val stateB = heroActive && (beat > 0.62f || chorusLine)

        // Track 3D camera yaw/pitch toward the newly spoken word's position
        val focusX = if (vw > 0) ((wx[aw] / vw.toFloat()) - 0.5f) * 2f else 0f
        val focusY = if (vh > 0) ((wy[aw] / vh.toFloat()) - 0.5f) * 2f else 0f
        CameraRigMath.evaluateInto(
            out = camPose,
            positionMs = positionMs,
            wordStartMs = activeWord.startMs,
            wordDurationMs = SyncMath.wordDur(activeWord),
            wordIndex = aw,
            lineSeed = line.startMs,
            beatGlow = beat,
            playbackSpeed = sp,
            pacingMode = pacingMode,
            unitPx = u,
            intensity = if (stateB) 1.10f else 0.90f,
            focusX = focusX,
            focusY = focusY,
        )

        val entry = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val et = SyncMath.clamp01((positionMs - activeWord.startMs) / entry)
        val amp = when (pacingMode) {
            LyricsPacingMode.FAST -> 0.06f
            LyricsPacingMode.SPEECH -> 0.045f
            else -> 0.03f
        }
        val punch = 1f + amp * sin(Math.PI.toFloat() * et)

        if (stateB) {
            val wc = wash.ensure(vw, vh)
            wash.clear()
            washFillP.color = 0xFFE81010.toInt()
            wc.drawPaint(washFillP)
            washFillP.color = alphaOf(0xFFB00404.toInt(), 0.35f)
            wc.drawPaint(washFillP)
            val txt = heroUpper
            val wp = SyncMath.wordProgress(positionMs, hero)
            var shown = if (SyncMath.wordDur(hero) > 500f && txt.length > 4) {
                val chunks = (txt.length / 3).coerceIn(2, 4)
                val per = (txt.length + chunks - 1) / chunks
                val k = (SyncMath.clamp01(wp / 0.7f) * chunks).toInt().coerceAtLeast(1)
                min(txt.length, k * per)
            } else {
                txt.length
            }
            if (shown in 1 until txt.length && Character.isHighSurrogate(txt[shown - 1])) {
                shown++
            }
            cutP.typeface = black
            cutP.textScaleX = 1f
            cutP.letterSpacing = -0.02f
            cutP.textSize = heroFit
            val full = cutP.measureText(txt)
            val cx = vw * 0.5f - full * 0.5f
            wc.save()
            cameraRig.applyToCanvas(wc, vw, vh, camPose, depthScale = 1.0f)
            wc.translate(vw * 0.5f, vh * 0.5f)
            wc.scale(punch, punch)
            wc.drawText(txt, 0, shown, cx - vw * 0.5f, cutP.textSize * 0.34f, cutP)
            wc.restore()
            overP.alpha = (255 * 0.78f * fade).toInt()
            wash.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }
            if (subjectMask == null) {
                vignetteP.alpha = (255 * fade).toInt()
                canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), vignetteP)
            }
        } else {
            val tc = textLayer.ensure(vw, vh)
            textLayer.clear()
            inkP.letterSpacing = -0.03f
            for (i in 0 until nWords) {
                val w = line.words[i]
                if (positionMs < w.startMs) continue
                val e = SyncMath.clamp01(
                    (positionMs - w.startMs) / SyncMath.entryMs(SyncMath.wordDur(w), pacingMode, sp),
                )
                val s = SyncMath.popScale(e)
                inkP.typeface = if (wItalic[i]) blackItalic else sansBold
                inkP.textSize = wsz[i]
                val tw = inkP.measureText(w.text)
                val alpha = (if (i == heroIdx) 0.88f else 0.78f) * SyncMath.easeOutCubic(e) * fade
                inkP.color = alphaOf(lerpColor(0xFFC80808.toInt(), 0xFFE01414.toInt(), HashRand.f01(w.startMs)), alpha)
                val depth = if (i == heroIdx) 1.05f else 0.68f
                tc.save()
                cameraRig.applyToCanvas(tc, vw, vh, camPose, depthScale = depth)
                tc.translate(wx[i], wy[i])
                tc.scale(s * (if (i == aw) punch else 1f), s * (if (i == aw) punch else 1f))
                if (i == aw) {
                    // Draw echoes shadowless to avoid 3x CPU blur passes on software OffscreenLayer
                    inkP.clearShadowLayer()
                    cameraRig.drawWithMotionEcho(
                        tc, inkP, w.text, -tw * 0.5f, inkP.textSize * 0.34f, camPose, drawPrimary = false,
                    )
                }
                inkP.setShadowLayer(4f * u, 0f, 2f * u, alphaOf(0xFF380000.toInt(), 0.35f * fade))
                tc.drawText(w.text, -tw * 0.5f, inkP.textSize * 0.34f, inkP)
                tc.restore()
            }
            inkP.clearShadowLayer()
            subjectMask?.let {
                if (!it.isRecycled) tc.drawBitmap(it, maskM, maskP)
            }
            overP.alpha = 255
            textLayer.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }
            if (subjectMask == null) {
                vignetteP.alpha = 140
                canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), vignetteP)
            }
        }
        return true
    }

    override fun release() {
        wash.release()
        textLayer.release()
        vignetteP.shader = null
        subjectMask = null
        resetBaseState()
    }
}
