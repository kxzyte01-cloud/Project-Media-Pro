package com.projectmediapro.feature.news

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import com.projectmediapro.core.model.NewsAnimState
import com.projectmediapro.core.model.NewsClockMode
import com.projectmediapro.core.model.NewsMotionStyle
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsOverlayLayout
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.NewsThemeVariant
import com.projectmediapro.core.model.TrendDirection
import java.util.Calendar
import java.util.Locale
import kotlin.math.min

/**
 * Ground-up anti-algorithm broadcast & investigative Android Canvas renderer for all 15
 * [NewsTemplateId] graphics.
 *
 * Every template uses its own physical visual method (mechanical split-flap steel rails, torn-tape
 * brutalist poster blocks, broadsheet deckle-edge letterpress, Swiss stepped keyline monoliths,
 * oscilloscope telemetry brackets, LED exchange ribbons, camera tally hardware, perspective OTS
 * monitors, multi-blade shutter stingers, forensic grease-pencil/FOIA redaction, microfilm
 * viewfinders, dual-feed satellite consoles, 2.5D press clippings, vernier chronology rulers, and
 * control-room squeeze-back L-bars) with zero generic rounded-card shells.
 *
 * Shared identically by live editor preview, [NewsStudioSheet], and
 * [com.projectmediapro.app.data.export.ExportOverlayCompositor] so preview == export 1:1.
 */
class NewsCanvasRenderer {

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
    }

    internal data class Palette(
        val primary: Int,
        val secondary: Int,
        val text: Int,
        val accent: Int,
        val accentInk: Int,
        val mutedText: Int,
        val isLightSurface: Boolean,
    )

    internal val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    internal val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.MITER
    }
    internal val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    internal val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    internal val serifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    internal val serifItalicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    }
    internal val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    internal val rectScratch = RectF()
    internal val rectScratch2 = RectF()
    internal val pathScratch = Path()
    internal val pathScratch2 = Path()
    internal val pathMeasureScratch = PathMeasure()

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
        resetPaints()
        val pal = resolvePalette(item)
        val unit = min(w, h)
        val fontScale = if (item.style.fontScale.isFinite()) item.style.fontScale.coerceIn(0.75f, 1.5f) else 1f
        val bgOpacity = if (item.style.backgroundOpacity.isFinite()) item.style.backgroundOpacity.coerceIn(0.25f, 1f) else 0.92f
        val opacity = bgOpacity * anim.alpha
        val rough = if (item.style.roughEdgeIntensity.isFinite()) item.style.roughEdgeIntensity.coerceIn(0f, 1f) else 0f

        canvas.save()
        applyMotionTransform(canvas, item, anim, w, h)

        when (item.templateId) {
            NewsTemplateId.BREAKING_DESK_16_9 ->
                drawSplitFlapWireDesk(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.BREAKING_SHORTS_9_16 ->
                drawTornTapeFlashBanner(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.EDITORIAL_QUOTE_CARD ->
                drawBroadsheetLetterpressQuote(canvas, item, anim, pal, w, h, unit, fontScale, opacity, rough, isPortrait)
            NewsTemplateId.SPEAKER_LOWER_THIRD ->
                drawArchitecturalKeylineLowerThird(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.STAT_PROOF_CARD ->
                drawTelemetryReadoutStat(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.DATA_TICKER_DESK ->
                drawLedMatrixExchangeRibbon(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.LIVE_BUG_CLOCK ->
                drawBroadcastTallyLampClock(canvas, item, anim, pal, w, h, unit, fontScale, opacity)
            NewsTemplateId.OTS_TOPIC_CARD ->
                drawStudioMonitorOtsCard(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.STINGER_WIPE ->
                drawShutterBladeStinger(canvas, item, anim, pal, w, h, unit, fontScale)
            NewsTemplateId.CALLOUT_ANNOTATOR ->
                drawForensicCalloutAnnotator(canvas, item, anim, pal, w, h, unit, fontScale, rough)
            NewsTemplateId.SOURCE_ARCHIVE_HUD ->
                drawMicrofilmArchiveHud(canvas, item, anim, pal, w, h, unit, fontScale, opacity)
            NewsTemplateId.DUAL_BOX_SPLIT ->
                drawSatelliteDualFeedConsole(canvas, item, anim, pal, w, h, unit, fontScale, opacity)
            NewsTemplateId.ARTICLE_PUSH_IN_25D ->
                drawPerspectivePressClipping(canvas, item, anim, pal, w, h, unit, fontScale, opacity, rough, isPortrait)
            NewsTemplateId.TIMELINE_SCRUBBER ->
                drawVernierChronologyRail(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
            NewsTemplateId.L_BAR_STUDIO_FRAME ->
                drawControlRoomLBar(canvas, item, anim, pal, w, h, unit, fontScale, opacity, isPortrait)
        }

        canvas.restore()
        resetPaints()
    }

    private fun resetPaints() {
        fillPaint.shader = null
        fillPaint.pathEffect = null
        strokePaint.shader = null
        strokePaint.pathEffect = null
        strokePaint.strokeCap = Paint.Cap.SQUARE
        strokePaint.strokeJoin = Paint.Join.MITER
        textPaint.letterSpacing = 0f
        textPaint.textAlign = Paint.Align.LEFT
        bodyPaint.letterSpacing = 0f
        bodyPaint.textAlign = Paint.Align.LEFT
        serifPaint.letterSpacing = 0f
        serifPaint.textAlign = Paint.Align.LEFT
        serifItalicPaint.letterSpacing = 0f
        serifItalicPaint.textAlign = Paint.Align.LEFT
        monoPaint.letterSpacing = 0f
        monoPaint.textAlign = Paint.Align.LEFT
    }

    private fun applyMotionTransform(
        canvas: Canvas,
        item: NewsOverlayItem,
        anim: NewsAnimState,
        w: Float,
        h: Float,
    ) {
        if (item.templateId == NewsTemplateId.STINGER_WIPE || item.templateId == NewsTemplateId.CALLOUT_ANNOTATOR) {
            return
        }
        val inv = (1f - anim.slideProgress).coerceIn(0f, 1f)
        when (item.motion.inOutStyle) {
            NewsMotionStyle.SLIDE -> canvas.translate(0f, inv * h * 0.045f)
            NewsMotionStyle.WIPE -> {
                val clipW = (w * anim.slideProgress).coerceAtLeast(1f)
                if (item.content.wipeRightToLeft) {
                    canvas.clipRect(w - clipW, 0f, w, h)
                } else {
                    canvas.clipRect(0f, 0f, clipW, h)
                }
            }
            NewsMotionStyle.POP -> {
                val s = 0.90f + 0.10f * anim.slideProgress
                canvas.scale(s, s, w * 0.5f, h * 0.5f)
            }
            NewsMotionStyle.FADE, NewsMotionStyle.NONE -> Unit
        }
    }

    // =========================================================================
    // Shared Anti-Algorithm Geometry, Texture & Typography Helpers
    // =========================================================================

    /** Builds a sharp chamfered polygon (cut corners) instead of a generic rounded rect. */
    internal fun buildChamferedPath(
        out: Path,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        chamferTL: Float = 0f,
        chamferTR: Float = 0f,
        chamferBR: Float = 0f,
        chamferBL: Float = 0f,
    ) {
        out.reset()
        val maxC = min((right - left) * 0.45f, (bottom - top) * 0.45f).coerceAtLeast(0f)
        val tl = chamferTL.coerceIn(0f, maxC)
        val tr = chamferTR.coerceIn(0f, maxC)
        val br = chamferBR.coerceIn(0f, maxC)
        val bl = chamferBL.coerceIn(0f, maxC)

        out.moveTo(left + tl, top)
        out.lineTo(right - tr, top)
        if (tr > 0f) out.lineTo(right, top + tr)
        out.lineTo(right, bottom - br)
        if (br > 0f) out.lineTo(right - br, bottom)
        out.lineTo(left + bl, bottom)
        if (bl > 0f) out.lineTo(left, bottom - bl)
        out.lineTo(left, top + tl)
        out.close()
    }

    /** Builds a deterministic torn-paper / deckle-edge rectangle for print/broadsheet templates. */
    internal fun buildDecklePaperPath(
        out: Path,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        amplitude: Float,
        seed: Int,
    ) {
        out.reset()
        val width = (right - left).coerceAtLeast(1f)
        val steps = 28
        val dx = width / steps
        out.moveTo(left, top + deterministicNoise(seed, 0) * amplitude)
        for (i in 1..steps) {
            val x = left + dx * i
            val y = top + deterministicNoise(seed, i * 17) * amplitude
            out.lineTo(x, y)
        }
        out.lineTo(right, bottom + deterministicNoise(seed + 31, steps) * amplitude)
        for (i in steps - 1 downTo 0) {
            val x = left + dx * i
            val y = bottom + deterministicNoise(seed + 73, i * 19) * amplitude
            out.lineTo(x, y)
        }
        out.close()
    }

    /** Draws four crisp optical corner brackets (`┌ ┐ └ ┘`) without an enclosing box. */
    internal fun drawCornerBrackets(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        armLen: Float,
        strokeWidth: Float,
        color: Int,
    ) {
        strokePaint.color = color
        strokePaint.strokeWidth = strokeWidth
        strokePaint.strokeCap = Paint.Cap.SQUARE
        // Top-Left
        canvas.drawLine(left, top + armLen, left, top, strokePaint)
        canvas.drawLine(left, top, left + armLen, top, strokePaint)
        // Top-Right
        canvas.drawLine(right - armLen, top, right, top, strokePaint)
        canvas.drawLine(right, top, right, top + armLen, strokePaint)
        // Bottom-Right
        canvas.drawLine(right, bottom - armLen, right, bottom, strokePaint)
        canvas.drawLine(right, bottom, right - armLen, bottom, strokePaint)
        // Bottom-Left
        canvas.drawLine(left + armLen, bottom, left, bottom, strokePaint)
        canvas.drawLine(left, bottom, left, bottom - armLen, strokePaint)
    }

    /** Draws slanted broadcast hazard/signal stripes clipped inside a rectangle. */
    internal fun drawDiagonalStripes(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        stripeWidth: Float,
        gap: Float,
        color: Int,
    ) {
        if (right <= left || bottom <= top) return
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        fillPaint.color = color
        val h = bottom - top
        val step = (stripeWidth + gap).coerceAtLeast(4f)
        var x = left - h
        while (x < right + h) {
            pathScratch2.reset()
            pathScratch2.moveTo(x, bottom)
            pathScratch2.lineTo(x + stripeWidth, bottom)
            pathScratch2.lineTo(x + stripeWidth + h * 0.65f, top)
            pathScratch2.lineTo(x + h * 0.65f, top)
            pathScratch2.close()
            canvas.drawPath(pathScratch2, fillPaint)
            x += step
        }
        canvas.restore()
    }

    /** Word-wraps text cleanly into up to [maxLines], ellipsizing only the final line if needed. */
    internal fun wrapLines(
        text: String,
        paint: Paint,
        maxWidth: Float,
        maxLines: Int,
    ): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || maxWidth <= 0f || maxLines <= 0) return emptyList()
        if (maxLines == 1 || paint.measureText(cleaned) <= maxWidth) {
            return listOf(fitEllipsis(cleaned, paint, maxWidth))
        }
        val words = cleaned.split(WHITESPACE_REGEX)
        val lines = ArrayList<String>(maxLines)
        var current = ""
        var index = 0
        while (index < words.size) {
            val word = words[index]
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
                index++
            } else if (current.isEmpty()) {
                lines.add(fitEllipsis(word, paint, maxWidth))
                index++
                if (lines.size >= maxLines) break
            } else {
                if (lines.size == maxLines - 1) {
                    val remaining = words.subList(index, words.size).joinToString(" ")
                    lines.add(fitEllipsis("$current $remaining", paint, maxWidth))
                    current = ""
                    break
                } else {
                    lines.add(current)
                    current = ""
                }
            }
        }
        if (current.isNotEmpty() && lines.size < maxLines) {
            lines.add(fitEllipsis(current, paint, maxWidth))
        }
        return lines
    }

    internal fun buildTickerString(item: NewsOverlayItem): String {
        if (item.content.tickerItems.isNotEmpty()) {
            val sep = "  ${item.content.tickerSeparator.ifBlank { "//" }}  "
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
            "${item.headline.ifBlank { "WIRE SERVICE DISPATCH" }}  ///  ${item.content.locationLabel}"
        }
    }

    @Volatile
    private var defaultSystemBaseSec: Int = computeNowSeconds()

    fun refreshSystemClockAnchor() {
        defaultSystemBaseSec = computeNowSeconds()
    }

    private fun computeNowSeconds(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.HOUR_OF_DAY) * 3600 +
            cal.get(Calendar.MINUTE) * 60 +
            cal.get(Calendar.SECOND)
    }

    internal fun resolveClockString(item: NewsOverlayItem, elapsedSec: Float, includeSeconds: Boolean = false): String {
        return when (item.content.clockMode) {
            NewsClockMode.OFF -> ""
            NewsClockMode.SYSTEM_TIME -> {
                val baseSec = if (item.content.systemClockStartMinutes >= 0) {
                    item.content.systemClockStartMinutes * 60
                } else {
                    defaultSystemBaseSec
                }
                formatSecondsClock(baseSec + elapsedSec.coerceAtLeast(0f).toInt(), includeSeconds)
            }
            NewsClockMode.CUSTOM_START -> {
                val baseSec = item.content.customClockStartMinutes.coerceIn(0, 23 * 60 + 59) * 60
                formatSecondsClock(baseSec + elapsedSec.coerceAtLeast(0f).toInt(), includeSeconds)
            }
        }
    }

    private fun formatSecondsClock(rawSeconds: Int, includeSeconds: Boolean): String {
        val daySec = 24 * 3600
        val wrapped = ((rawSeconds % daySec) + daySec) % daySec
        val hh = wrapped / 3600
        val mm = (wrapped % 3600) / 60
        val ss = wrapped % 60
        return if (includeSeconds) {
            String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
        } else {
            String.format(Locale.US, "%02d:%02d", hh, mm)
        }
    }

    internal fun resolvePalette(item: NewsOverlayItem): Palette {
        if (item.style.useCustomColors) {
            val txt = item.style.textColorArgb.toInt()
            val sec = item.style.secondaryColorArgb.toInt()
            val pri = item.style.primaryColorArgb.toInt()
            val acc = item.style.highlightColorArgb.toInt()
            val isLight = relativeLuminance(sec) > 0.45f
            val ink = if (isLight && relativeLuminance(acc) > 0.55f) darken(pri, 0.85f) else acc
            return Palette(
                primary = pri,
                secondary = sec,
                text = txt,
                accent = acc,
                accentInk = ink,
                mutedText = withAlpha(txt, 0.72f),
                isLightSurface = isLight,
            )
        }
        return when (item.theme) {
            NewsThemeVariant.BROADCAST_RED -> Palette(
                primary = 0xFFD91E2A.toInt(),
                secondary = 0xFF0C1018.toInt(),
                text = 0xFFF8FAFC.toInt(),
                accent = 0xFFFACC15.toInt(),
                accentInk = 0xFFFACC15.toInt(),
                mutedText = 0xFFCBD5E1.toInt(),
                isLightSurface = false,
            )
            NewsThemeVariant.CREAM_PAPER -> Palette(
                primary = 0xFFB91C1C.toInt(),
                secondary = 0xFFF3ECDC.toInt(),
                text = 0xFF14171F.toInt(),
                accent = 0xFFFFDF38.toInt(),
                accentInk = 0xFF991B1B.toInt(),
                mutedText = 0xFF475569.toInt(),
                isLightSurface = true,
            )
            NewsThemeVariant.DARK_NOIR -> Palette(
                primary = 0xFFF59E0B.toInt(),
                secondary = 0xFF0A0E14.toInt(),
                text = 0xFFF8FAFC.toInt(),
                accent = 0xFF22D3EE.toInt(),
                accentInk = 0xFF22D3EE.toInt(),
                mutedText = 0xFF94A3B8.toInt(),
                isLightSurface = false,
            )
            NewsThemeVariant.SLATE_BLUE -> Palette(
                primary = 0xFF2563EB.toInt(),
                secondary = 0xFF0B1324.toInt(),
                text = 0xFFF8FAFC.toInt(),
                accent = 0xFF38BDF8.toInt(),
                accentInk = 0xFF38BDF8.toInt(),
                mutedText = 0xFFCBD5E1.toInt(),
                isLightSurface = false,
            )
        }
    }

    internal fun contrastInkFor(bgColor: Int): Int =
        if (relativeLuminance(bgColor) > 0.52f) 0xFF0B0F17.toInt() else 0xFFFFFFFF.toInt()

    private fun relativeLuminance(color: Int): Float {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /** Deterministic pseudo-random noise in [-1f, 1f] so hand-drawn/torn edges never flicker. */
    internal fun deterministicNoise(seed: Int, index: Int): Float {
        var x = (seed * 73856093) xor (index * 19349663)
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return ((x and 0xFFFF) / 32767.5f) - 1f
    }

    internal fun fitEllipsis(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ell = "…"
        val ellW = paint.measureText(ell)
        var end = text.length
        while (end > 1 && paint.measureText(text, 0, end) + ellW > maxWidth) {
            end--
        }
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end).trimEnd() + ell
    }

    internal fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    internal fun darken(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    internal fun lighten(color: Int, factor: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * factor).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }
}
