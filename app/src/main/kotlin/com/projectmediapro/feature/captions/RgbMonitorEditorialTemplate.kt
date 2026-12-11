package com.projectmediapro.feature.captions

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class RgbMonitorEditorialTemplate(private val fullBleed: Boolean = false) : BaseLyricTemplate() {

    private val wallBright = intArrayOf(
        0xFF1C1EE0.toInt(), 0xFFD80A1E.toInt(), 0xFF0EE02A.toInt(),
        0xFFE8D20E.toInt(), 0xFFD816CC.toInt(), 0xFF0EE0D8.toInt(),
    )
    private val wallDark = intArrayOf(
        0xFF0A0C5A.toInt(), 0xFF4A0208.toInt(), 0xFF04480E.toInt(),
        0xFF4E4404.toInt(), 0xFF4A0644.toInt(), 0xFF044A48.toInt(),
    )
    private val darkBg = 0xFF060606.toInt()
    private val darkInk = 0xFFF2F2EE.toInt()
    private val lightBg = 0xFFF0F0EA.toInt()
    private val lightInk = 0xFF080808.toInt()

    private val geoBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val serifBold = Typeface.create("serif", Typeface.BOLD)
    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val bgP = Paint()
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wallP = Paint()
    private val rect = RectF()
    private val screen = RectF()
    private val wallGrads = arrayOfNulls<RadialGradient>(6)
    private val hopAnchors = floatArrayOf(0.25f, 0.5f, 0.75f)
    private var haloBlur: BlurMaskFilter? = null

    private var layoutId = 0
    private var nWords = 0
    private var basePolarity = 0
    private var colorIdx = 0
    private val rowOf = IntArray(24)
    private val rowStart = IntArray(6)
    private val rowEnd = IntArray(6)
    private var rows = 0
    private val wordX = FloatArray(24)
    private val wordW = FloatArray(24)
    private var fitSize = 0f
    private var lineText = ""
    private var sw = 0f
    private var sh = 0f

    override fun onSize(w: Int, h: Int) {
        for (i in 0 until 6) {
            wallGrads[i] = RadialGradient(
                w * 0.5f, h * 0.5f, max(w, h) * 0.75f,
                intArrayOf(wallBright[i], wallDark[i], 0xFF050506.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        haloBlur = BlurMaskFilter(max(1f, 22f * u), BlurMaskFilter.Blur.NORMAL)
        if (fullBleed) {
            screen.set(0f, 0f, w.toFloat(), h.toFloat())
        } else {
            var sW = w * 0.86f
            var sH = sW * 9f / 16f
            if (sH > h * 0.7f) {
                sH = h * 0.7f
                sW = sH * 16f / 9f
            }
            screen.set((w - sW) * 0.5f, (h - sH) * 0.5f, (w + sW) * 0.5f, (h + sH) * 0.5f)
        }
        sw = screen.width()
        sh = screen.height()
    }

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        val hash = HashRand.mix(line.startMs)
        basePolarity = ((hash ushr 3) and 1L).toInt()
        colorIdx = HashRand.mod(line.startMs + 6L, 6)
        layoutId = when {
            nWords == 1 -> if ((hash and 1L) == 0L) 2 else 4
            nWords >= 5 -> if ((hash and 1L) == 0L) 0 else 3
            else -> HashRand.mod(line.startMs + 2L, 3).let { if (it == 2) 3 else it }
        }
        rows = 0
        when (layoutId) {
            0 -> {
                lineText = line.text
                textP.typeface = geoBold
                textP.letterSpacing = -0.04f
                textP.textScaleX = 1f
                fitSize = TextFit.fit(textP, lineText, sw * 0.92f, sh * 0.065f)
                val space = textP.measureText(" ")
                var total = 0f
                for (i in 0 until nWords) total += textP.measureText(line.words[i].text) + space
                var x = sw * 0.5f - (total - space) * 0.5f
                for (i in 0 until nWords) {
                    wordX[i] = x
                    wordW[i] = textP.measureText(line.words[i].text)
                    x += wordW[i] + space
                }
            }
            1 -> {
                var i = 0
                while (i < nWords && rows < 5) {
                    val take = if (i == nWords - 1 || line.words[i].text.length > 5) 1 else min(2, nWords - i)
                    rowStart[rows] = i
                    rowEnd[rows] = i + take
                    for (k in i until i + take) rowOf[k] = rows
                    rows++
                    i += take
                }
                textP.typeface = serifBold
                textP.letterSpacing = 0f
                var rowFit = sh * 0.11f
                for (r in 0 until rows) {
                    val rowStr = line.words.subList(rowStart[r], rowEnd[r]).joinToString(" ") { it.text }
                    rowFit = min(rowFit, TextFit.fit(textP, rowStr, sw * 0.88f, rowFit))
                }
                fitSize = rowFit
            }
            2 -> {
                textP.typeface = condensedBold
                textP.textScaleX = 0.40f
                textP.letterSpacing = 0f
                fitSize = TextFit.fit(
                    textP,
                    line.words[0].text.uppercase(Locale.ROOT),
                    sw * 0.9f,
                    sh * 0.48f,
                )
                textP.textScaleX = 1f
            }
            3 -> {
                rows = if (nWords >= 2) 2 else 1
                val half = (nWords + 1) / 2
                rowStart[0] = 0
                rowEnd[0] = if (rows == 2) half else nWords
                if (rows == 2) {
                    rowStart[1] = half
                    rowEnd[1] = nWords
                }
                for (i in 0 until nWords) rowOf[i] = if (i < half || rows == 1) 0 else 1
                textP.typeface = geoBold
                textP.letterSpacing = -0.02f
                var rowFit = sh * 0.085f
                for (r in 0 until rows) {
                    val rowStr = line.words.subList(rowStart[r], rowEnd[r]).joinToString(" ") { it.text }
                    rowFit = min(rowFit, TextFit.fit(textP, rowStr, sw * 0.88f, rowFit))
                }
                fitSize = rowFit
                textP.textSize = fitSize
                for (r in 0 until rows) {
                    val space = textP.measureText(" ")
                    var total = 0f
                    for (i in rowStart[r] until rowEnd[r]) total += textP.measureText(line.words[i].text) + space
                    var x = sw * 0.5f - (total - space) * 0.5f
                    for (i in rowStart[r] until rowEnd[r]) {
                        wordX[i] = x
                        wordW[i] = textP.measureText(line.words[i].text)
                        x += wordW[i] + space
                    }
                }
            }
            else -> {
                fitSize = sh * 0.045f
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
        val beat = SyncMath.clamp01(beatGlow)
        val lp = SyncMath.lineProgress(positionMs, line)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (lineChanged(line) || resized) buildLayout(line)

        var aw = 0
        for (i in 0 until nWords) if (positionMs >= line.words[i].startMs) aw = i
        val wp = SyncMath.wordProgress(positionMs, line.words[aw])

        if (!fullBleed) {
            bgP.shader = null
            bgP.color = alphaOf(0xFF050506.toInt(), fade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            val blend = SyncMath.smoothstep(lp / 0.12f)
            wallP.shader = wallGrads[(colorIdx + 5) % 6]
            wallP.alpha = (255 * (1f - blend) * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), wallP)
            wallP.shader = wallGrads[colorIdx]
            wallP.alpha = (255 * blend * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), wallP)

            haloP.color = alphaOf(wallBright[colorIdx], 0.5f * (0.4f + 0.6f * beat))
            haloP.maskFilter = haloBlur
            rect.set(screen.left - 10f * u, screen.top - 10f * u, screen.right + 10f * u, screen.bottom + 10f * u)
            canvas.drawRoundRect(rect, 14f * u, 14f * u, haloP)
            haloP.maskFilter = null
            fillP.color = 0xFF101012.toInt()
            rect.set(screen.left - 7f * u, screen.top - 7f * u, screen.right + 7f * u, screen.bottom + 7f * u)
            canvas.drawRoundRect(rect, 10f * u, 10f * u, fillP)
            strokeP.color = 0xFF26262A.toInt()
            strokeP.strokeWidth = 1.5f * u
            canvas.drawRoundRect(rect, 10f * u, 10f * u, strokeP)
        }

        canvas.save()
        canvas.clipRect(screen)
        canvas.translate(screen.left, screen.top)
        val wordPolarity = if (layoutId == 2 || layoutId == 4) (aw + basePolarity) and 1 else basePolarity
        val bg = if (wordPolarity == 0) darkBg else lightBg
        val ink = if (wordPolarity == 0) darkInk else lightInk
        fillP.color = alphaOf(bg, fade)
        canvas.drawRect(0f, 0f, sw, sh, fillP)
        textP.alpha = (255 * fade).toInt()

        when (layoutId) {
            0 -> {
                textP.typeface = geoBold
                textP.letterSpacing = -0.04f
                textP.textSize = fitSize
                val y = sh * 0.5f + fitSize * 0.34f
                for (i in 0 until nWords) {
                    val w = line.words[i]
                    if (positionMs < w.startMs) continue
                    val glitchT = if (i == aw) SyncMath.clamp01(wp / 0.2f) else 1f
                    val off = 5f * u * (1f - SyncMath.easeOutCubic(glitchT))
                    if (off > 0.3f) {
                        textP.color = alphaOf(0xFF00E0FF.toInt(), 0.6f * fade)
                        canvas.drawText(w.text, wordX[i] - off, y, textP)
                        textP.color = alphaOf(0xFFFF2020.toInt(), 0.6f * fade)
                        canvas.drawText(w.text, wordX[i] + off, y, textP)
                    }
                    textP.color = alphaOf(ink, fade)
                    canvas.save()
                    canvas.translate(wordX[i] + wordW[i] * 0.5f, y)
                    canvas.scale(1f + 0.06f * (1f - glitchT), 1f)
                    canvas.drawText(w.text, -wordW[i] * 0.5f, 0f, textP)
                    canvas.restore()
                }
            }
            1 -> {
                textP.typeface = serifBold
                textP.letterSpacing = 0f
                textP.textSize = fitSize
                val lh = fitSize * 0.88f
                val top = sh * 0.5f - (rows - 1) * lh * 0.5f
                for (r in 0 until rows) {
                    val first = line.words[rowStart[r]]
                    if (positionMs < first.startMs) continue
                    val e = SyncMath.clamp01(
                        (positionMs - first.startMs) / SyncMath.entryMs(SyncMath.wordDur(first), pacingMode, sp),
                    )
                    val s = SyncMath.popScale(e)
                    var total = 0f
                    val space = textP.measureText(" ")
                    for (i in rowStart[r] until rowEnd[r]) total += textP.measureText(line.words[i].text) + space
                    var x = sw * 0.5f - (total - space) * 0.5f
                    val y = top + r * lh
                    canvas.save()
                    canvas.translate(sw * 0.5f, y)
                    canvas.scale(s, s)
                    canvas.translate(-sw * 0.5f, -y)
                    textP.color = alphaOf(ink, SyncMath.easeOutCubic(e) * fade)
                    for (i in rowStart[r] until rowEnd[r]) {
                        canvas.drawText(line.words[i].text, x, y, textP)
                        x += textP.measureText(line.words[i].text) + space
                    }
                    canvas.restore()
                }
                textP.typeface = mono
                textP.textSize = sh * 0.018f
                textP.color = alphaOf(ink, 0.55f * fade)
                val tag = ".mp4"
                canvas.drawText(tag, sw * 0.5f - textP.measureText(tag) * 0.5f, sh * 0.965f, textP)
                fillP.color = alphaOf(ink, 0.4f * fade)
                for (k in 0 until 4) {
                    rect.set(
                        sw * 0.955f, sh * (0.05f + 0.045f * k),
                        sw * 0.955f + 5f * u, sh * (0.05f + 0.045f * k) + 5f * u,
                    )
                    canvas.drawRoundRect(rect, 1.5f * u, 1.5f * u, fillP)
                }
            }
            2 -> {
                textP.typeface = condensedBold
                textP.textScaleX = 0.40f
                textP.textSize = fitSize
                textP.color = alphaOf(ink, fade)
                val txt = line.words[0].text.uppercase(Locale.ROOT)
                val tw = textP.measureText(txt)
                canvas.drawText(txt, sw * 0.5f - tw * 0.5f, sh * 0.5f + fitSize * 0.34f, textP)
                textP.textScaleX = 1f
            }
            3 -> {
                textP.typeface = geoBold
                textP.letterSpacing = -0.02f
                textP.textSize = fitSize
                val lh = fitSize * 1.25f
                val top = sh * 0.5f - (rows - 1) * lh * 0.5f + fitSize * 0.34f
                for (i in 0 until nWords) {
                    val y = top + rowOf[i] * lh
                    val active = i == aw && positionMs <= line.words[i].endMs
                    if (active) {
                        val pop = 1f + 0.04f * (1f - SyncMath.easeOutCubic(SyncMath.clamp01(wp / 0.3f)))
                        canvas.save()
                        canvas.translate(wordX[i] + wordW[i] * 0.5f, y)
                        canvas.scale(pop, pop)
                        textP.style = Paint.Style.FILL
                        textP.color = alphaOf(ink, fade)
                        canvas.drawText(line.words[i].text, -wordW[i] * 0.5f, 0f, textP)
                        canvas.restore()
                    } else {
                        textP.style = Paint.Style.STROKE
                        textP.strokeWidth = 1.5f * u
                        textP.color = alphaOf(ink, 0.55f * fade)
                        canvas.drawText(line.words[i].text, wordX[i], y, textP)
                    }
                }
                textP.style = Paint.Style.FILL
            }
            else -> {
                textP.typeface = geoBold
                textP.letterSpacing = 0f
                textP.textSize = fitSize
                textP.color = alphaOf(ink, fade)
                val ax = sw * hopAnchors[aw % 3]
                val txt = line.words[aw].text
                canvas.drawText(txt, ax - textP.measureText(txt) * 0.5f, sh * 0.5f + fitSize * 0.34f, textP)
            }
        }
        canvas.restore()
        return true
    }

    override fun release() {
        wallP.shader = null
        resetBaseState()
    }
}
