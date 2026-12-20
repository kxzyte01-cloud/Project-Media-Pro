package com.projectmediapro.feature.captions

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

class EditorialCollageTemplate : BaseLyricTemplate() {

    private val cream = 0xFFEAEAD2.toInt()
    private val creamBorder = 0xFFD4D2BA.toInt()
    private val crimsonBg = 0xFF620606.toInt()
    private val inkCrimson = 0xFF7A0606.toInt()
    private val inkBlack = 0xFF0E0A0A.toInt()
    private val inkCream = 0xFFF4F0E2.toInt()
    private val neonPink = 0xFFFF148E.toInt()
    private val gold = 0xFFF8C038.toInt()

    private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val script = Typeface.create("serif", Typeface.ITALIC)
    private val wideSans = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val stampTf = Typeface.create("sans-serif", Typeface.BOLD)
    private val goldSerif = Typeface.create("serif", Typeface.BOLD)

    private val bgP = Paint()
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paperP = Paint()
    private val haloP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val path = Path()
    private val clipCircle = Path()
    private val scribble = Path()
    private val scribbleDst = Path()
    private val scribbleMeasure = PathMeasure()
    private var scribbleLen = 0f
    private val leafPaths = ArrayList<Path>()
    private val stemL = Path()
    private val stemR = Path()
    private val stemMeasureL = PathMeasure()
    private val stemMeasureR = PathMeasure()
    private var stemLen = 0f
    private var goldGrad: LinearGradient? = null
    private var crimsonRadial: RadialGradient? = null
    private var paperVignette: RadialGradient? = null
    private var blur6: BlurMaskFilter? = null
    private var blur8: BlurMaskFilter? = null
    private var blur10: BlurMaskFilter? = null

    private class BW(
        var x: Float,
        var y: Float,
        var size: Float,
        var voice: Int,
        var band: Int,
        var w: Float,
        var cachedText: String = "",
        var cachedUpperCodePoints: List<String> = emptyList(),
        // Lazily-computed uppercase form reused across frames (draw loop must stay zero-alloc).
        var cachedUpper: String = "",
    )

    private val bw = ArrayList<BW>(16)
    private val bandY = FloatArray(6)
    private var bands = 0
    private var heroBand = 0
    private var creamCard = true
    private var iris = false
    private var ribbonTilt = 0f

    override fun onSize(w: Int, h: Int) {
        crimsonRadial = RadialGradient(
            w * 0.5f, h * 0.45f, max(w, h) * 0.75f,
            intArrayOf(0xFF8E0808.toInt(), crimsonBg, 0xFF260303.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        paperVignette = RadialGradient(
            w * 0.5f, h * 0.5f, max(w, h) * 0.75f,
            intArrayOf(0, 0, 0x66C8C4AA),
            floatArrayOf(0f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )
        goldGrad = LinearGradient(
            0f, 0f, 0f, h * 0.12f,
            0xFFFFF0A0.toInt(), 0xFFF2A818.toInt(),
            Shader.TileMode.CLAMP,
        )
        blur6 = BlurMaskFilter(max(1f, 6f * u), BlurMaskFilter.Blur.NORMAL)
        blur8 = BlurMaskFilter(max(1f, 8f * u), BlurMaskFilter.Blur.NORMAL)
        blur10 = BlurMaskFilter(max(1f, 10f * u), BlurMaskFilter.Blur.NORMAL)

        scribble.reset()
        val r = SeededRand(55L)
        var x = w * 0.04f
        var y = h * 0.5f
        scribble.moveTo(x, y)
        while (x < w * 0.96f) {
            val nx = x + w * 0.12f
            val ny = h * (0.42f + 0.16f * r.next())
            scribble.cubicTo(
                x + w * 0.04f, y - h * 0.06f * r.next(),
                nx - w * 0.04f, ny + h * 0.06f * r.next(),
                nx, ny,
            )
            x = nx
            y = ny
        }
        scribbleMeasure.setPath(scribble, false)
        scribbleLen = scribbleMeasure.length

        leafPaths.clear()
        stemL.reset()
        stemL.moveTo(w * 0.06f, h * 0.98f)
        stemL.quadTo(w * 0.02f, h * 0.72f, w * 0.30f, h * 0.60f)
        stemR.reset()
        stemR.moveTo(w * 0.94f, h * 0.98f)
        stemR.quadTo(w * 0.98f, h * 0.72f, w * 0.70f, h * 0.60f)
        stemMeasureL.setPath(stemL, false)
        stemMeasureR.setPath(stemR, false)
        stemLen = stemMeasureL.length
        val pm = PathMeasure(stemL, false)
        val pos = FloatArray(2)
        val tan = FloatArray(2)
        val mm = Matrix()
        for (side in 0 until 2) {
            pm.setPath(if (side == 0) stemL else stemR, false)
            for (k in 0 until 8) {
                val d = stemLen * (0.15f + 0.8f * k / 8f)
                pm.getPosTan(d, pos, tan)
                val ang = Math.toDegrees(atan2(tan[1].toDouble(), tan[0].toDouble())).toFloat()
                for (lr in 0 until 2) {
                    val leaf = Path()
                    rect.set(-h * 0.028f, -h * 0.010f, h * 0.028f, h * 0.010f)
                    leaf.addOval(rect, Path.Direction.CW)
                    mm.reset()
                    mm.postRotate(ang + if (lr == 0) 38f else -38f)
                    mm.postTranslate(pos[0], pos[1])
                    leaf.transform(mm)
                    leafPaths.add(leaf)
                }
            }
        }
    }

    private fun buildLayout(line: CaptionLine) {
        bw.clear()
        creamCard = (HashRand.mix(line.startMs) and 1L) == 0L
        iris = !creamCard && (HashRand.mod(line.startMs + 3L, 3) == 0)
        ribbonTilt = if ((HashRand.mix(line.startMs + 9L) and 1L) == 0L) 0f else -10f
        val n = min(16, line.words.size)
        bands = 0
        var i = 0
        while (i < n && bands < 5) {
            val take = if (line.words[i].text.length > 6 || i == n - 1) 1 else min(2, n - i)
            bandY[bands] = vh * (0.30f + 0.155f * bands)
            var totalW = 0f
            for (k in 0 until take) {
                val idx = i + k
                val voice = when {
                    idx == n - 1 -> 4
                    idx == 0 -> 0
                    idx % 4 == 1 -> 1
                    idx % 4 == 2 -> 2
                    else -> 3
                }
                val size = when (voice) {
                    0 -> vh * 0.085f
                    1 -> vh * 0.075f
                    2 -> vh * 0.11f
                    3 -> vh * 0.055f
                    else -> vh * 0.10f
                }
                textP.typeface = when (voice) {
                    0 -> condensed
                    1 -> script
                    2 -> wideSans
                    3 -> stampTf
                    else -> goldSerif
                }
                textP.letterSpacing = if (voice == 0) -0.02f else 0f
                val sample = if (voice == 0 || voice == 2 || voice == 4) {
                    line.words[idx].text.uppercase(Locale.ROOT)
                } else {
                    line.words[idx].text
                }
                val fitted = TextFit.fit(textP, sample, vw * 0.84f, size)
                val wMeas = textP.measureText(sample)
                bw.add(BW(0f, bandY[bands], fitted, voice, bands, wMeas))
                totalW += wMeas + vw * 0.03f
            }
            var x = vw * 0.5f - totalW * 0.5f
            for (b in bw.size - take until bw.size) {
                bw[b].x = x + bw[b].w * 0.5f
                x += bw[b].w + vw * 0.03f
            }
            i += take
            bands++
        }
        heroBand = max(0, bands - 1)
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
        for (i in 0 until line.words.size) if (positionMs >= line.words[i].startMs) aw = i
        // Layout renders at most the first 16 words: clamp the active-word math to the rendered
        // range so the camera/entry timing never tracks a word that is not on screen.
        val renderedWordCount = min(16, line.words.size)
        if (aw >= renderedWordCount) aw = renderedWordCount - 1
        val activeBand = if (aw < bw.size) bw[aw].band else heroBand
        val entry = SyncMath.entryMs(SyncMath.wordDur(line.words[aw]), pacingMode, sp) * 2f
        val pan = SyncMath.damped(
            SyncMath.clamp01((positionMs - line.words[aw].startMs) / entry),
            pacingMode.overshoot,
        )
        val targetY = if (activeBand < bands) bandY[activeBand] else vh * 0.5f
        val camY = SyncMath.lerp(vh * 0.5f, targetY, pan)
        val zoom = 1.05f + 0.17f * beat * SyncMath.smoothstep(lp)

        bgP.shader = null
        if (iris) {
            bgP.color = alphaOf(cream, fade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            paperP.shader = paperVignette
            paperP.alpha = (255 * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), paperP)
            val r = SyncMath.lerp(vw * 0.15f, vh * 0.95f, SyncMath.easeOutCubic(lp / 0.18f))
            clipCircle.reset()
            clipCircle.addCircle(vw * 0.5f, vh * 0.5f, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipCircle)
            bgP.shader = crimsonRadial
            bgP.alpha = (255 * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            canvas.restore()
            strokeP.color = alphaOf(0xFF8E0808.toInt(), 0.5f * fade)
            strokeP.strokeWidth = 8f * u
            strokeP.maskFilter = blur10
            canvas.drawCircle(vw * 0.5f, vh * 0.5f, r, strokeP)
            strokeP.maskFilter = null
        } else if (creamCard) {
            bgP.color = alphaOf(cream, fade)
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
            paperP.shader = paperVignette
            paperP.alpha = (255 * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), paperP)
            strokeP.color = alphaOf(creamBorder, fade)
            strokeP.strokeWidth = 2f * u
            rect.set(6f * u, 6f * u, vw - 6f * u, vh - 6f * u)
            canvas.drawRect(rect, strokeP)
        } else {
            bgP.shader = crimsonRadial
            bgP.alpha = (255 * fade).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), bgP)
        }

        canvas.save()
        canvas.translate(vw * 0.5f, vh * 0.5f)
        canvas.scale(zoom, zoom)
        canvas.translate(-vw * 0.5f, -camY)

        val onCream = creamCard && !iris
        val mainInk = if (onCream) inkCrimson else inkCream
        val contrastInk = if (onCream) inkBlack else Color.WHITE

        if (bands > 0) {
            canvas.save()
            canvas.translate(vw * 0.5f, bandY[heroBand])
            canvas.rotate(ribbonTilt)
            fillP.color = if (onCream) 0xFF720606.toInt() else 0xFFF2EFE0.toInt()
            fillP.alpha = (255 * fade).toInt()
            rect.set(-vw * 0.6f, -vh * 0.10f, vw * 0.6f, vh * 0.10f)
            canvas.drawRect(rect, fillP)
            strokeP.color = 0xFF000000.toInt()
            strokeP.strokeWidth = 2f * u
            strokeP.alpha = (230 * fade).toInt()
            canvas.drawLine(rect.left, rect.top, rect.right, rect.top, strokeP)
            canvas.drawLine(rect.left, rect.bottom, rect.right, rect.bottom, strokeP)
            canvas.restore()
        }

        for (i in 0 until bw.size) {
            if (i >= line.words.size) break
            val w = line.words[i]
            val b = bw[i]
            if (positionMs < w.startMs) continue
            val e = SyncMath.clamp01(
                (positionMs - w.startMs) / SyncMath.entryMs(SyncMath.wordDur(w), pacingMode, sp),
            )
            val a = SyncMath.easeOutCubic(e) * fade
            val s = SyncMath.popScale(e)
            val inHeroRibbon = b.band == heroBand
            val ink = if (inHeroRibbon) (if (onCream) inkCream else inkCrimson) else mainInk
            canvas.save()
            canvas.translate(b.x, b.y)
            canvas.scale(s, s)
            when (b.voice) {
                0 -> {
                    textP.typeface = condensed
                    textP.textSize = b.size
                    textP.letterSpacing = -0.02f
                    textP.color = alphaOf(ink, a)
                    if (b.cachedUpper.isEmpty()) b.cachedUpper = w.text.uppercase(Locale.ROOT)
                    canvas.drawText(b.cachedUpper, -b.w * 0.5f, b.size * 0.34f, textP)
                }
                1 -> {
                    textP.typeface = script
                    textP.textSize = b.size
                    textP.letterSpacing = 0f
                    glowP.typeface = script
                    glowP.textSize = b.size
                    glowP.color = alphaOf(Color.WHITE, 0.6f * a * pacingMode.bloomMul)
                    glowP.maskFilter = blur8
                    canvas.drawText(w.text, -b.w * 0.5f, -b.size * 0.1f, glowP)
                    textP.color = alphaOf(if (onCream) inkCrimson else Color.WHITE, a)
                    canvas.drawText(w.text, -b.w * 0.5f, -b.size * 0.1f, textP)
                }
                2 -> {
                    textP.typeface = wideSans
                    textP.letterSpacing = 0f
                    textP.textSize = b.size
                    textP.style = Paint.Style.STROKE
                    textP.strokeWidth = 2f * u
                    textP.color = alphaOf(contrastInk, 0.75f * a)
                    if (b.cachedUpper.isEmpty()) b.cachedUpper = w.text.uppercase(Locale.ROOT)
                    canvas.drawText(b.cachedUpper, -b.w * 0.5f, b.size * 0.4f, textP)
                    textP.style = Paint.Style.FILL
                }
                3 -> {
                    textP.typeface = stampTf
                    textP.letterSpacing = 0f
                    textP.textSize = b.size * 0.72f
                    if (b.cachedText != w.text) {
                        val list = ArrayList<String>(w.text.length)
                        var ci = 0
                        while (ci < w.text.length) {
                            val cp = Character.codePointAt(w.text, ci)
                            val end = ci + Character.charCount(cp)
                            list.add(w.text.substring(ci, end).uppercase(Locale.ROOT))
                            ci = end
                        }
                        b.cachedText = w.text
                        b.cachedUpperCodePoints = list
                    }
                    val cps = b.cachedUpperCodePoints
                    val n = cps.size
                    val box = b.size
                    var x = -(n * (box + 3f * u)) * 0.5f
                    for (c in 0 until n) {
                        val ang = -4f + 9f * HashRand.f01(w.startMs + c)
                        canvas.save()
                        canvas.translate(x + box * 0.5f, 0f)
                        canvas.rotate(ang)
                        rect.set(-box * 0.5f, -box * 0.62f, box * 0.5f, box * 0.38f)
                        fillP.color = alphaOf(0xFFF4F0E2.toInt(), a)
                        fillP.setShadowLayer((3f * u).coerceAtMost(25f), 0f, 1.5f * u, alphaOf(0xFF400404.toInt(), 0.5f * a))
                        canvas.drawRoundRect(rect, 3f * u, 3f * u, fillP)
                        fillP.clearShadowLayer()
                        strokeP.color = alphaOf(0xFF5A0606.toInt(), a)
                        strokeP.strokeWidth = 2f * u
                        canvas.drawRoundRect(rect, 3f * u, 3f * u, strokeP)
                        val ch = cps[c]
                        textP.color = alphaOf(inkCrimson, a)
                        canvas.drawText(ch, -textP.measureText(ch) * 0.5f, 0f, textP)
                        canvas.restore()
                        x += box + 3f * u
                    }
                }
                else -> {
                    textP.typeface = goldSerif
                    textP.letterSpacing = 0f
                    textP.textSize = b.size
                    textP.shader = goldGrad
                    glowP.typeface = goldSerif
                    glowP.textSize = b.size
                    glowP.color = alphaOf(0xFFFF9900.toInt(), 0.55f * a * pacingMode.bloomMul)
                    glowP.maskFilter = blur10
                    if (b.cachedUpper.isEmpty()) b.cachedUpper = w.text.uppercase(Locale.ROOT)
                    val up = b.cachedUpper
                    canvas.drawText(up, -b.w * 0.5f, b.size * 0.34f, glowP)
                    textP.color = alphaOf(gold, a)
                    canvas.drawText(up, -b.w * 0.5f, b.size * 0.34f, textP)
                    textP.shader = null
                    canvas.save()
                    canvas.rotate(-6f)
                    haloP.color = alphaOf(0xFFFFD850.toInt(), 0.9f * a)
                    haloP.strokeWidth = 3f * u
                    rect.set(-b.w * 0.62f, -b.size * 0.55f, b.w * 0.62f, b.size * 0.55f)
                    haloP.maskFilter = blur6
                    canvas.drawOval(rect, haloP)
                    haloP.maskFilter = null
                    canvas.drawOval(rect, haloP)
                    canvas.restore()
                }
            }
            canvas.restore()
        }

        val heroW = line.words[line.words.size - 1]
        val hp = SyncMath.wordProgress(positionMs, heroW)
        if (hp > 0f) {
            glowP.color = alphaOf(0xFFFFF8EC.toInt(), 0.9f * fade)
            glowP.maskFilter = blur10
            glowP.style = Paint.Style.STROKE
            glowP.strokeWidth = 6f * u
            strokeP.color = alphaOf(0xFFFFF8EC.toInt(), 0.9f * fade)
            strokeP.strokeWidth = 2.2f * u
            path.reset()
            stemMeasureL.getSegment(0f, stemLen * hp, path, true)
            canvas.drawPath(path, strokeP)
            canvas.drawPath(path, glowP)
            path.reset()
            stemMeasureR.getSegment(0f, stemLen * hp, path, true)
            canvas.drawPath(path, strokeP)
            canvas.drawPath(path, glowP)
            glowP.style = Paint.Style.FILL
            val leaves = (16 * hp).toInt()
            for (side in 0 until 2) {
                for (k in 0 until min(leaves, 8)) {
                    val idx = side * 16 + k * 2
                    if (idx + 1 < leafPaths.size) {
                        canvas.drawPath(leafPaths[idx], glowP)
                        canvas.drawPath(leafPaths[idx + 1], glowP)
                    }
                }
            }
            glowP.maskFilter = null
        }

        scribbleDst.reset()
        scribbleMeasure.getSegment(0f, scribbleLen * lp, scribbleDst, true)
        strokeP.color = alphaOf(neonPink, 0.6f * fade)
        strokeP.strokeWidth = 10f * u
        strokeP.maskFilter = blur10
        canvas.drawPath(scribbleDst, strokeP)
        strokeP.maskFilter = null
        strokeP.color = alphaOf(neonPink, 0.95f * fade)
        strokeP.strokeWidth = 3f * u
        canvas.drawPath(scribbleDst, strokeP)

        canvas.restore()
        return true
    }

    override fun release() {
        leafPaths.clear()
        bgP.shader = null
        paperP.shader = null
        textP.shader = null
        resetBaseState()
    }
}
