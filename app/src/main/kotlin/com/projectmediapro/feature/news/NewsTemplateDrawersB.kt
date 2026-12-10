package com.projectmediapro.feature.news

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.projectmediapro.core.model.NewsAnimState
import com.projectmediapro.core.model.NewsCalloutMode
import com.projectmediapro.core.model.NewsOverlayItem
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// =============================================================================
// Templates 9–15: Rebuilt from scratch with distinct anti-algorithm methods
// =============================================================================

/**
 * 9. STINGER_WIPE — "Shutter-Blade Optical Wipe"
 * Three staggered, high-velocity broadcast shutter blades (obsidian lead blade, primary brand core
 * blade, hot accent trailing flash blade) sweeping across the frame with a giant parallax headline
 * slug clipped strictly inside the core blade.
 */
internal fun NewsCanvasRenderer.drawShutterBladeStinger(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
) {
    val rawT = anim.normalizedProgress.coerceIn(0f, 1f)
    val dir = if (item.content.wipeRightToLeft) -1f else 1f
    val skew = w * 0.16f * dir

    fun drawBlade(phase: Float, widthFrac: Float, color: Int, alphaScale: Float): Boolean {
        if (phase <= 0f || phase >= 1f) return false
        val env = sin(phase * PI).toFloat().coerceIn(0f, 1f)
        val travel = if (dir > 0f) (-w * 0.35f + (w * 1.70f) * phase) else (w * 1.35f - (w * 1.70f) * phase)
        val halfW = w * (0.14f + widthFrac * env)
        pathScratch.reset()
        pathScratch.moveTo(travel - halfW + skew, 0f)
        pathScratch.lineTo(travel + halfW + skew, 0f)
        pathScratch.lineTo(travel + halfW - skew, h)
        pathScratch.lineTo(travel - halfW - skew, h)
        pathScratch.close()
        fillPaint.color = withAlpha(color, (env * alphaScale).coerceIn(0f, 1f))
        canvas.drawPath(pathScratch, fillPaint)
        return true
    }

    // Blade 1: Dark obsidian lead shutter
    drawBlade((rawT * 1.12f).coerceIn(0f, 1f), 0.42f, darken(pal.secondary, 0.72f), 0.96f)

    // Blade 2: Trailing hot accent flash
    drawBlade(((rawT - 0.14f) / 0.86f).coerceIn(0f, 1f), 0.24f, pal.accent, 0.90f)

    // Blade 3: Core primary brand blade with clipped giant headline slug
    val corePhase = ((rawT - 0.06f) / 0.88f).coerceIn(0f, 1f)
    if (drawBlade(corePhase, 0.56f, pal.primary, 0.98f)) {
        val coreEnv = sin(corePhase * PI).toFloat().coerceIn(0f, 1f)
        canvas.save()
        canvas.clipPath(pathScratch)

        // Subtle broadcast scanlines inside core blade
        strokePaint.color = withAlpha(Color.WHITE, coreEnv * 0.16f)
        strokePaint.strokeWidth = max(1.5f, unit * 0.004f)
        canvas.drawLine(0f, h * 0.36f, w, h * 0.36f, strokePaint)
        canvas.drawLine(0f, h * 0.64f, w, h * 0.64f, strokePaint)

        // Giant kinetic parallax headline slug
        textPaint.textSize = unit * 0.115f * fontScale
        textPaint.letterSpacing = 0.06f
        val slug = fitEllipsis(item.headline.ifBlank { item.badgeLabel.ifBlank { "BREAKING" } }.uppercase(Locale.US), textPaint, w * 0.86f)
        val tw = textPaint.measureText(slug)
        val parallaxShift = (corePhase - 0.5f) * w * 0.14f * dir
        textPaint.color = withAlpha(contrastInkFor(pal.primary), coreEnv)
        canvas.drawText(slug, (w - tw) * 0.5f + parallaxShift, h * 0.54f, textPaint)
        textPaint.letterSpacing = 0f

        if (item.subline.isNotBlank()) {
            monoPaint.textSize = unit * 0.032f * fontScale
            monoPaint.letterSpacing = 0.14f
            val sub = fitEllipsis(item.subline.uppercase(Locale.US), monoPaint, w * 0.72f)
            monoPaint.color = withAlpha(pal.accent, coreEnv)
            canvas.drawText(sub, (w - monoPaint.measureText(sub)) * 0.5f - parallaxShift * 0.5f, h * 0.61f, monoPaint)
            monoPaint.letterSpacing = 0f
        }
        canvas.restore()
    }
}

/**
 * 10. CALLOUT_ANNOTATOR — "Forensic Grease-Pencil & Evidence Redaction"
 * Organic double-pass hand-drawn grease-pencil oval (animated via PathMeasure with deterministic
 * overshoot), energetic double-stroke marker underline, or jagged-edge FOIA black redaction bar
 * with stenciled micro-stamp.
 */
internal fun NewsCanvasRenderer.drawForensicCalloutAnnotator(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    rough: Float,
) {
    val cx = w * item.motion.anchorX.coerceIn(0.14f, 0.86f)
    val cy = h * item.motion.anchorY.coerceIn(0.14f, 0.86f)
    val sc = item.motion.scale.coerceIn(0.5f, 2f)
    val rx = unit * 0.22f * sc
    val ry = unit * 0.10f * sc
    val p = anim.highlightProgress.coerceIn(0f, 1f)
    val strokeW = (item.style.strokeWidthDp.coerceIn(2f, 16f) / 360f) * unit
    val seed = item.id.hashCode()

    when (item.content.calloutMode) {
        NewsCalloutMode.CIRCLE -> {
            // Double-pass hand-drawn grease-pencil oval with natural start/end overshoot (410 deg sweep)
            val steps = 48
            val totalAngle = (PI * 2.28).toFloat() // 410 degrees for authentic hand overshoot
            pathScratch.reset()
            for (i in 0..steps) {
                val frac = i.toFloat() / steps.toFloat()
                val angle = -PI.toFloat() * 0.55f + totalAngle * frac
                val wobble = 1f + deterministicNoise(seed, i * 11) * (0.04f + 0.08f * rough)
                val spiral = 1f + (frac - 0.5f) * 0.06f
                val px = cx + cos(angle) * rx * wobble * spiral
                val py = cy + sin(angle) * ry * wobble * spiral
                if (i == 0) pathScratch.moveTo(px, py) else pathScratch.lineTo(px, py)
            }

            pathMeasureScratch.setPath(pathScratch, false)
            val totalLen = pathMeasureScratch.length
            pathScratch2.reset()
            if (totalLen > 0f && p > 0.005f) {
                pathMeasureScratch.getSegment(0f, totalLen * p, pathScratch2, true)
                pathScratch2.rLineTo(0f, 0f) // Hardware-accelerated Canvas safeguard
            }

            // Soft ink-bleed under-stroke + crisp core grease-pencil stroke
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeJoin = Paint.Join.ROUND
            strokePaint.color = withAlpha(pal.primary, anim.alpha * 0.34f)
            strokePaint.strokeWidth = strokeW * 1.55f
            canvas.drawPath(pathScratch2, strokePaint)

            strokePaint.color = withAlpha(pal.accent, anim.alpha)
            strokePaint.strokeWidth = strokeW
            canvas.drawPath(pathScratch2, strokePaint)
        }

        NewsCalloutMode.UNDERLINE -> {
            // Energetic double-stroke marker underline with slight upward slant and organic wobble
            val startX = cx - rx
            val endX = cx + rx
            val baseY = cy + ry * 0.42f
            val slant = -unit * 0.014f

            fun buildHandLine(out: Path, yOffset: Float, lineSeed: Int) {
                out.reset()
                val segs = 16
                for (i in 0..segs) {
                    val f = i.toFloat() / segs.toFloat()
                    val x = startX + (endX - startX) * f
                    val y = baseY + yOffset + slant * f + deterministicNoise(lineSeed, i * 7) * unit * (0.004f + 0.010f * rough)
                    if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
                }
            }

            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeJoin = Paint.Join.ROUND

            // Primary stroke (0..0.75)
            buildHandLine(pathScratch, 0f, seed)
            pathMeasureScratch.setPath(pathScratch, false)
            val p1 = (p / 0.72f).coerceIn(0f, 1f)
            pathScratch2.reset()
            if (pathMeasureScratch.length > 0f && p1 > 0.005f) {
                pathMeasureScratch.getSegment(0f, pathMeasureScratch.length * p1, pathScratch2, true)
                pathScratch2.rLineTo(0f, 0f)
            }
            strokePaint.color = withAlpha(pal.accent, anim.alpha)
            strokePaint.strokeWidth = strokeW
            canvas.drawPath(pathScratch2, strokePaint)

            // Secondary lighter echo stroke (0.45..1.0)
            val p2 = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
            if (p2 > 0.01f) {
                buildHandLine(pathScratch, strokeW * 1.15f, seed + 97)
                pathMeasureScratch.setPath(pathScratch, false)
                pathScratch2.reset()
                if (pathMeasureScratch.length > 0f) {
                    pathMeasureScratch.getSegment(0f, pathMeasureScratch.length * p2, pathScratch2, true)
                    pathScratch2.rLineTo(0f, 0f)
                }
                strokePaint.color = withAlpha(pal.primary, anim.alpha * 0.85f)
                strokePaint.strokeWidth = strokeW * 0.58f
                canvas.drawPath(pathScratch2, strokePaint)
            }
        }

        NewsCalloutMode.REDACTION_BAR -> {
            // Harsh matte-black FOIA censor tape with jagged cut ends + stenciled micro-stamp
            val barLeft = cx - rx
            val barW = (rx * 2f) * p
            val barTop = cy - ry * 0.52f
            val barBot = cy + ry * 0.52f
            if (barW > 4f) {
                val jag = unit * (0.003f + 0.008f * rough)
                buildDecklePaperPath(pathScratch, barLeft, barTop, barLeft + barW, barBot, jag, seed + 13)
                fillPaint.color = withAlpha(0xFF06070A.toInt(), anim.alpha * 0.97f)
                canvas.drawPath(pathScratch, fillPaint)

                if (p > 0.55f) {
                    val stamp = item.badgeLabel.ifBlank { "REDACTED" }.uppercase(Locale.US)
                    monoPaint.textSize = unit * 0.024f * fontScale
                    monoPaint.letterSpacing = 0.14f
                    val safeStamp = fitEllipsis(stamp, monoPaint, (barW - unit * 0.04f).coerceAtLeast(16f))
                    monoPaint.color = withAlpha(pal.primary, anim.alpha * ((p - 0.55f) / 0.45f).coerceIn(0f, 1f))
                    canvas.drawText(safeStamp, barLeft + unit * 0.02f, barBot - (barBot - barTop) * 0.30f, monoPaint)
                    monoPaint.letterSpacing = 0f
                }
            }
        }
    }

    // Optional compact forensic callout tag anchored above target when headline is provided
    val note = item.headline.trim()
    if (note.isNotEmpty() && p > 0.35f) {
        val tagAlpha = anim.alpha * ((p - 0.35f) / 0.40f).coerceIn(0f, 1f)
        monoPaint.textSize = unit * 0.026f * fontScale
        val safeNote = fitEllipsis(note.uppercase(Locale.US), monoPaint, (w * 0.65f).coerceAtLeast(60f))
        val nw = monoPaint.measureText(safeNote) + unit * 0.044f
        val nh = unit * 0.048f
        val tagLeft = (cx - nw * 0.5f).coerceIn(unit * 0.03f, (w - nw - unit * 0.03f).coerceAtLeast(unit * 0.03f))
        val tagTop = (cy - ry - nh - unit * 0.022f).coerceAtLeast(unit * 0.03f)
        fillPaint.color = withAlpha(pal.secondary, tagAlpha * 0.92f)
        canvas.drawRect(tagLeft, tagTop, tagLeft + nw, tagTop + nh, fillPaint)
        fillPaint.color = withAlpha(pal.primary, tagAlpha)
        canvas.drawRect(tagLeft, tagTop, tagLeft + unit * 0.010f, tagTop + nh, fillPaint)
        monoPaint.color = withAlpha(pal.text, tagAlpha)
        canvas.drawText(safeNote, tagLeft + unit * 0.024f, tagTop + nh * 0.70f, monoPaint)
    }
}

/**
 * 11. SOURCE_ARCHIVE_HUD — "Microfilm / VHS Timecode Slate"
 * Full-frame documentary archival viewfinder: four crisp screen-corner optical L-brackets,
 * inverted YEAR stamp block paired with a mono-spaced archive source reel strip, subtle left-margin
 * calibration ruler, and optional telecine scanlines + PLAY indicator.
 */
internal fun NewsCanvasRenderer.drawMicrofilmArchiveHud(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    opacity: Float,
) {
    val edge = unit * 0.036f

    // 1. Optional telecine horizontal scanlines across frame
    if (item.content.archiveScanlines) {
        fillPaint.color = withAlpha(Color.WHITE, opacity * 0.055f)
        var y = 0f
        val step = (unit * 0.016f).coerceAtLeast(4f)
        while (y < h) {
            canvas.drawRect(0f, y, w, y + 1.5f, fillPaint)
            y += step
        }
    }

    // 2. Full-frame optical viewfinder corner brackets
    drawCornerBrackets(
        canvas = canvas,
        left = edge,
        top = edge,
        right = w - edge,
        bottom = h - edge,
        armLen = unit * 0.052f,
        strokeWidth = max(1.5f, unit * 0.0042f),
        color = withAlpha(pal.accent, anim.alpha * 0.72f),
    )

    // 3. Top-left inverted YEAR stamp + archive reel citation strip
    val slateX = edge + unit * 0.022f
    val slateY = edge + unit * 0.018f
    val slateH = unit * 0.068f
    val yearStr = item.content.yearTag.ifBlank { "2026" }.uppercase(Locale.US)
    val sourceStr = item.headline.ifBlank { "PUBLIC ARCHIVE REEL" }.uppercase(Locale.US)

    monoPaint.textSize = unit * 0.032f * fontScale
    val maxSlateW = (w - slateX * 2f).coerceAtLeast(80f)
    val safeYear = fitEllipsis(yearStr, monoPaint, (maxSlateW * 0.34f).coerceAtLeast(32f))
    val yearW = monoPaint.measureText(safeYear) + unit * 0.044f
    val safeSource = fitEllipsis(sourceStr, monoPaint, (maxSlateW - yearW - unit * 0.06f).coerceAtLeast(30f))
    val sourceW = monoPaint.measureText(safeSource) + unit * 0.052f

    // Inverted year block
    fillPaint.color = withAlpha(pal.accent, opacity)
    canvas.drawRect(slateX, slateY, slateX + yearW, slateY + slateH, fillPaint)
    monoPaint.color = withAlpha(contrastInkFor(pal.accent), anim.alpha)
    canvas.drawText(safeYear, slateX + unit * 0.022f, slateY + slateH * 0.68f, monoPaint)

    // Source strip next to year
    fillPaint.color = withAlpha(pal.secondary, opacity * 0.90f)
    canvas.drawRect(slateX + yearW, slateY, slateX + yearW + sourceW, slateY + slateH, fillPaint)
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.55f)
    strokePaint.strokeWidth = max(1f, unit * 0.0025f)
    canvas.drawRect(slateX + yearW, slateY, slateX + yearW + sourceW, slateY + slateH, strokePaint)
    monoPaint.color = withAlpha(pal.text, anim.alpha)
    canvas.drawText(safeSource, slateX + yearW + unit * 0.024f, slateY + slateH * 0.68f, monoPaint)

    // 4. Top-right reel counter / PLAY indicator
    val playPulse = 0.55f + 0.45f * abs(sin(anim.elapsedSec * 3.2f))
    val reelSec = anim.elapsedSec.toInt()
    val reelTag = String.format(Locale.US, "▸ ARCH %02d:%02d", reelSec / 60, reelSec % 60)
    monoPaint.textSize = unit * 0.026f * fontScale
    val rw = monoPaint.measureText(reelTag)
    val rx = w - edge - unit * 0.022f - rw
    if (rx > slateX + yearW + sourceW + unit * 0.02f) {
        monoPaint.color = withAlpha(pal.accent, anim.alpha * playPulse)
        canvas.drawText(reelTag, rx, slateY + slateH * 0.65f, monoPaint)
    }

    // 5. Left margin microfilm sprocket ruler ticks
    strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.32f)
    strokePaint.strokeWidth = max(1f, unit * 0.0025f)
    val tickTop = h * 0.30f
    val tickBot = h * 0.70f
    var ty = tickTop
    var idx = 0
    val tStep = (unit * 0.032f).coerceAtLeast(10f)
    while (ty <= tickBot) {
        val len = if (idx % 3 == 0) unit * 0.020f else unit * 0.010f
        canvas.drawLine(edge, ty, edge + len, ty, strokePaint)
        ty += tStep
        idx++
    }
}

/**
 * 12. DUAL_BOX_SPLIT — "Live Satellite Dual-Feed Console"
 * Network two-shot satellite interview frame: twin sharp-cornered broadcast feed apertures linked
 * by a central signal bridge with live status diode, top transmission header, and stepped
 * architectural lower-third nameplates anchored inside each feed.
 */
internal fun NewsCanvasRenderer.drawSatelliteDualFeedConsole(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    opacity: Float,
) {
    val pad = w * 0.038f
    val gap = w * 0.028f
    val boxW = ((w - pad * 2f - gap) * 0.5f).coerceAtLeast(40f)
    val boxH = h * 0.62f
    val top = h * 0.16f
    val leftBoxX = pad
    val rightBoxX = pad + boxW + gap

    // 1. Top satellite link header bar bridging both feeds
    val headText = item.headline.ifBlank { item.badgeLabel.ifBlank { "DUAL SATELLITE LINK" } }.uppercase(Locale.US)
    monoPaint.textSize = unit * 0.028f * fontScale
    monoPaint.letterSpacing = 0.10f
    val safeHead = fitEllipsis(headText, monoPaint, (w - pad * 2f - unit * 0.10f).coerceAtLeast(50f))
    val headW = monoPaint.measureText(safeHead) + unit * 0.09f
    val headH = unit * 0.056f
    val headLeft = (w - headW) * 0.5f
    val headTop = (top - headH - unit * 0.014f).coerceAtLeast(unit * 0.02f)

    buildChamferedPath(pathScratch, headLeft, headTop, headLeft + headW, headTop + headH, chamferTL = unit * 0.012f, chamferTR = unit * 0.012f)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)
    strokePaint.color = withAlpha(pal.primary, anim.alpha * 0.85f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
    canvas.drawPath(pathScratch, strokePaint)

    val pulse = 0.5f + 0.5f * abs(sin(anim.elapsedSec * 4.5f))
    fillPaint.color = withAlpha(pal.accent, anim.alpha * pulse)
    canvas.drawCircle(headLeft + unit * 0.028f, headTop + headH * 0.5f, unit * 0.008f, fillPaint)

    monoPaint.color = withAlpha(pal.text, anim.alpha)
    canvas.drawText(safeHead, headLeft + unit * 0.048f, headTop + headH * 0.68f, monoPaint)
    monoPaint.letterSpacing = 0f

    // 2. Twin precision broadcast feed frames + central signal bridge
    fun drawFeedAperture(x: Float, label: String, feedCode: String) {
        strokePaint.color = withAlpha(pal.primary, opacity)
        strokePaint.strokeWidth = max(2f, unit * 0.006f)
        canvas.drawRect(x, top, x + boxW, top + boxH, strokePaint)

        // Subtle inner technical hairline
        val inset = unit * 0.010f
        strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.35f)
        strokePaint.strokeWidth = max(1f, unit * 0.002f)
        canvas.drawRect(x + inset, top + inset, x + boxW - inset, top + boxH - inset, strokePaint)

        // Top-left feed code chip
        monoPaint.textSize = unit * 0.022f * fontScale
        val cw = monoPaint.measureText(feedCode) + unit * 0.028f
        val ch = unit * 0.040f
        fillPaint.color = withAlpha(pal.secondary, opacity * 0.88f)
        canvas.drawRect(x + inset, top + inset, x + inset + cw, top + inset + ch, fillPaint)
        monoPaint.color = withAlpha(pal.accent, anim.alpha)
        canvas.drawText(feedCode, x + inset + unit * 0.014f, top + inset + ch * 0.72f, monoPaint)

        // Bottom stepped architectural nameplate
        val nameH = unit * 0.068f
        val nameTop = top + boxH - nameH
        fillPaint.color = withAlpha(pal.secondary, opacity * 0.94f)
        canvas.drawRect(x, nameTop, x + boxW, top + boxH, fillPaint)
        fillPaint.color = withAlpha(pal.primary, anim.alpha)
        canvas.drawRect(x, nameTop, x + unit * 0.018f, top + boxH, fillPaint)

        textPaint.textSize = unit * 0.032f * fontScale
        textPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(
            fitEllipsis(label.uppercase(Locale.US), textPaint, (boxW - unit * 0.055f).coerceAtLeast(24f)),
            x + unit * 0.032f,
            nameTop + nameH * 0.68f,
            textPaint,
        )
    }

    drawFeedAperture(leftBoxX, item.content.dualBoxLeftLabel.ifBlank { "ANCHOR" }, "CAM 01")
    drawFeedAperture(rightBoxX, item.content.dualBoxRightLabel.ifBlank { "LIVE FEED" }, "SAT 02")

    // Central telemetry bridge connecting left and right feeds
    val midX = leftBoxX + boxW + gap * 0.5f
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.75f)
    strokePaint.strokeWidth = max(1.5f, unit * 0.004f)
    canvas.drawLine(leftBoxX + boxW, top + boxH * 0.5f, rightBoxX, top + boxH * 0.5f, strokePaint)
    fillPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawCircle(midX, top + boxH * 0.5f, unit * 0.012f, fillPaint)
}

/**
 * 13. ARTICLE_PUSH_IN_25D — "3D Perspective Press Clipping"
 * Distinct from Editorial Quote: an authentic tilted newspaper article page that smoothly pushes
 * toward the viewer while tilting upright, complete with masthead bar, dateline, faux blurred
 * surrounding newsprint body columns, and a glowing angled highlighter sweep across the focal line.
 */
internal fun NewsCanvasRenderer.drawPerspectivePressClipping(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    opacity: Float,
    rough: Float,
    isPortrait: Boolean,
) {
    val progress = anim.normalizedProgress.coerceIn(0f, 1f)
    val pushScale = 0.90f + 0.12f * progress
    val tiltDeg = -2.8f + 2.4f * progress

    val pageW = w * if (isPortrait) 0.86f else 0.72f
    val pageH = unit * 0.44f
    val left = (w - pageW) * 0.5f
    val top = ((h - pageH) * 0.46f).coerceAtLeast(h * 0.12f)
    val innerPad = unit * 0.050f
    val maxW = (pageW - innerPad * 2f).coerceAtLeast(60f)
    val seed = item.id.hashCode() + 404

    canvas.save()
    canvas.scale(pushScale, pushScale, w * 0.5f, top + pageH * 0.5f)
    canvas.rotate(tiltDeg, w * 0.5f, top + pageH * 0.5f)

    // 1. Deep parallax drop shadow underneath tilted clipping
    val shX = unit * (0.020f + 0.010f * progress)
    val shY = unit * (0.026f + 0.012f * progress)
    fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.46f)
    canvas.drawRect(left + shX, top + shY, left + pageW + shX, top + pageH + shY, fillPaint)

    // 2. Crisp printed article sheet with subtle top/bottom cut edges
    val amp = unit * (0.002f + 0.005f * rough)
    buildDecklePaperPath(pathScratch, left, top, left + pageW, top + pageH, amp, seed)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    canvas.save()
    canvas.clipPath(pathScratch)

    // 3. Publication masthead & dateline
    val mastTop = top + innerPad * 0.65f
    val pubName = item.subline.ifBlank { item.badgeLabel.ifBlank { "THE DAILY DISPATCH" } }.uppercase(Locale.US)
    serifPaint.textSize = unit * 0.028f * fontScale
    serifPaint.letterSpacing = 0.12f
    serifPaint.color = withAlpha(pal.text, anim.alpha * 0.88f)
    canvas.drawText(fitEllipsis(pubName, serifPaint, maxW * 0.68f), left + innerPad, mastTop + unit * 0.024f, serifPaint)
    serifPaint.letterSpacing = 0f

    monoPaint.textSize = unit * 0.022f * fontScale
    val dateStr = fitEllipsis(item.content.yearTag.ifBlank { "2026" }, monoPaint, (maxW * 0.28f).coerceAtLeast(24f))
    monoPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawText(dateStr, left + pageW - innerPad - monoPaint.measureText(dateStr), mastTop + unit * 0.024f, monoPaint)

    val ruleY = mastTop + unit * 0.040f
    strokePaint.color = withAlpha(pal.text, anim.alpha * 0.82f)
    strokePaint.strokeWidth = max(2f, unit * 0.0055f)
    canvas.drawLine(left + innerPad, ruleY, left + pageW - innerPad, ruleY, strokePaint)

    // 4. Faux muted newsprint context lines ABOVE the focal quote
    val fauxColor = withAlpha(pal.text, anim.alpha * 0.14f)
    fillPaint.color = fauxColor
    var fauxY = ruleY + unit * 0.024f
    val barH = unit * 0.011f
    val colGap = unit * 0.032f
    val colW = (maxW - colGap) * 0.5f
    for (row in 0 until 2) {
        val w1 = colW * if (row == 0) 0.96f else 0.78f
        val w2 = colW * if (row == 0) 0.90f else 0.64f
        canvas.drawRect(left + innerPad, fauxY, left + innerPad + w1, fauxY + barH, fillPaint)
        canvas.drawRect(left + innerPad + colW + colGap, fauxY, left + innerPad + colW + colGap + w2, fauxY + barH, fillPaint)
        fauxY += barH + unit * 0.012f
    }

    // 5. Focal pulled article sentence with vivid highlighter sweep
    serifPaint.textSize = unit * 0.050f * fontScale
    val lines = wrapLines(item.headline.ifBlank { "Documents reveal coordinated shift across regional networks." }, serifPaint, maxW, 2)
    val lineH = serifPaint.textSize * 1.28f
    var textY = fauxY + serifPaint.textSize * 1.05f
    val total = lines.size.coerceAtLeast(1)

    for (i in lines.indices) {
        val line = lines[i]
        val lw = serifPaint.measureText(line)
        val segStart = i.toFloat() / total.toFloat()
        val segEnd = (i + 1).toFloat() / total.toFloat()
        val sweep = ((anim.highlightProgress - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)

        if (sweep > 0.01f) {
            fillPaint.color = withAlpha(pal.accent, anim.alpha * 0.65f)
            canvas.drawRect(
                left + innerPad - unit * 0.008f,
                textY - serifPaint.textSize * 0.85f,
                left + innerPad + lw * sweep + unit * 0.008f,
                textY + serifPaint.textSize * 0.18f,
                fillPaint,
            )
        }
        serifPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(line, left + innerPad, textY, serifPaint)
        textY += lineH
    }

    // 6. Faux muted newsprint context lines BELOW the focal quote
    fillPaint.color = fauxColor
    var belowY = textY - unit * 0.004f
    for (row in 0 until 2) {
        if (belowY + barH > top + pageH - innerPad * 0.5f) break
        val w1 = colW * if (row == 0) 0.92f else 0.70f
        val w2 = colW * if (row == 0) 0.85f else 0.52f
        canvas.drawRect(left + innerPad, belowY, left + innerPad + w1, belowY + barH, fillPaint)
        canvas.drawRect(left + innerPad + colW + colGap, belowY, left + innerPad + colW + colGap + w2, belowY + barH, fillPaint)
        belowY += barH + unit * 0.012f
    }

    canvas.restore()
    canvas.restore()
}

/**
 * 14. TIMELINE_SCRUBBER — "Vernier Chronology Rail"
 * Precision documentary chronology ruler with calibrated major/minor drafting ticks, 5 milestone
 * nodes, active high-contrast fill track, sharp diamond vernier cursor + hairline needle, and
 * inverted year tag paired with the milestone headline.
 */
internal fun NewsCanvasRenderer.drawVernierChronologyRail(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    opacity: Float,
    isPortrait: Boolean,
) {
    val pad = w * 0.048f
    val railW = (w - pad * 2f).coerceAtLeast(100f)
    val barH = unit * 0.145f
    val top = (h - barH - h * (if (isPortrait) 0.34f else 0.045f)).coerceAtLeast(h * 0.08f)
    val chamfer = unit * 0.018f

    // 1. Chamfered architectural ruler backing
    buildChamferedPath(pathScratch, pad, top, pad + railW, top + barH, chamferTL = chamfer, chamferBR = chamfer)
    fillPaint.color = withAlpha(pal.secondary, opacity * 0.94f)
    canvas.drawPath(pathScratch, fillPaint)
    strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.35f)
    strokePaint.strokeWidth = max(1f, unit * 0.0025f)
    canvas.drawPath(pathScratch, strokePaint)

    // 2. Top row: Inverted YEAR block + Milestone Headline
    val x0 = pad + unit * 0.036f
    val x1 = pad + railW - unit * 0.036f
    val trackW = (x1 - x0).coerceAtLeast(40f)
    val yearTag = item.content.yearTag.ifBlank { "2026" }

    monoPaint.textSize = unit * 0.030f * fontScale
    val safeYearTag = fitEllipsis(yearTag, monoPaint, (trackW * 0.34f).coerceAtLeast(32f))
    val yw = monoPaint.measureText(safeYearTag) + unit * 0.036f
    val yh = unit * 0.046f
    val yTop = top + unit * 0.016f
    fillPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawRect(x0, yTop, x0 + yw, yTop + yh, fillPaint)
    monoPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(safeYearTag, x0 + unit * 0.018f, yTop + yh * 0.72f, monoPaint)

    textPaint.textSize = unit * 0.034f * fontScale
    textPaint.color = withAlpha(pal.text, anim.alpha)
    val head = fitEllipsis(item.headline.ifBlank { "Key Chronology Milestone" }, textPaint, (trackW - yw - unit * 0.028f).coerceAtLeast(30f))
    canvas.drawText(head, x0 + yw + unit * 0.024f, yTop + yh * 0.72f, textPaint)

    // 3. Calibrated vernier ruler ticks along track
    val trackY = top + barH * 0.70f
    val totalTicks = 24
    for (i in 0..totalTicks) {
        val frac = i.toFloat() / totalTicks.toFloat()
        val tx = x0 + trackW * frac
        val isMajor = i % 6 == 0
        val tickH = if (isMajor) unit * 0.022f else unit * 0.011f
        val passed = frac <= anim.normalizedProgress
        strokePaint.color = withAlpha(if (passed) pal.accentInk else pal.mutedText, anim.alpha * if (passed) 0.90f else 0.35f)
        strokePaint.strokeWidth = max(1f, unit * if (isMajor) 0.0038f else 0.0022f)
        canvas.drawLine(tx, trackY - tickH, tx, trackY + tickH * 0.4f, strokePaint)
    }

    // 4. Base rail + active fill track
    strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.35f)
    strokePaint.strokeWidth = max(2f, unit * 0.006f)
    canvas.drawLine(x0, trackY, x1, trackY, strokePaint)

    val curX = x0 + trackW * anim.normalizedProgress.coerceIn(0f, 1f)
    strokePaint.color = withAlpha(pal.accentInk, anim.alpha)
    strokePaint.strokeWidth = max(2.5f, unit * 0.008f)
    canvas.drawLine(x0, trackY, curX, trackY, strokePaint)

    // 5. Sharp diamond vernier cursor + vertical hairline needle
    val d = unit * 0.018f
    pathScratch2.reset()
    pathScratch2.moveTo(curX, trackY - d)
    pathScratch2.lineTo(curX + d * 0.85f, trackY)
    pathScratch2.lineTo(curX, trackY + d)
    pathScratch2.lineTo(curX - d * 0.85f, trackY)
    pathScratch2.close()
    fillPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawPath(pathScratch2, fillPaint)
    strokePaint.color = withAlpha(Color.WHITE, anim.alpha * 0.9f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
    canvas.drawPath(pathScratch2, strokePaint)
}

/**
 * 15. L_BAR_STUDIO_FRAME — "Control-Room Squeeze-Back L-Frame"
 * Full broadcast squeeze-back layout: structured left studio telemetry column (masthead badge,
 * multi-line sidebar brief, live clock & location) + full-width bottom headline rail with angled
 * primary lead tab, metallic seam dividers, and optical corner brackets framing the video window.
 */
internal fun NewsCanvasRenderer.drawControlRoomLBar(
    canvas: Canvas,
    item: NewsOverlayItem,
    anim: NewsAnimState,
    pal: NewsCanvasRenderer.Palette,
    w: Float,
    h: Float,
    unit: Float,
    fontScale: Float,
    opacity: Float,
    isPortrait: Boolean,
) {
    val sideW = w * if (isPortrait) 0.30f else 0.24f
    val bottomH = h * if (isPortrait) 0.16f else 0.19f
    val pad = unit * 0.028f

    // 1. L-Bar structural chassis (left telemetry column + bottom headline banner)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawRect(0f, 0f, sideW, h - bottomH, fillPaint)
    canvas.drawRect(0f, h - bottomH, w, h, fillPaint)

    // Metallic hairline aperture dividers separating L-Bar from live video window
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.80f)
    strokePaint.strokeWidth = max(1.5f, unit * 0.0045f)
    canvas.drawLine(sideW, 0f, sideW, h - bottomH, strokePaint)
    canvas.drawLine(sideW, h - bottomH, w, h - bottomH, strokePaint)

    // Subtle viewfinder corner ticks inside the open video aperture
    drawCornerBrackets(
        canvas = canvas,
        left = sideW + unit * 0.018f,
        top = unit * 0.018f,
        right = w - unit * 0.018f,
        bottom = h - bottomH - unit * 0.018f,
        armLen = unit * 0.030f,
        strokeWidth = max(1f, unit * 0.0028f),
        color = withAlpha(pal.text, anim.alpha * 0.30f),
    )

    // 2. Left sidebar Zone A: Inverted studio masthead block
    val mastH = unit * 0.082f
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawRect(0f, 0f, sideW, mastH, fillPaint)

    textPaint.textSize = unit * 0.034f * fontScale
    textPaint.letterSpacing = 0.08f
    textPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    val badge = fitEllipsis(item.badgeLabel.ifBlank { "STUDIO" }.uppercase(Locale.US), textPaint, (sideW - pad * 2f).coerceAtLeast(24f))
    canvas.drawText(badge, pad, mastH * 0.66f, textPaint)
    textPaint.letterSpacing = 0f

    // 3. Left sidebar Zone B: Multi-line wrapped sidebar brief
    val sideHead = item.content.sidebarHeadline.ifBlank { item.subline.ifBlank { "Live Studio Coverage" } }
    bodyPaint.textSize = unit * 0.032f * fontScale
    bodyPaint.color = withAlpha(pal.text, anim.alpha)
    val sideLines = wrapLines(sideHead, bodyPaint, (sideW - pad * 2f).coerceAtLeast(24f), 4)
    var sy = mastH + unit * 0.056f
    for (line in sideLines) {
        if (sy > h - bottomH - unit * 0.11f) break
        canvas.drawText(line, pad, sy, bodyPaint)
        sy += bodyPaint.textSize * 1.32f
    }

    // 4. Left sidebar Zone C: Location + Live Clock readout above bottom seam
    val locTop = h - bottomH - unit * 0.095f
    if (locTop > mastH + unit * 0.04f) {
        strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.28f)
        strokePaint.strokeWidth = max(1f, unit * 0.0022f)
        canvas.drawLine(pad, locTop, sideW - pad, locTop, strokePaint)

        monoPaint.textSize = unit * 0.026f * fontScale
        monoPaint.color = withAlpha(pal.accentInk, anim.alpha)
        val loc = fitEllipsis(item.content.locationLabel.ifBlank { "DESK" }.uppercase(Locale.US), monoPaint, (sideW - pad * 2f).coerceAtLeast(24f))
        canvas.drawText(loc, pad, locTop + unit * 0.036f, monoPaint)

        val clock = resolveClockString(item, anim.elapsedSec, includeSeconds = true)
        if (clock.isNotEmpty()) {
            monoPaint.color = withAlpha(pal.mutedText, anim.alpha)
            canvas.drawText(fitEllipsis(clock, monoPaint, (sideW - pad * 2f).coerceAtLeast(24f)), pad, locTop + unit * 0.070f, monoPaint)
        }
    }

    // 5. Bottom full-width headline banner with angled primary lead tab
    val bannerTop = h - bottomH
    val leadW = sideW
    val slant = unit * 0.028f
    pathScratch.reset()
    pathScratch.moveTo(0f, bannerTop)
    pathScratch.lineTo(leadW + slant, bannerTop)
    pathScratch.lineTo(leadW, h)
    pathScratch.lineTo(0f, h)
    pathScratch.close()
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    val livePulse = 0.5f + 0.5f * abs(sin(anim.elapsedSec * 4.2f))
    fillPaint.color = withAlpha(pal.accent, anim.alpha * livePulse)
    canvas.drawRect(pad, bannerTop + bottomH * 0.34f, pad + unit * 0.016f, bannerTop + bottomH * 0.66f, fillPaint)

    monoPaint.textSize = unit * 0.028f * fontScale
    monoPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    val tabTag = fitEllipsis(item.content.tab2Label.ifBlank { "ON AIR" }.uppercase(Locale.US), monoPaint, (leadW - pad * 2.4f).coerceAtLeast(20f))
    canvas.drawText(tabTag, pad + unit * 0.028f, bannerTop + bottomH * 0.58f, monoPaint)

    // Bottom primary headline
    val headX = leadW + slant + unit * 0.028f
    val headMaxW = (w - headX - pad).coerceAtLeast(40f)
    textPaint.textSize = unit * 0.052f * fontScale
    textPaint.color = withAlpha(pal.text, anim.alpha)
    val headLines = wrapLines(item.headline.ifBlank { "HEADLINE COVERAGE" }.uppercase(Locale.US), textPaint, headMaxW, 2)
    if (headLines.size == 1) {
        canvas.drawText(headLines[0], headX, bannerTop + bottomH * 0.60f, textPaint)
    } else if (headLines.size >= 2) {
        canvas.drawText(headLines[0], headX, bannerTop + bottomH * 0.42f, textPaint)
        canvas.drawText(headLines[1], headX, bannerTop + bottomH * 0.80f, textPaint)
    }
}
