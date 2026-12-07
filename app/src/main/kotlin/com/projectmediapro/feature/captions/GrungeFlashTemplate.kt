package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class GrungeFlashTemplate : BaseLyricTemplate() {

    private val black = 0xFF040404.toInt()
    private val white = 0xFFF6F6F6.toInt()
    private val dimGray = 0xFF484848.toInt()
    private val bleedRed = 0xFFE62028.toInt()
    private val quietTf = Typeface.create("sans-serif", Typeface.BOLD)
    private val impactTf = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    private val letters = OffscreenLayer()
    private var grunge: Bitmap? = null
    private val bgP = Paint()
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bleedP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grungeP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dustP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val cameraRig = KineticCamera3D()
    private val camPose = MutableCameraPose3D()

    private val impactSize = FloatArray(24)
    private val upperWords = Array(24) { "" }
    private val quietX = FloatArray(24)
    private var impactLine = false
    private var nWords = 0
    private var quietSize = 0f
    private val dustX = FloatArray(56)
    private val dustY = FloatArray(56)
    private val dustR = FloatArray(56)

    override fun onSize(w: Int, h: Int) {
        letters.ensure(w, h)
        grunge?.let { if (!it.isRecycled) it.recycle() }
        grunge = Textures.grungeMask(w, h, 313L)
        val r = SeededRand(19L)
        for (i in 0 until 56) {
            val ang = r.range(0f, 6.283f)
            val rad = r.range(0.18f, 0.46f) * min(w, h)
            dustX[i] = w * 0.5f + cos(ang) * rad * 1.3f
            dustY[i] = h * 0.5f + sin(ang) * rad
            dustR[i] = r.range(1f, 3f) * u
        }
    }

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        var short = 0
        for (i in 0 until nWords) if (line.words[i].text.length <= 5) short++
        impactLine = nWords <= 3 && short == nWords
        quietSize = vh * 0.036f
        if (impactLine) {
            textP.typeface = impactTf
            textP.textScaleX = 0.78f
            textP.letterSpacing = -0.03f
            for (i in 0 until nWords) {
                val up = line.words[i].text.uppercase(Locale.ROOT)
                upperWords[i] = up
                impactSize[i] = TextFit.fit(
                    textP,
                    up,
                    vw * 0.74f,
                    vh * 0.42f,
                )
            }
            textP.textScaleX = 1f
        } else {
            textP.typeface = quietTf
            textP.letterSpacing = -0.02f
            quietSize = TextFit.fit(textP, line.text, vw * 0.88f, vh * 0.036f)
            val space = textP.measureText(" ")
            var total = 0f
            for (i in 0 until nWords) total += textP.measureText(line.words[i].text) + space
            var x = vw * 0.5f - (total - space) * 0.5f
            for (i in 0 until nWords) {
                quietX[i] = x
                x += textP.measureText(line.words[i].text) + space
            }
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
        if (lineChanged(line) || resized) buildLayout(line)

        var aw = 0
        for (i in 0 until nWords) if (positionMs >= line.words[i].startMs) aw = i
        val w = line.words[aw]
        val wp = SyncMath.wordProgress(positionMs, w)
        val sinceStart = positionMs - w.startMs
        val dimFrame = sinceStart in 0L until (16.7f / sp).toLong()

        CameraRigMath.evaluateInto(
            out = camPose,
            positionMs = positionMs,
            wordStartMs = w.startMs,
            wordDurationMs = SyncMath.wordDur(w),
            wordIndex = aw,
            lineSeed = line.startMs,
            beatGlow = beat,
            playbackSpeed = sp,
            pacingMode = pacingMode,
            unitPx = u,
            intensity = if (impactLine) 1.15f else 0.65f,
        )

        val polarity = (aw + (HashRand.mix(line.startMs) and 1L).toInt()) and 1
        if (impactLine) {
            val bg = if (polarity == 0) black else white
            val ink = if (polarity == 0) white else black
            bgP.color = alphaOf(if (dimFrame) dimGray else bg, fade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)

            // Subtle offset print registration marks anchored at mid-depth
            val markSize = 8f * u
            markP.strokeWidth = 1.1f * u
            markP.color = alphaOf(ink, 0.24f * fade)
            canvas.save()
            cameraRig.applyToCanvas(canvas, vw, vh, camPose, depthScale = 0.45f)
            val mx = vw * 0.08f
            val my = vh * 0.10f
            canvas.drawLine(mx - markSize, my, mx + markSize, my, markP)
            canvas.drawLine(mx, my - markSize, mx, my + markSize, markP)
            canvas.drawLine(vw - mx - markSize, vh - my, vw - mx + markSize, vh - my, markP)
            canvas.drawLine(vw - mx, vh - my - markSize, vw - mx, vh - my + markSize, markP)
            canvas.restore()

            val lc = letters.ensure(vw, vh)
            letters.clear()
            textP.typeface = impactTf
            textP.textScaleX = 0.78f
            textP.letterSpacing = -0.03f
            textP.textSize = impactSize[aw]
            textP.color = ink
            textP.alpha = 255
            val txt = upperWords[aw]
            val tw = textP.measureText(txt)
            val zoom = 1f + 0.14f * wp

            lc.save()
            cameraRig.applyToCanvas(lc, vw, vh, camPose, depthScale = 1.0f)
            lc.translate(vw * 0.5f, vh * 0.5f)
            lc.scale(zoom, zoom)
            // Misregistered xerox ink bleed on beat peaks
            if (beat > 0.45f) {
                val bleedOff = (2.8f + 3.2f * beat) * u
                bleedP.set(textP)
                bleedP.color = alphaOf(bleedRed, 0.42f * beat)
                lc.drawText(txt, -tw * 0.5f + bleedOff, textP.textSize * 0.34f - bleedOff * 0.35f, bleedP)
            }
            cameraRig.drawWithMotionEcho(lc, textP, txt, -tw * 0.5f, textP.textSize * 0.34f, camPose)
            lc.restore()
            textP.textScaleX = 1f
            grungeP.alpha = 166
            grunge?.let { if (!it.isRecycled) lc.drawBitmap(it, 0f, 0f, grungeP) }
            overP.alpha = (255 * fade).toInt()
            letters.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }
        } else {
            bgP.color = alphaOf(black, fade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            textP.typeface = quietTf
            textP.letterSpacing = -0.02f
            textP.textSize = quietSize
            canvas.save()
            cameraRig.applyToCanvas(canvas, vw, vh, camPose, depthScale = 0.85f)
            for (i in 0 until nWords) {
                val wi = line.words[i]
                if (positionMs < wi.startMs) continue
                val e = SyncMath.clamp01(
                    (positionMs - wi.startMs) / SyncMath.entryMs(SyncMath.wordDur(wi), pacingMode, sp),
                )
                val rise = 4f * u * (1f - SyncMath.easeOutCubic(e))
                textP.color = alphaOf(white, SyncMath.easeOutCubic(e) * fade)
                if (i == aw) {
                    cameraRig.drawWithMotionEcho(canvas, textP, wi.text, quietX[i], vh * 0.5f + rise, camPose, maxEchoes = 1)
                } else {
                    canvas.drawText(wi.text, quietX[i], vh * 0.5f + rise, textP)
                }
            }
            canvas.restore()
        }

        // Foreground parallax dust motes whipping faster than the typography plane
        canvas.save()
        cameraRig.applyToCanvas(canvas, vw, vh, camPose, depthScale = 1.45f)
        for (i in 0 until 56) {
            val tw = 0.5f + 0.5f * sin(es * 3f + i * 1.7f)
            dustP.color = alphaOf(if (impactLine && polarity == 1) black else white, 0.24f * tw * fade)
            canvas.drawCircle(dustX[i], dustY[i], dustR[i], dustP)
        }
        canvas.restore()
        return true
    }

    override fun release() {
        letters.release()
        grunge?.let { if (!it.isRecycled) it.recycle() }
        grunge = null
        resetBaseState()
    }
}
