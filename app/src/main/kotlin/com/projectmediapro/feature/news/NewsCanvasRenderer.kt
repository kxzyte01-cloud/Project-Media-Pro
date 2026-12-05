package com.projectmediapro.feature.news

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.projectmediapro.core.model.NewsAnimState
import com.projectmediapro.core.model.NewsCalloutMode
import com.projectmediapro.core.model.NewsClockMode
import com.projectmediapro.core.model.NewsCorner
import com.projectmediapro.core.model.NewsMotionStyle
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsOverlayLayout
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.NewsThemeVariant
import com.projectmediapro.core.model.TrendDirection
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Shared broadcast-grade Android Canvas renderer for all 15 [NewsTemplateId] graphics.
 * Used identically by live editor preview, NewsStudioSheet live preview stage, and
 * [com.projectmediapro.app.data.export.ExportOverlayCompositor] so preview == export 1:1.
 */
class NewsCanvasRenderer {

    private data class Palette(
        val primary: Int,
        val secondary: Int,
        val text: Int,
        val accent: Int,
        val mutedText: Int,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val serifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    private val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val rectScratch = RectF()
    private val rectScratch2 = RectF()
    private val pathScratch = Path()

    /** Draws every visible news overlay at [positionMs]. Returns true if anything was drawn. */
    fun drawAll(
        canvas: Canvas,
        overlays: List<NewsOverlayItem>,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        captionsActive: Boolean = false,
    ): Boolean {
        if (overlays.isEmpty() || widthPx <= 0 || heightPx <= 0) return false
        val isPortrait = heightPx > widthPx
        var drewAny = false
        for (item in overlays) {
            if (NewsOverlayLayout.shouldSuppressOverlay(item, isPortrait, captionsActive)) continue
            val anim = NewsOverlayLayout.evaluateAnimation(item, positionMs)
            if (!anim.visible) continue
            drawItem(canvas, item, anim, widthPx.toFloat(), heightPx.toFloat(), isPortrait)
            drewAny = true
        }
        return drewAny
    }

    /** Draws a single overlay with an explicit [NewsAnimState] (used by live template preview). */
    fun drawSingle(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        widthPx: Int,
        heightPx: Int,
    ) {
        if (!anim.visible || widthPx <= 0 || heightPx <= 0) return
        drawItem(canvas, item, anim, widthPx.toFloat(), heightPx.toFloat(), heightPx > widthPx)
    }

    private fun drawItem(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        w: Float,
        h: Float,
        isPortrait: Boolean,
    ) {
        val pal = resolvePalette(item)
        val unit = min(w, h)
        val fontScale = item.style.fontScale.coerceIn(0.75f, 1.5f)
        val opacity = item.style.backgroundOpacity.coerceIn(0.2f, 1f) * anim.alpha
        val radius = (item.style.cornerRadiusDp.coerceIn(0f, 24f) / 360f) * unit

        canvas.save()
        applyMotionTransform(canvas, item, anim, w, h)

        when (item.templateId) {
            NewsTemplateId.BREAKING_DESK_16_9 -> drawBreakingDesk(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius, isPortrait)
            NewsTemplateId.BREAKING_SHORTS_9_16 -> drawBreakingShorts(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.EDITORIAL_QUOTE_CARD -> drawEditorialQuote(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.SPEAKER_LOWER_THIRD -> drawSpeakerLowerThird(canvas, item, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.STAT_PROOF_CARD -> drawStatProof(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.DATA_TICKER_DESK -> drawDataTicker(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.LIVE_BUG_CLOCK -> drawLiveBugClock(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.OTS_TOPIC_CARD -> drawOtsTopicCard(canvas, item, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.STINGER_WIPE -> drawStingerWipe(canvas, item, anim, pal, w, h, unit, fontScale)
            NewsTemplateId.CALLOUT_ANNOTATOR -> drawCalloutAnnotator(canvas, item, anim, pal, w, h, unit)
            NewsTemplateId.SOURCE_ARCHIVE_HUD -> drawSourceArchiveHud(canvas, item, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.DUAL_BOX_SPLIT -> drawDualBoxSplit(canvas, item, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.ARTICLE_PUSH_IN_25D -> drawArticlePushIn(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.TIMELINE_SCRUBBER -> drawTimelineScrubber(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
            NewsTemplateId.L_BAR_STUDIO_FRAME -> drawLBarStudioFrame(canvas, item, pal, w, h, unit, fontScale, opacity, radius)
        }

        canvas.restore()
    }

    private fun applyMotionTransform(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        w: Float,
        h: Float,
    ) {
        val inv = (1f - anim.slideProgress).coerceIn(0f, 1f)
        when (item.motion.inOutStyle) {
            NewsMotionStyle.SLIDE -> canvas.translate(0f, inv * h * 0.06f)
            NewsMotionStyle.WIPE -> {
                val clipW = (w * anim.slideProgress).coerceAtLeast(1f)
                if (item.content.wipeRightToLeft) {
                    canvas.clipRect(w - clipW, 0f, w, h)
                } else {
                    canvas.clipRect(0f, 0f, clipW, h)
                }
            }
            NewsMotionStyle.POP -> {
                val s = 0.88f + 0.12f * anim.slideProgress
                canvas.scale(s, s, w * 0.5f, h * 0.5f)
            }
            NewsMotionStyle.FADE, NewsMotionStyle.NONE -> Unit
        }
    }

    private fun drawBreakingDesk(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
        isPortrait: Boolean,
    ) {
        val pad = w * 0.04f
        val barH = unit * if (isPortrait) 0.24f else 0.20f
        val tickerH = unit * 0.065f
        val bottom = h - h * 0.05f
        val top = bottom - barH - tickerH

        // Top badge row: BREAKING + LIVE + Location
        val badgeH = unit * 0.068f
        val badgeTop = top - badgeH * 0.85f
        val tab1Raw = item.badgeLabel.ifBlank { item.content.tab1Label.ifBlank { "BREAKING" } }.uppercase(Locale.US)
        textPaint.textSize = unit * 0.036f * fontScale
        val maxTab1W = (w - pad * 2f) * 0.52f
        val tab1 = fitEllipsis(tab1Raw, textPaint, (maxTab1W - unit * 0.08f).coerceAtLeast(24f))
        val tab1W = (textPaint.measureText(tab1) + unit * 0.08f).coerceAtMost(maxTab1W)
        rectScratch.set(pad, badgeTop, pad + tab1W, badgeTop + badgeH)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 0.6f, radius * 0.6f, fillPaint)
        textPaint.color = withAlpha(Color.WHITE, anim.alpha)
        canvas.drawText(tab1, pad + unit * 0.04f, badgeTop + badgeH * 0.70f, textPaint)

        // Pulsing LIVE pill
        if (item.content.showLiveDot) {
            val pulse = 0.65f + 0.35f * sin(anim.elapsedSec * 5f)
            val liveX = pad + tab1W + unit * 0.02f
            val liveText = item.content.tab2Label.ifBlank { "LIVE" }.uppercase(Locale.US)
            val liveW = textPaint.measureText(liveText) + unit * 0.09f
            rectScratch.set(liveX, badgeTop, liveX + liveW, badgeTop + badgeH)
            fillPaint.color = withAlpha(pal.secondary, opacity)
            canvas.drawRoundRect(rectScratch, radius * 0.6f, radius * 0.6f, fillPaint)
            fillPaint.color = withAlpha(0xFFEF4444.toInt(), anim.alpha * pulse)
            canvas.drawCircle(liveX + unit * 0.032f, badgeTop + badgeH * 0.5f, unit * 0.013f, fillPaint)
            textPaint.color = withAlpha(pal.text, anim.alpha)
            canvas.drawText(liveText, liveX + unit * 0.055f, badgeTop + badgeH * 0.70f, textPaint)
        }

        // Main headline bar with subtle broadcast gradient
        rectScratch.set(pad, top, w - pad, top + barH)
        fillPaint.shader = LinearGradient(
            pad, top, w - pad, top + barH,
            withAlpha(pal.secondary, opacity),
            withAlpha(darken(pal.secondary, 0.78f), opacity),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(rectScratch, radius, radius, fillPaint)
        fillPaint.shader = null

        // Left crimson accent stripe
        rectScratch2.set(pad, top, pad + unit * 0.018f, top + barH)
        fillPaint.color = withAlpha(pal.primary, anim.alpha)
        canvas.drawRoundRect(rectScratch2, radius * 0.4f, radius * 0.4f, fillPaint)

        // Headline & Subline
        val textX = pad + unit * 0.048f
        val maxTextW = (w - pad * 2f - unit * 0.08f).coerceAtLeast(40f)
        textPaint.textSize = unit * 0.056f * fontScale
        textPaint.color = withAlpha(pal.text, anim.alpha)
        val headline = fitEllipsis(item.headline.ifBlank { "BREAKING NEWS UPDATE" }, textPaint, maxTextW)
        canvas.drawText(headline, textX, top + barH * 0.48f, textPaint)

        val sub = item.subline.ifBlank { item.content.locationLabel }
        if (sub.isNotBlank()) {
            bodyPaint.textSize = unit * 0.036f * fontScale
            bodyPaint.color = withAlpha(pal.accent, anim.alpha)
            canvas.drawText(fitEllipsis(sub, bodyPaint, maxTextW), textX, top + barH * 0.80f, bodyPaint)
        }

        // Bottom scrolling ticker strip
        val tickerTop = top + barH + unit * 0.008f
        rectScratch.set(pad, tickerTop, w - pad, tickerTop + tickerH)
        fillPaint.color = withAlpha(pal.primary, opacity * 0.92f)
        canvas.drawRoundRect(rectScratch, radius * 0.5f, radius * 0.5f, fillPaint)

        val tickerStr = buildTickerString(item)
        bodyPaint.textSize = unit * 0.032f * fontScale
        bodyPaint.color = withAlpha(Color.WHITE, anim.alpha)
        canvas.save()
        canvas.clipRect(pad + unit * 0.02f, tickerTop, w - pad - unit * 0.02f, tickerTop + tickerH)
        val textW = bodyPaint.measureText(tickerStr).coerceAtLeast(1f)
        val gap = unit * 0.16f
        val cycle = textW + gap
        val scaledSpeed = item.motion.tickerSpeedPxPerSec.coerceIn(30f, 320f) * (unit / 360f)
        val scrollPx = (anim.elapsedSec * scaledSpeed) % cycle
        var drawX = pad + unit * 0.03f - scrollPx
        while (drawX < w - pad) {
            canvas.drawText(tickerStr, drawX, tickerTop + tickerH * 0.68f, bodyPaint)
            drawX += cycle
        }
        canvas.restore()
    }

    private fun drawBreakingShorts(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val pad = w * 0.06f
        val top = h * 0.09f
        val cardH = unit * 0.25f

        // Centered breaking pill
        textPaint.textSize = unit * 0.038f * fontScale
        val maxPillW = (w - pad * 2f).coerceAtLeast(48f)
        val pillText = fitEllipsis(item.badgeLabel.ifBlank { "BREAKING NEWS" }.uppercase(Locale.US), textPaint, (maxPillW - unit * 0.10f).coerceAtLeast(24f))
        val pillW = (textPaint.measureText(pillText) + unit * 0.10f).coerceAtMost(maxPillW)
        val pillH = unit * 0.072f
        val pillLeft = (w - pillW) * 0.5f
        rectScratch.set(pillLeft, top, pillLeft + pillW, top + pillH)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch, pillH * 0.5f, pillH * 0.5f, fillPaint)
        textPaint.color = withAlpha(Color.WHITE, anim.alpha)
        val pillTx = pillLeft + (pillW - textPaint.measureText(pillText)) * 0.5f
        canvas.drawText(pillText, pillTx, top + pillH * 0.68f, textPaint)

        // Impact card
        val cardTop = top + pillH + unit * 0.022f
        rectScratch.set(pad, cardTop, w - pad, cardTop + cardH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 1.2f, radius * 1.2f, fillPaint)

        strokePaint.color = withAlpha(pal.accent, anim.alpha * 0.85f)
        strokePaint.strokeWidth = unit * 0.007f
        canvas.drawRoundRect(rectScratch, radius * 1.2f, radius * 1.2f, strokePaint)

        val maxW = (w - pad * 2f - unit * 0.08f).coerceAtLeast(40f)
        textPaint.textSize = unit * 0.058f * fontScale
        textPaint.color = withAlpha(pal.text, anim.alpha)
        val head = fitEllipsis(item.headline.ifBlank { "MAJOR STORY DEVELOPING" }, textPaint, maxW)
        canvas.drawText(head, pad + (w - pad * 2f - textPaint.measureText(head)) * 0.5f, cardTop + cardH * 0.46f, textPaint)

        if (item.subline.isNotBlank()) {
            bodyPaint.textSize = unit * 0.038f * fontScale
            bodyPaint.color = withAlpha(pal.mutedText, anim.alpha)
            val sub = fitEllipsis(item.subline, bodyPaint, maxW)
            canvas.drawText(sub, pad + (w - pad * 2f - bodyPaint.measureText(sub)) * 0.5f, cardTop + cardH * 0.78f, bodyPaint)
        }
    }

    private fun drawEditorialQuote(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val cardW = w * 0.82f
        val cardH = unit * 0.34f
        val left = (w - cardW) * 0.5f
        val top = h * 0.28f

        // Soft drop shadow
        rectScratch.set(left + unit * 0.012f, top + unit * 0.016f, left + cardW + unit * 0.012f, top + cardH + unit * 0.016f)
        fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.36f)
        canvas.drawRoundRect(rectScratch, radius * 1.2f, radius * 1.2f, fillPaint)

        // Editorial paper card
        rectScratch.set(left, top, left + cardW, top + cardH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 1.2f, radius * 1.2f, fillPaint)

        // Top editorial masthead bar
        rectScratch2.set(left, top, left + cardW, top + unit * 0.022f)
        fillPaint.color = withAlpha(pal.primary, anim.alpha)
        canvas.drawRoundRect(rectScratch2, radius * 0.5f, radius * 0.5f, fillPaint)

        // Animated highlighter sweep behind quote
        val innerPad = unit * 0.055f
        val maxW = (cardW - innerPad * 2f).coerceAtLeast(40f)
        serifPaint.textSize = unit * 0.054f * fontScale
        val quote = fitEllipsis("\"${item.headline.ifBlank { "Editorial highlight quote." }}\"", serifPaint, maxW)
        val quoteW = serifPaint.measureText(quote)
        val hlW = quoteW * anim.highlightProgress
        val hlY = top + cardH * 0.40f
        rectScratch2.set(left + innerPad - unit * 0.01f, hlY - unit * 0.048f, left + innerPad + hlW + unit * 0.01f, hlY + unit * 0.014f)
        fillPaint.color = withAlpha(pal.accent, anim.alpha * 0.55f)
        canvas.drawRoundRect(rectScratch2, unit * 0.012f, unit * 0.012f, fillPaint)

        serifPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.drawText(quote, left + innerPad, hlY, serifPaint)

        val attribution = item.subline.ifBlank { item.badgeLabel.ifBlank { "SOURCE REPORT" } }
        bodyPaint.textSize = unit * 0.036f * fontScale
        bodyPaint.color = withAlpha(pal.primary, anim.alpha)
        canvas.drawText("— ${fitEllipsis(attribution, bodyPaint, maxW)}", left + innerPad, top + cardH * 0.78f, bodyPaint)
    }

    private fun drawSpeakerLowerThird(
        canvas: Canvas,
        item: NewsOverlayItem,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val pad = w * 0.05f
        val cardW = (w * 0.58f).coerceAtLeast(unit * 0.55f).coerceAtMost(w - pad * 2f)
        val cardH = unit * 0.16f
        val top = h - h * 0.10f - cardH

        rectScratch.set(pad, top, pad + cardW, top + cardH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius, radius, fillPaint)

        // Vertical broadcast bar
        rectScratch2.set(pad, top, pad + unit * 0.02f, top + cardH)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch2, radius * 0.4f, radius * 0.4f, fillPaint)

        val tx = pad + unit * 0.05f
        val maxW = (cardW - unit * 0.08f).coerceAtLeast(40f)
        textPaint.textSize = unit * 0.052f * fontScale
        textPaint.color = withAlpha(pal.text, opacity)
        canvas.drawText(fitEllipsis(item.headline.ifBlank { "Anchor Name" }, textPaint, maxW), tx, top + cardH * 0.46f, textPaint)

        bodyPaint.textSize = unit * 0.034f * fontScale
        bodyPaint.color = withAlpha(pal.accent, opacity)
        canvas.drawText(fitEllipsis(item.subline.ifBlank { "Senior Correspondent" }, bodyPaint, maxW), tx, top + cardH * 0.78f, bodyPaint)
    }

    private fun drawStatProof(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val cardW = w * 0.62f
        val cardH = unit * 0.28f
        val left = (w - cardW) * 0.5f
        val top = h * 0.24f

        rectScratch.set(left, top, left + cardW, top + cardH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 1.2f, radius * 1.2f, fillPaint)

        // Animated progress underline
        val barW = (cardW - unit * 0.08f) * anim.slideProgress
        rectScratch2.set(left + unit * 0.04f, top + cardH - unit * 0.025f, left + unit * 0.04f + barW, top + cardH - unit * 0.012f)
        fillPaint.color = withAlpha(pal.accent, anim.alpha)
        canvas.drawRoundRect(rectScratch2, unit * 0.006f, unit * 0.006f, fillPaint)

        val maxW = (cardW - unit * 0.08f).coerceAtLeast(40f)
        textPaint.textSize = unit * 0.095f * fontScale
        textPaint.color = withAlpha(pal.accent, anim.alpha)
        val stat = fitEllipsis(item.headline.ifBlank { "94.2%" }, textPaint, maxW)
        canvas.drawText(stat, left + (cardW - textPaint.measureText(stat)) * 0.5f, top + cardH * 0.50f, textPaint)

        bodyPaint.textSize = unit * 0.038f * fontScale
        bodyPaint.color = withAlpha(pal.text, anim.alpha)
        val label = fitEllipsis(item.subline.ifBlank { "Verified studio metric" }, bodyPaint, maxW)
        canvas.drawText(label, left + (cardW - bodyPaint.measureText(label)) * 0.5f, top + cardH * 0.78f, bodyPaint)
    }

    private fun drawDataTicker(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val barH = unit * 0.095f
        val top = h - barH - h * 0.04f
        val pad = w * 0.03f
        rectScratch.set(pad, top, w - pad, top + barH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 0.7f, radius * 0.7f, fillPaint)

        textPaint.textSize = unit * 0.036f * fontScale
        val maxBadgeW = ((w - pad * 2f) * 0.42f).coerceAtLeast(36f)
        val badge = fitEllipsis(item.badgeLabel.ifBlank { "MARKETS" }.uppercase(Locale.US), textPaint, (maxBadgeW - unit * 0.06f).coerceAtLeast(20f))
        val badgeW = (textPaint.measureText(badge) + unit * 0.06f).coerceAtMost(maxBadgeW)
        rectScratch2.set(pad, top, pad + badgeW, top + barH)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch2, radius * 0.7f, radius * 0.7f, fillPaint)
        textPaint.color = withAlpha(Color.WHITE, anim.alpha)
        canvas.drawText(badge, pad + unit * 0.035f, top + barH * 0.65f, textPaint)

        val content = buildTickerString(item)
        monoPaint.textSize = unit * 0.035f * fontScale
        monoPaint.color = withAlpha(pal.text, anim.alpha)
        canvas.save()
        canvas.clipRect(pad + badgeW + unit * 0.02f, top, w - pad - unit * 0.02f, top + barH)
        val tw = monoPaint.measureText(content).coerceAtLeast(1f)
        val cycle = tw + unit * 0.16f
        val scaledSpeed = item.motion.tickerSpeedPxPerSec.coerceIn(30f, 320f) * (unit / 360f)
        val scrollPx = (anim.elapsedSec * scaledSpeed) % cycle
        var x = pad + badgeW + unit * 0.03f - scrollPx
        while (x < w - pad) {
            canvas.drawText(content, x, top + barH * 0.65f, monoPaint)
            x += cycle
        }
        canvas.restore()
    }

    private fun drawLiveBugClock(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val margin = unit * 0.05f
        val pillH = unit * 0.082f
        val label = item.badgeLabel.ifBlank { "LIVE" }.uppercase(Locale.US)
        val clockStr = resolveClockString(item, anim.elapsedSec)
        val loc = item.content.locationLabel.ifBlank { item.headline }.take(18)

        textPaint.textSize = unit * 0.036f * fontScale
        monoPaint.textSize = unit * 0.034f * fontScale
        val maxBugW = (w - margin * 2f).coerceAtLeast(60f)
        val safeLabel = fitEllipsis(label, textPaint, (maxBugW * 0.40f).coerceAtLeast(24f))
        val liveW = (textPaint.measureText(safeLabel) + unit * 0.09f).coerceAtMost(maxBugW * 0.55f)
        val rightRaw = if (clockStr.isNotEmpty() && loc.isNotEmpty()) "$loc  $clockStr" else (clockStr.ifEmpty { loc })
        val availRight = (maxBugW - liveW - unit * 0.06f).coerceAtLeast(0f)
        val rightText = if (availRight > 20f) fitEllipsis(rightRaw, monoPaint, availRight) else ""
        val rightW = if (rightText.isNotEmpty()) monoPaint.measureText(rightText) + unit * 0.06f else 0f
        val totalW = (liveW + rightW).coerceAtMost(maxBugW)

        val left = when (item.motion.corner) {
            NewsCorner.TOP_LEFT, NewsCorner.BOTTOM_LEFT -> margin
            NewsCorner.TOP_RIGHT, NewsCorner.BOTTOM_RIGHT -> (w - margin - totalW).coerceAtLeast(margin)
        }
        val top = when (item.motion.corner) {
            NewsCorner.TOP_LEFT, NewsCorner.TOP_RIGHT -> margin
            NewsCorner.BOTTOM_LEFT, NewsCorner.BOTTOM_RIGHT -> (h - margin - pillH).coerceAtLeast(margin)
        }

        rectScratch.set(left, top, left + totalW, top + pillH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius * 0.7f, radius * 0.7f, fillPaint)

        rectScratch2.set(left, top, left + liveW, top + pillH)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch2, radius * 0.7f, radius * 0.7f, fillPaint)

        if (item.content.showLiveDot) {
            val pulse = 0.55f + 0.45f * sin(anim.elapsedSec * 5f)
            fillPaint.color = withAlpha(Color.WHITE, anim.alpha * pulse)
            canvas.drawCircle(left + unit * 0.034f, top + pillH * 0.5f, unit * 0.013f, fillPaint)
        }
        textPaint.color = withAlpha(Color.WHITE, anim.alpha)
        canvas.drawText(safeLabel, left + unit * 0.06f, top + pillH * 0.66f, textPaint)

        if (rightText.isNotEmpty()) {
            monoPaint.color = withAlpha(pal.text, anim.alpha)
            canvas.drawText(rightText, left + liveW + unit * 0.03f, top + pillH * 0.66f, monoPaint)
        }
    }

    private fun drawOtsTopicCard(
        canvas: Canvas,
        item: NewsOverlayItem,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val cardW = w * 0.34f
        val cardH = unit * 0.30f
        val margin = w * 0.04f
        val left = when (item.motion.corner) {
            NewsCorner.TOP_LEFT, NewsCorner.BOTTOM_LEFT -> margin
            else -> w - margin - cardW
        }
        val top = when (item.motion.corner) {
            NewsCorner.TOP_LEFT, NewsCorner.TOP_RIGHT -> h * 0.10f
            NewsCorner.BOTTOM_LEFT, NewsCorner.BOTTOM_RIGHT -> (h - h * 0.10f - cardH).coerceAtLeast(h * 0.10f)
        }

        rectScratch.set(left, top, left + cardW, top + cardH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius, radius, fillPaint)

        rectScratch2.set(left, top, left + cardW, top + unit * 0.07f)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRoundRect(rectScratch2, radius, radius, fillPaint)

        val pad = unit * 0.03f
        val maxW = (cardW - pad * 2f).coerceAtLeast(30f)
        textPaint.textSize = unit * 0.032f * fontScale
        textPaint.color = withAlpha(Color.WHITE, opacity)
        canvas.drawText(fitEllipsis(item.badgeLabel.ifBlank { "TOPIC" }.uppercase(Locale.US), textPaint, maxW), left + pad, top + unit * 0.048f, textPaint)

        textPaint.textSize = unit * 0.046f * fontScale
        textPaint.color = withAlpha(pal.text, opacity)
        canvas.drawText(fitEllipsis(item.headline.ifBlank { "Key Story" }, textPaint, maxW), left + pad, top + cardH * 0.56f, textPaint)

        if (item.subline.isNotBlank()) {
            bodyPaint.textSize = unit * 0.032f * fontScale
            bodyPaint.color = withAlpha(pal.mutedText, opacity)
            canvas.drawText(fitEllipsis(item.subline, bodyPaint, maxW), left + pad, top + cardH * 0.80f, bodyPaint)
        }
    }

    private fun drawStingerWipe(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
    ) {
        val t = anim.normalizedProgress
        val sweep = sin(t * PI).toFloat().coerceIn(0f, 1f)
        val bandW = w * (0.25f + 0.95f * sweep)
        val cx = w * t
        pathScratch.reset()
        val skew = w * 0.14f
        pathScratch.moveTo(cx - bandW * 0.5f + skew, 0f)
        pathScratch.lineTo(cx + bandW * 0.5f + skew, 0f)
        pathScratch.lineTo(cx + bandW * 0.5f - skew, h)
        pathScratch.lineTo(cx - bandW * 0.5f - skew, h)
        pathScratch.close()
        fillPaint.color = withAlpha(pal.primary, sweep * 0.96f)
        canvas.drawPath(pathScratch, fillPaint)

        textPaint.textSize = unit * 0.09f * fontScale
        val slug = fitEllipsis(item.headline.ifBlank { item.badgeLabel.ifBlank { "BREAKING" } }.uppercase(Locale.US), textPaint, w * 0.86f)
        textPaint.color = withAlpha(Color.WHITE, sweep)
        val tw = textPaint.measureText(slug)
        canvas.drawText(slug, (w - tw) * 0.5f, h * 0.53f, textPaint)
    }

    private fun drawCalloutAnnotator(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
    ) {
        val cx = w * item.motion.anchorX.coerceIn(0.12f, 0.88f)
        val cy = h * item.motion.anchorY.coerceIn(0.12f, 0.88f)
        val sc = item.motion.scale.coerceIn(0.5f, 2f)
        val rx = unit * 0.22f * sc
        val ry = unit * 0.10f * sc
        val p = anim.highlightProgress.coerceIn(0f, 1f)

        strokePaint.color = withAlpha(pal.accent, anim.alpha)
        strokePaint.strokeWidth = (item.style.strokeWidthDp.coerceIn(2f, 16f) / 360f) * unit
        when (item.content.calloutMode) {
            NewsCalloutMode.CIRCLE -> {
                rectScratch.set(cx - rx, cy - ry, cx + rx, cy + ry)
                canvas.drawArc(rectScratch, -90f, 360f * p, false, strokePaint)
            }
            NewsCalloutMode.UNDERLINE -> {
                val startX = cx - rx
                val endX = startX + (rx * 2f) * p
                canvas.drawLine(startX, cy + ry * 0.4f, endX, cy + ry * 0.4f, strokePaint)
            }
            NewsCalloutMode.REDACTION_BAR -> {
                rectScratch.set(cx - rx, cy - ry * 0.55f, cx - rx + (rx * 2f) * p, cy + ry * 0.55f)
                fillPaint.color = withAlpha(Color.BLACK, anim.alpha * 0.94f)
                canvas.drawRoundRect(rectScratch, unit * 0.01f, unit * 0.01f, fillPaint)
            }
        }
    }

    private fun drawSourceArchiveHud(
        canvas: Canvas,
        item: NewsOverlayItem,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val margin = unit * 0.045f
        val barH = unit * 0.075f
        val tag = "${item.content.yearTag.ifBlank { "2026" }}  |  ${item.headline.ifBlank { "ARCHIVE FOOTAGE" }}"
        monoPaint.textSize = unit * 0.032f * fontScale
        val barW = (monoPaint.measureText(tag) + unit * 0.07f).coerceAtMost(w - margin * 2f)
        rectScratch.set(margin, margin, margin + barW, margin + barH)
        fillPaint.color = withAlpha(pal.secondary, opacity * 0.9f)
        canvas.drawRoundRect(rectScratch, radius * 0.6f, radius * 0.6f, fillPaint)
        strokePaint.color = withAlpha(pal.accent, opacity * 0.8f)
        strokePaint.strokeWidth = unit * 0.005f
        canvas.drawRoundRect(rectScratch, radius * 0.6f, radius * 0.6f, strokePaint)
        monoPaint.color = withAlpha(pal.text, opacity)
        canvas.drawText(fitEllipsis(tag, monoPaint, barW - unit * 0.04f), margin + unit * 0.03f, margin + barH * 0.66f, monoPaint)

        if (item.content.archiveScanlines) {
            fillPaint.color = withAlpha(Color.WHITE, opacity * 0.05f)
            var y = 0f
            val step = (unit * 0.018f).coerceAtLeast(4f)
            while (y < h) {
                canvas.drawRect(0f, y, w, y + 1.5f, fillPaint)
                y += step
            }
        }
    }

    private fun drawDualBoxSplit(
        canvas: Canvas,
        item: NewsOverlayItem,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val pad = w * 0.04f
        val gap = w * 0.025f
        val boxW = (w - pad * 2f - gap) * 0.5f
        val boxH = h * 0.60f
        val top = h * 0.16f
        val labelH = unit * 0.068f

        strokePaint.color = withAlpha(pal.primary, opacity)
        strokePaint.strokeWidth = unit * 0.01f
        rectScratch.set(pad, top, pad + boxW, top + boxH)
        canvas.drawRoundRect(rectScratch, radius, radius, strokePaint)
        rectScratch2.set(pad + boxW + gap, top, pad + boxW * 2f + gap, top + boxH)
        canvas.drawRoundRect(rectScratch2, radius, radius, strokePaint)

        // Labels under left and right boxes
        fillPaint.color = withAlpha(pal.secondary, opacity)
        rectScratch.set(pad, top + boxH - labelH, pad + boxW, top + boxH)
        canvas.drawRoundRect(rectScratch, radius * 0.5f, radius * 0.5f, fillPaint)
        rectScratch2.set(pad + boxW + gap, top + boxH - labelH, pad + boxW * 2f + gap, top + boxH)
        canvas.drawRoundRect(rectScratch2, radius * 0.5f, radius * 0.5f, fillPaint)

        textPaint.textSize = unit * 0.032f * fontScale
        textPaint.color = withAlpha(pal.text, opacity)
        val leftLabel = item.content.dualBoxLeftLabel.ifBlank { "ANCHOR" }
        val rightLabel = item.content.dualBoxRightLabel.ifBlank { "LIVE FEED" }
        canvas.drawText(fitEllipsis(leftLabel, textPaint, boxW - unit * 0.04f), pad + unit * 0.02f, top + boxH - labelH * 0.30f, textPaint)
        canvas.drawText(fitEllipsis(rightLabel, textPaint, boxW - unit * 0.04f), pad + boxW + gap + unit * 0.02f, top + boxH - labelH * 0.30f, textPaint)
    }

    private fun drawArticlePushIn(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val pushScale = 0.94f + 0.08f * anim.normalizedProgress
        canvas.save()
        canvas.scale(pushScale, pushScale, w * 0.5f, h * 0.45f)
        drawEditorialQuote(canvas, item, anim, pal, w, h, unit, fontScale, opacity, radius)
        canvas.restore()
    }

    private fun drawTimelineScrubber(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val pad = w * 0.06f
        val barH = unit * 0.13f
        val top = h - barH - h * 0.05f
        rectScratch.set(pad, top, w - pad, top + barH)
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRoundRect(rectScratch, radius, radius, fillPaint)

        val lineY = top + barH * 0.65f
        val x0 = pad + unit * 0.05f
        val x1 = w - pad - unit * 0.05f
        strokePaint.color = withAlpha(pal.mutedText, opacity * 0.45f)
        strokePaint.strokeWidth = unit * 0.012f
        canvas.drawLine(x0, lineY, x1, lineY, strokePaint)

        val curX = x0 + (x1 - x0) * anim.normalizedProgress
        strokePaint.color = withAlpha(pal.accent, opacity)
        canvas.drawLine(x0, lineY, curX, lineY, strokePaint)
        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawCircle(curX, lineY, unit * 0.02f, fillPaint)

        textPaint.textSize = unit * 0.036f * fontScale
        textPaint.color = withAlpha(pal.text, opacity)
        val label = "${item.content.yearTag.ifBlank { "2026" }}  •  ${item.headline.ifBlank { "Timeline Event" }}"
        canvas.drawText(fitEllipsis(label, textPaint, x1 - x0), x0, top + barH * 0.36f, textPaint)
    }

    private fun drawLBarStudioFrame(
        canvas: Canvas,
        item: NewsOverlayItem,
        pal: Palette,
        w: Float,
        h: Float,
        unit: Float,
        fontScale: Float,
        opacity: Float,
        radius: Float,
    ) {
        val sideW = w * 0.24f
        val bottomH = h * 0.18f
        fillPaint.color = withAlpha(pal.secondary, opacity)
        canvas.drawRect(0f, 0f, sideW, h, fillPaint)
        canvas.drawRect(0f, h - bottomH, w, h, fillPaint)

        fillPaint.color = withAlpha(pal.primary, opacity)
        canvas.drawRect(sideW - unit * 0.01f, 0f, sideW, h - bottomH, fillPaint)
        canvas.drawRect(0f, h - bottomH, w, h - bottomH + unit * 0.01f, fillPaint)

        val pad = unit * 0.03f
        textPaint.textSize = unit * 0.036f * fontScale
        textPaint.color = withAlpha(pal.accent, opacity)
        canvas.drawText(fitEllipsis(item.badgeLabel.ifBlank { "STUDIO" }.uppercase(Locale.US), textPaint, sideW - pad * 2f), pad, h * 0.14f, textPaint)

        val sideHead = item.content.sidebarHeadline.ifBlank { item.subline.ifBlank { "Live Coverage" } }
        bodyPaint.textSize = unit * 0.032f * fontScale
        bodyPaint.color = withAlpha(pal.text, opacity)
        canvas.drawText(fitEllipsis(sideHead, bodyPaint, sideW - pad * 2f), pad, h * 0.24f, bodyPaint)

        textPaint.textSize = unit * 0.052f * fontScale
        textPaint.color = withAlpha(pal.text, opacity)
        canvas.drawText(fitEllipsis(item.headline.ifBlank { "HEADLINE COVERAGE" }, textPaint, w - pad * 2f), pad, h - bottomH * 0.38f, textPaint)
    }

    private fun buildTickerString(item: NewsOverlayItem): String {
        if (item.content.tickerItems.isNotEmpty()) {
            val sep = "  ${item.content.tickerSeparator.ifBlank { "•" }}  "
            return item.content.tickerItems.joinToString(sep) { ti ->
                val arrow = when (ti.trend) {
                    TrendDirection.UP -> "▲ "
                    TrendDirection.DOWN -> "▼ "
                    TrendDirection.NEUTRAL -> ""
                }
                if (ti.delta.isNotBlank()) "${ti.text} $arrow${ti.delta}" else ti.text
            }
        }
        return item.tickerText.ifBlank {
            "${item.headline.ifBlank { "LIVE STUDIO COVERAGE" }}  •  ${item.content.locationLabel}"
        }
    }

    private fun resolveClockString(item: NewsOverlayItem, elapsedSec: Float): String {
        return when (item.content.clockMode) {
            NewsClockMode.OFF -> ""
            NewsClockMode.SYSTEM_TIME -> {
                val baseMin = if (item.content.systemClockStartMinutes >= 0) {
                    item.content.systemClockStartMinutes
                } else {
                    val cal = Calendar.getInstance()
                    cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                }
                val totalMin = (baseMin + (elapsedSec / 60f).toInt()) % (24 * 60)
                String.format(Locale.US, "%02d:%02d", totalMin / 60, totalMin % 60)
            }
            NewsClockMode.CUSTOM_START -> {
                val base = item.content.customClockStartMinutes.coerceIn(0, 23 * 60 + 59)
                val totalMin = (base + (elapsedSec / 60f).toInt()) % (24 * 60)
                String.format(Locale.US, "%02d:%02d", totalMin / 60, totalMin % 60)
            }
        }
    }

    private fun resolvePalette(item: NewsOverlayItem): Palette {
        if (item.style.useCustomColors) {
            val txt = item.style.textColorArgb.toInt()
            return Palette(
                primary = item.style.primaryColorArgb.toInt(),
                secondary = item.style.secondaryColorArgb.toInt(),
                text = txt,
                accent = item.style.highlightColorArgb.toInt(),
                mutedText = withAlpha(txt, 0.78f),
            )
        }
        return when (item.theme) {
            NewsThemeVariant.BROADCAST_RED -> Palette(0xFFD91E2A.toInt(), 0xFF101520.toInt(), 0xFFFFFFFF.toInt(), 0xFFFACC15.toInt(), 0xFFCBD5E1.toInt())
            NewsThemeVariant.CREAM_PAPER -> Palette(0xFFC81E2B.toInt(), 0xFFF5EFE0.toInt(), 0xFF151821.toInt(), 0xFFFFE548.toInt(), 0xFF475569.toInt())
            NewsThemeVariant.DARK_NOIR -> Palette(0xFFF59E0B.toInt(), 0xFF0D1119.toInt(), 0xFFF9FAFB.toInt(), 0xFF22D3EE.toInt(), 0xFF94A3B8.toInt())
            NewsThemeVariant.SLATE_BLUE -> Palette(0xFF1D4ED8.toInt(), 0xFF0F172A.toInt(), 0xFFF8FAFC.toInt(), 0xFF38BDF8.toInt(), 0xFFCBD5E1.toInt())
        }
    }

    private fun fitEllipsis(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ell = "…"
        val ellW = paint.measureText(ell)
        var end = text.length
        while (end > 1 && paint.measureText(text, 0, end) + ellW > maxWidth) {
            end--
        }
        if (end > 1 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end).trimEnd() + ell
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    private fun darken(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }
}
