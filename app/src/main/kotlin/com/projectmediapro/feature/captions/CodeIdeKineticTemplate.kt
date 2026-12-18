package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class CodeIdeKineticTemplate(
    val variant: Variant = Variant.SPOTLIGHT_TUNNEL,
) : BaseLyricTemplate() {

    enum class Variant { SPOTLIGHT_TUNNEL, MULTIPLAYER_FLIP, MACRO_NOIR, BRIDGE_3D }

    /* ---- palette ---- */
    private val cBase = 0xFFEAECEF.toInt()
    private val cPunct = 0xFF6E7781.toInt()
    private val cDanger = 0xFFFF2636.toInt()
    private val cDangerGlow = 0xFFFF1E2A.toInt()
    private val cHero = 0xFFF4B840.toInt()
    private val cHeroGlow = 0xFFFFAA20.toInt()
    private val cControl = 0xFF56D39A.toInt()
    private val cString = 0xFFF27D72.toInt()
    private val cComment = 0xFF7B8894.toInt()
    private val cGutter = 0xFF5A636C.toInt()
    private val cCursor = 0xFFFF1E2D.toInt()

    private val danger = setOf("i", "me", "creep", "hell", "yours", "hide", "rage", "gun", "blood")
    private val control = setOf("if", "with", "try", "catch", "and")

    /* ---- layout cache ---- */
    private class Tok(
        val text: String,
        val color: Int,
        val glow: Int,
        val glowA: Float,
        val wordIdx: Int,
        val attachEnd: Boolean,
        var x: Float = 0f,
        var w: Float = 0f,
    )

    private class CodeLine(
        val toks: ArrayList<Tok>,
        val plain: String,
        val num: Int,
        val words: List<CaptionWord>,
        val heroWord: Int,
        val findBar: String,
        var width: Float = 0f,
    )

    private val history = ArrayList<CodeLine>()
    private var active: CodeLine? = null
    private var prevLineEndX = 0f
    private var lineCounter = 0
    private var headerComment = "// 3:12 a.m."
    private val idleHistory = ArrayList<CodeLine>()
    private var idleCacheKey = Long.MIN_VALUE
    private var idleCacheCount = -1

    /* ---- offscreen ---- */
    private val sheet = OffscreenLayer()
    private val small = OffscreenLayer()
    private val dof = OffscreenLayer()
    private var sheetScale = 1.5f
    private var sheetW = 0
    private var sheetH = 0
    private var fs = 0f
    private var lineH = 0f
    private var x0 = 0f
    private var gutterX = 0f
    private var yActive = 0f
    private val smallRect = RectF()

    /* ---- paints / fx (pre-allocated) ---- */
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono }
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorBloom = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillTextP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = monoBold }
    private val filterP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ghostP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val redP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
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
    private val cyanP = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0f, 0f, 0f, 0f, 0f,
                    0f, 1f, 0f, 0f, 0f,
                    0f, 0f, 1f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    }
    private val dofMaskP = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val grainP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val vignetteP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frameP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xC8000000.toInt()
    }
    private val bgP = Paint()
    private val fxP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val coneP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val audienceP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF050507.toInt() }
    private val audienceRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x734A5568
    }
    private val tintP = Paint(Paint.ANTI_ALIAS_FLAG)

    private val cam = Camera()
    private val m = Matrix()
    private val camM = Matrix()
    private val tmpM = Matrix()
    private val dofM = Matrix()
    private val grainM = Matrix()
    private val pts = FloatArray(2)
    private val hpts = FloatArray(2)
    private val p1 = FloatArray(2)
    private val p2 = FloatArray(2)
    private val whipAlphas = floatArrayOf(0.35f, 0.22f, 0.12f)
    private val rect = RectF()
    private val rect2 = RectF()
    private val path = Path()
    private val audiencePath = Path()
    private val conePath = Path()
    private val emberPath = Path()
    private var emberLen = 0f
    private val emberMeasure = PathMeasure()

    private var grainTile: Bitmap? = null
    private var grainShader: BitmapShader? = null
    private var bgGrad: LinearGradient? = null
    private var dofGrad: LinearGradient? = null
    private var vignette: RadialGradient? = null
    private var coneGradA: LinearGradient? = null
    private var coneGradB: LinearGradient? = null
    private var pillarGrad: LinearGradient? = null
    private var pillarGradW: LinearGradient? = null
    private var emberBlur: BlurMaskFilter? = null
    private var orbBlur: BlurMaskFilter? = null
    private var pillarBlur: BlurMaskFilter? = null
    private val tints = IntArray(3)
    private val tintGrads = arrayOfNulls<RadialGradient>(3)

    override fun onSize(w: Int, h: Int) {
        sheetScale = min(1.5f, 2560f / max(1, max(w, h)))
        sheetW = max(2, (w * sheetScale).toInt())
        sheetH = max(2, (h * sheetScale).toInt())
        sheet.ensure(sheetW, sheetH)
        small.ensure(max(1, sheetW / 6), max(1, sheetH / 6))
        dof.ensure(w, h)
        smallRect.set(0f, 0f, max(1, sheetW / 6).toFloat(), max(1, sheetH / 6).toFloat())
        fs = vh * 0.075f * sheetScale
        lineH = fs * 1.5f
        gutterX = sheetW * 0.08f
        x0 = sheetW * 0.13f
        yActive = sheetH * 0.60f
        textP.typeface = mono
        glowP.typeface = mono
        glowP.maskFilter = BlurMaskFilter(max(1f, fs * 0.10f), BlurMaskFilter.Blur.NORMAL)
        cursorBloom.maskFilter = BlurMaskFilter(max(1f, fs * 0.16f), BlurMaskFilter.Blur.NORMAL)
        emberBlur = BlurMaskFilter(max(1f, 6f * u), BlurMaskFilter.Blur.NORMAL)
        orbBlur = BlurMaskFilter(max(1f, min(w, h) * 0.06f), BlurMaskFilter.Blur.NORMAL)
        pillarBlur = BlurMaskFilter(max(1f, 8f * u), BlurMaskFilter.Blur.NORMAL)

        grainTile?.let { if (!it.isRecycled) it.recycle() }
        val tile = Textures.grainTile(128, 911L, variant == Variant.MACRO_NOIR)
        grainTile = tile
        val gShader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        grainShader = gShader
        grainP.shader = gShader

        bgGrad = if (variant == Variant.MULTIPLAYER_FLIP) {
            LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                0xFF081E24.toInt(), 0xFF123642.toInt(),
                Shader.TileMode.CLAMP,
            )
        } else {
            null
        }
        dofGrad = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000,
                0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(),
            ),
            floatArrayOf(0f, 0.06f, 0.22f, 0.78f, 0.94f, 1f),
            Shader.TileMode.CLAMP,
        )
        dofMaskP.shader = dofGrad
        val heavy = variant == Variant.MACRO_NOIR
        vignette = RadialGradient(
            w * 0.5f, h * 0.5f, max(w, h) * 0.72f,
            intArrayOf(0x00000000, 0x00000000, if (heavy) 0xB4000000.toInt() else 0x8C000000.toInt()),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        vignetteP.shader = vignette
        frameP.strokeWidth = 5f * u

        coneGradA = LinearGradient(0f, 0f, 0f, h * 0.8f, 0x2EF4B840, 0x00F4B840, Shader.TileMode.CLAMP)
        coneGradB = LinearGradient(0f, 0f, 0f, h * 0.8f, 0x2A5A9BFF, 0x005A9BFF, Shader.TileMode.CLAMP)
        pillarGrad = LinearGradient(0f, 0f, 0f, h * 0.34f, 0xE6FF1E2D.toInt(), 0x00FF1E2D, Shader.TileMode.CLAMP)
        pillarGradW = LinearGradient(0f, 0f, 0f, h * 0.34f, 0xE6FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        tints[0] = 0xFFFF6A1A.toInt()
        tints[1] = 0xFFB8D8F0.toInt()
        tints[2] = 0xFF1A4899.toInt()
        for (i in 0 until 3) {
            tintGrads[i] = RadialGradient(
                w * 0.5f, h * 0.5f, max(w, h) * 0.7f,
                intArrayOf(0, 0, alphaOf(tints[i], 0.30f)),
                floatArrayOf(0f, 0.66f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        // audience silhouette (Variant A)
        audiencePath.reset()
        audiencePath.moveTo(0f, h.toFloat())
        val ra = SeededRand(41L)
        var x = 0f
        audiencePath.lineTo(0f, h * 0.965f)
        while (x < w) {
            val hw = ra.range(w * 0.045f, w * 0.085f)
            val hh = ra.range(h * 0.02f, h * 0.05f)
            audiencePath.quadTo(x + hw * 0.2f, h * 0.965f - hh * 0.4f, x + hw * 0.5f, h * 0.965f - hh)
            audiencePath.quadTo(x + hw * 0.8f, h * 0.965f - hh * 0.4f, x + hw, h * 0.965f)
            x += hw
        }
        audiencePath.lineTo(w.toFloat(), h.toFloat())
        audiencePath.close()
        audienceRim.strokeWidth = 1.2f * u

        conePath.reset()
        conePath.moveTo(0f, -h * 0.05f)
        conePath.lineTo(-w * 0.16f, h * 0.78f)
        conePath.lineTo(w * 0.16f, h * 0.78f)
        conePath.close()

        // ember jagged wave (Variant D)
        emberPath.reset()
        val re = SeededRand(77L)
        var ex = 0f
        var first = true
        while (ex < sheetW) {
            val ey = re.range(-fs * 0.5f, fs * 0.5f)
            if (first) {
                emberPath.moveTo(ex, ey)
                first = false
            } else {
                emberPath.lineTo(ex, ey)
            }
            ex += re.range(fs * 0.4f, fs * 0.9f)
        }
        emberMeasure.setPath(emberPath, false)
        emberLen = emberMeasure.length

        active?.let { measureLine(it) }
        for (i in 0 until history.size) measureLine(history[i])
        for (i in 0 until idleHistory.size) measureLine(idleHistory[i])
    }

    /* ================= CODE FORMATTER (layout-time only) ================= */

    private fun wordColor(w: CaptionWord, isHero: Boolean): IntArray {
        val lower = w.text.lowercase(Locale.ROOT)
        return when {
            danger.contains(lower) -> intArrayOf(cDanger, cDangerGlow, 89)
            isHero -> intArrayOf(cHero, cHeroGlow, 82)
            control.contains(lower) -> intArrayOf(cControl, 0, 0)
            w.text.contains('\'') -> intArrayOf(cString, 0, 0)
            else -> intArrayOf(cBase, 0xFFFFFFFF.toInt(), 46)
        }
    }

    private fun buildLine(line: CaptionLine): CodeLine {
        lineCounter = max(1, (line.startMs / 1_500L).toInt() + 1)
        val camel = variant == Variant.BRIDGE_3D
        val ws = line.words
        val n = ws.size
        val heroIdx = if (n > 0) n - 1 else 0
        val toks = ArrayList<Tok>(n * 2 + 6)
        val sb = StringBuilder()

        fun word(i: Int): String {
            val t = ws[i].text.lowercase(Locale.ROOT)
            return if (camel && i > 0) t.replaceFirstChar { it.uppercase(Locale.ROOT) } else t
        }

        fun addWord(i: Int) {
            val t = word(i)
            val hero = i == heroIdx || SyncMath.wordDur(ws[i]) > 450f
            val cc = wordColor(ws[i], hero)
            toks.add(Tok(t, cc[0], cc[1], cc[2] / 255f, i, false))
            sb.append(t)
        }

        fun addPunct(s: String, attachTo: Int) {
            toks.add(Tok(s, cPunct, 0, 0f, attachTo, true))
            sb.append(s)
        }

        val question = line.text.trim().endsWith("?")
        if (question) {
            toks.add(Tok("if", cControl, 0, 0f, 0, false))
            sb.append("if")
            addPunct(" (", 0)
            addWord(0)
            if (n >= 2) {
                addPunct(".", 0)
                addWord(1)
            }
            addPunct("()) {", if (n >= 2) 1 else 0)
            for (i in 2 until n) {
                if (i > 2) addPunct(".", i - 1)
                addWord(i)
            }
            if (n > 2) addPunct(" }", n - 1)
        } else {
            when {
                n <= 1 -> {
                    if (n == 1) addWord(0)
                    addPunct("();", 0)
                }
                n == 2 -> {
                    addWord(0)
                    addPunct(".", 0)
                    addWord(1)
                    addPunct("();", 1)
                }
                else -> {
                    addWord(0)
                    addPunct(".", 0)
                    addWord(1)
                    addPunct("(", 1)
                    for (i in 2 until n) {
                        if (i > 2) addPunct(".", i - 1)
                        addWord(i)
                    }
                    addPunct(");", n - 1)
                }
            }
        }
        val heroText = if (n > 0) ws[heroIdx].text else ""
        return CodeLine(toks, sb.toString(), lineCounter, ws, heroIdx, "find: $heroText   0 results")
    }

    private fun measureLine(cl: CodeLine) {
        textP.textSize = fs
        var x = x0
        for (i in 0 until cl.toks.size) {
            val t = cl.toks[i]
            t.x = x
            t.w = textP.measureText(t.text)
            x += t.w
        }
        cl.width = x - x0
    }

    /* ================= DRAW ================= */

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        line: CaptionLine?,
        playbackSpeed: Float = 1f,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
        previousLines: List<CaptionLine> = emptyList(),
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val es = SyncMath.effSec(positionMs, sp)
        val beat = SyncMath.clamp01(beatGlow)
        val lp = SyncMath.lineProgress(positionMs, line)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)

        if (lineChanged(line)) {
            if (previousLines.isNotEmpty()) {
                history.clear()
                val tailStart = max(0, previousLines.size - 5)
                for (idx in tailStart until previousLines.size) {
                    val src = previousLines[idx]
                    if (src.words.isNotEmpty()) {
                        val built = buildLine(src)
                        measureLine(built)
                        history.add(built)
                    }
                }
                history.lastOrNull()?.let { prevLineEndX = x0 + it.width }
            } else {
                val prev = active
                if (prev != null && line.startTimeUs >= (prev.words.firstOrNull()?.startUs ?: 0L)) {
                    prevLineEndX = x0 + prev.width
                    history.add(prev)
                    if (history.size > 5) history.removeAt(0)
                } else {
                    history.clear()
                }
                prevLineEndX = x0
            }
            val built = buildLine(line)
            measureLine(built)
            active = built
        }
        val cl = active ?: return false
        val ws = cl.words

        var aw = 0
        for (i in 0 until ws.size) if (positionMs >= ws[i].startMs) aw = i
        val awp = SyncMath.wordProgress(positionMs, ws[aw])
        val entry = SyncMath.entryMs(SyncMath.wordDur(ws[aw]), pacingMode, sp)
        val inGap = positionMs > ws[ws.size - 1].endMs

        /* ---------- render code sheet ---------- */
        val sc = sheet.ensure(sheetW, sheetH)
        sheet.clear()
        textP.textSize = fs
        glowP.textSize = fs

        textP.color = cComment
        textP.alpha = 200
        sc.drawText(headerComment, x0, yActive - (history.size + 1.6f) * lineH, textP)

        for (r in 0 until history.size) {
            val hl = history[r]
            val y = yActive - (history.size - r) * lineH
            drawGutter(sc, hl.num, y, 100)
            textP.color = cBase
            textP.alpha = if (variant == Variant.MACRO_NOIR) 70 else 110
            sc.drawText(hl.plain, x0, y, textP)
        }

        fillP.color = 0x0FFFFFFF
        sc.drawRect(0f, yActive - fs * 1.08f, sheetW.toFloat(), yActive + fs * 0.42f, fillP)
        drawGutter(sc, cl.num, yActive, 102)

        var cursorX = x0
        var heroX0 = x0
        var heroX1 = x0
        val glitch = variant == Variant.SPOTLIGHT_TUNNEL && beat > 0.4f
        for (i in 0 until cl.toks.size) {
            val t = cl.toks[i]
            var count: Int = when {
                t.wordIdx < aw -> t.text.length
                t.wordIdx > aw -> 0
                t.attachEnd -> if (awp >= 0.999f || positionMs >= ws[aw].endMs) t.text.length else 0
                else -> (t.text.length * SyncMath.clamp01(awp / 0.85f)).toInt()
            }
            if (count in 1 until t.text.length && Character.isHighSurrogate(t.text[count - 1])) {
                count++
            }
            if (t.wordIdx == cl.heroWord && !t.attachEnd) {
                heroX0 = t.x
                heroX1 = t.x + t.w
            }
            if (count <= 0) continue
            val isHeroTok = t.wordIdx == cl.heroWord && !t.attachEnd
            val isDangerTok = t.color == cDanger
            if (t.glow != 0 && t.glowA > 0f) {
                glowP.textSize = fs
                glowP.color = alphaOf(t.glow, t.glowA * pacingMode.bloomMul)
                sc.drawText(t.text, 0, count, t.x, yActive, glowP)
            }
            textP.textSize = fs
            textP.color = t.color
            textP.alpha = 255
            if (glitch && (isHeroTok || isDangerTok) && !t.attachEnd) {
                drawGlitchChars(sc, t, count, yActive, cl.heroWord)
            } else if (variant == Variant.MULTIPLAYER_FLIP && isHeroTok && lp > 0.86f) {
                drawCollapseChars(sc, t, count, yActive, (lp - 0.86f) / 0.14f)
            } else {
                sc.drawText(t.text, 0, count, t.x, yActive, textP)
            }
            cursorX = t.x + textP.measureText(t.text, 0, count)
        }

        // Variant D — amber underline sweep + crimson drips + ember sweep
        if (variant == Variant.BRIDGE_3D && heroX1 > heroX0) {
            val uw = (heroX1 - heroX0) * SyncMath.easeOutCubic(awp)
            fxP.color = cHero
            fxP.alpha = 235
            sc.drawRect(heroX0, yActive + fs * 0.16f, heroX0 + uw, yActive + fs * 0.16f + 2.5f * u, fxP)
            fxP.color = alphaOf(cHeroGlow, 0.35f)
            sc.drawRect(heroX0, yActive + fs * 0.10f, heroX0 + uw, yActive + fs * 0.30f, fxP)
            if (ws.isNotEmpty() && danger.contains(ws[cl.heroWord].text.lowercase(Locale.ROOT))) {
                fxP.color = 0xFFE6192E.toInt()
                for (k in 0 until 3) {
                    val dx = heroX0 + (heroX1 - heroX0) * HashRand.f01(cl.num * 31L + k)
                    val len = SyncMath.lerp(20f, 90f, HashRand.f01(cl.num * 7L + k)) * u * awp
                    sc.drawRoundRect(
                        dx - 1f * u, yActive + fs * 0.2f,
                        dx + 1f * u, yActive + fs * 0.2f + len,
                        1f * u, 1f * u, fxP,
                    )
                    sc.drawCircle(dx, yActive + fs * 0.2f + len, 2.2f * u, fxP)
                }
            }
            if (beat > 0.6f) {
                sc.save()
                sc.translate(x0, yActive - fs * 0.35f)
                path.reset()
                emberMeasure.getSegment(0f, emberLen * SyncMath.clamp01(lp * 1.4f), path, true)
                fxStroke.color = 0xFFFF5500.toInt()
                fxStroke.strokeWidth = 3.5f * u
                fxStroke.alpha = 210
                fxStroke.maskFilter = emberBlur
                sc.drawPath(path, fxStroke)
                fxStroke.maskFilter = null
                fxStroke.color = 0xFFFFCC33.toInt()
                fxStroke.strokeWidth = 1.4f * u
                sc.drawPath(path, fxStroke)
                fxP.color = 0xFFFFA030.toInt()
                for (k in 0 until 8) {
                    val sxp = cl.width * HashRand.f01(cl.num * 13L + k) * lp
                    val syp = -fs * (0.2f + 1.1f * HashRand.f01(cl.num * 17L + k)) * lp
                    fxP.alpha = (200 * (1f - lp)).toInt()
                    sc.drawCircle(sxp, syp, 1.6f * u, fxP)
                }
                sc.restore()
            }
        }

        // Variant B — mirror echo of hero word
        if (variant == Variant.MULTIPLAYER_FLIP && heroX1 > heroX0 && ws.isNotEmpty()) {
            val ht = ws[cl.heroWord].text.lowercase(Locale.ROOT)
            sc.save()
            sc.translate(0f, yActive * 2f + fs * 0.5f)
            sc.scale(1f, -1f)
            textP.color = alphaOf(cBase, 0.28f)
            sc.drawText(ht, heroX0, yActive, textP)
            sc.restore()
        }

        // cursor + bloom + pills
        val blinkA = if (inGap) {
            val ph = ((es % 0.5f) + 0.5f) % 0.5f / 0.5f
            if (ph < 0.5f) SyncMath.clamp01(min(ph, 0.5f - ph) / 0.08f) else 0f
        } else {
            1f
        }
        val cw = fs * 0.56f * 0.6f
        val chh = fs * 1.18f
        rect.set(cursorX + 1f, yActive - chh * 0.82f, cursorX + 1f + cw, yActive + chh * 0.18f)
        if (blinkA > 0.01f) {
            cursorBloom.color = alphaOf(cCursor, 0.45f * blinkA)
            rect2.set(rect.left - cw * 0.2f, rect.top, rect.right + cw * 0.2f, rect.bottom)
            sc.drawRoundRect(rect2, 1.5f, 1.5f, cursorBloom)
            cursorBloom.color = alphaOf(cCursor, 0.22f * blinkA)
            rect2.set(rect.left - cw * 0.6f, rect.top, rect.right + cw * 0.6f, rect.bottom)
            sc.drawRoundRect(rect2, 1.5f, 1.5f, cursorBloom)
            cursorBloom.color = alphaOf(cCursor, 0.10f * blinkA)
            rect2.set(rect.left - cw * 1.1f, rect.top, rect.right + cw * 1.1f, rect.bottom)
            sc.drawRoundRect(rect2, 1.5f, 1.5f, cursorBloom)
            cursorP.color = alphaOf(cCursor, blinkA)
            sc.drawRoundRect(rect, 1.5f, 1.5f, cursorP)
        }
        if (variant == Variant.MULTIPLAYER_FLIP || variant == Variant.BRIDGE_3D) {
            // Place collaborator pill cleanly to the right of the cursor so it never overlaps typed lyric glyphs.
            drawPill(sc, cursorX + cw + 4f * u, rect.top - 2f * u, "me", cCursor, Color.WHITE)
            if (inGap) {
                val gx = cursorX + fs * 3f
                cursorP.color = alphaOf(0xFFDCE2E8.toInt(), 0.85f * blinkA)
                sc.drawRect(gx, rect.top, gx + cw * 0.7f, rect.bottom, cursorP)
                drawPill(sc, gx, rect.top - 4f * u, "you", 0xFFDCE2E8.toInt(), 0xFF121418.toInt())
            }
        }
        if (variant == Variant.MULTIPLAYER_FLIP && inGap && positionMs < line.endMs - 120) {
            pillTextP.textSize = fs * 0.55f
            val tw = pillTextP.measureText(cl.findBar) + fs * 0.6f
            rect.set(x0, yActive + fs * 0.55f, x0 + tw, yActive + fs * 1.35f)
            pillP.color = alphaOf(0xFF141A1E.toInt(), 0.88f)
            sc.drawRoundRect(rect, 4f * u, 4f * u, pillP)
            fxStroke.color = 0xFF3A464E.toInt()
            fxStroke.strokeWidth = 1f * u
            sc.drawRoundRect(rect, 4f * u, 4f * u, fxStroke)
            pillTextP.color = cComment
            sc.drawText(cl.findBar, x0 + fs * 0.3f, yActive + fs * 1.12f, pillTextP)
        }

        /* ---------- 3D follow camera (analytical, deterministic) ---------- */
        val prevAnchor = if (aw == 0) {
            prevLineEndX
        } else {
            var px = x0
            for (i in 0 until cl.toks.size) {
                val t = cl.toks[i]
                if (t.wordIdx == aw - 1) px = t.x + t.w
            }
            px
        }
        val tt = SyncMath.clamp01((positionMs - ws[aw].startMs) / entry)
        val cx = SyncMath.lerp(prevAnchor, cursorX, SyncMath.damped(tt, pacingMode.overshoot))
        val cy = yActive
        val whipDelta = cursorX - prevAnchor
        val whipping = tt < 1f && abs(whipDelta) > sheetW * 0.20f

        val pull = SyncMath.smoothstep((lp - 0.78f) / 0.22f)
        val macro = when (variant) {
            Variant.MACRO_NOIR -> 1.75f
            Variant.MULTIPLAYER_FLIP -> 1.55f
            else -> 1.60f
        }
        val heroSlam = SyncMath.slam(
            positionMs,
            ws[cl.heroWord].startMs,
            (SyncMath.wordDur(ws[cl.heroWord]) * 0.45f).coerceIn(60f / sp, 280f / sp),
        )
        val zoom = SyncMath.lerp(macro, 1.05f, pull) +
            0.05f * heroSlam * (if (pacingMode == LyricsPacingMode.FAST) 1.4f else 1f)

        val bridgeEnv = if (variant == Variant.BRIDGE_3D) SyncMath.smoothstep((beat - 0.4f) / 0.35f) else 0f
        val pitch = SyncMath.lerp(13f, 60f, bridgeEnv)
        var yaw = SyncMath.lerp(-6f, 8f, cx / max(1, sheetW)) - 2f
        var roll = 2.5f * sin(es * 0.35f)
        if (variant == Variant.MULTIPLAYER_FLIP && (HashRand.mix(line.startMs) and 3L) == 0L) {
            val flipIn = SyncMath.smoothstep(lp / 0.12f)
            val flipOut = SyncMath.smoothstep((lp - 0.88f) / 0.12f)
            val swing = flipIn - flipOut
            val dir = if ((HashRand.mix(line.startMs + 19L) and 1L) == 0L) 1f else -1f
            roll += 11f * dir * swing
            yaw += 9f * dir * swing
        }
        val shake = pacingMode.shakeAmp * vw * heroSlam
        val ax = vw * 0.60f + shake * sin(es * 61f)
        val ay = vh * 0.54f + shake * cos(es * 53f)

        cam.save()
        cam.rotateX(pitch)
        cam.rotateY(yaw)
        cam.rotateZ(roll)
        cam.getMatrix(camM)
        cam.restore()
        m.set(camM)
        m.preTranslate(-cx, -cy)
        m.postScale(zoom / sheetScale, zoom / sheetScale)
        m.postTranslate(ax, ay)

        /* ---------- composite ---------- */
        val stageFade = 1f
        val localBgGrad = bgGrad
        if (localBgGrad != null) {
            bgP.shader = localBgGrad
            bgP.alpha = (255 * stageFade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            bgP.shader = null
        } else {
            val baseBg = when (variant) {
                Variant.MULTIPLAYER_FLIP -> 0xFF081E24.toInt()
                Variant.MACRO_NOIR -> 0xFF060606.toInt()
                else -> 0xFF0C0E12.toInt()
            }
            bgP.shader = null
            bgP.color = alphaOf(baseBg, stageFade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
        }

        if (variant == Variant.SPOTLIGHT_TUNNEL) {
            for (k in 0 until 2) {
                canvas.save()
                canvas.translate(vw * (0.38f + 0.24f * k), 0f)
                canvas.rotate(6f * sin(es * 0.4f + k * 2.1f))
                coneP.shader = if (k == 0) coneGradA else coneGradB
                coneP.alpha = (255 * (0.5f + 0.5f * beat) * fade).toInt()
                canvas.drawPath(conePath, coneP)
                canvas.restore()
            }
            if (beat > 0.55f) {
                val mind = min(vw, vh).toFloat()
                fxStroke.style = Paint.Style.STROKE
                for (k in 0 until 8) {
                    val z = (((es * 0.8f + k / 8f) % 1f) + 1f) % 1f
                    val s = 0.05f * exp(z * 3.0f)
                    val rw = s * mind * 0.9f
                    val rh = rw * 14f / 9f
                    rect.set(vw * 0.5f - rw, vh * 0.5f - rh, vw * 0.5f + rw, vh * 0.5f + rh)
                    fxStroke.color = alphaOf(if (k % 2 == 0) Color.WHITE else cCursor, (0.15f + 0.5f * z) * beat)
                    fxStroke.strokeWidth = SyncMath.lerp(2f, 8f, z) * u
                    canvas.drawRoundRect(rect, 6f * u, 6f * u, fxStroke)
                }
                fxP.shader = null
                fxP.color = alphaOf(Color.WHITE, 0.5f * beat)
                fxP.maskFilter = orbBlur
                canvas.drawCircle(vw * 0.5f, vh * 0.5f, mind * 0.035f, fxP)
                fxP.maskFilter = null
            }
        }

        val sheetBmp = sheet.bitmap ?: return false
        bmpP.alpha = (255 * SyncMath.lerp(0.82f, 1f, fade)).toInt()
        if (whipping) {
            val decay = 1f - SyncMath.smoothstep(tt)
            val dir = if (whipDelta > 0) -1f else 1f
            for (k in 0 until 3) {
                tmpM.set(m)
                tmpM.postTranslate(dir * (k + 1) * 14f * u * decay, 0f)
                ghostP.alpha = (255 * whipAlphas[k] * decay * fade).toInt()
                canvas.drawBitmap(sheetBmp, tmpM, ghostP)
            }
            val kpx = (abs(whipDelta) * 0.012f).coerceIn(2f * u, 10f * u) * decay
            tmpM.set(m)
            tmpM.postTranslate(kpx, 0f)
            redP.alpha = (110 * fade).toInt()
            canvas.drawBitmap(sheetBmp, tmpM, redP)
            tmpM.set(m)
            tmpM.postTranslate(-kpx, 0f)
            cyanP.alpha = (110 * fade).toInt()
            canvas.drawBitmap(sheetBmp, tmpM, cyanP)
        }
        canvas.drawBitmap(sheetBmp, m, bmpP)

        // tilt-shift DOF: downscaled soft copy masked to top/bottom 22%
        val smc = small.ensure(max(1, sheetW / 6), max(1, sheetH / 6))
        small.clear()
        smc.drawBitmap(sheetBmp, null, smallRect, filterP)
        val smallBmp = small.bitmap
        val dc = dof.ensure(vw, vh)
        dof.clear()
        if (smallBmp != null) {
            dofM.set(m)
            dofM.preScale(6f, 6f)
            dc.drawBitmap(smallBmp, dofM, filterP)
            dc.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), dofMaskP)
            dof.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, bmpP) }
        }

        if (variant == Variant.SPOTLIGHT_TUNNEL) {
            canvas.drawPath(audiencePath, audienceP)
            canvas.drawPath(audiencePath, audienceRim)
        }

        pts[0] = cx
        pts[1] = cy
        m.mapPoints(pts)
        if (variant == Variant.MULTIPLAYER_FLIP && beat > 0.3f) {
            fxStroke.color = 0xFF7EC8D4.toInt()
            fxStroke.strokeWidth = 1.4f * u
            for (k in 0 until 3) {
                val ph = (((es * 0.8f + k / 3f) % 1f) + 1f) % 1f
                fxStroke.alpha = (255 * 0.25f * (1f - ph) * beat).toInt()
                canvas.drawCircle(pts[0], pts[1], ph * min(vw, vh) * 0.22f, fxStroke)
            }
        }

        if (variant == Variant.MACRO_NOIR) {
            val hw = (heroX1 - heroX0) * zoom / sheetScale
            if (aw == cl.heroWord && hw > 0f) {
                hpts[0] = (heroX0 + heroX1) * 0.5f
                hpts[1] = yActive - fs * 0.3f
                m.mapPoints(hpts)
                fxStroke.color = alphaOf(0xFFE88A84.toInt(), 0.75f * (1f - awp))
                fxStroke.strokeWidth = 2.5f * u
                canvas.drawCircle(
                    hpts[0], hpts[1],
                    SyncMath.lerp(0.8f, 2.4f, SyncMath.easeOutCubic(awp)) * hw * 0.5f,
                    fxStroke,
                )
            }
            val ti = HashRand.mod(ws[aw].startMs, 3)
            tintP.shader = tintGrads[ti]
            tintP.alpha = (255 * 0.55f * (0.4f + 0.6f * beat)).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), tintP)
        }

        if (variant == Variant.BRIDGE_3D && bridgeEnv > 0.5f) {
            val pa = SyncMath.clamp01((bridgeEnv - 0.5f) * 2f) * fade
            p1[0] = heroX0 + (heroX1 - heroX0) * 0.5f
            p1[1] = yActive
            m.mapPoints(p1)
            p2[0] = x0 + cl.width * 0.15f
            p2[1] = yActive
            m.mapPoints(p2)
            pillarGrad?.let { drawPillar(canvas, p1[0], p1[1], it, 0xFFFF1E2D.toInt(), pa) }
            pillarGradW?.let { drawPillar(canvas, p2[0], p2[1], it, Color.WHITE, pa * 0.9f) }
        }

        val gh = HashRand.mix(positionMs / 33L)
        grainM.reset()
        grainM.postTranslate(((gh ushr 40) % 128L).toFloat(), ((gh ushr 52) % 128L).toFloat())
        grainShader?.setLocalMatrix(grainM)
        grainP.alpha = if (variant == Variant.MACRO_NOIR) 26 else 20
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), grainP)
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), vignetteP)
        rect.set(2f * u, 2f * u, vw - 2f * u, vh - 2f * u)
        canvas.drawRoundRect(rect, 18f * u, 18f * u, frameP)
        return true
    }

    /**
     * Renders the persistent IDE screen during instrumental gaps, intros, and pauses:
     * keeps up to 5 previous lyric code lines visible in the editor buffer with a blinking
     * cursor on the next ready line and gentle 3D breathing camera drift.
     */
    fun drawIdle(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        previousLines: List<CaptionLine>,
        playbackSpeed: Float = 1f,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val es = SyncMath.effSec(positionMs, sp) * pacingMode.animRateMul.coerceIn(0.65f, 1.35f)
        val beat = SyncMath.clamp01(beatGlow)

        val tailStart = max(0, previousLines.size - 5)
        val tailCount = previousLines.size - tailStart
        var contentKey = tailCount.toLong()
        for (idx in tailStart until previousLines.size) {
            val l = previousLines[idx]
            contentKey = contentKey * 31L + l.startTimeUs + l.text.hashCode().toLong()
        }
        if (resized || contentKey != idleCacheKey || tailCount != idleCacheCount) {
            idleHistory.clear()
            for (idx in tailStart until previousLines.size) {
                val src = previousLines[idx]
                if (src.words.isNotEmpty()) {
                    val built = buildLine(src)
                    measureLine(built)
                    idleHistory.add(built)
                }
            }
            idleCacheKey = contentKey
            idleCacheCount = tailCount
        }

        val sc = sheet.ensure(sheetW, sheetH)
        sheet.clear()
        textP.textSize = fs
        glowP.textSize = fs

        textP.color = cComment
        textP.alpha = 200
        sc.drawText(headerComment, x0, yActive - (idleHistory.size + 1.6f) * lineH, textP)

        for (r in 0 until idleHistory.size) {
            val hl = idleHistory[r]
            val y = yActive - (idleHistory.size - r) * lineH
            val isLatest = r == idleHistory.size - 1
            drawGutter(sc, hl.num, y, if (isLatest) 135 else 95)
            if (isLatest) {
                for (ti in 0 until hl.toks.size) {
                    val tok = hl.toks[ti]
                    textP.color = tok.color
                    textP.alpha = if (variant == Variant.MACRO_NOIR) 165 else 200
                    sc.drawText(tok.text, tok.x, y, textP)
                }
            } else {
                textP.color = cBase
                textP.alpha = if (variant == Variant.MACRO_NOIR) 70 else 110
                sc.drawText(hl.plain, x0, y, textP)
            }
        }

        // Active standby line below history with blinking cursor
        fillP.color = 0x0FFFFFFF
        sc.drawRect(0f, yActive - fs * 1.08f, sheetW.toFloat(), yActive + fs * 0.42f, fillP)
        val nextNum = (idleHistory.lastOrNull()?.num ?: 0) + 1
        drawGutter(sc, nextNum, yActive, 108)

        val standbyComment = if (idleHistory.isEmpty()) "// awaiting vocals..." else "// ..."
        textP.color = cComment
        textP.alpha = 165
        sc.drawText(standbyComment, x0, yActive, textP)
        val cursorX = x0 + textP.measureText(standbyComment) + fs * 0.35f

        val ph = ((es % 0.8f) + 0.8f) % 0.8f / 0.8f
        val blinkA = if (ph < 0.55f) SyncMath.clamp01(min(ph, 0.55f - ph) / 0.09f) else 0f
        val cw = fs * 0.56f * 0.6f
        val chh = fs * 1.18f
        rect.set(cursorX + 1f, yActive - chh * 0.82f, cursorX + 1f + cw, yActive + chh * 0.18f)
        if (blinkA > 0.01f) {
            cursorBloom.color = alphaOf(cCursor, 0.40f * blinkA)
            rect2.set(rect.left - cw * 0.4f, rect.top, rect.right + cw * 0.4f, rect.bottom)
            sc.drawRoundRect(rect2, 1.5f, 1.5f, cursorBloom)
            cursorP.color = alphaOf(cCursor, blinkA)
            sc.drawRoundRect(rect, 1.5f, 1.5f, cursorP)
        }
        if (variant == Variant.MULTIPLAYER_FLIP || variant == Variant.BRIDGE_3D) {
            // Place collaborator pill cleanly to the right of the cursor so it never overlaps typed lyric glyphs.
            drawPill(sc, cursorX + cw + 4f * u, rect.top - 2f * u, "me", cCursor, Color.WHITE)
            val gx = cursorX + fs * 2.6f
            cursorP.color = alphaOf(0xFFDCE2E8.toInt(), 0.78f * (0.4f + 0.6f * blinkA))
            sc.drawRect(gx, rect.top, gx + cw * 0.7f, rect.bottom, cursorP)
            drawPill(sc, gx, rect.top - 4f * u, "you", 0xFFDCE2E8.toInt(), 0xFF121418.toInt())
        }

        // Smooth 3D breathing camera focused on the code buffer
        val cx = x0 + sheetW * 0.24f + sin(es * 0.32f) * sheetW * 0.03f
        val cy = yActive - lineH * 0.65f + cos(es * 0.25f) * lineH * 0.12f
        val zoom = 1.16f + 0.03f * sin(es * 0.6f) + beat * 0.025f
        val pitch = 11f + sin(es * 0.4f) * 2.5f
        val yaw = -3f + sin(es * 0.35f) * 4.5f
        val roll = 1.8f * sin(es * 0.30f)

        cam.save()
        cam.rotateX(pitch)
        cam.rotateY(yaw)
        cam.rotateZ(roll)
        cam.getMatrix(camM)
        cam.restore()
        m.set(camM)
        m.preTranslate(-cx, -cy)
        m.postScale(zoom / sheetScale, zoom / sheetScale)
        m.postTranslate(vw * 0.52f, vh * 0.56f)

        val localBgGrad = bgGrad
        if (localBgGrad != null) {
            bgP.shader = localBgGrad
            bgP.alpha = 255
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            bgP.shader = null
        } else {
            val baseBg = when (variant) {
                Variant.MULTIPLAYER_FLIP -> 0xFF081E24.toInt()
                Variant.MACRO_NOIR -> 0xFF060606.toInt()
                else -> 0xFF0C0E12.toInt()
            }
            bgP.shader = null
            bgP.color = baseBg
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
        }

        if (variant == Variant.SPOTLIGHT_TUNNEL) {
            for (k in 0 until 2) {
                canvas.save()
                canvas.translate(vw * (0.38f + 0.24f * k), 0f)
                canvas.rotate(6f * sin(es * 0.4f + k * 2.1f))
                coneP.shader = if (k == 0) coneGradA else coneGradB
                coneP.alpha = (255 * (0.45f + 0.45f * beat)).toInt()
                canvas.drawPath(conePath, coneP)
                canvas.restore()
            }
        }

        val sheetBmp = sheet.bitmap ?: return false
        bmpP.alpha = 255
        canvas.drawBitmap(sheetBmp, m, bmpP)

        val smc = small.ensure(max(1, sheetW / 6), max(1, sheetH / 6))
        small.clear()
        smc.drawBitmap(sheetBmp, null, smallRect, filterP)
        val smallBmp = small.bitmap
        val dc = dof.ensure(vw, vh)
        dof.clear()
        if (smallBmp != null) {
            dofM.set(m)
            dofM.preScale(6f, 6f)
            dc.drawBitmap(smallBmp, dofM, filterP)
            dc.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), dofMaskP)
            dof.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, bmpP) }
        }

        if (variant == Variant.SPOTLIGHT_TUNNEL) {
            canvas.drawPath(audiencePath, audienceP)
            canvas.drawPath(audiencePath, audienceRim)
        }
        if (variant == Variant.MULTIPLAYER_FLIP && beat > 0.2f) {
            pts[0] = cursorX
            pts[1] = yActive
            m.mapPoints(pts)
            fxStroke.color = 0xFF7EC8D4.toInt()
            fxStroke.strokeWidth = 1.4f * u
            for (k in 0 until 3) {
                val phR = (((es * 0.7f + k / 3f) % 1f) + 1f) % 1f
                fxStroke.alpha = (255 * 0.22f * (1f - phR) * beat).toInt()
                canvas.drawCircle(pts[0], pts[1], phR * min(vw, vh) * 0.20f, fxStroke)
            }
        }
        if (variant == Variant.MACRO_NOIR) {
            tintP.shader = tintGrads[0]
            tintP.alpha = (255 * 0.42f * (0.4f + 0.6f * beat)).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), tintP)
        }

        val gh = HashRand.mix(positionMs / 33L)
        grainM.reset()
        grainM.postTranslate(((gh ushr 40) % 128L).toFloat(), ((gh ushr 52) % 128L).toFloat())
        grainShader?.setLocalMatrix(grainM)
        grainP.alpha = if (variant == Variant.MACRO_NOIR) 26 else 20
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), grainP)
        canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), vignetteP)
        rect.set(2f * u, 2f * u, vw - 2f * u, vh - 2f * u)
        canvas.drawRoundRect(rect, 18f * u, 18f * u, frameP)
        return true
    }

    private fun drawGutter(sc: Canvas, num: Int, y: Float, alpha: Int) {
        textP.textSize = fs * 0.72f
        textP.color = cGutter
        textP.alpha = alpha
        val s = num.toString()
        sc.drawText(s, gutterX - textP.measureText(s), y, textP)
        textP.textSize = fs
    }

    private fun drawPill(sc: Canvas, x: Float, bottom: Float, label: String, bg: Int, fg: Int) {
        pillTextP.textSize = fs * 0.52f
        val tw = pillTextP.measureText(label) + fs * 0.34f
        val maxX = (sc.width.toFloat() - tw - 2f * u).coerceAtLeast(2f * u)
        val clampedX = x.coerceIn(2f * u, maxX)
        rect2.set(clampedX, bottom - fs * 0.66f, clampedX + tw, bottom)
        pillP.color = bg
        sc.drawRoundRect(rect2, 4f * u, 4f * u, pillP)
        pillTextP.color = fg
        sc.drawText(label, clampedX + fs * 0.17f, bottom - fs * 0.16f, pillTextP)
    }

    private fun drawGlitchChars(sc: Canvas, t: Tok, count: Int, y: Float, seed: Int) {
        var x = t.x
        var i = 0
        var glyphIdx = 0
        val limit = min(count, t.text.length)
        while (i < limit) {
            val cp = Character.codePointAt(t.text, i)
            val end = min(limit, i + Character.charCount(cp))
            val raw = t.text.substring(i, end)
            val h = HashRand.mix(seed * 131L + glyphIdx * 17L + t.wordIdx)
            val s = if ((h and 1L) == 0L) raw.uppercase(Locale.ROOT) else raw.lowercase(Locale.ROOT)
            val dy = (((h ushr 8) % 100L) / 100f - 0.5f) * 0.08f * fs
            val rot = (((h ushr 16) % 100L) / 100f - 0.5f) * 16f
            val cw = textP.measureText(s)
            sc.save()
            sc.translate(x + cw * 0.5f, y + dy)
            sc.rotate(rot)
            textP.color = 0xFFFF2636.toInt()
            sc.drawText(s, -cw * 0.5f - 1.5f * u, 0f, textP)
            textP.color = Color.WHITE
            sc.drawText(s, -cw * 0.5f + 1.5f * u, 0f, textP)
            sc.restore()
            x += cw
            i = end
            glyphIdx++
        }
    }

    private fun drawCollapseChars(sc: Canvas, t: Tok, count: Int, y: Float, p: Float) {
        var x = t.x
        var i = 0
        var glyphIdx = 0
        val limit = min(count, t.text.length)
        while (i < limit) {
            val cp = Character.codePointAt(t.text, i)
            val end = min(limit, i + Character.charCount(cp))
            val s = t.text.substring(i, end)
            val cw = textP.measureText(s)
            val stag = SyncMath.clamp01(p * 1.6f - glyphIdx * 0.09f)
            val dy = SyncMath.easeOutCubic(stag) * (8f + 10f * HashRand.f01(glyphIdx * 7L)) * u
            val rot = stag * (HashRand.f01(glyphIdx * 13L) - 0.5f) * 24f
            sc.save()
            sc.translate(x + cw * 0.5f, y + dy)
            sc.rotate(rot)
            sc.drawText(s, -cw * 0.5f, 0f, textP)
            sc.restore()
            x += cw
            i = end
            glyphIdx++
        }
    }

    private fun drawPillar(canvas: Canvas, x: Float, baseY: Float, grad: LinearGradient, core: Int, a: Float) {
        val ph = vh * 0.34f
        val pw = 6f * u
        canvas.save()
        canvas.translate(x, baseY - ph)
        tintP.shader = grad
        tintP.alpha = (255 * a).toInt()
        canvas.drawRect(-pw * 0.5f, 0f, pw * 0.5f, ph, tintP)
        canvas.restore()
        fxP.shader = null
        fxP.color = alphaOf(core, 0.8f * a)
        fxP.maskFilter = pillarBlur
        canvas.drawRect(x - pw * 0.5f, baseY - ph, x + pw * 0.5f, baseY, fxP)
        fxP.maskFilter = null
        canvas.save()
        canvas.translate(x, baseY)
        canvas.scale(1f, -0.6f)
        canvas.translate(-x, -baseY)
        canvas.save()
        canvas.translate(x, baseY - ph)
        tintP.alpha = (255 * a * 0.25f).toInt()
        canvas.drawRect(-pw * 0.5f, 0f, pw * 0.5f, ph, tintP)
        canvas.restore()
        canvas.restore()
    }

    override fun release() {
        sheet.release()
        small.release()
        dof.release()
        grainP.shader = null
        vignetteP.shader = null
        bgP.shader = null
        dofMaskP.shader = null
        coneP.shader = null
        tintP.shader = null
        grainTile?.let { if (!it.isRecycled) it.recycle() }
        grainTile = null
        grainShader = null
        history.clear()
        idleHistory.clear()
        idleCacheKey = Long.MIN_VALUE
        idleCacheCount = -1
        active = null
        prevLineEndX = 0f
        resetBaseState()
    }
}
