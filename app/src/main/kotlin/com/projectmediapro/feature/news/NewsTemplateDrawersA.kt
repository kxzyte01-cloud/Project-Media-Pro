package com.projectmediapro.feature.news

import android.graphics.Canvas
import android.graphics.Color
import com.projectmediapro.core.model.NewsAnimState
import com.projectmediapro.core.model.NewsCorner
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.TrendDirection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// =============================================================================
// Templates 1–8: Rebuilt from scratch with distinct anti-algorithm methods
// =============================================================================

/**
 * 1. BREAKING_DESK_16_9 — "Split-Flap Wire Desk"
 * Mechanical newsroom chyron: 45° chamfered steel plates, horizontal split-flap hinge seam
 * bisecting the badge block, hard directional offset shadow, calibration ticks along the top rail,
 * and a hairline-ruled wire-service crawl with slanted chevron dividers.
 */
internal fun NewsCanvasRenderer.drawSplitFlapWireDesk(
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
    val pad = w * 0.036f
    val railW = (w - pad * 2f).coerceAtLeast(80f)
    val mainH = unit * if (isPortrait) 0.22f else 0.175f
    val tickerH = unit * 0.064f
    val badgeH = unit * 0.066f
    val chamfer = unit * 0.022f
    val bottom = h - h * if (isPortrait) 0.34f else 0.048f
    val tickerTop = bottom - tickerH
    val mainTop = tickerTop - mainH - unit * 0.006f
    val badgeTop = mainTop - badgeH + unit * 0.008f

    // 1. Hard offset directional shadow (mechanical plate, no soft blur)
    val sh = unit * 0.010f
    buildChamferedPath(pathScratch, pad + sh, mainTop + sh, pad + railW + sh, mainTop + mainH + sh, chamferTR = chamfer)
    fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.55f)
    canvas.drawPath(pathScratch, fillPaint)

    // 2. Top-left split-flap BREAKING badge housing
    val tab1Raw = item.badgeLabel.ifBlank { item.content.tab1Label.ifBlank { "BREAKING" } }.uppercase(Locale.US)
    textPaint.textSize = unit * 0.034f * fontScale
    textPaint.letterSpacing = 0.08f
    val maxBadgeW = railW * 0.48f
    val tab1 = fitEllipsis(tab1Raw, textPaint, (maxBadgeW - unit * 0.08f).coerceAtLeast(24f))
    val badgeW = (textPaint.measureText(tab1) + unit * 0.08f).coerceAtMost(maxBadgeW)

    buildChamferedPath(pathScratch, pad, badgeTop, pad + badgeW, badgeTop + badgeH, chamferTL = chamfer * 0.7f, chamferTR = chamfer * 0.7f)
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    // Split-flap horizontal hinge seam bisecting the badge
    val hingeY = badgeTop + badgeH * 0.50f
    strokePaint.color = withAlpha(Color.BLACK, anim.alpha * 0.42f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.0035f)
    canvas.drawLine(pad + unit * 0.008f, hingeY, pad + badgeW - unit * 0.008f, hingeY, strokePaint)

    textPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(tab1, pad + unit * 0.038f, badgeTop + badgeH * 0.70f, textPaint)
    textPaint.letterSpacing = 0f

    // Adjacent hardware LIVE / location tab
    var nextTabX = pad + badgeW + unit * 0.010f
    if (item.content.showLiveDot) {
        val liveLabel = item.content.tab2Label.ifBlank { "LIVE" }.uppercase(Locale.US)
        monoPaint.textSize = unit * 0.030f * fontScale
        val liveW = monoPaint.measureText(liveLabel) + unit * 0.082f
        if (nextTabX + liveW < pad + railW - unit * 0.04f) {
            buildChamferedPath(pathScratch, nextTabX, badgeTop + unit * 0.005f, nextTabX + liveW, badgeTop + badgeH, chamferTR = chamfer * 0.6f)
            fillPaint.color = withAlpha(darken(pal.secondary, 0.85f), opacity)
            canvas.drawPath(pathScratch, fillPaint)
            val pulse = 0.45f + 0.55f * abs(sin(anim.elapsedSec * 4.2f))
            fillPaint.color = withAlpha(0xFFEF4444.toInt(), anim.alpha * pulse)
            canvas.drawRect(
                nextTabX + unit * 0.022f,
                badgeTop + badgeH * 0.34f,
                nextTabX + unit * 0.044f,
                badgeTop + badgeH * 0.70f,
                fillPaint,
            )
            monoPaint.color = withAlpha(pal.text, anim.alpha)
            canvas.drawText(liveLabel, nextTabX + unit * 0.056f, badgeTop + badgeH * 0.70f, monoPaint)
            nextTabX += liveW + unit * 0.012f
        }
    }

    // Top steel calibration ruler ticks along the exposed right edge of main plate
    val tickStartX = max(nextTabX + unit * 0.01f, pad + railW * 0.58f)
    val tickEndX = pad + railW - chamfer
    if (tickEndX > tickStartX + unit * 0.04f) {
        strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.65f)
        strokePaint.strokeWidth = max(1f, unit * 0.003f)
        var tx = tickStartX
        var idx = 0
        val step = (unit * 0.022f).coerceAtLeast(6f)
        while (tx < tickEndX) {
            val th = if (idx % 4 == 0) unit * 0.018f else unit * 0.010f
            canvas.drawLine(tx, mainTop - th, tx, mainTop, strokePaint)
            tx += step
            idx++
        }
    }

    // 3. Main chamfered steel headline plate
    buildChamferedPath(pathScratch, pad, mainTop, pad + railW, mainTop + mainH, chamferTR = chamfer)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    // Top 1.5px metallic rim & left kinetic signal block
    val leftLeadW = unit * 0.026f
    fillPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawRect(pad, mainTop, pad + leftLeadW, mainTop + mainH, fillPaint)
    if (item.content.showChevrons) {
        drawDiagonalStripes(
            canvas,
            pad,
            mainTop,
            pad + leftLeadW,
            mainTop + mainH,
            stripeWidth = unit * 0.008f,
            gap = unit * 0.010f,
            color = withAlpha(Color.BLACK, anim.alpha * 0.28f),
        )
    }

    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.72f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.0035f)
    canvas.drawLine(pad + leftLeadW, mainTop + strokePaint.strokeWidth * 0.5f, pad + railW - chamfer, mainTop + strokePaint.strokeWidth * 0.5f, strokePaint)

    // 4. Headline (up to 2 crisp lines if needed) + Location/Subline
    val contentX = pad + leftLeadW + unit * 0.036f
    val maxTextW = (railW - leftLeadW - unit * 0.075f).coerceAtLeast(40f)
    val subText = item.subline.ifBlank { item.content.locationLabel }
    val hasSub = subText.isNotBlank()

    textPaint.textSize = unit * (if (hasSub) 0.052f else 0.060f) * fontScale
    textPaint.color = withAlpha(pal.text, anim.alpha)
    val rawHeadline = item.headline.ifBlank { "BREAKING WIRE DISPATCH" }.uppercase(Locale.US)
    val headLines = wrapLines(rawHeadline, textPaint, maxTextW, if (hasSub) 1 else 2)

    // Subtle left-to-right kinetic reveal clip on headline
    canvas.save()
    val revealW = maxTextW * anim.slideProgress.coerceIn(0.05f, 1f)
    canvas.clipRect(contentX, mainTop, contentX + revealW + unit * 0.02f, mainTop + mainH)
    if (headLines.size == 1) {
        val y = if (hasSub) mainTop + mainH * 0.48f else mainTop + mainH * 0.62f
        canvas.drawText(headLines[0], contentX, y, textPaint)
    } else if (headLines.size >= 2) {
        canvas.drawText(headLines[0], contentX, mainTop + mainH * 0.42f, textPaint)
        canvas.drawText(headLines[1], contentX, mainTop + mainH * 0.80f, textPaint)
    }
    canvas.restore()

    if (hasSub) {
        monoPaint.textSize = unit * 0.030f * fontScale
        monoPaint.color = withAlpha(pal.accentInk, anim.alpha * 0.94f)
        val prefix = if (item.content.showChevrons) "/// " else ""
        canvas.drawText(fitEllipsis("$prefix$subText", monoPaint, maxTextW), contentX, mainTop + mainH * 0.82f, monoPaint)
    }

    // 5. Wire-service bottom crawl strip
    buildChamferedPath(pathScratch, pad, tickerTop, pad + railW, tickerTop + tickerH, chamferBL = chamfer * 0.6f)
    fillPaint.color = withAlpha(darken(pal.primary, 0.82f), opacity * 0.96f)
    canvas.drawPath(pathScratch, fillPaint)

    val tickerStr = buildTickerString(item)
    monoPaint.textSize = unit * 0.030f * fontScale
    monoPaint.color = withAlpha(contrastInkFor(darken(pal.primary, 0.82f)), anim.alpha)
    canvas.save()
    canvas.clipRect(pad + unit * 0.028f, tickerTop, pad + railW - unit * 0.02f, tickerTop + tickerH)
    val tw = monoPaint.measureText(tickerStr).coerceAtLeast(1f)
    val gap = unit * 0.14f
    val cycle = tw + gap
    val scaledSpeed = item.motion.tickerSpeedPxPerSec.coerceIn(30f, 320f) * (unit / 360f)
    val scrollPx = (anim.elapsedSec * scaledSpeed) % cycle
    var drawX = pad + unit * 0.03f - scrollPx
    while (drawX < pad + railW) {
        canvas.drawText(tickerStr, drawX, tickerTop + tickerH * 0.68f, monoPaint)
        drawX += cycle
    }
    canvas.restore()
}

/**
 * 2. BREAKING_SHORTS_9_16 — "Torn-Tape Flash Banner"
 * Full-bleed poster-scale vertical impact: tilted diagonal hazard tape across the top safe zone
 * paired with staggered solid ink backing strips hugging each line of giant stacked brutalist type.
 */
internal fun NewsCanvasRenderer.drawTornTapeFlashBanner(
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
    val top = h * if (isPortrait) 0.14f else 0.07f
    val tapeH = unit * 0.070f

    canvas.save()
    // Subtle editorial poster tilt (-1.8 deg) for high-energy vertical stop-scroll
    canvas.rotate(-1.8f, w * 0.5f, top + tapeH * 2f)

    // 1. Edge-to-edge hazard tape banner
    val bleed = w * 0.05f
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawRect(-bleed, top, w + bleed, top + tapeH, fillPaint)

    val hazardEnd = w * 0.14f
    drawDiagonalStripes(canvas, -bleed, top, hazardEnd, top + tapeH, unit * 0.018f, unit * 0.018f, withAlpha(Color.BLACK, anim.alpha * 0.35f))
    drawDiagonalStripes(canvas, w - hazardEnd, top, w + bleed, top + tapeH, unit * 0.018f, unit * 0.018f, withAlpha(Color.BLACK, anim.alpha * 0.35f))

    val badgeText = item.badgeLabel.ifBlank { "FLASH ALERT" }.uppercase(Locale.US)
    monoPaint.textSize = unit * 0.036f * fontScale
    monoPaint.letterSpacing = 0.12f
    val safeBadge = fitEllipsis(badgeText, monoPaint, (w - hazardEnd * 2.2f).coerceAtLeast(40f))
    val bw = monoPaint.measureText(safeBadge)
    monoPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(safeBadge, (w - bw) * 0.5f, top + tapeH * 0.69f, monoPaint)
    monoPaint.letterSpacing = 0f

    // 2. Stacked solid-ink headline strips (hug each line tightly, zero empty card box)
    val padX = w * 0.06f
    val maxTextW = (w - padX * 2f - unit * 0.08f).coerceAtLeast(60f)
    textPaint.textSize = unit * 0.066f * fontScale
    val rawHead = item.headline.ifBlank { "MAJOR STORY DEVELOPING" }.uppercase(Locale.US)
    val lines = wrapLines(rawHead, textPaint, maxTextW, 2)
    val stripH = unit * 0.092f
    val stripGap = unit * 0.014f
    var curY = top + tapeH + unit * 0.026f

    val strobe = 0.5f + 0.5f * sin(anim.elapsedSec * 7.5f)
    for (i in lines.indices) {
        val line = lines[i]
        val lw = textPaint.measureText(line)
        val boxW = (lw + unit * 0.09f).coerceAtMost(w - padX * 2f)
        // Slight asymmetric stagger between line 1 and line 2
        val staggerShift = if (i % 2 == 0) -unit * 0.012f else unit * 0.018f
        val left = ((w - boxW) * 0.5f + staggerShift).coerceIn(padX * 0.5f, (w - boxW - padX * 0.5f).coerceAtLeast(padX * 0.5f))

        // Hard black offset shadow block
        fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.62f)
        canvas.drawRect(left + unit * 0.012f, curY + unit * 0.012f, left + boxW + unit * 0.012f, curY + stripH + unit * 0.012f, fillPaint)

        // Solid ink backing strip
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRect(left, curY, left + boxW, curY + stripH, fillPaint)

        // Left animated strobe accent notch
        fillPaint.color = withAlpha(pal.accent, anim.alpha * (0.65f + 0.35f * strobe))
        canvas.drawRect(left, curY, left + unit * 0.018f, curY + stripH, fillPaint)

        textPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(line, left + unit * 0.044f, curY + stripH * 0.72f, textPaint)
        curY += stripH + stripGap
    }

    // 3. Compact subline punch tag underneath
    if (item.subline.isNotBlank()) {
        bodyPaint.textSize = unit * 0.036f * fontScale
        val sub = fitEllipsis(item.subline, bodyPaint, maxTextW)
        val sw = bodyPaint.measureText(sub) + unit * 0.06f
        val subH = unit * 0.058f
        val subLeft = (w - sw) * 0.5f
        fillPaint.color = withAlpha(pal.accent, opacity * 0.95f)
        canvas.drawRect(subLeft, curY + unit * 0.004f, subLeft + sw, curY + unit * 0.004f + subH, fillPaint)
        bodyPaint.color = withAlpha(contrastInkFor(pal.accent), anim.alpha)
        canvas.drawText(sub, subLeft + unit * 0.03f, curY + unit * 0.004f + subH * 0.70f, bodyPaint)
    }

    canvas.restore()
}

/**
 * 3. EDITORIAL_QUOTE_CARD — "Broadsheet Letterpress Cutout"
 * Authentic printed newspaper clipping with deterministic hand-torn deckle edges, subtle vertical
 * column rules, giant gutter drop-quote glyph, multi-line wrapped serif type, staggered highlighter
 * marker sweeps per line, and a double-rule broadsheet attribution footer.
 */
internal fun NewsCanvasRenderer.drawBroadsheetLetterpressQuote(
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
    val cardW = w * if (isPortrait) 0.88f else 0.76f
    val left = (w - cardW) * 0.5f
    val innerPad = unit * 0.058f
    val gutterW = unit * 0.068f
    val maxTextW = (cardW - innerPad * 2f - gutterW).coerceAtLeast(60f)

    serifPaint.textSize = unit * 0.052f * fontScale
    val rawQuote = item.headline.ifBlank { "A turning point in independent reporting." }
    val lines = wrapLines(rawQuote, serifPaint, maxTextW, 3)
    val lineH = serifPaint.textSize * 1.32f
    val headerH = unit * 0.068f
    val footerH = unit * 0.072f
    val cardH = max(unit * 0.30f, headerH + lines.size * lineH + footerH + innerPad * 0.8f)
    val top = ((h - cardH) * 0.44f).coerceAtLeast(h * 0.14f)

    val amp = unit * (0.004f + 0.011f * rough)
    val seed = item.id.hashCode()

    // 1. Offset print drop shadow
    buildDecklePaperPath(pathScratch, left + unit * 0.014f, top + unit * 0.018f, left + cardW + unit * 0.014f, top + cardH + unit * 0.018f, amp, seed)
    fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.42f)
    canvas.drawPath(pathScratch, fillPaint)

    // 2. Deckle-edged newsprint sheet
    buildDecklePaperPath(pathScratch, left, top, left + cardW, top + cardH, amp, seed)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    // Subtle newsprint 3-column hairline rules inside paper
    canvas.save()
    canvas.clipPath(pathScratch)
    val ruleColor = withAlpha(pal.text, anim.alpha * 0.08f)
    strokePaint.color = ruleColor
    strokePaint.strokeWidth = max(1f, unit * 0.002f)
    canvas.drawLine(left + cardW * 0.33f, top, left + cardW * 0.33f, top + cardH, strokePaint)
    canvas.drawLine(left + cardW * 0.66f, top, left + cardW * 0.66f, top + cardH, strokePaint)

    // 3. Broadsheet masthead double-rule at top
    val mastY = top + innerPad * 0.72f
    monoPaint.textSize = unit * 0.026f * fontScale
    monoPaint.letterSpacing = 0.12f
    monoPaint.color = withAlpha(pal.primary, anim.alpha)
    val sectionTag = item.badgeLabel.ifBlank { "SPECIAL DISPATCH" }.uppercase(Locale.US)
    canvas.drawText(fitEllipsis(sectionTag, monoPaint, cardW - innerPad * 2f), left + innerPad, mastY, monoPaint)
    monoPaint.letterSpacing = 0f

    strokePaint.color = withAlpha(pal.text, anim.alpha * 0.75f)
    strokePaint.strokeWidth = max(1.8f, unit * 0.005f)
    canvas.drawLine(left + innerPad, mastY + unit * 0.014f, left + cardW - innerPad, mastY + unit * 0.014f, strokePaint)
    strokePaint.strokeWidth = max(1f, unit * 0.002f)
    canvas.drawLine(left + innerPad, mastY + unit * 0.024f, left + cardW - innerPad, mastY + unit * 0.024f, strokePaint)

    // 4. Giant letterpress quotation mark in left gutter
    serifPaint.textSize = unit * 0.145f * fontScale
    serifPaint.color = withAlpha(pal.primary, anim.alpha * 0.82f)
    canvas.drawText("“", left + innerPad * 0.75f, mastY + unit * 0.14f, serifPaint)

    // 5. Multi-line serif quote with staggered physical marker highlight sweeps
    serifPaint.textSize = unit * 0.052f * fontScale
    val textX = left + innerPad + gutterW
    var baselineY = mastY + unit * 0.088f
    val totalLines = lines.size.coerceAtLeast(1)

    for (i in lines.indices) {
        val line = lines[i]
        val lineW = serifPaint.measureText(line)
        val segStart = i.toFloat() / totalLines.toFloat()
        val segEnd = (i + 1).toFloat() / totalLines.toFloat()
        val lineSweep = ((anim.highlightProgress - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)

        if (lineSweep > 0.01f) {
            val hlPadX = unit * 0.012f
            val hlTop = baselineY - serifPaint.textSize * 0.84f
            val hlBot = baselineY + serifPaint.textSize * 0.20f
            val skewY = unit * 0.006f * (0.4f + rough) * (if (i % 2 == 0) 1f else -1f)
            val hlRight = textX + lineW * lineSweep + hlPadX
            pathScratch2.reset()
            pathScratch2.moveTo(textX - hlPadX, hlTop + skewY)
            pathScratch2.lineTo(hlRight, hlTop - skewY * 0.5f)
            pathScratch2.lineTo(hlRight - unit * 0.006f, hlBot + skewY * 0.4f)
            pathScratch2.lineTo(textX - hlPadX + unit * 0.005f, hlBot - skewY)
            pathScratch2.close()
            fillPaint.color = withAlpha(pal.accent, anim.alpha * 0.52f)
            canvas.drawPath(pathScratch2, fillPaint)
        }

        serifPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(line, textX, baselineY, serifPaint)
        baselineY += lineH
    }

    // 6. Broadsheet byline footer
    val footY = top + cardH - innerPad * 0.58f
    strokePaint.color = withAlpha(pal.text, anim.alpha * 0.28f)
    strokePaint.strokeWidth = max(1f, unit * 0.0025f)
    canvas.drawLine(textX, footY - unit * 0.044f, left + cardW - innerPad, footY - unit * 0.044f, strokePaint)

    val attribution = item.subline.ifBlank { item.content.locationLabel.ifBlank { "EDITORIAL DESK" } }
    serifItalicPaint.textSize = unit * 0.034f * fontScale
    serifItalicPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawText(fitEllipsis("— $attribution", serifItalicPaint, maxTextW), textX, footY, serifItalicPaint)
    canvas.restore()
}

/**
 * 4. SPEAKER_LOWER_THIRD — "Architectural Keyline Plate"
 * Swiss-grid broadcast monolith: vertical index spine + sharp chamfered upper name plane extending
 * past a stepped, recessed lower credentials bar with staggered dual-plane entrance.
 */
internal fun NewsCanvasRenderer.drawArchitecturalKeylineLowerThird(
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
    val pad = w * 0.045f
    val maxAvailW = (w - pad * 2f).coerceAtLeast(100f)
    val spineW = unit * 0.022f
    val nameH = unit * 0.092f
    val roleH = unit * 0.062f
    val gapY = unit * 0.006f
    val totalH = nameH + gapY + roleH
    val bottomMargin = h * (if (isPortrait) 0.36f else 0.09f)
    val top = (h - bottomMargin - totalH).coerceAtLeast(h * 0.08f)

    val speakerName = item.headline.ifBlank { "ALEX RIVERA" }.uppercase(Locale.US)
    val speakerRole = item.subline.ifBlank { "Senior Investigative Correspondent" }

    textPaint.textSize = unit * 0.048f * fontScale
    bodyPaint.textSize = unit * 0.032f * fontScale

    val nameTextW = textPaint.measureText(speakerName)
    val roleTextW = bodyPaint.measureText(speakerRole)
    val maxPlateW = (maxAvailW - spineW).coerceAtLeast(1f)
    val namePlateW = (nameTextW + unit * 0.12f).coerceIn(min(unit * 0.34f, maxPlateW), maxPlateW)
    val maxRoleW = (maxPlateW * 0.92f).coerceAtLeast(1f)
    val rolePlateW = (roleTextW + unit * 0.11f).coerceIn(min(unit * 0.28f, maxRoleW), maxRoleW)

    val slidePrimary = anim.slideProgress.coerceIn(0f, 1f)
    val slideSecondary = ((anim.slideProgress - 0.18f) / 0.82f).coerceIn(0f, 1f)
    val chamfer = unit * 0.020f

    // 1. Vertical accent index spine
    fillPaint.color = withAlpha(pal.primary, anim.alpha)
    canvas.drawRect(pad, top, pad + spineW, top + totalH * slidePrimary, fillPaint)
    // Bright top cap indicator on spine
    fillPaint.color = withAlpha(pal.accent, anim.alpha)
    canvas.drawRect(pad, top, pad + spineW, top + unit * 0.020f, fillPaint)

    // 2. Upper name monolith (slides right from spine)
    val plateX = pad + spineW + unit * 0.008f
    canvas.save()
    canvas.clipRect(plateX, top - unit * 0.01f, plateX + namePlateW * slidePrimary + unit * 0.02f, top + nameH + unit * 0.01f)
    buildChamferedPath(pathScratch, plateX, top, plateX + namePlateW, top + nameH, chamferTR = chamfer)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    // Crisp bottom hairline on name plate
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.65f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
    canvas.drawLine(plateX, top + nameH - strokePaint.strokeWidth * 0.5f, plateX + namePlateW, top + nameH - strokePaint.strokeWidth * 0.5f, strokePaint)

    textPaint.color = withAlpha(pal.text, anim.alpha)
    canvas.drawText(
        fitEllipsis(speakerName, textPaint, namePlateW - unit * 0.07f),
        plateX + unit * 0.036f,
        top + nameH * 0.68f,
        textPaint,
    )
    canvas.restore()

    // 3. Stepped recessed lower role bar (offset slightly right & staggered reveal)
    val roleTop = top + nameH + gapY
    val roleX = plateX + unit * 0.016f
    if (slideSecondary > 0.02f) {
        canvas.save()
        canvas.clipRect(roleX, roleTop, roleX + rolePlateW * slideSecondary + unit * 0.02f, roleTop + roleH + unit * 0.01f)
        buildChamferedPath(pathScratch, roleX, roleTop, roleX + rolePlateW, roleTop + roleH, chamferBR = chamfer * 0.85f)
        fillPaint.color = withAlpha(darken(pal.primary, 0.86f), opacity * 0.94f)
        canvas.drawPath(pathScratch, fillPaint)

        bodyPaint.color = withAlpha(contrastInkFor(darken(pal.primary, 0.86f)), anim.alpha)
        canvas.drawText(
            fitEllipsis(speakerRole, bodyPaint, rolePlateW - unit * 0.06f),
            roleX + unit * 0.030f,
            roleTop + roleH * 0.68f,
            bodyPaint,
        )
        canvas.restore()
    }
}

/**
 * 5. STAT_PROOF_CARD — "Oscilloscope / Telemetry Readout"
 * Scientific instrument aesthetic: open corner brackets (`┌ ┐ └ ┘`), subtle coordinate dot-matrix
 * field, giant tabular hero figure with vertical odometer reveal clip, and an 18-segment LED
 * telemetry level meter instead of a generic rounded card.
 */
internal fun NewsCanvasRenderer.drawTelemetryReadoutStat(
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
    val fieldW = w * if (isPortrait) 0.80f else 0.56f
    val fieldH = unit * 0.32f
    val left = (w - fieldW) * 0.5f
    val top = h * if (isPortrait) 0.24f else 0.22f

    // 1. Translucent instrument telemetry field (no rounded pill border)
    fillPaint.color = withAlpha(pal.secondary, opacity * 0.90f)
    canvas.drawRect(left, top, left + fieldW, top + fieldH, fillPaint)

    // Subtle coordinate dot-grid
    val dotStep = (unit * 0.038f).coerceAtLeast(10f)
    fillPaint.color = withAlpha(pal.accent, anim.alpha * 0.14f)
    var gx = left + dotStep * 0.6f
    while (gx < left + fieldW - dotStep * 0.3f) {
        var gy = top + dotStep * 0.6f
        while (gy < top + fieldH - dotStep * 0.3f) {
            canvas.drawCircle(gx, gy, max(1f, unit * 0.0025f), fillPaint)
            gy += dotStep
        }
        gx += dotStep
    }

    // Open technical corner brackets
    drawCornerBrackets(
        canvas = canvas,
        left = left,
        top = top,
        right = left + fieldW,
        bottom = top + fieldH,
        armLen = unit * 0.036f,
        strokeWidth = max(2f, unit * 0.006f),
        color = withAlpha(pal.accentInk, anim.alpha),
    )

    // Top telemetry index tag
    val tag = item.badgeLabel.ifBlank { "VERIFIED METRIC" }.uppercase(Locale.US)
    monoPaint.textSize = unit * 0.026f * fontScale
    monoPaint.letterSpacing = 0.12f
    monoPaint.color = withAlpha(pal.primary, anim.alpha)
    val safeTag = fitEllipsis("■ $tag", monoPaint, fieldW - unit * 0.09f)
    canvas.drawText(safeTag, left + unit * 0.045f, top + unit * 0.046f, monoPaint)
    monoPaint.letterSpacing = 0f

    // 2. Hero tabular figure with vertical reveal clip
    val statText = item.headline.ifBlank { "94.2%" }
    val maxW = (fieldW - unit * 0.09f).coerceAtLeast(40f)
    monoPaint.textSize = unit * 0.105f * fontScale
    val safeStat = fitEllipsis(statText, monoPaint, maxW)
    val statW = monoPaint.measureText(safeStat)
    val statBaseline = top + fieldH * 0.56f

    canvas.save()
    canvas.clipRect(left, statBaseline - monoPaint.textSize, left + fieldW, statBaseline + unit * 0.015f)
    val slideY = (1f - anim.slideProgress) * monoPaint.textSize * 0.75f
    monoPaint.color = withAlpha(pal.text, anim.alpha)
    canvas.drawText(safeStat, left + (fieldW - statW) * 0.5f, statBaseline + slideY, monoPaint)
    canvas.restore()

    // 3. 18-segment LED / telemetry level bar
    val segCount = 18
    val meterLeft = left + unit * 0.048f
    val meterRight = left + fieldW - unit * 0.048f
    val meterW = (meterRight - meterLeft).coerceAtLeast(36f)
    val segGap = unit * 0.008f
    val segW = ((meterW - segGap * (segCount - 1)) / segCount).coerceAtLeast(2f)
    val segH = unit * 0.022f
    val segTop = top + fieldH * 0.65f
    val activeCount = (segCount * anim.slideProgress.coerceIn(0f, 1f)).toInt().coerceIn(0, segCount)

    for (i in 0 until segCount) {
        val sx = meterLeft + i * (segW + segGap)
        val isLit = i < activeCount
        val segColor = when {
            !isLit -> withAlpha(pal.mutedText, anim.alpha * 0.22f)
            i >= segCount - 3 -> withAlpha(pal.primary, anim.alpha)
            else -> withAlpha(pal.accentInk, anim.alpha)
        }
        fillPaint.color = segColor
        canvas.drawRect(sx, segTop, sx + segW, segTop + segH, fillPaint)
    }

    // 4. Verified caption below meter
    val label = item.subline.ifBlank { "Studio Telemetry Verification" }
    bodyPaint.textSize = unit * 0.034f * fontScale
    bodyPaint.color = withAlpha(pal.mutedText, anim.alpha)
    val safeLabel = fitEllipsis(label, bodyPaint, maxW)
    canvas.drawText(safeLabel, left + (fieldW - bodyPaint.measureText(safeLabel)) * 0.5f, top + fieldH * 0.89f, bodyPaint)
}

/**
 * 6. DATA_TICKER_DESK — "LED Matrix Exchange Ribbon"
 * Full-bleed anodized dark aluminum exchange rail with subtle pixel-column matrix lines,
 * hard-angled trapezoidal badge housing, pulsing status diode, and individually colored
 * UP/DOWN/NEUTRAL trend items.
 */
internal fun NewsCanvasRenderer.drawLedMatrixExchangeRibbon(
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
    val barH = unit * 0.096f
    val top = (h - barH - h * (if (isPortrait) 0.34f else 0.036f)).coerceAtLeast(h * 0.08f)

    // 1. Edge-to-edge dark exchange rail
    fillPaint.color = withAlpha(darken(pal.secondary, 0.85f), opacity)
    canvas.drawRect(0f, top, w, top + barH, fillPaint)

    // Subtle LED matrix vertical column lines
    strokePaint.color = withAlpha(Color.WHITE, anim.alpha * 0.05f)
    strokePaint.strokeWidth = 1f
    val colStep = (unit * 0.020f).coerceAtLeast(6f)
    var cx = 0f
    while (cx < w) {
        canvas.drawLine(cx, top, cx, top + barH, strokePaint)
        cx += colStep
    }

    // Top & bottom metallic rail hairlines
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.70f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
    canvas.drawLine(0f, top, w, top, strokePaint)
    strokePaint.color = withAlpha(pal.primary, anim.alpha * 0.60f)
    canvas.drawLine(0f, top + barH, w, top + barH, strokePaint)

    // 2. Angled trapezoidal badge housing on left
    textPaint.textSize = unit * 0.034f * fontScale
    textPaint.letterSpacing = 0.08f
    val maxBadgeW = (w * 0.38f).coerceAtLeast(48f)
    val badge = fitEllipsis(item.badgeLabel.ifBlank { "MARKETS" }.uppercase(Locale.US), textPaint, (maxBadgeW - unit * 0.09f).coerceAtLeast(24f))
    val badgeW = (textPaint.measureText(badge) + unit * 0.10f).coerceAtMost(maxBadgeW)
    val slant = unit * 0.026f

    pathScratch.reset()
    pathScratch.moveTo(0f, top)
    pathScratch.lineTo(badgeW + slant, top)
    pathScratch.lineTo(badgeW, top + barH)
    pathScratch.lineTo(0f, top + barH)
    pathScratch.close()
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawPath(pathScratch, fillPaint)

    // Pulsing LED diode inside badge
    val pulse = 0.45f + 0.55f * abs(sin(anim.elapsedSec * 4.5f))
    fillPaint.color = withAlpha(pal.accent, anim.alpha * pulse)
    canvas.drawRect(unit * 0.024f, top + barH * 0.34f, unit * 0.042f, top + barH * 0.66f, fillPaint)

    textPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(badge, unit * 0.056f, top + barH * 0.65f, textPaint)
    textPaint.letterSpacing = 0f

    // 3. Scrolling exchange items (with individual UP/DOWN color coding when tickerItems present)
    val clipLeft = badgeW + slant + unit * 0.012f
    val clipRight = w - unit * 0.016f
    if (clipRight <= clipLeft + 16f) return

    monoPaint.textSize = unit * 0.034f * fontScale
    val baselineY = top + barH * 0.65f
    val scaledSpeed = item.motion.tickerSpeedPxPerSec.coerceIn(30f, 320f) * (unit / 360f)

    canvas.save()
    canvas.clipRect(clipLeft, top, clipRight, top + barH)

    if (item.content.tickerItems.isNotEmpty()) {
        val gap = unit * 0.065f
        val chipPadX = unit * 0.022f
        val chipH = barH * 0.68f
        val chipTop = top + (barH - chipH) * 0.5f

        val sepText = " ${item.content.tickerSeparator.ifBlank { "//" }}"
        val sepPad = unit * 0.01f
        val sepW = if (!item.content.tickerChipMode) sepPad + monoPaint.measureText(sepText) else 0f

        var cycleW = 0f
        for (ti in item.content.tickerItems) {
            val labelW = monoPaint.measureText(ti.text)
            val deltaStr = formatDelta(ti.delta, ti.trend)
            val deltaW = if (deltaStr.isNotEmpty()) monoPaint.measureText(" $deltaStr") else 0f
            cycleW += labelW + deltaW + (if (item.content.tickerChipMode) chipPadX * 2f else 0f) + sepW + gap
        }
        cycleW = cycleW.coerceAtLeast(1f)
        val scrollPx = (anim.elapsedSec * scaledSpeed) % cycleW
        var drawX = clipLeft + unit * 0.02f - scrollPx

        while (drawX < clipRight) {
            var itemX = drawX
            for (ti in item.content.tickerItems) {
                val deltaStr = formatDelta(ti.delta, ti.trend)
                val labelW = monoPaint.measureText(ti.text)
                val deltaW = if (deltaStr.isNotEmpty()) monoPaint.measureText(" $deltaStr") else 0f
                val totalItemW = labelW + deltaW + (if (item.content.tickerChipMode) chipPadX * 2f else 0f)

                if (itemX + totalItemW + sepW > clipLeft && itemX < clipRight) {
                    if (item.content.tickerChipMode) {
                        fillPaint.color = withAlpha(lighten(pal.secondary, 0.14f), opacity * 0.9f)
                        canvas.drawRect(itemX, chipTop, itemX + totalItemW, chipTop + chipH, fillPaint)
                    }
                    val textStartX = if (item.content.tickerChipMode) itemX + chipPadX else itemX
                    monoPaint.color = withAlpha(pal.text, anim.alpha)
                    canvas.drawText(ti.text, textStartX, baselineY, monoPaint)

                    if (deltaStr.isNotEmpty()) {
                        monoPaint.color = withAlpha(trendColor(ti.trend, pal.accent), anim.alpha)
                        canvas.drawText(" $deltaStr", textStartX + labelW, baselineY, monoPaint)
                    }
                    if (!item.content.tickerChipMode) {
                        monoPaint.color = withAlpha(pal.mutedText, anim.alpha * 0.55f)
                        canvas.drawText(sepText, textStartX + labelW + deltaW + sepPad, baselineY, monoPaint)
                    }
                }
                itemX += totalItemW + sepW + gap
            }
            drawX += cycleW
        }
    } else {
        val content = buildTickerString(item)
        val tw = monoPaint.measureText(content).coerceAtLeast(1f)
        val cycle = tw + unit * 0.16f
        val scrollPx = (anim.elapsedSec * scaledSpeed) % cycle
        monoPaint.color = withAlpha(pal.text, anim.alpha)
        var x = clipLeft + unit * 0.02f - scrollPx
        while (x < clipRight) {
            canvas.drawText(content, x, baselineY, monoPaint)
            x += cycle
        }
    }
    canvas.restore()
}

private fun formatDelta(delta: String, trend: TrendDirection): String {
    if (delta.isBlank()) return ""
    return when (trend) {
        TrendDirection.UP -> "▲$delta"
        TrendDirection.DOWN -> "▼$delta"
        TrendDirection.NEUTRAL -> delta
    }
}

private fun trendColor(trend: TrendDirection, fallback: Int): Int = when (trend) {
    TrendDirection.UP -> 0xFF22C55E.toInt()
    TrendDirection.DOWN -> 0xFFEF4444.toInt()
    TrendDirection.NEUTRAL -> fallback
}

/**
 * 7. LIVE_BUG_CLOCK — "Broadcast Tally Lamp & SMPTE Timecode"
 * Control-room camera tally hardware: sharp chamfered metallic bezel, recessed glowing tally LED
 * with concentric ring, tabular HH:MM:SS live clock, and hairline-separated location callout.
 */
internal fun NewsCanvasRenderer.drawBroadcastTallyLampClock(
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
    val margin = unit * 0.044f
    val pillH = unit * 0.080f
    val chamfer = unit * 0.016f
    val label = item.badgeLabel.ifBlank { "ON AIR" }.uppercase(Locale.US)
    val clockStr = resolveClockString(item, anim.elapsedSec, includeSeconds = true)
    val loc = item.content.locationLabel.ifBlank { item.headline }.uppercase(Locale.US).take(16)

    textPaint.textSize = unit * 0.032f * fontScale
    textPaint.letterSpacing = 0.08f
    monoPaint.textSize = unit * 0.032f * fontScale
    val maxBugW = (w - margin * 2f).coerceAtLeast(70f)

    val safeLabel = fitEllipsis(label, textPaint, (maxBugW * 0.38f).coerceAtLeast(28f))
    val tallyPad = if (item.content.showLiveDot) unit * 0.095f else unit * 0.060f
    val liveW = (textPaint.measureText(safeLabel) + tallyPad).coerceAtMost(maxBugW * 0.52f)

    val rightRaw = when {
        loc.isNotEmpty() && clockStr.isNotEmpty() -> "$loc  |  $clockStr"
        clockStr.isNotEmpty() -> clockStr
        else -> loc
    }
    val availRight = (maxBugW - liveW - unit * 0.05f).coerceAtLeast(0f)
    val rightText = if (availRight > 24f) fitEllipsis(rightRaw, monoPaint, availRight) else ""
    val rightW = if (rightText.isNotEmpty()) monoPaint.measureText(rightText) + unit * 0.056f else 0f
    val totalW = (liveW + rightW).coerceAtMost(maxBugW)

    val left = when (item.motion.corner) {
        NewsCorner.TOP_LEFT, NewsCorner.BOTTOM_LEFT -> margin
        NewsCorner.TOP_RIGHT, NewsCorner.BOTTOM_RIGHT -> (w - margin - totalW).coerceAtLeast(margin)
    }
    val top = when (item.motion.corner) {
        NewsCorner.TOP_LEFT, NewsCorner.TOP_RIGHT -> margin
        NewsCorner.BOTTOM_LEFT, NewsCorner.BOTTOM_RIGHT -> (h - margin - pillH).coerceAtLeast(margin)
    }

    // 1. Hardware chassis bezel
    buildChamferedPath(pathScratch, left, top, left + totalW, top + pillH, chamferTL = chamfer, chamferBR = chamfer)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)
    strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.45f)
    strokePaint.strokeWidth = max(1f, unit * 0.0028f)
    canvas.drawPath(pathScratch, strokePaint)

    // 2. Tally lamp housing on left
    buildChamferedPath(pathScratch2, left, top, left + liveW, top + pillH, chamferTL = chamfer)
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawPath(pathScratch2, fillPaint)

    if (item.content.showLiveDot) {
        val pulse = 0.45f + 0.55f * abs(sin(anim.elapsedSec * 4.0f))
        val dotInk = contrastInkFor(pal.primary)
        val dotX = left + unit * 0.036f
        val dotY = top + pillH * 0.50f
        strokePaint.color = withAlpha(dotInk, anim.alpha * 0.55f * pulse)
        strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
        canvas.drawCircle(dotX, dotY, unit * 0.017f, strokePaint)
        fillPaint.color = withAlpha(dotInk, anim.alpha * (0.65f + 0.35f * pulse))
        canvas.drawCircle(dotX, dotY, unit * 0.009f, fillPaint)
    }

    val labelX = left + if (item.content.showLiveDot) unit * 0.064f else unit * 0.028f
    textPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(safeLabel, labelX, top + pillH * 0.67f, textPaint)
    textPaint.letterSpacing = 0f

    if (rightText.isNotEmpty()) {
        monoPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(rightText, left + liveW + unit * 0.028f, top + pillH * 0.67f, monoPaint)
    }
}

/**
 * 8. OTS_TOPIC_CARD — "Angled Over-the-Shoulder Monitor Frame"
 * Studio OTS monitor box with 3D offset depth backing plate, chamfered signal bezel, slanted
 * broadcast header stripes, multi-line wrapped topic brief, and viewfinder registration ticks.
 */
internal fun NewsCanvasRenderer.drawStudioMonitorOtsCard(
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
    val cardW = w * if (isPortrait) 0.54f else 0.34f
    val cardH = unit * 0.34f
    val margin = w * 0.042f
    val left = when (item.motion.corner) {
        NewsCorner.TOP_LEFT, NewsCorner.BOTTOM_LEFT -> margin
        else -> (w - margin - cardW).coerceAtLeast(margin)
    }
    val top = when (item.motion.corner) {
        NewsCorner.TOP_LEFT, NewsCorner.TOP_RIGHT -> h * 0.09f
        NewsCorner.BOTTOM_LEFT, NewsCorner.BOTTOM_RIGHT -> (h - h * 0.09f - cardH).coerceAtLeast(h * 0.09f)
    }

    val chamfer = unit * 0.026f
    val depthOffset = unit * 0.016f

    // 1. Offset 3D studio monitor backplate
    buildChamferedPath(
        pathScratch,
        left + depthOffset,
        top + depthOffset,
        left + cardW + depthOffset,
        top + cardH + depthOffset,
        chamferTR = chamfer,
        chamferBL = chamfer,
    )
    fillPaint.color = withAlpha(pal.primary, anim.alpha * 0.35f)
    canvas.drawPath(pathScratch, fillPaint)

    // 2. Main cut-corner monitor shell
    buildChamferedPath(pathScratch, left, top, left + cardW, top + cardH, chamferTR = chamfer, chamferBL = chamfer)
    fillPaint.color = withAlpha(pal.secondary, opacity)
    canvas.drawPath(pathScratch, fillPaint)
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.72f)
    strokePaint.strokeWidth = max(1.4f, unit * 0.004f)
    canvas.drawPath(pathScratch, strokePaint)

    // 3. Top signal header with slanted broadcast stripes
    val headerH = unit * 0.068f
    canvas.save()
    canvas.clipPath(pathScratch)
    fillPaint.color = withAlpha(pal.primary, opacity)
    canvas.drawRect(left, top, left + cardW, top + headerH, fillPaint)
    drawDiagonalStripes(
        canvas,
        left + cardW * 0.62f,
        top,
        left + cardW,
        top + headerH,
        stripeWidth = unit * 0.012f,
        gap = unit * 0.012f,
        color = withAlpha(Color.BLACK, anim.alpha * 0.25f),
    )

    val pad = unit * 0.032f
    val maxW = (cardW - pad * 2f).coerceAtLeast(40f)
    monoPaint.textSize = unit * 0.028f * fontScale
    monoPaint.letterSpacing = 0.10f
    monoPaint.color = withAlpha(contrastInkFor(pal.primary), anim.alpha)
    canvas.drawText(
        fitEllipsis(item.badgeLabel.ifBlank { "TOPIC BRIEF" }.uppercase(Locale.US), monoPaint, maxW * 0.72f),
        left + pad,
        top + headerH * 0.68f,
        monoPaint,
    )
    monoPaint.letterSpacing = 0f

    // 4. Multi-line wrapped topic headline
    textPaint.textSize = unit * 0.044f * fontScale
    textPaint.color = withAlpha(pal.text, anim.alpha)
    val lines = wrapLines(item.headline.ifBlank { "KEY STORY DEVELOPING" }, textPaint, maxW, 2)
    var curY = top + headerH + unit * 0.062f
    for (line in lines) {
        canvas.drawText(line, left + pad, curY, textPaint)
        curY += textPaint.textSize * 1.24f
    }

    // Crisp hairline divider + subline deck
    val ruleY = top + cardH - unit * 0.072f
    strokePaint.color = withAlpha(pal.mutedText, anim.alpha * 0.35f)
    strokePaint.strokeWidth = max(1f, unit * 0.0025f)
    canvas.drawLine(left + pad, ruleY, left + cardW - pad, ruleY, strokePaint)

    val sub = item.subline.ifBlank { item.content.locationLabel }
    if (sub.isNotBlank()) {
        bodyPaint.textSize = unit * 0.030f * fontScale
        bodyPaint.color = withAlpha(pal.accentInk, anim.alpha)
        canvas.drawText(fitEllipsis(sub, bodyPaint, maxW), left + pad, top + cardH - unit * 0.028f, bodyPaint)
    }
    canvas.restore()

    // Viewfinder registration crosshair tick at outer top-left
    val tick = unit * 0.014f
    strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.85f)
    strokePaint.strokeWidth = max(1.2f, unit * 0.003f)
    canvas.drawLine(left - tick * 1.4f, top, left - tick * 0.3f, top, strokePaint)
    canvas.drawLine(left, top - tick * 1.4f, left, top - tick * 0.3f, strokePaint)
}
