package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.min

class MatteWindowTemplate : BaseLyricTemplate() {

    private val matte = OffscreenLayer()
    private val wideBlack = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val bgP = Paint()
    private val cutP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = wideBlack
        letterSpacing = 0.02f
        textScaleX = 1.04f
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = wideBlack
        letterSpacing = 0.02f
        textScaleX = 1.04f
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)

    private val cameraRig = KineticCamera3D()
    private val camPose = MutableCameraPose3D()

    private val sizes = FloatArray(24)
    private val upperWords = Array(24) { "" }
    private var nWords = 0

    override fun onSize(w: Int, h: Int) {
        matte.ensure(w, h)
    }

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        val base = if (vw >= vh) vh * 0.22f else vh * 0.14f
        for (i in 0 until nWords) {
            val up = line.words[i].text.uppercase(Locale.ROOT)
            upperWords[i] = up
            sizes[i] = TextFit.fit(cutP, up, vw * 0.78f / 1.04f, base)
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
        val w = line.words[aw]
        val wp = SyncMath.wordProgress(positionMs, w)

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
            intensity = 0.85f,
        )

        var scale = when (pacingMode) {
            LyricsPacingMode.FAST -> SyncMath.lerp(0.95f, 1.06f, wp)
            LyricsPacingMode.MELODIC -> SyncMath.lerp(0.99f, 1.03f, wp)
            else -> SyncMath.lerp(0.98f, 1.04f, wp)
        }
        val climax = (aw == nWords - 1) || (SyncMath.wordDur(w) > 750f && beat > 0.5f)
        var matteAlpha = 1f
        var climaxT = 0f
        if (climax && wp > 0.60f) {
            climaxT = SyncMath.easeInOutCubic((wp - 0.60f) / 0.40f)
            scale = SyncMath.lerp(1.04f, 1.38f, climaxT)
            matteAlpha = 1f - climaxT
        }
        matteAlpha *= fade

        val mc = matte.ensure(vw, vh)
        matte.clear()
        bgP.color = alphaOf(0xFF000000.toInt(), matteAlpha)
        mc.drawPaint(bgP)
        cutP.textSize = sizes[aw]
        val txt = upperWords[aw]
        val tw = cutP.measureText(txt)
        mc.save()
        cameraRig.applyToCanvas(mc, vw, vh, camPose, depthScale = 0.92f)
        mc.translate(vw * 0.5f, vh * 0.5f)
        mc.scale(scale, scale)
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, cutP)
        // Razor-thin optical aperture rim framing the punched-out portal
        rimP.textSize = cutP.textSize
        rimP.strokeWidth = (1.1f + 0.8f * climaxT) * u
        rimP.color = alphaOf(0xFFF5D89B.toInt(), (0.28f + 0.36f * climaxT) * matteAlpha)
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, rimP)
        mc.restore()
        overP.alpha = 255
        matte.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }
        return true
    }

    override fun release() {
        matte.release()
        resetBaseState()
    }
}
