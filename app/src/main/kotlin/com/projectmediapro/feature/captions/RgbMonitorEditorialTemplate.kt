package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin chromatic split math for [RgbMonitorEditorialTemplate], exposed internally
 * so onset decay, beat pulse, and NaN/zero boundaries are unit-tested on the JVM.
 */
internal object RgbMonitorChromaticMath {

    /**
     * Computes RGB channel separation in pixels for a word at normalized progress [wordProgress]
     * (`0..1`), beat intensity [beatGlow] (`0..1`), and viewport scale unit [unitPx].
     * Always finite and non-negative.
     */
    fun channelOffsetPx(wordProgress: Float, beatGlow: Float, unitPx: Float): Float {
        if (!unitPx.isFinite() || unitPx <= 0f) return 0f
        val wp = SyncMath.clamp01(wordProgress)
        val beat = SyncMath.clamp01(beatGlow)
        val kickT = SyncMath.clamp01(wp / 0.28f)
        val onsetKick = 6.2f * (1f - SyncMath.easeOutCubic(kickT))
        val steadyPulse = 1.25f + 2.4f * beat
        return (onsetKick + steadyPulse) * unitPx
    }
}

/**
 * Transparent-background RGB kinetic lyric template.
 *
 * Renders pure RGB chromatic-split typography (red / green / cyan phosphor separation + crisp
 * legibility shadow + phosphor-white core ink) directly over the underlying video frame with
 * zero opaque monitor bezel, wall backdrop, or solid screen fill.
 *
 * All Paint objects and layout buffers are reused across frames (zero steady-state allocations),
 * and rendering is 100% deterministic from media time for live preview and Media3 export parity.
 */
class RgbMonitorEditorialTemplate(
    @Suppress("UNUSED_PARAMETER") fullBleed: Boolean = false,
) : BaseLyricTemplate() {

    private val rgbRed = 0xFFFF2442.toInt()
    private val rgbGreen = 0xFF18F26A.toInt()
    private val rgbCyan = 0xFF00E5FF.toInt()
    private val coreInk = 0xFFF8FAFC.toInt()
    private val shadowInk = 0xFF020617.toInt()

    private val geoBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val serifBold = Typeface.create("serif", Typeface.BOLD)
    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shadowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val hopAnchors = floatArrayOf(0.28f, 0.50f, 0.72f)

    private var layoutId = 0
    private var nWords = 0
    private var rows = 0
    private var rowOf = IntArray(24)
    private var rowStart = IntArray(12)
    private var rowEnd = IntArray(12)
    private var rowWidth = FloatArray(12)
    private var wordX = FloatArray(24)
    private var wordW = FloatArray(24)
    private var wordSpace = 0f
    private var fitSize = 0f
    private var singleUpper = ""
    private var safeW = 0f

    override fun onSize(w: Int, h: Int) {
        safeW = w * 0.86f
    }

    private fun ensureWordCapacity(count: Int) {
        if (count > rowOf.size) {
            rowOf = IntArray(count)
            wordX = FloatArray(count)
            wordW = FloatArray(count)
        }
        val maxRows = max(12, count)
        if (maxRows > rowStart.size) {
            rowStart = IntArray(maxRows)
            rowEnd = IntArray(maxRows)
            rowWidth = FloatArray(maxRows)
        }
    }

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        ensureWordCapacity(count)
        nWords = count
        val hash = HashRand.mix(line.startMs)
        layoutId = when {
            nWords == 1 -> {
                if ((hash and 1L) == 0L) 2 else 4
            }
            nWords >= 8 -> 3
            nWords >= 5 -> {
                if ((hash and 1L) == 0L) 0 else 3
            }
            else -> {
                val pick = HashRand.mod(line.startMs + 2L, 4)
                if (pick == 2) 4 else pick
            }
        }
        rows = 0
        singleUpper = if (nWords == 1) line.words[0].text.uppercase(Locale.ROOT) else ""
        val minDim = min(vw.toFloat(), vh.toFloat())

        when (layoutId) {
            0 -> {
                textP.typeface = geoBold
                textP.letterSpacing = -0.03f
                textP.textScaleX = 1f
                fitSize = TextFit.fit(textP, buildRowMeasureString(line, 0, nWords), safeW, minDim * 0.088f)
                textP.textSize = fitSize
                wordSpace = textP.measureText(" ")
                var total = 0f
                for (i in 0 until nWords) {
                    val w = textP.measureText(line.words[i].text)
                    wordW[i] = w
                    total += w + wordSpace
                }
                var x = vw * 0.5f - (total - wordSpace) * 0.5f
                for (i in 0 until nWords) {
                    wordX[i] = x
                    x += wordW[i] + wordSpace
                }
            }
            1 -> {
                var i = 0
                while (i < nWords && rows < rowStart.size) {
                    val take = if (i == nWords - 1 || line.words[i].text.length > 5) 1 else min(2, nWords - i)
                    rowStart[rows] = i
                    rowEnd[rows] = i + take
                    for (k in i until i + take) rowOf[k] = rows
                    rows++
                    i += take
                }
                textP.typeface = serifBold
                textP.letterSpacing = 0f
                textP.textScaleX = 1f
                var rowFit = minDim * 0.125f
                for (r in 0 until rows) {
                    val rowStr = buildRowMeasureString(line, rowStart[r], rowEnd[r])
                    rowFit = min(rowFit, TextFit.fit(textP, rowStr, safeW, rowFit))
                }
                fitSize = rowFit
                textP.textSize = fitSize
                wordSpace = textP.measureText(" ")
                for (r in 0 until rows) {
                    var total = 0f
                    for (idx in rowStart[r] until rowEnd[r]) {
                        val w = textP.measureText(line.words[idx].text)
                        wordW[idx] = w
                        total += w + wordSpace
                    }
                    rowWidth[r] = max(0f, total - wordSpace)
                }
            }
            2 -> {
                textP.typeface = condensedBold
                textP.textScaleX = 0.58f
                textP.letterSpacing = 0.02f
                fitSize = TextFit.fit(textP, singleUpper, safeW, minDim * 0.28f)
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
                textP.textScaleX = 1f
                var rowFit = minDim * 0.098f
                for (r in 0 until rows) {
                    val rowStr = buildRowMeasureString(line, rowStart[r], rowEnd[r])
                    rowFit = min(rowFit, TextFit.fit(textP, rowStr, safeW, rowFit))
                }
                fitSize = rowFit
                textP.textSize = fitSize
                wordSpace = textP.measureText(" ")
                for (r in 0 until rows) {
                    var total = 0f
                    for (idx in rowStart[r] until rowEnd[r]) {
                        val w = textP.measureText(line.words[idx].text)
                        wordW[idx] = w
                        total += w + wordSpace
                    }
                    var x = vw * 0.5f - max(0f, total - wordSpace) * 0.5f
                    for (idx in rowStart[r] until rowEnd[r]) {
                        wordX[idx] = x
                        x += wordW[idx] + wordSpace
                    }
                }
            }
            else -> {
                textP.typeface = geoBold
                textP.letterSpacing = 0f
                textP.textScaleX = 1f
                fitSize = minDim * 0.095f
                for (i in 0 until nWords) {
                    fitSize = min(fitSize, TextFit.fit(textP, line.words[i].text, safeW * 0.84f, fitSize))
                }
            }
        }
    }

    private fun buildRowMeasureString(line: CaptionLine, start: Int, end: Int): String {
        if (end - start <= 1) return line.words[start].text
        val sb = StringBuilder(32)
        for (i in start until end) {
            if (i > start) sb.append(' ')
            sb.append(line.words[i].text)
        }
        return sb.toString()
    }

    private fun syncAuxPaints() {
        shadowP.typeface = textP.typeface
        shadowP.textSize = textP.textSize
        shadowP.letterSpacing = textP.letterSpacing
        shadowP.textScaleX = textP.textScaleX

        strokeP.typeface = textP.typeface
        strokeP.textSize = textP.textSize
        strokeP.letterSpacing = textP.letterSpacing
        strokeP.textScaleX = textP.textScaleX
    }

    /**
     * Draws a single word on a fully transparent background with a crisp dark legibility shadow,
     * 3-channel R/G/C chromatic split, and phosphor-white core ink.
     */
    private fun drawRgbWord(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        rgbOff: Float,
        alpha: Float,
    ) {
        val a = SyncMath.clamp01(alpha)
        if (a <= 0.002f) return

        // Dark drop shadow keeps transparent-background text legible over bright video frames
        shadowP.color = alphaOf(shadowInk, 0.72f * a)
        canvas.drawText(text, x + 2.2f * u, y + 2.6f * u, shadowP)

        if (rgbOff > 0.25f) {
            // Red channel shifted left-up
            textP.color = alphaOf(rgbRed, 0.72f * a)
            canvas.drawText(text, x - rgbOff, y - rgbOff * 0.22f, textP)

            // Green phosphor micro-shift
            textP.color = alphaOf(rgbGreen, 0.42f * a)
            canvas.drawText(text, x + rgbOff * 0.22f, y + rgbOff * 0.18f, textP)

            // Cyan/blue channel shifted right-down
            textP.color = alphaOf(rgbCyan, 0.74f * a)
            canvas.drawText(text, x + rgbOff, y + rgbOff * 0.22f, textP)
        }

        // Crisp phosphor-white core glyph on top
        textP.color = alphaOf(coreInk, a)
        canvas.drawText(text, x, y, textP)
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
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var aw = -1
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) aw = i
        }
        if (aw < 0 && layoutId != 3) return false
        val wp = if (aw >= 0) SyncMath.wordProgress(positionMs, line.words[aw]) else 1f
        val activeRgbOff = min(RgbMonitorChromaticMath.channelOffsetPx(wp, beat, u), fitSize * 0.18f)
        val settledRgbOff = min((0.9f + 1.1f * beat) * u, fitSize * 0.08f)
        val centerY = vh * 0.50f

        when (layoutId) {
            0 -> {
                textP.typeface = geoBold
                textP.letterSpacing = -0.03f
                textP.textScaleX = 1f
                textP.textSize = fitSize
                syncAuxPaints()
                val y = centerY + fitSize * 0.34f
                for (i in 0 until nWords) {
                    val w = line.words[i]
                    if (positionMs < w.startMs) continue
                    val isActive = i == aw
                    val off = if (isActive) activeRgbOff else settledRgbOff
                    val glitchT = if (isActive) SyncMath.clamp01(wp / 0.22f) else 1f
                    canvas.save()
                    canvas.translate(wordX[i] + wordW[i] * 0.5f, y)
                    canvas.scale(1f + 0.06f * (1f - glitchT), 1f)
                    drawRgbWord(canvas, w.text, -wordW[i] * 0.5f, 0f, off, fade)
                    canvas.restore()
                }
            }
            1 -> {
                textP.typeface = serifBold
                textP.letterSpacing = 0f
                textP.textScaleX = 1f
                textP.textSize = fitSize
                syncAuxPaints()
                val lh = fitSize * 1.04f
                val top = centerY - (rows - 1) * lh * 0.5f + fitSize * 0.34f
                for (r in 0 until rows) {
                    val first = line.words[rowStart[r]]
                    if (positionMs < first.startMs) continue
                    val e = SyncMath.clamp01(
                        (positionMs - first.startMs) / max(1f, SyncMath.entryMs(SyncMath.wordDur(first), pacingMode, sp)),
                    )
                    val s = SyncMath.popScale(e)
                    val rowAlpha = SyncMath.easeOutCubic(e) * fade
                    val isRowActive = aw in rowStart[r] until rowEnd[r]
                    val off = if (isRowActive) activeRgbOff else settledRgbOff
                    var x = vw * 0.5f - rowWidth[r] * 0.5f
                    val y = top + r * lh
                    canvas.save()
                    canvas.translate(vw * 0.5f, y)
                    canvas.scale(s, s)
                    canvas.translate(-vw * 0.5f, -y)
                    for (i in rowStart[r] until rowEnd[r]) {
                        drawRgbWord(canvas, line.words[i].text, x, y, off, rowAlpha)
                        x += wordW[i] + wordSpace
                    }
                    canvas.restore()
                }
            }
            2 -> {
                textP.typeface = condensedBold
                textP.textScaleX = 0.58f
                textP.letterSpacing = 0.02f
                textP.textSize = fitSize
                syncAuxPaints()
                val tw = textP.measureText(singleUpper)
                val pop = 1f + 0.05f * (1f - SyncMath.easeOutCubic(SyncMath.clamp01(wp / 0.25f)))
                canvas.save()
                canvas.translate(vw * 0.5f, centerY)
                canvas.scale(pop, pop)
                drawRgbWord(canvas, singleUpper, -tw * 0.5f, fitSize * 0.34f, activeRgbOff * 1.15f, fade)
                canvas.restore()
                textP.textScaleX = 1f
            }
            3 -> {
                textP.typeface = geoBold
                textP.letterSpacing = -0.02f
                textP.textScaleX = 1f
                textP.textSize = fitSize
                syncAuxPaints()
                val lh = fitSize * 1.28f
                val top = centerY - (rows - 1) * lh * 0.5f + fitSize * 0.34f
                for (i in 0 until nWords) {
                    val y = top + rowOf[i] * lh
                    val active = aw >= 0 && i == aw && positionMs <= line.words[i].endMs
                    if (active) {
                        val pop = 1f + 0.05f * (1f - SyncMath.easeOutCubic(SyncMath.clamp01(wp / 0.30f)))
                        canvas.save()
                        canvas.translate(wordX[i] + wordW[i] * 0.5f, y)
                        canvas.scale(pop, pop)
                        drawRgbWord(canvas, line.words[i].text, -wordW[i] * 0.5f, 0f, activeRgbOff, fade)
                        canvas.restore()
                    } else {
                        // Crisp hollow RGB-edged outline on transparent background (capped to fitSize)
                        strokeP.strokeWidth = min(2.6f * u, fitSize * 0.09f)
                        strokeP.color = alphaOf(shadowInk, 0.58f * fade)
                        canvas.drawText(line.words[i].text, wordX[i] + 1.5f * u, y + 1.8f * u, strokeP)

                        strokeP.strokeWidth = min(1.6f * u, fitSize * 0.06f)
                        strokeP.color = alphaOf(rgbCyan, 0.45f * fade)
                        canvas.drawText(line.words[i].text, wordX[i] + settledRgbOff, y, strokeP)

                        strokeP.color = alphaOf(coreInk, 0.72f * fade)
                        canvas.drawText(line.words[i].text, wordX[i], y, strokeP)
                    }
                }
            }
            else -> {
                textP.typeface = geoBold
                textP.letterSpacing = 0f
                textP.textScaleX = 1f
                textP.textSize = fitSize
                syncAuxPaints()
                val ax = if (nWords == 1) vw * 0.50f else vw * hopAnchors[aw % 3]
                val txt = line.words[aw].text
                val tw = textP.measureText(txt)
                val minX = vw * 0.07f
                val maxX = (vw - tw - vw * 0.07f).coerceAtLeast(minX)
                val drawX = (ax - tw * 0.5f).coerceIn(minX, maxX)
                drawRgbWord(canvas, txt, drawX, centerY + fitSize * 0.34f, activeRgbOff, fade)
            }
        }
        return true
    }

    override fun release() {
        nWords = 0
        rows = 0
        resetBaseState()
    }
}
