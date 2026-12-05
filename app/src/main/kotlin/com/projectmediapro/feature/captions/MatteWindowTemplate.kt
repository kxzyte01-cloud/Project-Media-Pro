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
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)

    private val sizes = FloatArray(24)
    private var nWords = 0

    override fun onSize(w: Int, h: Int) {
        matte.ensure(w, h)
    }

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        val base = if (vw >= vh) vh * 0.22f else vh * 0.14f
        for (i in 0 until nWords) {
            sizes[i] = TextFit.fit(cutP, line.words[i].text.uppercase(Locale.ROOT), vw * 0.84f / 1.04f, base)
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
        if (line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (lineChanged(line) || resized) buildLayout(line)

        var aw = 0
        for (i in 0 until nWords) if (positionMs >= line.words[i].startMs) aw = i
        val w = line.words[aw]
        val wp = SyncMath.wordProgress(positionMs, w)

        var scale = when (pacingMode) {
            LyricsPacingMode.FAST -> SyncMath.lerp(0.95f, 1.05f, wp)
            LyricsPacingMode.MELODIC -> SyncMath.lerp(0.99f, 1.02f, wp)
            else -> SyncMath.lerp(0.98f, 1.03f, wp)
        }
        val climax = (aw == nWords - 1) || (SyncMath.wordDur(w) > 750f && beat > 0.5f)
        var matteAlpha = 1f
        if (climax && wp > 0.60f) {
            val t = SyncMath.easeInOutCubic((wp - 0.60f) / 0.40f)
            scale = SyncMath.lerp(1.03f, 1.35f, t)
            matteAlpha = 1f - t
        }
        matteAlpha *= fade

        val mc = matte.ensure(vw, vh)
        matte.clear()
        bgP.color = alphaOf(0xFF000000.toInt(), matteAlpha)
        mc.drawPaint(bgP)
        cutP.textSize = sizes[aw]
        val txt = w.text.uppercase(Locale.ROOT)
        val tw = cutP.measureText(txt)
        mc.save()
        mc.translate(vw * 0.5f, vh * 0.5f)
        mc.scale(scale, scale)
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, cutP)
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
