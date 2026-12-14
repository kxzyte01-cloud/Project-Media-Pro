package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Shader
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Six original, anti-algorithm kinetic lyric templates grounded in distinct physical
 * typography and mechanical display artifacts:
 * 1. [ThermalReceiptTemplate]    - POS thermal paper slip feeding up with vermilion ink stamp.
 * 2. [SplitFlapBoardTemplate]    - Mechanical Solari departure board with midline hinge flip.
 * 3. [RisographOverprintTemplate] - Two-drum indie risograph print with misregistered ink plates.
 * 4. [DraftingBlueprintTemplate] - Cyanotype architectural drafting plate with live dimension callouts.
 * 5. [CassetteJCardTemplate]     - Archival hi-fi cassette J-card liner notes with spinning tape reels.
 * 6. [TransitLedStripTemplate]   - Subway platform wayfinding rail where every word is a station stop.
 *
 * All six templates are zero-allocation on steady-state frames, resolution-independent via
 * [BaseLyricTemplate.u], guarded against degenerate viewport sizes, and 100% deterministic from
 * media time so paused preview and Media3 export frames match identically.
 */

// =================================================================================================
// 1. THERMAL RECEIPT — POS thermal paper feed with serrated tear edge & vermilion rubber stamp
// =================================================================================================
class ThermalReceiptTemplate : BaseLyricTemplate() {

    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val monoNorm = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        letterSpacing = 0.04f
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoNorm
        letterSpacing = 0.06f
    }
    private val stampBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.MITER
    }
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    override fun onSize(w: Int, h: Int) {
        rulePaint.pathEffect = DashPathEffect(floatArrayOf(max(1f, 6f * u), max(1f, 5f * u)), 0f)
    }
    private val tearPath = Path()
    private val rect = RectF()
    private val stampRect = RectF()

    private val upperWords = Array(24) { "" }
    private val wordStamps = Array(24) { "" }
    private var slipHeaderText = "LYRIC SLIP // #100"
    private var shortSlipHeaderText = "SLIP #100"
    private var lastCachedSpeed = -1f
    private var syncHeaderText = "SYNC 1.0X"
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        val slipNo = (abs(line.startMs / 100L) % 900L) + 100L
        slipHeaderText = "LYRIC SLIP // #$slipNo"
        shortSlipHeaderText = "SLIP #$slipNo"
        for (i in 0 until nWords) {
            val w = line.words[i]
            upperWords[i] = w.text.uppercase(Locale.ROOT)
            val totalCs = (max(0L, w.startMs) / 10L) % 10_000L
            wordStamps[i] = String.format(Locale.US, "%02d.%02d", totalCs / 100L, totalCs % 100L)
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
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false
        if (sp != lastCachedSpeed) {
            lastCachedSpeed = sp
            syncHeaderText = String.format(Locale.US, "SYNC %.1fX", sp)
        }

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val feedT = SyncMath.easeOutQuart(rawT)
        val stampSpring = SyncMath.damped(rawT, pacingMode.overshoot + 0.04f)

        val slipW = min(vw * 0.78f, 290f * u)
        val rowH = 34f * u
        val visibleRows = min(nWords, 5)
        val headerH = 26f * u
        val footerH = 20f * u
        val slipH = headerH + visibleRows * rowH + footerH
        val slipLeft = (vw - slipW) * 0.5f
        val slipTop = (vh * 0.50f - slipH * 0.5f + (1f - feedT) * 10f * u)
            .coerceIn(8f * u, max(8f * u, vh - slipH - 8f * u))

        // Subtle drop shadow under paper slip
        shadowPaint.color = alphaOf(0xFF000000.toInt(), 0.34f * fade)
        canvas.drawRect(
            slipLeft + 4f * u,
            slipTop + 5f * u,
            slipLeft + slipW + 4f * u,
            slipTop + slipH + 5f * u,
            shadowPaint,
        )

        // Thermal paper body with serrated zigzag bottom edge
        tearPath.reset()
        tearPath.moveTo(slipLeft, slipTop)
        tearPath.lineTo(slipLeft + slipW, slipTop)
        tearPath.lineTo(slipLeft + slipW, slipTop + slipH - 6f * u)
        val teeth = 22
        val toothW = slipW / teeth
        for (t in teeth downTo 1) {
            val xMid = slipLeft + (t - 0.5f) * toothW
            val xNext = slipLeft + (t - 1) * toothW
            tearPath.lineTo(xMid, slipTop + slipH)
            tearPath.lineTo(xNext, slipTop + slipH - 6f * u)
        }
        tearPath.close()

        paperPaint.color = alphaOf(0xFFF4EFE6.toInt(), 0.96f * fade)
        canvas.drawPath(tearPath, paperPaint)

        // Header line + dashed thermal divider
        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFF52525B.toInt(), 0.85f * fade)
        metaPaint.textAlign = Paint.Align.LEFT
        val headerLabel = if (slipW < 210f * u) shortSlipHeaderText else slipHeaderText
        canvas.drawText(headerLabel, slipLeft + 14f * u, slipTop + 16f * u, metaPaint)
        metaPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(syncHeaderText, slipLeft + slipW - 14f * u, slipTop + 16f * u, metaPaint)

        rulePaint.strokeWidth = 1f * u
        rulePaint.color = alphaOf(0xFF71717A.toInt(), 0.55f * fade)
        canvas.drawLine(slipLeft + 12f * u, slipTop + headerH - 3f * u, slipLeft + slipW - 12f * u, slipTop + headerH - 3f * u, rulePaint)

        // Sliding window of up to 5 words so active word sits prominently
        val windowStart = max(0, min(activeIdx - 2, nWords - visibleRows))
        val maxWordW = max(28f * u, slipW - 92f * u)

        for (slot in 0 until visibleRows) {
            val idx = windowStart + slot
            val wordText = upperWords[idx]
            val rowCenterY = slipTop + headerH + (slot + 0.5f) * rowH
            val isActive = idx == activeIdx
            val isPast = idx < activeIdx

            // Right-aligned thermal timestamp
            metaPaint.textAlign = Paint.Align.RIGHT
            metaPaint.textSize = 9.5f * u
            metaPaint.color = alphaOf(
                if (isActive) 0xFFD92D20.toInt() else 0xFF71717A.toInt(),
                (if (isActive) 0.95f else if (isPast) 0.72f else 0.35f) * fade,
            )
            canvas.drawText(wordStamps[idx], slipLeft + slipW - 14f * u, rowCenterY + 3.5f * u, metaPaint)

            // Word ink
            inkPaint.textAlign = Paint.Align.LEFT
            val targetSize = if (isActive) 18.5f * u else 15.5f * u
            val fitLimitW = if (isActive) max(24f * u, (maxWordW - 14f * u) / 1.18f) else maxWordW
            val fittedSize = TextFit.fit(inkPaint, wordText, fitLimitW, targetSize)
            val wordW = inkPaint.measureText(wordText)
            val textX = slipLeft + 16f * u
            val textBaseline = rowCenterY + fittedSize * 0.34f

            if (isActive) {
                canvas.save()
                val stampCx = textX + wordW * 0.5f
                val stampCy = rowCenterY
                val tilt = (HashRand.f01(line.startMs + idx * 31L) - 0.5f) * 3.4f
                val slamScale = SyncMath.lerp(1.14f, 1.0f + beat * 0.03f, stampSpring)
                canvas.translate(stampCx, stampCy)
                canvas.rotate(tilt)
                canvas.scale(slamScale, slamScale)

                // Vermilion rubber-stamp frame + ink fill
                val padX = 6f * u
                val padY = 2.5f * u
                stampRect.set(
                    -wordW * 0.5f - padX,
                    -fittedSize * 0.52f - padY,
                    wordW * 0.5f + padX,
                    fittedSize * 0.46f + padY,
                )
                paperPaint.color = alphaOf(0xFFD92D20.toInt(), 0.11f * fade)
                canvas.drawRect(stampRect, paperPaint)

                stampBorderPaint.strokeWidth = 1.8f * u
                stampBorderPaint.color = alphaOf(0xFFD92D20.toInt(), 0.92f * fade)
                canvas.drawRect(stampRect, stampBorderPaint)

                inkPaint.color = alphaOf(0xFFD92D20.toInt(), 0.98f * fade)
                canvas.drawText(wordText, -wordW * 0.5f, fittedSize * 0.34f, inkPaint)
                canvas.restore()
            } else {
                val alpha = (if (isPast) 0.86f else 0.28f) * fade
                inkPaint.color = alphaOf(0xFF18181B.toInt(), alpha)
                canvas.drawText(wordText, textX, textBaseline, inkPaint)
            }
        }

        // Bottom receipt barcode-style ticks (bounded step prevents spin on tiny surfaces)
        val barTop = slipTop + slipH - footerH + 3f * u
        val barBottom = slipTop + slipH - 9f * u
        paperPaint.color = alphaOf(0xFF18181B.toInt(), 0.55f * fade)
        var bx = slipLeft + 16f * u
        val bxEnd = slipLeft + slipW - 16f * u
        var barSeed = line.startMs + activeIdx * 17L
        var barGuard = 0
        while (bx < bxEnd && barGuard++ < 256) {
            val bw = max(1f, (1.1f + HashRand.f01(barSeed) * 2.2f) * u)
            if (bx + bw <= bxEnd) {
                rect.set(bx, barTop, bx + bw, barBottom)
                canvas.drawRect(rect, paperPaint)
            }
            bx += bw + max(1.5f, (1.8f + HashRand.f01(barSeed + 5L) * 2.4f) * u)
            barSeed += 13L
        }

        return true
    }

    override fun release() {
        lastCachedSpeed = -1f
        resetBaseState()
    }
}

// =================================================================================================
// 2. SPLIT-FLAP BOARD — Mechanical Solari departure board with per-tile midline hinge flip
// =================================================================================================
class SplitFlapBoardTemplate : BaseLyricTemplate() {

    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val slitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedBold
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        letterSpacing = 0.08f
    }

    private val meshRenderer = ScultaMesh3DRenderer()
    private val chassisMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF232934.toInt(),
        accentArgb = 0xFFF59E0B.toInt(),
        metallic = 0.62f,
        roughness = 0.28f,
        edgeAlpha = 0.24f,
    )
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val housingRect = RectF()
    private val tileRect = RectF()
    private var upperWords = Array(24) { "" }
    private var wordCodePoints = Array<List<String>>(24) { emptyList() }
    private var prevHeaders = Array(24) { "" }
    private var nextHeaders = Array(24) { "" }
    private var gateLabels = Array(24) { "" }
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > upperWords.size) {
            upperWords = Array(count) { "" }
            wordCodePoints = Array(count) { emptyList() }
            prevHeaders = Array(count) { "" }
            nextHeaders = Array(count) { "" }
            gateLabels = Array(count) { "" }
        }
        nWords = count
        for (i in 0 until nWords) {
            val upper = line.words[i].text.uppercase(Locale.ROOT)
            upperWords[i] = upper
            wordCodePoints[i] = codePointStrings(upper)
        }
        for (i in 0 until nWords) {
            prevHeaders[i] = if (i > 0) "PREV ${upperWords[i - 1]}" else "DEPARTURES"
            nextHeaders[i] = if (i + 1 < nWords) "NEXT ${upperWords[i + 1]}" else ""
            gateLabels[i] = String.format(Locale.US, "GATE %02d / %02d", i + 1, nWords)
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
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]

        val flipDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp) * 1.15f
        val baseFlipT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, flipDur))

        val activeCodePoints = wordCodePoints[activeIdx]
        val charCount = max(3, min(16, activeCodePoints.size))
        val boardMaxW = vw * 0.90f
        val padX = 12f * u
        val gap = min(4.5f * u, max(1.5f * u, (boardMaxW * 0.015f)))
        val rawTileW = (boardMaxW - padX * 2f - gap * (charCount - 1)) / charCount
        val tileW = min(rawTileW, 38f * u).coerceAtLeast(8f * u)
        val tileH = tileW * 1.44f
        val totalTilesW = tileW * charCount + gap * (charCount - 1)
        val boardW = min(boardMaxW, totalTilesW + padX * 2f)
        val boardH = tileH + 46f * u
        val sec = SyncMath.effSec(positionMs, sp)
        // Unique mechanical Solari drum recoil + pitch snap coupled to each word flip
        val recoil = sin(baseFlipT * PI.toFloat()) * (1f - baseFlipT * 0.45f)
        val kickY = recoil * 3.5f * u

        val boardLeft = (vw - boardW) * 0.5f
        val boardTop = (vh * 0.56f - boardH * 0.5f + kickY)
            .coerceIn(12f * u, max(12f * u, vh - boardH - 8f * u))

        // Sculta 3D mechanical Solari drum chassis above the departure board
        val rawModuleScale = min(vw * 0.22f, vh * 0.14f) * (1f + beat * 0.03f)
        val maxModuleScale = ((boardTop - 6f * u) / 1.18f).coerceAtLeast(1f)
        val moduleScale = min(rawModuleScale, maxModuleScale)
        val moduleCx = vw * 0.5f
        val moduleCy = (boardTop - moduleScale * 0.68f).coerceAtLeast(moduleScale * 0.50f)
        shadowPaint.color = alphaOf(0xFF09090B.toInt(), 0.28f * fade)
        canvas.drawOval(
            moduleCx - moduleScale * 0.92f,
            moduleCy + moduleScale * 0.22f,
            moduleCx + moduleScale * 0.92f,
            moduleCy + moduleScale * 0.48f,
            shadowPaint,
        )
        chassisMaterial.rimIntensity = 0.42f + beat * 0.24f + recoil * 0.18f
        chassisMaterial.overallAlpha = 0.95f * fade
        chassisMaterial.lightYawRad = 0.35f + sin(sec * 0.8f) * 0.30f
        chassisMaterial.lightPitchRad = 0.72f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.splitFlapModule,
            cx = moduleCx,
            cy = moduleCy,
            scalePx = moduleScale,
            yawRad = sin(sec * 0.85f) * 0.32f,
            pitchRad = -0.34f + recoil * 0.52f + beat * 0.04f,
            rollRad = sin(sec * 0.55f) * 0.04f,
            material = chassisMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.85f * u,
        )

        // Matte aluminum departure housing
        housingRect.set(boardLeft, boardTop, boardLeft + boardW, boardTop + boardH)
        housingPaint.color = alphaOf(0xFF101216.toInt(), 0.94f * fade)
        canvas.drawRoundRect(housingRect, 8f * u, 8f * u, housingPaint)

        borderPaint.strokeWidth = 1.4f * u
        borderPaint.color = alphaOf(0xFF333A45.toInt(), 0.9f * fade)
        canvas.drawRoundRect(housingRect, 8f * u, 8f * u, borderPaint)

        // Header bar inside housing: status LED + context words
        val ledCx = boardLeft + 15f * u
        val ledCy = boardTop + 14f * u
        tilePaint.color = alphaOf(0xFFF59E0B.toInt(), (0.65f + 0.35f * beat) * fade)
        canvas.drawCircle(ledCx, ledCy, 3.2f * u, tilePaint)

        val availHeaderW = (boardW - 36f * u).coerceAtLeast(24f)
        val prevHdr = prevHeaders[activeIdx]
        val nextHdr = nextHeaders[activeIdx]
        labelPaint.textSize = 9f * u
        val rawPrevW = labelPaint.measureText(prevHdr)
        val nextW = if (nextHdr.isNotEmpty()) labelPaint.measureText(nextHdr) else 0f
        val prevW = if (rawPrevW > availHeaderW * 0.55f) {
            TextFit.fit(labelPaint, prevHdr, availHeaderW * 0.55f, 9f * u)
            labelPaint.measureText(prevHdr)
        } else {
            rawPrevW
        }
        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.color = alphaOf(0xFF94A3B8.toInt(), 0.85f * fade)
        canvas.drawText(prevHdr, ledCx + 8f * u, ledCy + 3.2f * u, labelPaint)

        if (nextHdr.isNotEmpty() && prevW + nextW + 16f * u <= availHeaderW) {
            labelPaint.textSize = 9f * u
            labelPaint.textAlign = Paint.Align.RIGHT
            labelPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.72f * fade)
            canvas.drawText(nextHdr, boardLeft + boardW - 14f * u, ledCy + 3.2f * u, labelPaint)
        }

        // Individual split-flap character tiles (Unicode code-point safe)
        val prevCodePoints = if (activeIdx > 0) wordCodePoints[activeIdx - 1] else emptyList()
        val tilesStartX = boardLeft + (boardW - totalTilesW) * 0.5f
        val tilesTop = boardTop + 26f * u
        val midY = tilesTop + tileH * 0.5f
        glyphPaint.textSize = tileH * 0.72f
        val glyphBaselineOffset = glyphPaint.textSize * 0.35f

        for (i in 0 until charCount) {
            val ch = when {
                i == 15 && activeCodePoints.size > 16 -> "…"
                i < activeCodePoints.size -> activeCodePoints[i]
                else -> " "
            }
            val prevCh = if (i < prevCodePoints.size) prevCodePoints[i] else " "
            val tx = tilesStartX + i * (tileW + gap)

            // Stagger each flap slightly from left to right
            val stagger = if (charCount > 1) (i.toFloat() / (charCount - 1)) * 0.32f else 0f
            val localT = SyncMath.clamp01((baseFlipT - stagger) / max(0.25f, 1f - stagger))
            val eased = SyncMath.easeOutCubic(localT)
            val flapAngle = eased * PI.toFloat() // 0..PI
            val cosA = cos(flapAngle)

            // Back static housing for tile
            tileRect.set(tx, tilesTop, tx + tileW, tilesTop + tileH)
            tilePaint.color = alphaOf(0xFF1B1F27.toInt(), 0.98f * fade)
            canvas.drawRoundRect(tileRect, 3.5f * u, 3.5f * u, tilePaint)

            // Draw static top half = new char
            canvas.save()
            canvas.clipRect(tx, tilesTop, tx + tileW, midY)
            glyphPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.96f * fade)
            canvas.drawText(ch, tx + tileW * 0.5f, midY + glyphBaselineOffset, glyphPaint)
            canvas.restore()

            // Draw static bottom half = old char before 90 deg, new char after 90 deg
            canvas.save()
            canvas.clipRect(tx, midY, tx + tileW, tilesTop + tileH)
            val bottomChar = if (eased < 0.5f && localT > 0.001f) prevCh else ch
            tilePaint.color = alphaOf(0xFF161A21.toInt(), 0.98f * fade)
            canvas.drawRect(tx, midY, tx + tileW, tilesTop + tileH, tilePaint)
            glyphPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.92f * fade)
            canvas.drawText(bottomChar, tx + tileW * 0.5f, midY + glyphBaselineOffset, glyphPaint)
            canvas.restore()

            // Active hinged flap leaf folding down over midline
            if (localT > 0.001f && localT < 0.999f) {
                canvas.save()
                val scaleY = max(0.04f, abs(cosA))
                canvas.translate(tx + tileW * 0.5f, midY)
                canvas.scale(1f, scaleY)
                canvas.translate(-(tx + tileW * 0.5f), -midY)
                if (eased < 0.5f) {
                    canvas.clipRect(tx, tilesTop, tx + tileW, midY)
                    tilePaint.color = alphaOf(0xFF232833.toInt(), 0.98f * fade)
                    canvas.drawRect(tx, tilesTop, tx + tileW, midY, tilePaint)
                    glyphPaint.color = alphaOf(0xFFF8FAFC.toInt(), 0.90f * fade)
                    canvas.drawText(prevCh, tx + tileW * 0.5f, midY + glyphBaselineOffset, glyphPaint)
                } else {
                    canvas.clipRect(tx, midY, tx + tileW, tilesTop + tileH)
                    tilePaint.color = alphaOf(0xFF232833.toInt(), 0.98f * fade)
                    canvas.drawRect(tx, midY, tx + tileW, tilesTop + tileH, tilePaint)
                    glyphPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.98f * fade)
                    canvas.drawText(ch, tx + tileW * 0.5f, midY + glyphBaselineOffset, glyphPaint)
                }
                canvas.restore()
            }

            // Center mechanical hinge slit + micro rivets
            slitPaint.color = alphaOf(0xFF07080A.toInt(), 0.95f * fade)
            canvas.drawRect(tx, midY - 1.1f * u, tx + tileW, midY + 1.1f * u, slitPaint)
            slitPaint.color = alphaOf(0xFF64748B.toInt(), 0.7f * fade)
            canvas.drawRect(tx + 1.5f * u, midY - 2.2f * u, tx + 3.2f * u, midY + 2.2f * u, slitPaint)
            canvas.drawRect(tx + tileW - 3.2f * u, midY - 2.2f * u, tx + tileW - 1.5f * u, midY + 2.2f * u, slitPaint)
        }

        // Bottom counter bar
        labelPaint.textSize = 8.5f * u
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.color = alphaOf(0xFF64748B.toInt(), 0.8f * fade)
        canvas.drawText(
            gateLabels[activeIdx],
            boardLeft + boardW * 0.5f,
            boardTop + boardH - 7f * u,
            labelPaint,
        )

        return true
    }

    override fun release() {
        nWords = 0
        if (upperWords.size > 24) {
            upperWords = Array(24) { "" }
            wordCodePoints = Array(24) { emptyList() }
            prevHeaders = Array(24) { "" }
            nextHeaders = Array(24) { "" }
            gateLabels = Array(24) { "" }
        } else {
            upperWords.fill("")
            wordCodePoints.fill(emptyList())
            prevHeaders.fill("")
            nextHeaders.fill("")
            gateLabels.fill("")
        }
        resetBaseState()
    }
}

// =================================================================================================
// 3. RISOGRAPH OVERPRINT — Two-drum indie risograph print with misregistered ink plates & crosshairs
// =================================================================================================
class RisographOverprintTemplate : BaseLyricTemplate() {

    private val heavySans = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val serifNorm = Typeface.create("serif", Typeface.ITALIC)
    private val monoNorm = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val plateAPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = heavySans
        textAlign = Paint.Align.CENTER
        letterSpacing = -0.02f
    }
    private val plateBPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = heavySans
        textAlign = Paint.Align.CENTER
        letterSpacing = -0.02f
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = heavySans
        textAlign = Paint.Align.CENTER
        letterSpacing = -0.02f
    }
    private val contextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = serifNorm
        textAlign = Paint.Align.CENTER
    }
    private val regPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val halftonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoNorm
        letterSpacing = 0.08f
    }
    private var halftoneBitmap: Bitmap? = null

    override fun onSize(w: Int, h: Int) {
        rebuildHalftoneTile()
    }

    private fun rebuildHalftoneTile() {
        halftonePaint.shader = null
        halftoneBitmap?.let { if (!it.isRecycled) it.recycle() }
        halftoneBitmap = null
        val stepPx = max(6, (8.5f * u).toInt())
        val tileSize = stepPx * 2
        val bmp = Bitmap.createBitmap(tileSize, tileSize, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFFF59E0B.toInt()
        }
        val r = max(1.2f, 1.8f * u)
        c.drawCircle(stepPx * 0.5f, stepPx * 0.5f, r, p)
        c.drawCircle(stepPx * 1.5f, stepPx * 0.5f, r, p)
        c.drawCircle(stepPx * 1.0f, stepPx * 1.5f, r, p)
        c.drawCircle(0f, stepPx * 1.5f, r, p)
        c.drawCircle(tileSize.toFloat(), stepPx * 1.5f, r, p)
        halftoneBitmap = bmp
        halftonePaint.shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    private val upperWords = Array(24) { "" }
    private val contextLines = Array(24) { "" }
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        for (i in 0 until nWords) {
            upperWords[i] = line.words[i].text.uppercase(Locale.ROOT)
        }
        for (i in 0 until nWords) {
            val prev = if (i > 0) line.words[i - 1].text else ""
            val next = if (i + 1 < nWords) line.words[i + 1].text else ""
            contextLines[i] = when {
                prev.isNotEmpty() && next.isNotEmpty() -> "$prev  /  $next"
                prev.isNotEmpty() -> prev
                else -> next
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
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val wordText = upperWords[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val snap = SyncMath.damped(rawT, pacingMode.overshoot)
        val wp = SyncMath.wordProgress(positionMs, activeWord)

        val cx = vw * 0.5f
        val cy = vh * 0.52f
        val maxW = vw * 0.78f
        val baseSize = if (vw >= vh) vh * 0.19f else vh * 0.115f
        val textSize = TextFit.fit(corePaint, wordText, maxW, baseSize)
        val textW = corePaint.measureText(wordText)
        val baselineY = cy + textSize * 0.34f

        // Halftone ink band behind active word (clamped inside frame so crosshairs stay visible)
        val margin = 20f * u
        val halfBandW = max(textW * 0.56f, 44f * u)
        val bandLeft = max(margin, cx - halfBandW)
        val bandRight = min(vw - margin, cx + halfBandW)
        val bandTop = cy - textSize * 0.58f
        val bandBottom = cy + textSize * 0.52f
        if (bandRight > bandLeft) {
            halftonePaint.alpha = (SyncMath.clamp01((0.24f + 0.10f * beat) * fade) * 255f).toInt()
            canvas.drawRect(bandLeft, bandTop, bandRight, bandBottom, halftonePaint)
        }

        // Ink plate misregistration: snaps from wide offset into deliberate 3.4u print registration
        val settleMisreg = (3.4f + 2.2f * beat) * u
        val drift = SyncMath.lerp(22f * u, settleMisreg, snap)
        val dirSign = if (activeIdx % 2 == 0) 1f else -1f

        // Plate A: Fluo-Pink drum
        plateAPaint.textSize = textSize
        plateAPaint.color = alphaOf(0xFFFF3D8B.toInt(), 0.86f * fade)
        canvas.drawText(wordText, cx - drift * dirSign, baselineY - drift * 0.45f, plateAPaint)

        // Plate B: Cobalt-Blue drum
        plateBPaint.textSize = textSize
        plateBPaint.color = alphaOf(0xFF1D63FF.toInt(), 0.84f * fade)
        canvas.drawText(wordText, cx + drift * dirSign, baselineY + drift * 0.45f, plateBPaint)

        // Overprint core: Warm bone-white knockout with crisp contrast
        corePaint.textSize = textSize
        corePaint.color = alphaOf(0xFFFFFBF2.toInt(), 0.96f * fade)
        canvas.drawText(wordText, cx, baselineY, corePaint)

        // Ink-roller progress rule sweeping beneath the word
        val barY = bandBottom + 10f * u
        val barW = min(vw - margin * 2f, max(textW * 0.85f, 96f * u))
        dotPaint.color = alphaOf(0xFFFF3D8B.toInt(), 0.30f * fade)
        canvas.drawRect(cx - barW * 0.5f, barY, cx + barW * 0.5f, barY + 3f * u, dotPaint)
        dotPaint.color = alphaOf(0xFFF59E0B.toInt(), 0.94f * fade)
        canvas.drawRect(cx - barW * 0.5f, barY, cx - barW * 0.5f + barW * wp, barY + 3f * u, dotPaint)

        // Surrounding italic serif context line above
        val ctxLine = contextLines[activeIdx]
        if (ctxLine.isNotEmpty()) {
            TextFit.fit(contextPaint, ctxLine, vw * 0.88f, 14f * u)
            contextPaint.color = alphaOf(0xFFFFFBF2.toInt(), 0.76f * fade)
            canvas.drawText(ctxLine, cx, bandTop - 12f * u, contextPaint)
        }

        // Corner printmaker registration crosshairs (+)
        regPaint.strokeWidth = 1.2f * u
        regPaint.color = alphaOf(0xFFFFFBF2.toInt(), 0.72f * fade)
        val crossSize = 7f * u
        val minX = crossSize + 2f
        val maxX = max(minX, vw - crossSize - 2f)
        val crossLeft = (bandLeft - 10f * u).coerceIn(minX, maxX)
        val crossRight = (bandRight + 10f * u).coerceIn(minX, maxX)
        drawCrosshair(canvas, crossLeft, bandTop - 8f * u, crossSize)
        drawCrosshair(canvas, crossRight, bandTop - 8f * u, crossSize)
        drawCrosshair(canvas, crossLeft, barY + 8f * u, crossSize)
        drawCrosshair(canvas, crossRight, barY + 8f * u, crossSize)

        // Micro ink-drum label
        metaPaint.textSize = 8.5f * u
        metaPaint.textAlign = Paint.Align.CENTER
        metaPaint.color = alphaOf(0xFFFFFBF2.toInt(), 0.65f * fade)
        canvas.drawText("DRUM A: FLUO PINK  +  DRUM B: COBALT", cx, barY + 18f * u, metaPaint)

        return true
    }

    private fun drawCrosshair(canvas: Canvas, x: Float, y: Float, half: Float) {
        canvas.drawLine(x - half, y, x + half, y, regPaint)
        canvas.drawLine(x, y - half, x, y + half, regPaint)
        canvas.drawCircle(x, y, half * 0.45f, regPaint)
    }

    override fun release() {
        halftonePaint.shader = null
        halftoneBitmap?.let { if (!it.isRecycled) it.recycle() }
        halftoneBitmap = null
        resetBaseState()
    }
}

// =================================================================================================
// 4. DRAFTING BLUEPRINT — Cyanotype architectural plate with live animated dimension callouts
// =================================================================================================
class DraftingBlueprintTemplate : BaseLyricTemplate() {

    private val techSans = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val monoNorm = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = techSans
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.06f
    }
    private val outlineWordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = techSans
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.06f
        style = Paint.Style.STROKE
    }
    private val calloutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoNorm
        letterSpacing = 0.05f
    }

    private val plateRect = RectF()
    private val upperWords = Array(24) { "" }
    private val secLabels = Array(24) { "" }
    private val mmLabels = Array(24) { "" }
    private val wordSizes = FloatArray(24)
    private val wordWidths = FloatArray(24)
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        nWords = min(24, line.words.size)
        val plateW = min(vw * 0.88f, 340f * u)
        val plateH = min(vh * 0.28f, 152f * u)
        val maxWordW = max(32f, plateW * 0.76f)
        val baseSize = max(12f, plateH * 0.38f)
        val safeU = max(0.1f, u)
        for (i in 0 until nWords) {
            val w = line.words[i]
            val up = w.text.uppercase(Locale.ROOT)
            upperWords[i] = up
            val fitted = TextFit.fit(wordPaint, up, maxWordW, baseSize)
            val measured = wordPaint.measureText(up)
            wordSizes[i] = fitted
            wordWidths[i] = measured
            mmLabels[i] = "${(measured / safeU).toInt()}MM"
            val durSec = SyncMath.wordDur(w) / 1000f
            secLabels[i] = String.format(Locale.US, "SEC %02d/%02d  //  %.2fS", i + 1, nWords, durSec)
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
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val wordText = upperWords[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val drawT = SyncMath.easeOutCubic(SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur)))

        val plateW = min(vw * 0.88f, 340f * u)
        val plateH = min(vh * 0.28f, 152f * u)
        val plateLeft = (vw - plateW) * 0.5f
        val plateTop = vh * 0.52f - plateH * 0.5f
        val cx = plateLeft + plateW * 0.5f
        val cy = plateTop + plateH * 0.54f

        // Deep cyanotype blueprint plate
        plateRect.set(plateLeft, plateTop, plateLeft + plateW, plateTop + plateH)
        platePaint.color = alphaOf(0xFF0A244D.toInt(), 0.90f * fade)
        canvas.drawRect(plateRect, platePaint)

        // Subtle orthographic drafting grid inside plate (bounded step prevents spin)
        gridPaint.strokeWidth = 0.8f * u
        gridPaint.color = alphaOf(0xFF60A5FA.toInt(), 0.22f * fade)
        val step = max(6f, 18f * u)
        var gx = plateLeft + step
        while (gx < plateLeft + plateW) {
            canvas.drawLine(gx, plateTop, gx, plateTop + plateH, gridPaint)
            gx += step
        }
        var gy = plateTop + step
        while (gy < plateTop + plateH) {
            canvas.drawLine(plateLeft, gy, plateLeft + plateW, gy, gridPaint)
            gy += step
        }

        // Crisp double drafting border
        dimPaint.strokeWidth = 1.4f * u
        dimPaint.color = alphaOf(0xFFE0F2FE.toInt(), 0.85f * fade)
        canvas.drawRect(plateRect, dimPaint)
        dimPaint.strokeWidth = 0.8f * u
        dimPaint.color = alphaOf(0xFF93C5FD.toInt(), 0.45f * fade)
        canvas.drawRect(plateLeft + 4f * u, plateTop + 4f * u, plateLeft + plateW - 4f * u, plateTop + plateH - 4f * u, dimPaint)

        // Word measurement & drafting typography
        val textSize = wordSizes[activeIdx]
        val textW = wordWidths[activeIdx]
        val baselineY = cy + textSize * 0.34f

        // Faint drafted blueprint ghost offset + crisp chalk-white ink
        outlineWordPaint.textSize = textSize
        outlineWordPaint.strokeWidth = 1.1f * u
        outlineWordPaint.color = alphaOf(0xFF93C5FD.toInt(), 0.55f * fade)
        canvas.drawText(wordText, cx + 2.5f * u, baselineY + 2.5f * u, outlineWordPaint)

        wordPaint.textSize = textSize
        wordPaint.color = alphaOf(0xFFF0F7FF.toInt(), 0.98f * fade)
        canvas.drawText(wordText, cx, baselineY, wordPaint)

        // Live animated horizontal dimension line above word: |<--- XXXmm --->|
        val dimY = cy - textSize * 0.68f
        val halfSpan = (textW * 0.5f + 6f * u) * drawT
        dimPaint.strokeWidth = 1.2f * u
        dimPaint.color = alphaOf(0xFFFBBF24.toInt(), (0.85f + 0.15f * beat) * fade)
        canvas.drawLine(cx - halfSpan, dimY, cx + halfSpan, dimY, dimPaint)
        canvas.drawLine(cx - halfSpan, dimY - 5f * u, cx - halfSpan, dimY + 7f * u, dimPaint)
        canvas.drawLine(cx + halfSpan, dimY - 5f * u, cx + halfSpan, dimY + 7f * u, dimPaint)

        // Dimension measurement label
        calloutPaint.textSize = 9f * u
        calloutPaint.textAlign = Paint.Align.CENTER
        calloutPaint.color = alphaOf(0xFFFBBF24.toInt(), 0.95f * fade)
        canvas.drawText(mmLabels[activeIdx], cx, dimY - 4f * u, calloutPaint)

        // Right & left title block indices
        calloutPaint.textAlign = Paint.Align.RIGHT
        calloutPaint.color = alphaOf(0xFFBAE6FD.toInt(), 0.85f * fade)
        canvas.drawText(
            secLabels[activeIdx],
            plateLeft + plateW - 10f * u,
            plateTop + plateH - 10f * u,
            calloutPaint,
        )

        calloutPaint.textAlign = Paint.Align.LEFT
        calloutPaint.color = alphaOf(0xFF93C5FD.toInt(), 0.78f * fade)
        canvas.drawText("DWG NO. PMP-04", plateLeft + 10f * u, plateTop + plateH - 10f * u, calloutPaint)

        return true
    }

    override fun release() {
        resetBaseState()
    }
}

// =================================================================================================
// 5. CASSETTE J-CARD — Archival hi-fi cassette liner notes with racing stripes & spinning reels
// =================================================================================================
class CassetteJCardTemplate : BaseLyricTemplate() {

    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedBold
        letterSpacing = 0.01f
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        letterSpacing = 0.06f
    }

    private val meshRenderer = ScultaMesh3DRenderer()
    private val shellMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF27272A.toInt(),
        accentArgb = 0xFFD9381E.toInt(),
        metallic = 0.45f,
        roughness = 0.32f,
        edgeAlpha = 0.26f,
    )
    private val reelMaterial = ScultaMaterialStyle(
        baseArgb = 0xFFEFECE4.toInt(),
        accentArgb = 0xFFEAB308.toInt(),
        metallic = 0.35f,
        roughness = 0.28f,
        edgeAlpha = 0f,
    )
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val cardRect = RectF()
    private val highlightRect = RectF()
    private val boreScratch = FloatArray(3)
    private var wordsUpper = Array(24) { "" }
    private var wordWidths = FloatArray(24)
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > wordsUpper.size) {
            wordsUpper = Array(count) { "" }
            wordWidths = FloatArray(count)
        }
        nWords = count
        for (i in 0 until nWords) {
            wordsUpper[i] = line.words[i].text.uppercase(Locale.ROOT)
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
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val lineP = SyncMath.lineProgress(positionMs, line)
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val snapT = SyncMath.easeOutCubic(SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur)))

        val effSec = SyncMath.effSec(positionMs, sp)
        val cardW = min(vw * 0.88f, 344f * u)
        val cardH = 112f * u
        val cardLeft = (vw - cardW) * 0.5f
        val cardTop = (vh * 0.74f - cardH * 0.5f).coerceIn(8f * u, max(8f * u, vh - cardH - 8f * u))

        // Sculta 3D retro cassette shell + dual differential-speed spinning 3D tape reels
        val shellScale = min(vw * 0.26f, vh * 0.16f) * (1f + beat * 0.03f)
        val deckCx = vw * 0.5f
        val deckCy = (cardTop - shellScale * 0.62f).coerceAtLeast(shellScale * 0.55f)
        val deckYaw = sin(effSec * 0.72f) * 0.28f
        val deckPitch = -0.26f + (1f - snapT) * 0.14f + sin(effSec * 1.4f) * 0.04f + beat * 0.04f
        val deckRoll = sin(effSec * 1.1f) * 0.045f

        shadowPaint.color = alphaOf(0xFF09090B.toInt(), 0.30f * fade)
        canvas.drawOval(
            deckCx - shellScale * 0.96f,
            deckCy + shellScale * 0.28f,
            deckCx + shellScale * 0.96f,
            deckCy + shellScale * 0.56f,
            shadowPaint,
        )

        shellMaterial.rimIntensity = 0.44f + beat * 0.22f
        shellMaterial.overallAlpha = 0.96f * fade
        shellMaterial.lightYawRad = 0.40f + sin(effSec * 0.7f) * 0.35f
        shellMaterial.lightPitchRad = 0.68f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.cassetteShell,
            cx = deckCx,
            cy = deckCy,
            scalePx = shellScale,
            yawRad = deckYaw,
            pitchRad = deckPitch,
            rollRad = deckRoll,
            material = shellMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.85f * u,
        )

        // Twin 3D spoked tape reels seated coaxially inside the shell's (±0.434, +0.070, +0.055) spindle bores
        val sinRoll = sin(deckRoll)
        val cosRoll = cos(deckRoll)
        val sinYaw = sin(deckYaw)
        val cosYaw = cos(deckYaw)
        val sinPitch = sin(deckPitch)
        val cosPitch = cos(deckPitch)
        reelMaterial.rimIntensity = 0.36f + beat * 0.18f
        reelMaterial.overallAlpha = 0.95f * fade
        reelMaterial.lightYawRad = shellMaterial.lightYawRad
        reelMaterial.lightPitchRad = shellMaterial.lightPitchRad

        ScultaMesh3DMath.rotatePoint(
            x = -0.434f,
            y = 0.070f,
            z = 0.055f,
            sinRoll = sinRoll,
            cosRoll = cosRoll,
            sinYaw = sinYaw,
            cosYaw = cosYaw,
            sinPitch = sinPitch,
            cosPitch = cosPitch,
            out = boreScratch,
            outOffset = 0,
        )
        val leftPersp = 4.2f / max(ScultaMesh3DMath.NEAR_PLANE_Z, 4.2f - boreScratch[2])
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.cassetteReel,
            cx = deckCx + boreScratch[0] * shellScale * leftPersp,
            cy = deckCy - boreScratch[1] * shellScale * leftPersp,
            scalePx = shellScale * 0.20f * leftPersp,
            yawRad = deckYaw,
            pitchRad = deckPitch,
            rollRad = effSec * 2.65f,
            material = reelMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0f,
        )

        ScultaMesh3DMath.rotatePoint(
            x = 0.434f,
            y = 0.070f,
            z = 0.055f,
            sinRoll = sinRoll,
            cosRoll = cosRoll,
            sinYaw = sinYaw,
            cosYaw = cosYaw,
            sinPitch = sinPitch,
            cosPitch = cosPitch,
            out = boreScratch,
            outOffset = 0,
        )
        val rightPersp = 4.2f / max(ScultaMesh3DMath.NEAR_PLANE_Z, 4.2f - boreScratch[2])
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.cassetteReel,
            cx = deckCx + boreScratch[0] * shellScale * rightPersp,
            cy = deckCy - boreScratch[1] * shellScale * rightPersp,
            scalePx = shellScale * 0.20f * rightPersp,
            yawRad = deckYaw,
            pitchRad = deckPitch,
            rollRad = effSec * 3.12f,
            material = reelMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0f,
        )

        // Warm archival card stock background
        cardRect.set(cardLeft, cardTop, cardLeft + cardW, cardTop + cardH)
        cardPaint.color = alphaOf(0xFFEFECE4.toInt(), 0.96f * fade)
        canvas.drawRoundRect(cardRect, 4f * u, 4f * u, cardPaint)

        // 1980s Japanese hi-fi triple racing stripes along top edge
        val stripeH = 5.5f * u
        stripePaint.color = alphaOf(0xFFD9381E.toInt(), 0.95f * fade)
        canvas.drawRect(cardLeft, cardTop, cardLeft + cardW, cardTop + stripeH, stripePaint)
        stripePaint.color = alphaOf(0xFFEAB308.toInt(), 0.95f * fade)
        canvas.drawRect(cardLeft, cardTop + stripeH, cardLeft + cardW, cardTop + stripeH * 2f, stripePaint)
        stripePaint.color = alphaOf(0xFF1E3A8A.toInt(), 0.95f * fade)
        canvas.drawRect(cardLeft, cardTop + stripeH * 2f, cardLeft + cardW, cardTop + stripeH * 3f, stripePaint)

        // Top metadata row: SIDE A // CrO2 90 + spinning tape reel icon
        val metaY = cardTop + stripeH * 3f + 16f * u
        badgePaint.textSize = 9.5f * u
        badgePaint.textAlign = Paint.Align.LEFT
        badgePaint.color = alphaOf(0xFF18181B.toInt(), 0.88f * fade)
        canvas.drawText("SIDE A  //  CrO2  90  HIGH BIAS", cardLeft + 12f * u, metaY, badgePaint)

        // Deterministic spinning tape reels coupled to effSec
        val reelAngle = SyncMath.effSec(positionMs, sp) * 140f
        drawReel(canvas, cardLeft + cardW - 38f * u, metaY - 3f * u, 7.5f * u, reelAngle, fade)
        drawReel(canvas, cardLeft + cardW - 18f * u, metaY - 3f * u, 7.5f * u, reelAngle, fade)

        // Divider rule
        strokePaint.strokeWidth = 1f * u
        strokePaint.color = alphaOf(0xFF18181B.toInt(), 0.25f * fade)
        canvas.drawLine(cardLeft + 12f * u, metaY + 6f * u, cardLeft + cardW - 12f * u, metaY + 6f * u, strokePaint)

        // Single-line horizontal lyric strip centered on active word
        val textCenterY = cardTop + cardH * 0.64f
        val maxStripW = (cardW - 28f * u).coerceAtLeast(1f)
        wordPaint.textSize = 21f * u
        wordPaint.textAlign = Paint.Align.LEFT
        val spaceW = 7f * u

        for (i in 0 until nWords) {
            wordWidths[i] = wordPaint.measureText(wordsUpper[i])
        }
        var winStart = activeIdx
        var winEnd = activeIdx
        var usedW = wordWidths[activeIdx]
        while (true) {
            var expanded = false
            if (winStart > 0 && usedW + spaceW + wordWidths[winStart - 1] <= maxStripW) {
                winStart--
                usedW += spaceW + wordWidths[winStart]
                expanded = true
            }
            if (winEnd + 1 < nWords && usedW + spaceW + wordWidths[winEnd + 1] <= maxStripW) {
                winEnd++
                usedW += spaceW + wordWidths[winEnd]
                expanded = true
            }
            if (!expanded) break
        }
        if (winStart == winEnd && wordWidths[activeIdx] > maxStripW) {
            val fitted = TextFit.fit(wordPaint, wordsUpper[activeIdx], maxStripW, 21f * u)
            wordWidths[activeIdx] = wordPaint.measureText(wordsUpper[activeIdx])
            usedW = wordWidths[activeIdx]
            wordPaint.textSize = fitted
        }

        var cursorX = cardLeft + (cardW - usedW) * 0.5f
        val baselineY = textCenterY + wordPaint.textSize * 0.34f
        for (i in winStart..winEnd) {
            val wText = wordsUpper[i]
            val wWidth = wordWidths[i]
            if (i == activeIdx) {
                val padX = 5f * u
                val padY = 4f * u
                highlightRect.set(
                    cursorX - padX,
                    textCenterY - wordPaint.textSize * 0.54f - padY,
                    cursorX + wWidth * SyncMath.lerp(0.25f, 1f, snapT) + padX,
                    textCenterY + wordPaint.textSize * 0.44f + padY,
                )
                stripePaint.color = alphaOf(0xFF18181B.toInt(), 0.96f * fade)
                canvas.drawRect(highlightRect, stripePaint)
                wordPaint.color = alphaOf(0xFFEFECE4.toInt(), 0.98f * fade)
                canvas.drawText(wText, cursorX, baselineY, wordPaint)
            } else {
                val a = if (i < activeIdx) 0.78f else 0.34f
                wordPaint.color = alphaOf(0xFF18181B.toInt(), a * fade)
                canvas.drawText(wText, cursorX, baselineY, wordPaint)
            }
            cursorX += wWidth + spaceW
        }

        // Bottom tape transport progress rail
        val railY = cardTop + cardH - 12f * u
        val railLeft = cardLeft + 12f * u
        val railW = cardW - 24f * u
        stripePaint.color = alphaOf(0xFF18181B.toInt(), 0.16f * fade)
        canvas.drawRect(railLeft, railY, railLeft + railW, railY + 3.5f * u, stripePaint)
        stripePaint.color = alphaOf(0xFFD9381E.toInt(), (0.88f + 0.12f * beat) * fade)
        canvas.drawRect(railLeft, railY, railLeft + railW * lineP, railY + 3.5f * u, stripePaint)

        return true
    }

    private fun drawReel(canvas: Canvas, cx: Float, cy: Float, r: Float, angleDeg: Float, fade: Float) {
        strokePaint.strokeWidth = 1.2f * u
        strokePaint.color = alphaOf(0xFF18181B.toInt(), 0.85f * fade)
        canvas.drawCircle(cx, cy, r, strokePaint)
        canvas.drawCircle(cx, cy, r * 0.35f, strokePaint)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        for (k in 0 until 3) {
            canvas.drawLine(0f, -r * 0.35f, 0f, -r * 0.92f, strokePaint)
            canvas.rotate(120f)
        }
        canvas.restore()
    }

    override fun release() {
        nWords = 0
        if (wordsUpper.size > 24) {
            wordsUpper = Array(24) { "" }
            wordWidths = FloatArray(24)
        } else {
            wordsUpper.fill("")
        }
        resetBaseState()
    }
}

// =================================================================================================
// 6. TRANSIT LED STRIP — Subway platform wayfinding rail where every word is a station stop
// =================================================================================================
class TransitLedStripTemplate : BaseLyricTemplate() {

    private val sansBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val stationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansBold
        textAlign = Paint.Align.LEFT
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        textAlign = Paint.Align.CENTER
    }
    private val nextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        textAlign = Paint.Align.RIGHT
        letterSpacing = 0.04f
    }

    private val meshRenderer = ScultaMesh3DRenderer()
    private val localGantryMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF1F242D.toInt(),
        accentArgb = 0xFF10B981.toInt(),
        metallic = 0.68f,
        roughness = 0.26f,
        edgeAlpha = 0.24f,
    )
    private val expressGantryMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF1F242D.toInt(),
        accentArgb = 0xFFEF4444.toInt(),
        metallic = 0.68f,
        roughness = 0.26f,
        edgeAlpha = 0.24f,
    )
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val bezelRect = RectF()
    private val pillRect = RectF()
    private var wordsRaw = Array(24) { "" }
    private var nextClipped = Array(24) { "TERMINUS" }
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > wordsRaw.size) {
            wordsRaw = Array(count) { "" }
            nextClipped = Array(count) { "TERMINUS" }
        }
        nWords = count
        for (i in 0 until nWords) {
            wordsRaw[i] = line.words[i].text
        }
        for (i in 0 until nWords) {
            val next = if (i + 1 < nWords) wordsRaw[i + 1].uppercase(Locale.ROOT) else "TERMINUS"
            nextClipped[i] = if (next.length > 10) {
                val cut = if (Character.isHighSurrogate(next[9])) 9 else 10
                next.substring(0, cut)
            } else {
                next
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
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return false
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val wordText = wordsRaw[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val snapT = SyncMath.easeOutExpo(SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur)))

        // Alternate transit line color per phrase: Signal Emerald or Express Vermilion
        val isExpress = (abs(line.startMs / 500L) % 2L) == 1L
        val lineColor = if (isExpress) 0xFFEF4444.toInt() else 0xFF10B981.toInt()
        val lineCode = if (isExpress) "E2" else "M1"

        val effSec = SyncMath.effSec(positionMs, sp)
        val bezelW = min(vw * 0.90f, 356f * u)
        val bezelH = 88f * u
        val bezelLeft = (vw - bezelW) * 0.5f
        val bezelTop = (vh * 0.74f - bezelH * 0.5f).coerceIn(12f * u, max(12f * u, vh - bezelH - 8f * u))

        // Sculta 3D overhead subway gantry sign with train-arrival pendulum sway & station braking pitch
        val rawGantryScale = min(vw * 0.24f, vh * 0.14f) * (1f + beat * 0.03f)
        val maxGantryScale = ((bezelTop - 10f * u) / 1.50f).coerceAtLeast(1f)
        val gantryScale = min(rawGantryScale, maxGantryScale)
        val brakeImpulse = sin(snapT * PI.toFloat()) * (1f - snapT * 0.35f)
        val gantryCx = vw * 0.5f + sin(effSec * 0.90f) * 3.5f * u
        val gantryCy = (bezelTop - 4f * u - gantryScale * 0.76f).coerceAtLeast(gantryScale * 0.70f)

        shadowPaint.color = alphaOf(0xFF09090B.toInt(), 0.28f * fade)
        canvas.drawOval(
            gantryCx - gantryScale * 0.94f,
            gantryCy + gantryScale * 0.24f,
            gantryCx + gantryScale * 0.94f,
            gantryCy + gantryScale * 0.48f,
            shadowPaint,
        )

        val gantryMat = if (isExpress) expressGantryMaterial else localGantryMaterial
        gantryMat.rimIntensity = 0.44f + beat * 0.24f + brakeImpulse * 0.16f
        gantryMat.overallAlpha = 0.96f * fade
        gantryMat.lightYawRad = 0.32f + sin(effSec * 0.75f) * 0.34f
        gantryMat.lightPitchRad = 0.70f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.transitSignGantry,
            cx = gantryCx,
            cy = gantryCy,
            scalePx = gantryScale,
            yawRad = sin(effSec * 0.65f) * 0.26f,
            pitchRad = -0.22f + brakeImpulse * 0.42f + beat * 0.04f,
            rollRad = sin(effSec * 1.25f) * 0.06f + (1f - snapT) * 0.05f,
            material = gantryMat,
            cameraZ = 4.2f,
            edgeStrokePx = 0.85f * u,
        )

        // Obsidian aluminum transit sign bezel
        bezelRect.set(bezelLeft, bezelTop, bezelLeft + bezelW, bezelTop + bezelH)
        bezelPaint.color = alphaOf(0xFF0B0D10.toInt(), 0.94f * fade)
        canvas.drawRoundRect(bezelRect, 10f * u, 10f * u, bezelPaint)

        // Left route line pill (e.g. M1 / E2)
        val pillSize = 32f * u
        val pillLeft = bezelLeft + 12f * u
        val pillTop = bezelTop + 14f * u
        pillRect.set(pillLeft, pillTop, pillLeft + pillSize, pillTop + pillSize)
        accentPaint.color = alphaOf(lineColor, 0.98f * fade)
        canvas.drawRoundRect(pillRect, 7f * u, 7f * u, accentPaint)

        badgePaint.textSize = 14f * u
        badgePaint.color = alphaOf(0xFFFFFFFF.toInt(), 0.98f * fade)
        canvas.drawText(lineCode, pillLeft + pillSize * 0.5f, pillTop + pillSize * 0.67f, badgePaint)

        // Active station name (the active lyric word) sliding cleanly into place inside clipped zone
        val titleLeft = pillLeft + pillSize + 12f * u
        val maxTitleW = max(48f * u, bezelW - pillSize - 120f * u)
        val fittedTitle = TextFit.fit(stationPaint, wordText, maxTitleW, 23f * u)
        stationPaint.textSize = fittedTitle
        stationPaint.color = alphaOf(0xFFF8FAFC.toInt(), 0.98f * fade)
        val slideOffset = (1f - snapT) * 14f * u
        canvas.save()
        canvas.clipRect(titleLeft, pillTop - 4f * u, titleLeft + maxTitleW, pillTop + pillSize + 4f * u)
        canvas.drawText(wordText, titleLeft + slideOffset, pillTop + pillSize * 0.72f, stationPaint)
        canvas.restore()

        // Right-aligned amber LED "NEXT" station indicator
        nextPaint.textSize = 9.5f * u
        nextPaint.color = alphaOf(0xFFFBBF24.toInt(), 0.92f * fade)
        canvas.drawText("NEXT", bezelLeft + bezelW - 12f * u, pillTop + 11f * u, nextPaint)
        val nextText = nextClipped[activeIdx]
        nextPaint.textSize = TextFit.fit(nextPaint, nextText, max(24f * u, 68f * u), 11f * u)
        nextPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.85f * fade)
        canvas.drawText(nextText, bezelLeft + bezelW - 12f * u, pillTop + 26f * u, nextPaint)

        // Bottom horizontal station-stop transit rail
        val railY = bezelTop + bezelH - 18f * u
        val railStart = bezelLeft + 18f * u
        val railEnd = bezelLeft + bezelW - 18f * u
        val railSpan = max(1f, railEnd - railStart)

        railPaint.strokeWidth = 3f * u
        railPaint.color = alphaOf(0xFF27272A.toInt(), 0.95f * fade)
        canvas.drawLine(railStart, railY, railEnd, railY, railPaint)

        // Completed route highlight up to active word
        val stops = max(1, nWords)
        val prevFrac = if (stops > 1) max(0, activeIdx - 1).toFloat() / (stops - 1) else 0f
        val currFrac = if (stops > 1) activeIdx.toFloat() / (stops - 1) else 1f
        val trainFrac = SyncMath.lerp(prevFrac, currFrac, snapT)

        railPaint.color = alphaOf(lineColor, 0.95f * fade)
        canvas.drawLine(railStart, railY, railStart + railSpan * trainFrac, railY, railPaint)

        // Station nodes along the rail
        for (i in 0 until stops) {
            val frac = if (stops > 1) i.toFloat() / (stops - 1) else 0.5f
            val sx = railStart + railSpan * frac
            val isActive = i == activeIdx
            val isPast = i < activeIdx
            val nodeR = if (isActive) (4.6f + 1.2f * beat) * u else 2.8f * u
            accentPaint.color = alphaOf(
                when {
                    isActive -> 0xFFF8FAFC.toInt()
                    isPast -> lineColor
                    else -> 0xFF52525B.toInt()
                },
                0.98f * fade,
            )
            canvas.drawCircle(sx, railY, nodeR, accentPaint)
            if (isActive) {
                railPaint.strokeWidth = 1.6f * u
                railPaint.color = alphaOf(lineColor, 0.95f * fade)
                canvas.drawCircle(sx, railY, nodeR + 2.2f * u, railPaint)
            }
        }

        return true
    }

    override fun release() {
        nWords = 0
        if (wordsRaw.size > 24) {
            wordsRaw = Array(24) { "" }
            nextClipped = Array(24) { "TERMINUS" }
        } else {
            wordsRaw.fill("")
            nextClipped.fill("TERMINUS")
        }
        resetBaseState()
    }
}

private fun codePointStrings(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val out = ArrayList<String>(text.length)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val count = Character.charCount(cp)
        out.add(text.substring(i, i + count))
        i += count
    }
    return out
}
