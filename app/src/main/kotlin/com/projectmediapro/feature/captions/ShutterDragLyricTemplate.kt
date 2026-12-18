package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Engine #48 — `SHUTTER_DRAG_SERIF` ("Long-Exposure Shutter Drag").
 *
 * Synthesizes the strongest optical, layout, and engineering craft:
 * - Off-center lower-left editorial block (10% left margin, anchored at 82% vh, max 3 lines)
 *   with binary-search ragged-edge line balancing, regular-in-bold advance centering (zero
 *   horizontal jitter on snap), and right-edge streak clamping for 9:16 and 16:9 viewports.
 * - Rear-curtain flash snap: 7 deterministically stepped sodium-amber -> taillight-crimson
 *   exposure ghosts with subtle handheld micro-jitter & horizontal compression smear in from
 *   the right, snapping razor-sharp into bold tungsten-ivory serif at 0.18..0.28 of entryMs.
 * - Unit-space cached RadialGradient + LinearGradient vertical anamorphic sensor bloom driven
 *   by beatGlow * pacingMode.bloomMul and rear-curtain flash spikes, plus a soft full-width
 *   optical backing scrim (never boxy word pills).
 * - Smooth camera-pan exit blur with stepped exposure echoes that fade cleanly to 0.
 * - 100% scrub-deterministic, minSdk 26 pure Canvas, zero per-frame allocations in draw().
 */
class ShutterDragLyricTemplate : BaseLyricTemplate() {

    private companion object {
        const val COL_IVORY = 0xFFFFF6E5.toInt()
        const val COL_WHITE = 0xFFFFFFFF.toInt()
        const val COL_AMBER = 0xFFFFB443.toInt()
        const val COL_CRIMSON = 0xFFE84838.toInt()
        const val COL_SLATE = 0xFF9FB3C8.toInt()
        const val COL_INK = 0xFF050A14.toInt()

        const val UPCOMING_ALPHA = 0.34f
        const val GHOSTS = 7
        const val EXIT_ECHOES = 5
        const val MAX_LINES = 3

        const val LEFT_MARGIN = 0.10f
        const val RIGHT_MARGIN = 0.08f
        const val BLOCK_BOTTOM = 0.82f
        const val MAX_BLOCK_H = 0.30f
        const val LINE_H = 1.14f

        const val FLASH_START = 0.18f
        const val FLASH_END = 0.28f
        const val HEAD_TRAVEL = 0.52f
        const val STREAK_SPREAD = 0.88f

        const val CAMERA_STAMP = "1/4\"  f/2.0"
        val WHITESPACE = Regex("\\s+")

        // Precomputed 7-step amber -> crimson exposure ramp (zero per-frame color lerping).
        val GHOST_COLORS = IntArray(GHOSTS) { k ->
            lerpColor(COL_AMBER, COL_CRIMSON, k / (GHOSTS - 1).toFloat() * 0.92f)
        }
    }

    // ---------- Pre-allocated paints & unit-space shaders (zero draw-time allocations) ----------
    private val regPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.SERIF
        letterSpacing = 0.012f
    }
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        letterSpacing = 0.012f
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        letterSpacing = 0.012f
    }
    private val stampPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.15f
    }
    private val bloomRadialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(0xB8FFD58A.toInt(), 0x4DFFB443, 0x00FFB443),
            floatArrayOf(0f, 0.38f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    private val flareStreakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(0x00FFB443, 0xCCFFF0CC.toInt(), 0x00FFB443),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    private val scrimPaint = Paint().apply {
        shader = LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(0x00050A14, 0x44050A14, 0x00050A14),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    private val fm = Paint.FontMetrics()

    // ---------- Cached per-line layout state (rebuilt only on line/viewport change) ----------
    private var words: List<CaptionWord> = emptyList()
    private var wordCount = 0
    private var builtFor: CaptionLine? = null
    private var layoutDirty = true

    private var cap = 0
    private var boldW = FloatArray(0)
    private var regW = FloatArray(0)
    private var wx = FloatArray(0)
    private var wy = FloatArray(0)
    private var wSmear = FloatArray(0)
    private var wSeed = LongArray(0)
    private var xRel = FloatArray(0)
    private var lineW = FloatArray(0)
    private var lineOf = IntArray(0)

    private var spaceW = 0f
    private var fSize = 0f
    private var stampX = 0f
    private var stampY = 0f
    private var scrimTop = 0f
    private var scrimH = 1f

    // =========================================================================
    // Engine Contract
    // =========================================================================

    override fun onSize(w: Int, h: Int) {
        super.onSize(w, h)
        layoutDirty = true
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
        if (widthPx <= 0 || heightPx <= 0) return false
        ensureViewport(widthPx, heightPx)

        if (line == null) {
            lineChanged(null)
            builtFor = null
            words = emptyList()
            wordCount = 0
            return false
        }
        if (positionMs < line.startMs) return false

        val changed = lineChanged(line)
        if (changed || builtFor !== line) {
            rebuildLine(line)
            builtFor = line
        }
        if (layoutDirty) {
            rebuildLayout()
            layoutDirty = false
        }
        if (wordCount == 0 || fSize <= 0f) return false

        val spd = SyncMath.speed(playbackSpeed)
        val fade = SyncMath.clamp01(SyncMath.exitFade(positionMs, line, pacingMode, spd))
        if (fade <= 0.001f) return false

        val beat = SyncMath.clamp01(beatGlow)

        // 1. Soft full-width optical backing scrim so tungsten serif reads cleanly over bright footage.
        scrimPaint.alpha = (fade * 255f).toInt()
        canvas.save()
        canvas.translate(0f, scrimTop)
        canvas.scale(vw.toFloat(), scrimH)
        canvas.drawRect(0f, 0f, 1f, 1f, scrimPaint)
        canvas.restore()

        // 2. Quiet monospace camera exposure readout above the lyric block.
        stampPaint.color = alphaOf(COL_SLATE, (0.26f + 0.12f * beat) * fade)
        canvas.drawText(CAMERA_STAMP, stampX, stampY, stampPaint)

        // 3. Camera-pan exit blur: smooth leftward pan with stepped amber -> crimson echoes.
        val pe = 1f - fade
        val pan = SyncMath.easeInOutCubic(pe)
        val shift = -pan * vw * 0.22f
        val echoStep = pan * vw * 0.048f
        val echoGate = SyncMath.clamp01(pe * 6f)
        if (echoGate > 0.01f) {
            var k = EXIT_ECHOES
            while (k >= 1) {
                val kf = k / EXIT_ECHOES.toFloat()
                val echoAlpha = fade * 0.30f * (1f - 0.62f * kf) * echoGate
                drawExitEcho(
                    canvas = canvas,
                    pos = positionMs,
                    dx = shift + k * echoStep,
                    color = lerpColor(COL_AMBER, COL_CRIMSON, kf),
                    alpha = echoAlpha,
                )
                k--
            }
        }

        // 4. Main word pass: upcoming slate -> shutter-drag ghosts -> rear-curtain flash snap.
        drawWords(canvas, positionMs, shift, fade, beat, pacingMode, spd)
        return true
    }

    override fun release() {
        words = emptyList()
        wordCount = 0
        builtFor = null
        layoutDirty = true
        fSize = 0f
        resetBaseState()
    }

    // =========================================================================
    // Drawing Passes (zero allocations)
    // =========================================================================

    private fun drawWords(
        canvas: Canvas,
        pos: Long,
        shift: Float,
        fade: Float,
        beat: Float,
        mode: LyricsPacingMode,
        spd: Float,
    ) {
        val bloomMul = mode.bloomMul
        for (i in 0 until wordCount) {
            val w = words[i]
            val bx = wx[i] + shift
            val y = wy[i]

            // Upcoming word: cool twilight slate-silver, regular weight, centered in bold advance.
            if (pos < w.startMs) {
                regPaint.color = alphaOf(COL_SLATE, UPCOMING_ALPHA * fade)
                canvas.drawText(w.text, bx + (boldW[i] - regW[i]) * 0.5f, y, regPaint)
                continue
            }

            val wp = SyncMath.wordProgress(pos, w)
            val active = wp < 1f
            val entry = max(60f, SyncMath.entryMs(SyncMath.wordDur(w), mode, spd))
            val ep = SyncMath.clamp01((pos - w.startMs).toFloat() / entry)
            val snap = SyncMath.smoothstep(SyncMath.clamp01((ep - FLASH_START) / (FLASH_END - FLASH_START)))
            val flashPeak = SyncMath.clamp01(1f - abs(ep - 0.23f) / 0.09f)

            // Vertical anamorphic sensor bloom (radial halo + crisp vertical flare core) behind active word.
            if (active) {
                val bloomA = min(1f, max(beat * 0.46f * bloomMul, flashPeak * 0.52f)) * fade
                if (bloomA > 0.01f) {
                    val cx = bx + boldW[i] * 0.5f
                    val cy = y - fSize * 0.32f

                    bloomRadialPaint.alpha = (bloomA * 255f).toInt()
                    canvas.save()
                    canvas.translate(cx, cy)
                    canvas.scale(fSize * 0.14f + boldW[i] * 0.12f, fSize * 1.18f)
                    canvas.drawCircle(0f, 0f, 1f, bloomRadialPaint)
                    canvas.restore()

                    val coreA = min(0.55f, bloomA * 0.62f)
                    flareStreakPaint.alpha = (coreA * 255f).toInt()
                    canvas.save()
                    canvas.translate(cx, cy)
                    canvas.scale(max(1.2f, u * (1.2f + beat * 1.6f)), fSize * 1.35f)
                    canvas.drawRect(-1f, -1f, 1f, 1f, flareStreakPaint)
                    canvas.restore()
                }
            }

            // 7 stepped shutter-drag exposure ghosts smeared horizontally from the right.
            if (ep < 1f) {
                drawEntryGhosts(canvas, w.text, bx, y, boldW[i], ep, wSmear[i], wSeed[i], beat, fade)
            }

            // Latent upcoming placeholder fades smoothly out as the rear-curtain flash fires.
            if (snap < 1f) {
                regPaint.color = alphaOf(COL_SLATE, UPCOMING_ALPHA * (1f - snap) * fade)
                canvas.drawText(w.text, bx + (boldW[i] - regW[i]) * 0.5f, y, regPaint)
            }

            // Frozen tungsten-ivory front serif word with two-pass optical shadow & subtle flash pop.
            if (snap > 0f) {
                val wordAlpha = fade * snap
                val lift = SyncMath.clamp01(
                    (if (active) beat * 0.28f * bloomMul else 0f) + flashPeak * 0.25f
                )
                val frontColor = lerpColor(COL_IVORY, COL_WHITE, lift)
                val popScale = 1f + (if (ep < 1f) 0.042f * flashPeak else 0f) +
                    (if (active) 0.010f * beat else 0f)
                val drawAlpha = wordAlpha * (if (active) 1f else 0.94f)

                if (popScale > 1.003f) {
                    val pivotX = bx + boldW[i] * 0.5f
                    val halfW = boldW[i] * 0.5f
                    canvas.save()
                    canvas.translate(pivotX, y)
                    canvas.scale(popScale, popScale)
                    boldPaint.color = alphaOf(COL_INK, 0.30f * wordAlpha)
                    canvas.drawText(w.text, -halfW + 1.7f * u, 2.2f * u, boldPaint)
                    boldPaint.color = alphaOf(COL_INK, 0.55f * wordAlpha)
                    canvas.drawText(w.text, -halfW + 0.7f * u, 1.0f * u, boldPaint)
                    boldPaint.color = alphaOf(frontColor, drawAlpha)
                    canvas.drawText(w.text, -halfW, 0f, boldPaint)
                    canvas.restore()
                } else {
                    boldPaint.color = alphaOf(COL_INK, 0.30f * wordAlpha)
                    canvas.drawText(w.text, bx + 1.7f * u, y + 2.2f * u, boldPaint)
                    boldPaint.color = alphaOf(COL_INK, 0.55f * wordAlpha)
                    canvas.drawText(w.text, bx + 0.7f * u, y + 1.0f * u, boldPaint)
                    boldPaint.color = alphaOf(frontColor, drawAlpha)
                    canvas.drawText(w.text, bx, y, boldPaint)
                }
            }
        }
    }

    private fun drawEntryGhosts(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        wordWidth: Float,
        ep: Float,
        smear: Float,
        seed: Long,
        beat: Float,
        fade: Float,
    ) {
        val headT = SyncMath.clamp01(ep / 0.24f)
        val head = fSize * HEAD_TRAVEL * smear * (1f - SyncMath.easeOutCubic(headT))
        val inA = SyncMath.smoothstep(SyncMath.clamp01(ep / 0.08f))
        val outA = 1f - SyncMath.smoothstep(SyncMath.clamp01((ep - 0.24f) / 0.72f))
        val life = inA * outA * fade * (0.46f + 0.20f * beat)
        if (life <= 0.004f) return

        val decay = SyncMath.smoothstep(SyncMath.clamp01((ep - 0.20f) / 0.80f))
        val streak = fSize * STREAK_SPREAD * smear * (1f - 0.65f * decay)
        val jitterAmp = (1f - headT) * 1.4f * u
        val halfW = wordWidth * 0.5f

        var k = GHOSTS - 1
        while (k >= 0) {
            val kf = k / (GHOSTS - 1).toFloat()
            val sd = seed + k.toLong() * 1013L + 17L
            val flicker = 0.84f + 0.32f * HashRand.f01(sd)
            val ga = life * (1f - 0.70f * kf) * flicker
            if (ga > 0.004f) {
                val jx = (HashRand.f01(sd + 5L) - 0.5f) * jitterAmp
                val jy = (HashRand.f01(sd + 11L) - 0.5f) * 1.6f * u
                val gx = x + head + kf * streak + jx
                val sx = 1f - 0.08f * kf
                ghostPaint.color = alphaOf(GHOST_COLORS[k], ga)
                canvas.save()
                canvas.translate(gx + halfW, y + jy)
                canvas.scale(sx, 1f)
                canvas.drawText(text, -halfW, 0f, ghostPaint)
                canvas.restore()
            }
            k--
        }
    }

    private fun drawExitEcho(canvas: Canvas, pos: Long, dx: Float, color: Int, alpha: Float) {
        if (alpha <= 0.004f) return
        for (i in 0 until wordCount) {
            val w = words[i]
            if (pos >= w.startMs) {
                boldPaint.color = alphaOf(color, alpha)
                canvas.drawText(w.text, wx[i] + dx, wy[i], boldPaint)
            } else {
                regPaint.color = alphaOf(color, alpha * 0.55f)
                canvas.drawText(w.text, wx[i] + dx + (boldW[i] - regW[i]) * 0.5f, wy[i], regPaint)
            }
        }
    }

    // =========================================================================
    // Line Build & Balanced Layout (runs only on line or viewport change)
    // =========================================================================

    private fun rebuildLine(line: CaptionLine) {
        var list: List<CaptionWord> = emptyList()
        val src = line.words
        if (src.isNotEmpty()) {
            val tmp = ArrayList<CaptionWord>(src.size)
            for (i in src.indices) {
                val w = src[i]
                val t = w.text.trim()
                if (t.isEmpty()) continue
                tmp.add(if (t == w.text) w else w.copy(text = t))
            }
            list = tmp
        }
        if (list.isEmpty()) {
            list = synthesizeWords(line)
        }
        words = list
        wordCount = list.size
        ensureCapacity(wordCount)
        for (i in 0 until wordCount) {
            val w = list[i]
            wSeed[i] = w.id.hashCode().toLong() * 31L + w.text.hashCode().toLong() + i.toLong() * 131L
        }
        layoutDirty = true
    }

    private fun synthesizeWords(line: CaptionLine): List<CaptionWord> {
        val trimmed = line.text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parts = trimmed.split(WHITESPACE)
        val count = parts.size
        if (count == 0) return emptyList()
        val rawDurUs = max(0L, line.endTimeUs - line.startTimeUs)
        val totalUs = max(rawDurUs, count.toLong())
        val out = ArrayList<CaptionWord>(count)
        for (i in 0 until count) {
            val s = line.startTimeUs + (totalUs * i.toLong()) / count.toLong()
            val e = line.startTimeUs + (totalUs * (i + 1L)) / count.toLong()
            out.add(CaptionWord("shutter_syn_$i", parts[i], s, max(s + 1L, e)))
        }
        return out
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= cap) return
        val newCap = max(needed, 16)
        cap = newCap
        boldW = FloatArray(newCap)
        regW = FloatArray(newCap)
        wx = FloatArray(newCap)
        wy = FloatArray(newCap)
        wSmear = FloatArray(newCap)
        wSeed = LongArray(newCap)
        xRel = FloatArray(newCap)
        lineW = FloatArray(newCap)
        lineOf = IntArray(newCap)
    }

    private fun measureAt(size: Float): Float {
        regPaint.textSize = size
        boldPaint.textSize = size
        ghostPaint.textSize = size
        var widest = 0f
        for (i in 0 until wordCount) {
            val t = words[i].text
            val bw = boldPaint.measureText(t)
            boldW[i] = bw
            regW[i] = regPaint.measureText(t)
            if (bw > widest) widest = bw
        }
        spaceW = max(boldPaint.measureText(" "), size * 0.22f)
        return widest
    }

    private fun wrapGreedy(limit: Float): Int {
        var row = 0
        var x = 0f
        for (i in 0 until wordCount) {
            val bw = boldW[i]
            if (x > 0f && x + spaceW + bw > limit) {
                row++
                x = 0f
            }
            if (x > 0f) x += spaceW
            lineOf[i] = row
            xRel[i] = x
            x += bw
            if (row < lineW.size) lineW[row] = x
        }
        return row + 1
    }

    private fun rebuildLayout() {
        if (wordCount == 0 || vw <= 0 || vh <= 0) {
            fSize = 0f
            return
        }
        val x0 = vw * LEFT_MARGIN
        val maxW = max(1f, vw * (1f - LEFT_MARGIN - RIGHT_MARGIN))
        val maxBlockH = vh * MAX_BLOCK_H

        var size = u * when {
            wordCount <= 3 -> 40f
            wordCount <= 6 -> 34f
            wordCount <= 10 -> 29f
            else -> 25f
        }

        var tries = 0
        var lines: Int
        var widest: Float
        while (true) {
            widest = measureAt(size)
            lines = if (widest <= maxW) wrapGreedy(maxW) else MAX_LINES + 1
            var fits = lines <= MAX_LINES
            if (fits) {
                boldPaint.getFontMetrics(fm)
                val blockH = (lines - 1) * size * LINE_H + (fm.descent - fm.ascent)
                fits = blockH <= maxBlockH
            }
            if (fits || tries >= 48) break
            size *= if (widest > maxW) min(0.94f, (maxW / widest) * 0.985f) else 0.93f
            tries++
        }
        if (lines > MAX_LINES) lines = wrapGreedy(maxW)

        // Binary-search ragged-edge balancer: tightest width keeping the same line count.
        if (lines > 1) {
            var lo = widest
            var hi = maxW
            for (step in 0 until 8) {
                val mid = (lo + hi) * 0.5f
                if (wrapGreedy(mid) <= lines) hi = mid else lo = mid
            }
            lines = wrapGreedy(hi)
        }

        fSize = size
        boldPaint.getFontMetrics(fm)
        val lineH = size * LINE_H
        val lastBase = vh * BLOCK_BOTTOM - fm.descent
        val firstBase = lastBase - (lines - 1) * lineH
        val roomDiv = max(1f, size * (HEAD_TRAVEL + STREAK_SPREAD))
        for (i in 0 until wordCount) {
            wx[i] = x0 + xRel[i]
            wy[i] = firstBase + lineOf[i] * lineH
            wSmear[i] = SyncMath.clamp01((vw - (wx[i] + boldW[i])) / roomDiv)
        }

        // Camera stamp sits quietly above the top line's ascent.
        val stampSize = 7.5f * u
        stampPaint.textSize = stampSize
        val blockTop = firstBase + fm.ascent
        stampX = x0
        stampY = max(stampSize + 2f * u, blockTop - 5f * u)

        scrimTop = max(0f, stampY - stampSize - 10f * u)
        val scrimBottom = min(vh.toFloat(), vh * BLOCK_BOTTOM + 16f * u)
        scrimH = max(1f, scrimBottom - scrimTop)
    }
}
