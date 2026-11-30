package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.projectmediapro.core.model.NewsOverlayLayout
import com.projectmediapro.core.model.OccupiedBand
import java.io.File
import java.util.EnumMap
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object CaptionCanvasRenderer {

    private const val BASE_FONT_RATIO = 0.062f
    private const val MAX_LINE_WIDTH_RATIO = 0.86f
    private const val LINE_SPACING_MULTIPLIER = 1.24f
    private const val EDGE_MARGIN_RATIO = 0.05f
    private const val MAX_WORDS = 32
    private const val MAX_TOKENS = 96
    private const val HERO_EMPHASIS = 0.72f
    private const val CONNECTOR_EMPHASIS = 0.35f

    private const val ZINE_CREAM = 0xFFF4EFE6.toInt()
    private const val ZINE_CRIMSON_DEEP = 0xFF5C0609.toInt()
    private const val ZINE_RIBBON = 0xFFA50B10.toInt()
    private const val ZINE_GOLD = 0xFFF5B731.toInt()
    private const val ZINE_AMBER = 0xFFFF9F1C.toInt()
    private const val ZINE_PINK = 0xFFFF2E88.toInt()
    private const val MONITOR_WHITE = 0xFFF2F2F2.toInt()
    private const val MONITOR_BLACK = 0xFF050505.toInt()
    private const val POV_WASH = 0xFFCC0000.toInt()
    private const val POV_TEXT = 0xFFD90400.toInt()
    private const val IDE_BG = 0xFF0D0F14.toInt()
    private const val IDE_TAB = 0xFF1A1E28.toInt()
    private const val IDE_RED = 0xFFFF1E2D.toInt()
    private const val IDE_RED_GLOW = 0xFFFF2A36.toInt()
    private const val IDE_GUTTER = 0xFF3F4654.toInt()
    private const val IDE_COMMENT = 0xFF6B7280.toInt()
    private const val IDE_IDENT = 0xFFE5E7EB.toInt()
    private const val IDE_PUNCT = 0xFF8B949E.toInt()
    private const val IDE_AMBER = 0xFFF59E0B.toInt()
    private const val ACID_BG = 0xFF020302.toInt()
    private const val ACID_LIME = 0xFFC8FF00.toInt()
    private const val ACID_SILVER = 0xFFE2E8F0.toInt()
    private const val WINE_CENTER = 0xFF590606.toInt()
    private const val WINE_EDGE = 0xFF2B0202.toInt()
    private const val CREAM_CENTER = 0xFFEFE4CA.toInt()
    private const val CREAM_EDGE = 0xFFCBB994.toInt()
    private const val WINE_TEXT = 0xFFF7EEDB.toInt()
    private const val CREAM_TEXT = 0xFF38261A.toInt()
    private const val PLUM = 0xFF260508.toInt()
    private const val MAUVE = 0xFFA88FA0.toInt()
    private const val MAUVE_DUSTY = 0xFFB89CAF.toInt()
    private const val MIST_DARK = 0xFF2F3A36.toInt()
    private const val MIST_SILVER = 0xFFD5DDD9.toInt()
    private const val TERMINAL_BG = 0xFF0A0E14.toInt()
    private const val TERMINAL_CYAN = 0xFF22D3EE.toInt()
    private const val TERMINAL_EMERALD = 0xFF34D399.toInt()
    private const val COLD_WHITE = 0xFFF8FAFC.toInt()
    private const val COLD_NAVY = 0xFF050810.toInt()

    private val typefaceCache = EnumMap<CaptionFontFamily, Typeface>(CaptionFontFamily::class.java)
    private val customTypefaceCache = LinkedHashMap<String, Typeface>(8, 0.75f, true)
    private val editorialItalicTypeface: Typeface by lazy { Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC) }
    private val editorialRegularTypeface: Typeface by lazy { Typeface.create(Typeface.SERIF, Typeface.BOLD) }
    private val ultraHeavyTypeface: Typeface by lazy { Typeface.create("sans-serif-black", Typeface.BOLD) }
    private val geometricLightTypeface: Typeface by lazy { Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val geometricRegularTypeface: Typeface by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
    private val dstOutXfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)

    private val DARK_AGE_RED_TOKENS: Set<String> = setOf(
        "my", "me", "i", "you", "us", "their", "if", "when",
        "doesnt", "rage", "guns", "dark", "age", "burn", "alone", "hide", "cry", "blood",
    )

    private class RenderScratch {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val fxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val knockoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textAlign = Paint.Align.CENTER
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val boxRect = RectF()
        val srcRect = Rect()
        val dstRect = RectF()
        val scribblePath = Path()
        val segmentPath = Path()
        val cloudPath = Path()
        val pathMeasure = PathMeasure()
        val sweepMatrix = Matrix()

        val wordStates = arrayOfNulls<WordRenderState>(MAX_WORDS)
        val wordWidths = FloatArray(MAX_WORDS)
        val rowStart = IntArray(MAX_WORDS)
        val rowEnd = IntArray(MAX_WORDS)
        val rowWidths = FloatArray(MAX_WORDS)
        val fittedSizes = FloatArray(MAX_WORDS)
        val tokenStart = IntArray(MAX_TOKENS)
        val tokenEnd = IntArray(MAX_TOKENS)
        val tokenKind = IntArray(MAX_TOKENS)
        var tokenCount = 0
        val textBuilder = StringBuilder(160)

        var cachedLineKey: String? = null
        var cachedCodeLine: String = ""
        var cachedPrevCode: String = ""
        var cachedNextCode: String = ""
        var cachedLineNum0: String = "01"
        var cachedLineNum1: String = "02"
        var cachedLineNum2: String = "03"

        var vignetteKey: Long = Long.MIN_VALUE
        var vignetteShader: RadialGradient? = null
        var scrimKey: Long = Long.MIN_VALUE
        var scrimShader: LinearGradient? = null
        var sweepKey: Long = Long.MIN_VALUE
        var sweepShader: LinearGradient? = null

        var reflectBitmap: Bitmap? = null
        var reflectCanvas: Canvas? = null
        var reflectWidth: Int = 0
        var reflectHeight: Int = 0
    }

    private val scratchLocal = object : ThreadLocal<RenderScratch>() {
        override fun initialValue(): RenderScratch = RenderScratch()
    }

    fun render(
        canvas: Canvas,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
        occupiedBands: List<OccupiedBand> = emptyList(),
    ) {
        if (!frameState.hasVisibleContent || widthPx <= 1f || heightPx <= 1f) return
        val scratch = scratchLocal.get() ?: RenderScratch()
        val resolvedFrameState = if (occupiedBands.isNotEmpty()) {
            val safeY = NewsOverlayLayout.resolveCaptionSafeYFraction(
                requestedYFraction = frameState.style.position.yFraction,
                occupiedBands = occupiedBands,
            )
            if (safeY != frameState.style.position.yFraction) {
                frameState.copy(style = frameState.style.copy(position = frameState.style.position.copy(yFraction = safeY)))
            } else {
                frameState
            }
        } else {
            frameState
        }
        when (resolvedFrameState.style.templateId) {
            CaptionTemplateId.KNOCKOUT_MASK -> drawKnockoutMaskFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.COLD_INVERT -> drawColdInvertFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.CODE_POEM -> drawCodePoemFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.BLACKOUT_KINETIC -> drawBlackoutKineticFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.MONITOR_CONTRAST -> drawMonitorContrastFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.POV_CRIMSON_MASK -> drawPovCrimsonMaskFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.DARK_AGE_IDE -> drawDarkAgeIdeFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.ACID_WATER_REFLECT -> drawAcidWaterReflectFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.WINE_CREAM_SERIF -> drawWineCreamSerifFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.MAUVE_ZINE_SPLIT -> drawMauveZineSplitFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.CRIMSON_ZINE -> drawCrimsonZineFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.NEON_GLOW_STACK -> drawNeonGlowStackFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.MUSIC_PLAYER -> drawMusicPlayerFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            CaptionTemplateId.KINETIC_COLLAGE -> drawKineticCollageFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
            else -> drawGenericFrame(canvas, scratch, widthPx, heightPx, resolvedFrameState)
        }
    }

    private fun collectWords(scratch: RenderScratch, frameState: CaptionFrameState, paint: Paint): Int {
        var count = 0
        val words = frameState.words
        for (i in words.indices) {
            if (count >= MAX_WORDS) break
            val w = words[i]
            if (w.displayText.isBlank()) continue
            scratch.wordStates[count] = w
            scratch.wordWidths[count] = paint.measureText(w.displayText)
            count++
        }
        return count
    }

    private fun buildRows(scratch: RenderScratch, count: Int, spaceW: Float, maxWidth: Float, maxRows: Int): Int {
        if (count <= 0) return 0
        var rows = 0
        var start = 0
        var width = 0f
        var i = 0
        while (i < count) {
            val w = scratch.wordWidths[i]
            if (i == start) {
                width = w
            } else if (width + spaceW + w <= maxWidth || rows >= maxRows - 1) {
                width += spaceW + w
            } else {
                scratch.rowStart[rows] = start
                scratch.rowEnd[rows] = i
                scratch.rowWidths[rows] = width
                rows++
                start = i
                width = w
            }
            i++
        }
        scratch.rowStart[rows] = start
        scratch.rowEnd[rows] = count
        scratch.rowWidths[rows] = width
        return rows + 1
    }

    private fun buildBalancedRows(scratch: RenderScratch, count: Int, spaceW: Float, maxRows: Int): Int {
        if (count <= 0) return 0
        if (count <= 2 || maxRows <= 1) {
            scratch.rowStart[0] = 0
            scratch.rowEnd[0] = count
            var w = 0f
            for (i in 0 until count) w += scratch.wordWidths[i] + if (i > 0) spaceW else 0f
            scratch.rowWidths[0] = w
            return 1
        }
        val rows = min(maxRows, count)
        val per = ceil(count.toDouble() / rows.toDouble()).toInt().coerceAtLeast(1)
        var rowCount = 0
        var idx = 0
        while (idx < count && rowCount < MAX_WORDS) {
            val end = min(count, idx + per)
            var w = 0f
            for (i in idx until end) w += scratch.wordWidths[i] + if (i > idx) spaceW else 0f
            scratch.rowStart[rowCount] = idx
            scratch.rowEnd[rowCount] = end
            scratch.rowWidths[rowCount] = w
            rowCount++
            idx = end
        }
        return rowCount
    }

    private fun singleRowWidth(scratch: RenderScratch, count: Int, spaceW: Float): Float {
        var w = 0f
        for (i in 0 until count) {
            w += scratch.wordWidths[i]
            if (i > 0) w += spaceW
        }
        return w
    }

    private fun rowWidth(scratch: RenderScratch, row: Int, spaceW: Float): Float {
        var w = 0f
        for (i in scratch.rowStart[row] until scratch.rowEnd[row]) {
            w += scratch.wordWidths[i]
            if (i > scratch.rowStart[row]) w += spaceW
        }
        return w
    }

    private fun drawFullFrame(canvas: Canvas, scratch: RenderScratch, w: Float, h: Float, color: Int, alpha: Float) {
        scratch.boxPaint.shader = null
        scratch.boxPaint.xfermode = null
        scratch.boxPaint.color = applyAlpha(color, alpha)
        canvas.drawRect(0f, 0f, w, h, scratch.boxPaint)
    }

    private fun drawBars(canvas: Canvas, scratch: RenderScratch, w: Float, h: Float, top: Float, bottom: Float) {
        scratch.boxPaint.shader = null
        scratch.boxPaint.color = 0xFF000000.toInt()
        canvas.drawRect(0f, 0f, w, top, scratch.boxPaint)
        canvas.drawRect(0f, bottom, w, h, scratch.boxPaint)
    }

    private fun cachedRadial(
        scratch: RenderScratch,
        key: Long,
        cx: Float,
        cy: Float,
        radius: Float,
        center: Int,
        edge: Int,
    ): Shader? {
        if (scratch.vignetteKey != key || scratch.vignetteShader == null) {
            scratch.vignetteShader = RadialGradient(cx, cy, max(1f, radius), center, edge, Shader.TileMode.CLAMP)
            scratch.vignetteKey = key
        }
        return scratch.vignetteShader
    }

    private fun drawVignette(
        canvas: Canvas,
        scratch: RenderScratch,
        w: Float,
        h: Float,
        cx: Float,
        cy: Float,
        radius: Float,
        center: Int,
        edge: Int,
        alpha: Float,
        tag: Long,
    ) {
        val key = (w.toInt().toLong() shl 32) or (h.toInt().toLong() and 0xFFFFFFFFL) xor tag
        val shader = cachedRadial(scratch, key, cx, cy, radius, center, edge)
        scratch.boxPaint.shader = shader
        scratch.boxPaint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, scratch.boxPaint)
        scratch.boxPaint.shader = null
        scratch.boxPaint.alpha = 255
    }

    private fun drawFilmGrain(
        canvas: Canvas,
        scratch: RenderScratch,
        w: Float,
        h: Float,
        tick: Long,
        count: Int,
        color: Int,
        alpha: Float,
        minDim: Float,
    ) {
        val paint = scratch.fxPaint
        paint.shader = null
        for (i in 0 until count) {
            val seed = (tick * 1103515245L + i * 2654435761L) and 0x7FFFFFFFL
            val nx = (seed % 1000L) / 1000f
            val ny = ((seed / 1000L) % 1000L) / 1000f
            val r = minDim * (0.0016f + ((seed / 1_000_000L) % 4L) * 0.0009f)
            paint.color = applyAlpha(color, alpha * (0.20f + (i % 4) * 0.12f))
            canvas.drawCircle(nx * w, ny * h, r, paint)
        }
    }

    private fun drawVerticalScratches(
        canvas: Canvas,
        scratch: RenderScratch,
        w: Float,
        h: Float,
        tick: Long,
        count: Int,
        color: Int,
        alpha: Float,
    ) {
        val paint = scratch.fxStrokePaint
        paint.shader = null
        for (i in 0 until count) {
            val seed = (tick * 48271L + i * 7919L) and 0x7FFFFFFFL
            val x = w * (0.06f + ((seed % 880L) / 1000f))
            val yStart = h * (((seed / 1000L) % 400L) / 1000f)
            val yEnd = (yStart + h * (0.30f + (i % 3) * 0.20f)).coerceAtMost(h)
            paint.strokeWidth = 1.5f + (i % 3) * 0.7f
            paint.color = applyAlpha(color, alpha * (0.18f + (i % 3) * 0.08f))
            canvas.drawLine(x, yStart, x, yEnd, paint)
        }
    }

    private fun heroIndex(scratch: RenderScratch, count: Int): Int {
        var best = -1
        var bestScore = -1f
        for (i in 0 until count) {
            val st = scratch.wordStates[i] ?: continue
            val score = st.emphasis + if (st.isActive) 0.25f else 0f
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        return best
    }

    private fun activeOrLastIndex(scratch: RenderScratch, count: Int): Int {
        for (i in 0 until count) {
            val st = scratch.wordStates[i]
            if (st != null && st.isActive) return i
        }
        for (i in count - 1 downTo 0) {
            val st = scratch.wordStates[i]
            if (st != null && st.isSpoken) return i
        }
        return if (count > 0) count - 1 else -1
    }

    private fun fitFont(paint: Paint, text: CharSequence, desired: Float, maxWidth: Float): Float {
        paint.textSize = desired
        val measured = paint.measureText(text, 0, text.length).coerceAtLeast(1f)
        val fitted = if (measured > maxWidth) desired * (maxWidth / measured) else desired
        paint.textSize = fitted
        return fitted
    }

    private fun baselineFor(paint: Paint, centerY: Float): Float {
        val fm = paint.fontMetrics
        return centerY - (fm.ascent + fm.descent) * 0.5f
    }

    private fun drawSweepText(
        canvas: Canvas,
        scratch: RenderScratch,
        paint: Paint,
        text: CharSequence,
        end: Int,
        x: Float,
        y: Float,
        width: Float,
        progress: Float,
        primary: Int,
        highlight: Int,
        alpha: Float,
    ) {
        if (progress <= 0.001f) {
            paint.color = applyAlpha(primary, alpha)
            canvas.drawText(text, 0, end, x, y, paint)
            return
        }
        if (progress >= 0.999f) {
            paint.color = applyAlpha(highlight, alpha)
            canvas.drawText(text, 0, end, x, y, paint)
            return
        }
        val key = (highlight.toLong() shl 32) or (primary.toLong() and 0xFFFFFFFFL)
        if (scratch.sweepKey != key || scratch.sweepShader == null) {
            scratch.sweepShader = LinearGradient(0f, 0f, 1f, 0f, highlight, primary, Shader.TileMode.CLAMP)
            scratch.sweepKey = key
        }
        val shader = scratch.sweepShader
        if (shader == null) {
            paint.color = applyAlpha(primary, alpha)
            canvas.drawText(text, 0, end, x, y, paint)
            return
        }
        val split = x + width * progress
        val feather = max(6f, paint.textSize * 0.12f)
        scratch.sweepMatrix.setScale(feather, 1f)
        scratch.sweepMatrix.postTranslate(split - feather * 0.5f, 0f)
        shader.setLocalMatrix(scratch.sweepMatrix)
        paint.shader = shader
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        canvas.drawText(text, 0, end, x, y, paint)
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawGenericFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val templateBoost = when (style.templateId) {
            CaptionTemplateId.KINETIC_GRUNGE -> 1.18f
            CaptionTemplateId.EDITORIAL_SCRATCH -> 1.08f
            else -> 1.0f
        }
        val fontPx = minDim * BASE_FONT_RATIO * templateBoost *
            style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val typeface = resolveCustomTypeface(style.customFontPath) ?: when (style.templateId) {
            CaptionTemplateId.EDITORIAL_SCRATCH -> editorialRegularTypeface
            CaptionTemplateId.KINETIC_GRUNGE -> resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
            CaptionTemplateId.TYPEWRITER -> resolveTypeface(CaptionFontFamily.MONOSPACE)
            else -> resolveTypeface(style.fontFamily)
        }
        val fillPaint = scratch.fillPaint
        val strokePaint = scratch.strokePaint
        fillPaint.typeface = typeface
        fillPaint.textSize = fontPx
        fillPaint.letterSpacing = 0f
        fillPaint.textAlign = Paint.Align.LEFT
        fillPaint.textScaleX = 1f
        fillPaint.shader = null
        fillPaint.xfermode = null
        fillPaint.clearShadowLayer()
        strokePaint.typeface = typeface
        strokePaint.textSize = fontPx
        strokePaint.letterSpacing = 0f
        strokePaint.textAlign = Paint.Align.LEFT
        strokePaint.strokeWidth = fontPx * style.strokeWidthFraction.coerceIn(CaptionStyleBounds.STROKE_WIDTH_RANGE)
        val spaceW = fillPaint.measureText(" ")
        val count = collectWords(scratch, frameState, fillPaint)
        if (count == 0) return
        val maxContentW = widthPx * if (heightPx > widthPx) 0.80f else MAX_LINE_WIDTH_RATIO
        val rowCount = buildRows(scratch, count, spaceW, maxContentW, 3)
        val fm = fillPaint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * LINE_SPACING_MULTIPLIER
        val blockH = lineHeight * rowCount
        var maxBlockW = 0f
        for (r in 0 until rowCount) maxBlockW = max(maxBlockW, scratch.rowWidths[r])
        val edge = minDim * EDGE_MARGIN_RATIO
        val halfBound = maxBlockW * 0.5f + edge
        val cx = (widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE))
            .coerceIn(halfBound, max(halfBound, widthPx - halfBound))
        val desiredY = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val minCy = blockH * 0.5f + edge
        val maxCy = max(minCy, heightPx - blockH * 0.5f - edge)
        val cy = desiredY.coerceIn(minCy, maxCy)
        val blockTop = cy - blockH * 0.5f
        val lineAlpha = frameState.lineAlpha.coerceIn(0f, 1f)

        when (style.templateId) {
            CaptionTemplateId.KINETIC_GRUNGE -> drawFilmGrain(
                canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 80_000L, 18,
                0xFFFFFFFF.toInt(), lineAlpha * 0.5f, minDim,
            )
            CaptionTemplateId.EDITORIAL_SCRATCH -> {
                drawVignette(
                    canvas, scratch, widthPx, heightPx, widthPx * 0.5f, heightPx * 0.5f,
                    max(widthPx, heightPx) * 0.75f, 0x00000000, 0x59200A06, lineAlpha, 0x11L,
                )
                drawVerticalScratches(
                    canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 83_333L, 4,
                    0xFFFCA5A5.toInt(), lineAlpha,
                )
            }
            else -> Unit
        }
        if (style.backgroundBoxEnabled && !style.transparentBackground) {
            val padH = fontPx * 0.45f
            val padV = fontPx * 0.22f
            scratch.boxRect.set(cx - maxBlockW * 0.5f - padH, blockTop - padV, cx + maxBlockW * 0.5f + padH, blockTop + blockH + padV)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(style.backgroundBoxColorArgb.toInt(), lineAlpha)
            canvas.drawRoundRect(scratch.boxRect, fontPx * 0.28f, fontPx * 0.28f, scratch.boxPaint)
        }
        val baselineOffset = -fm.ascent + (lineHeight - (fm.descent - fm.ascent)) * 0.5f
        var globalIndex = 0
        for (r in 0 until rowCount) {
            val rowW = scratch.rowWidths[r]
            val baselineY = blockTop + r * lineHeight + baselineOffset
            var cursorX = cx - rowW * 0.5f
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                val st = scratch.wordStates[i]
                val fullW = scratch.wordWidths[i]
                if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                    val wordCx = cursorX + fullW * 0.5f
                    val wordCy = baselineY + (fm.ascent + fm.descent) * 0.5f
                    val combined = (lineAlpha * st.alpha).coerceIn(0f, 1f)
                    val visibleEnd = min(st.visibleCharCount, st.displayText.length)
                    canvas.save()
                    if (st.scale != 1f) canvas.scale(st.scale, st.scale, wordCx, wordCy)
                    if (style.templateId == CaptionTemplateId.KINETIC_GRUNGE) {
                        val tilt = ((globalIndex * 37) % 5 - 2) * 0.9f
                        canvas.rotate(tilt, wordCx, wordCy)
                    }
                    if (style.rainFontEnabled) {
                        drawRainWord(canvas, scratch, st, visibleEnd, cursorX, baselineY, fullW, fm, fontPx, globalIndex, frameState, style, combined)
                    } else {
                        drawGenericWord(canvas, scratch, st, visibleEnd, cursorX, baselineY, fullW, fontPx, style, combined, fillPaint, strokePaint)
                    }
                    if (style.templateId == CaptionTemplateId.TYPEWRITER && st.isActive && frameState.showCursor) {
                        val blinkOn = ((frameState.presentationTimeUs / 530_000L) and 1L) == 0L
                        if (blinkOn) {
                            val visW = fillPaint.measureText(st.displayText, 0, visibleEnd)
                            val caretX = cursorX + visW + fontPx * 0.12f
                            val caretW = max(2f, fontPx * 0.08f)
                            scratch.boxPaint.color = applyAlpha(style.highlightColorArgb.toInt(), combined)
                            canvas.drawRect(caretX, baselineY + fm.ascent * 0.92f, caretX + caretW, baselineY + fm.descent * 0.85f, scratch.boxPaint)
                        }
                    }
                    canvas.restore()
                }
                cursorX += fullW + spaceW
                globalIndex++
            }
        }
    }

    private fun drawGenericWord(
        canvas: Canvas,
        scratch: RenderScratch,
        st: WordRenderState,
        visibleEnd: Int,
        x: Float,
        y: Float,
        width: Float,
        fontPx: Float,
        style: CaptionStyle,
        alpha: Float,
        fillPaint: Paint,
        strokePaint: Paint,
    ) {
        val isHero = st.emphasis >= HERO_EMPHASIS
        val primary = style.primaryColorArgb.toInt()
        val highlight = style.highlightColorArgb.toInt()
        when (style.templateId) {
            CaptionTemplateId.EDITORIAL_SCRATCH -> {
                val useItalic = isHero || st.isActive
                val face = if (useItalic) editorialItalicTypeface else editorialRegularTypeface
                fillPaint.typeface = face
                val glow = max(3f, fontPx * (0.14f + 0.10f * st.beatPulse))
                fillPaint.setShadowLayer(glow, 0f, 0f, applyAlpha(0xCCDC2626.toInt(), alpha * 0.7f))
                fillPaint.color = applyAlpha(if (isHero) highlight else primary, alpha)
                canvas.drawText(st.displayText, 0, visibleEnd, x, y, fillPaint)
                fillPaint.clearShadowLayer()
                fillPaint.typeface = resolveCustomTypeface(style.customFontPath) ?: editorialRegularTypeface
            }
            CaptionTemplateId.KINETIC_GRUNGE -> {
                if (style.shadowEnabled) {
                    fillPaint.setShadowLayer(max(3f, fontPx * 0.16f), fontPx * 0.03f, fontPx * 0.04f, applyAlpha(style.shadowColorArgb.toInt(), alpha))
                }
                strokePaint.strokeWidth = fontPx * (0.07f + 0.03f * st.beatPulse)
                strokePaint.color = applyAlpha(style.strokeColorArgb.toInt(), alpha)
                canvas.drawText(st.displayText, 0, visibleEnd, x, y, strokePaint)
                fillPaint.color = applyAlpha(if (isHero) highlight else primary, alpha)
                canvas.drawText(st.displayText, 0, visibleEnd, x, y, fillPaint)
                fillPaint.clearShadowLayer()
            }
            CaptionTemplateId.POP_IN -> {
                if (style.strokeWidthFraction > 0.005f) {
                    strokePaint.color = applyAlpha(style.strokeColorArgb.toInt(), alpha)
                    canvas.drawText(st.displayText, 0, visibleEnd, x, y, strokePaint)
                }
                if (style.shadowEnabled) {
                    fillPaint.setShadowLayer(max(3f, fontPx * 0.16f), 0f, fontPx * 0.03f, applyAlpha(style.shadowColorArgb.toInt(), alpha))
                }
                fillPaint.color = applyAlpha(if (isHero) highlight else primary, alpha)
                canvas.drawText(st.displayText, 0, visibleEnd, x, y, fillPaint)
                fillPaint.clearShadowLayer()
            }
            CaptionTemplateId.TYPEWRITER, CaptionTemplateId.CLEAN_SUBTITLE -> {
                if (style.templateId == CaptionTemplateId.CLEAN_SUBTITLE && style.shadowEnabled) {
                    fillPaint.setShadowLayer(max(2f, fontPx * 0.10f), 0f, fontPx * 0.02f, applyAlpha(style.shadowColorArgb.toInt(), alpha))
                }
                if (style.templateId == CaptionTemplateId.TYPEWRITER && style.strokeWidthFraction > 0.005f) {
                    strokePaint.color = applyAlpha(style.strokeColorArgb.toInt(), alpha)
                    canvas.drawText(st.displayText, 0, visibleEnd, x, y, strokePaint)
                }
                fillPaint.color = applyAlpha(if (st.isActive && isHero) highlight else primary, alpha)
                canvas.drawText(st.displayText, 0, visibleEnd, x, y, fillPaint)
                fillPaint.clearShadowLayer()
            }
            else -> {
                if (style.shadowEnabled) {
                    fillPaint.setShadowLayer(max(3f, fontPx * 0.18f), 0f, 0f, applyAlpha(style.shadowColorArgb.toInt(), alpha))
                }
                if (style.strokeWidthFraction > 0.005f) {
                    strokePaint.strokeWidth = fontPx * style.strokeWidthFraction.coerceIn(CaptionStyleBounds.STROKE_WIDTH_RANGE) *
                        (1f + 0.35f * st.beatPulse)
                    strokePaint.color = applyAlpha(style.strokeColorArgb.toInt(), alpha)
                    canvas.drawText(st.displayText, 0, visibleEnd, x, y, strokePaint)
                }
                drawSweepText(canvas, scratch, fillPaint, st.displayText, visibleEnd, x, y, width, st.fillProgress, primary, highlight, alpha)
                fillPaint.clearShadowLayer()
            }
        }
    }

    private fun drawRainWord(
        canvas: Canvas,
        scratch: RenderScratch,
        st: WordRenderState,
        visibleEnd: Int,
        x: Float,
        y: Float,
        width: Float,
        fm: Paint.FontMetrics,
        fontPx: Float,
        wordIndex: Int,
        frameState: CaptionFrameState,
        style: CaptionStyle,
        alpha: Float,
    ) {
        val padX = fontPx * 0.35f
        val padY = fontPx * 0.45f
        val glyphH = (fm.descent - fm.ascent).coerceAtLeast(fontPx * 0.7f)
        val sceneW = width + padX * 2f
        val sceneH = glyphH + padY * 2f
        val scene = RainGlassRefractionEngine.acquireScene(sceneW, sceneH)
        val sceneCanvas = scene?.drawCanvas
        if (scene == null || sceneCanvas == null) {
            scratch.fillPaint.color = applyAlpha(style.primaryColorArgb.toInt(), alpha)
            canvas.drawText(st.displayText, 0, visibleEnd, x, y, scratch.fillPaint)
            return
        }
        val s = scene.scale
        val localX = padX * s
        val localBaseline = (padY - fm.ascent) * s
        val paint = scratch.fxPaint
        paint.typeface = scratch.fillPaint.typeface
        paint.textSize = fontPx * s
        paint.letterSpacing = 0f
        paint.textAlign = Paint.Align.LEFT
        paint.textScaleX = 1f
        paint.shader = null
        paint.clearShadowLayer()
        val dark = isLightColor(style.primaryColorArgb.toInt()).not()
        paint.color = applyAlpha(style.primaryColorArgb.toInt(), 1f)
        sceneCanvas.drawText(st.displayText, 0, visibleEnd, localX, localBaseline, paint)
        if (st.fillProgress > 0.001f) {
            paint.color = applyAlpha(style.highlightColorArgb.toInt(), st.fillProgress)
            sceneCanvas.drawText(st.displayText, 0, visibleEnd, localX, localBaseline, paint)
        }
        RainGlassRefractionEngine.composite(
            canvas = canvas,
            scene = scene,
            dstLeft = x - padX,
            dstTop = y + fm.ascent - padY,
            dstWidth = sceneW,
            dstHeight = sceneH,
            fontPxInScene = fontPx * s,
            seed = wordIndex * 131 + frameState.activeLineIndex * 17,
            timeUs = frameState.presentationTimeUs,
            alpha = alpha,
            darkScene = dark,
        )
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawNeonGlowStackFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = frameState.lineAlpha.coerceIn(0f, 1f)
        val fontPx = minDim * BASE_FONT_RATIO * 1.12f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.SANS_BOLD)
        paint.textSize = fontPx
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0.02f
        paint.shader = null
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val spaceW = paint.measureText(" ")
        val maxW = widthPx * MAX_LINE_WIDTH_RATIO
        val rows = buildBalancedRows(scratch, count, spaceW, 2)
        val lineHeight = fontPx * 1.16f
        val blockH = rows * lineHeight
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        if (!style.transparentBackground) {
            val top = (cy - blockH * 0.5f - fontPx * 1.2f).coerceAtLeast(0f)
            val bottom = (cy + blockH * 0.5f + fontPx * 1.2f).coerceAtMost(heightPx)
            val key = (widthPx.toInt().toLong() shl 32) or ((top.toInt().toLong() and 0xFFFFL) shl 16) or (bottom.toInt().toLong() and 0xFFFFL)
            if (scratch.scrimKey != key || scratch.scrimShader == null) {
                scratch.scrimShader = LinearGradient(
                    0f, top, 0f, bottom,
                    intArrayOf(0x00000000, 0x99000000.toInt(), 0x00000000),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                scratch.scrimKey = key
            }
            scratch.boxPaint.shader = scratch.scrimShader
            scratch.boxPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, top, widthPx, bottom, scratch.boxPaint)
            scratch.boxPaint.shader = null
            scratch.boxPaint.alpha = 255
        }
        val neon = if (style.highlightColorArgb != 0xFFFACC15L) style.highlightColorArgb.toInt() else 0xFF22D3EE.toInt()
        val fm = paint.fontMetrics
        val stroke = scratch.strokePaint
        stroke.typeface = paint.typeface
        stroke.textSize = fontPx
        stroke.letterSpacing = 0.02f
        stroke.textAlign = Paint.Align.LEFT
        for (r in 0 until rows) {
            val rowW = rowWidth(scratch, r, spaceW)
            val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
            val y = cy - blockH * 0.5f + r * lineHeight - fm.ascent
            canvas.save()
            canvas.scale(fit, fit, cx, y)
            var cursorX = cx - rowW * 0.5f
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                val st = scratch.wordStates[i]
                val w = scratch.wordWidths[i]
                if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                    val end = min(st.visibleCharCount, st.displayText.length)
                    val a = (alpha * st.alpha).coerceIn(0f, 1f)
                    val isHero = st.emphasis >= HERO_EMPHASIS
                    val glow = max(6f, fontPx * (0.24f + 0.20f * st.emphasis + 0.26f * st.beatPulse))
                    val wordCx = cursorX + w * 0.5f
                    canvas.save()
                    canvas.scale(st.scale, st.scale, wordCx, y + (fm.ascent + fm.descent) * 0.5f)
                    paint.setShadowLayer(glow, 0f, 0f, applyAlpha(neon, a * 0.92f))
                    paint.color = applyAlpha(neon, a * 0.92f)
                    canvas.drawText(st.displayText, 0, end, cursorX, y, paint)
                    stroke.strokeWidth = max(2f, fontPx * 0.05f)
                    stroke.color = applyAlpha(neon, a * 0.85f)
                    canvas.drawText(st.displayText, 0, end, cursorX, y, stroke)
                    paint.clearShadowLayer()
                    paint.color = applyAlpha(if (st.isActive || isHero) 0xFFFFFFFF.toInt() else neon, a)
                    canvas.drawText(st.displayText, 0, end, cursorX, y, paint)
                    canvas.restore()
                }
                cursorX += w + spaceW
            }
            canvas.restore()
        }
        paint.letterSpacing = 0f
    }

    private fun drawMusicPlayerFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = frameState.lineAlpha.coerceIn(0f, 1f)
        val cardAlpha = if (frameState.hasStationaryBackdrop) 1f else alpha
        val fontPx = minDim * BASE_FONT_RATIO * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val cardHalfW = widthPx * 0.44f
        val cardTop = cy - fontPx * 2.6f
        val cardBottom = cy + fontPx * 3.4f
        if (!style.transparentBackground) {
            scratch.boxRect.set(cx - cardHalfW, cardTop, cx + cardHalfW, cardBottom)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(0xE60A0F1A.toInt(), cardAlpha)
            canvas.drawRoundRect(scratch.boxRect, fontPx * 0.5f, fontPx * 0.5f, scratch.boxPaint)
            scratch.fxStrokePaint.color = applyAlpha(0x33FFFFFF, cardAlpha * 0.6f)
            scratch.fxStrokePaint.strokeWidth = max(1f, minDim * 0.0015f)
            canvas.drawRoundRect(scratch.boxRect, fontPx * 0.5f, fontPx * 0.5f, scratch.fxStrokePaint)
        }
        val neighbor = scratch.fxPaint
        neighbor.typeface = resolveTypeface(style.fontFamily)
        neighbor.textSize = fontPx * 0.66f
        neighbor.textAlign = Paint.Align.CENTER
        neighbor.clearShadowLayer()
        neighbor.shader = null
        val maxNeighborW = cardHalfW * 1.8f
        val prev = frameState.previousLineText
        if (prev != null && prev.isNotBlank()) {
            neighbor.color = applyAlpha(0xFFFFFFFF.toInt(), cardAlpha * 0.40f)
            canvas.drawText(ellipsizeToWidth(prev, neighbor, maxNeighborW), cx, cardTop + fontPx * 1.05f, neighbor)
        }
        val next = frameState.nextLineText
        if (next != null && next.isNotBlank()) {
            neighbor.color = applyAlpha(0xFFFFFFFF.toInt(), cardAlpha * 0.35f)
            canvas.drawText(ellipsizeToWidth(next, neighbor, maxNeighborW), cx, cardBottom - fontPx * 1.55f, neighbor)
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(style.fontFamily)
        paint.textSize = fontPx
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        paint.clearShadowLayer()
        val count = collectWords(scratch, frameState, paint)
        if (count > 0) {
            val spaceW = paint.measureText(" ")
            val maxW = cardHalfW * 1.82f
            val rows = buildRows(scratch, count, spaceW, maxW, 2)
            val fm = paint.fontMetrics
            val lineH = (fm.descent - fm.ascent) * 1.2f
            val blockH = rows * lineH
            for (r in 0 until rows) {
                val rowW = rowWidth(scratch, r, spaceW)
                val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                val y = cy - blockH * 0.5f + r * lineH - fm.ascent
                canvas.save()
                canvas.scale(fit, fit, cx, y)
                var cursorX = cx - rowW * 0.5f
                for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                    val st = scratch.wordStates[i]
                    val w = scratch.wordWidths[i]
                    if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                        val end = min(st.visibleCharCount, st.displayText.length)
                        val a = (alpha * st.alpha).coerceIn(0f, 1f)
                        val wordCx = cursorX + w * 0.5f
                        canvas.save()
                        canvas.scale(st.scale, st.scale, wordCx, y + (fm.ascent + fm.descent) * 0.5f)
                        if (st.emphasis >= HERO_EMPHASIS) {
                            paint.setShadowLayer(max(4f, fontPx * (0.18f + 0.2f * st.beatPulse)), 0f, 0f, applyAlpha(0x66FFFFFF, a))
                        }
                        drawSweepText(
                            canvas, scratch, paint, st.displayText, end, cursorX, y, w, st.fillProgress,
                            0xFFCBD5E1.toInt(), 0xFFFFFFFF.toInt(), a,
                        )
                        paint.clearShadowLayer()
                        canvas.restore()
                    }
                    cursorX += w + spaceW
                }
                canvas.restore()
            }
        }
        var beat = 0f
        for (i in 0 until count) beat = max(beat, scratch.wordStates[i]?.beatPulse ?: 0f)
        val barW = cardHalfW * 1.7f
        val barLeft = cx - barW * 0.5f
        val barY = cardBottom - fontPx * 0.75f
        val barH = max(3f, fontPx * 0.10f)
        scratch.boxRect.set(barLeft, barY - barH * 0.5f, barLeft + barW, barY + barH * 0.5f)
        scratch.boxPaint.color = applyAlpha(0xFFFFFFFF.toInt(), cardAlpha * 0.26f)
        canvas.drawRoundRect(scratch.boxRect, barH * 0.5f, barH * 0.5f, scratch.boxPaint)
        val progress = frameState.songProgressFraction.coerceIn(0f, 1f)
        val fillRight = barLeft + barW * progress
        scratch.boxRect.set(barLeft, barY - barH * 0.5f, max(barLeft + barH, fillRight), barY + barH * 0.5f)
        scratch.boxPaint.color = applyAlpha(0xFFFFFFFF.toInt(), cardAlpha * 0.92f)
        canvas.drawRoundRect(scratch.boxRect, barH * 0.5f, barH * 0.5f, scratch.boxPaint)
        scratch.fxPaint.color = applyAlpha(0xFFFFFFFF.toInt(), cardAlpha * (0.35f + 0.45f * beat))
        canvas.drawCircle(fillRight, barY, max(4f, fontPx * (0.16f + 0.06f * beat)), scratch.fxPaint)
        neighbor.textAlign = Paint.Align.LEFT
    }

    private fun drawKineticCollageFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = frameState.lineAlpha.coerceIn(0f, 1f)
        val darkScene = (frameState.activeLineIndex and 1) == 1
        val ink = if (darkScene) MIST_SILVER else MIST_DARK
        val fontPx = minDim * BASE_FONT_RATIO * 1.28f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath)
            ?: if (style.rainFontEnabled) geometricLightTypeface else geometricRegularTypeface
        paint.textSize = fontPx
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0.01f
        paint.shader = null
        paint.clearShadowLayer()
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val spaceW = paint.measureText(" ")
        val maxW = widthPx * 0.80f
        val singleHero = count == 1
        val rows = if (singleHero) buildBalancedRows(scratch, count, spaceW, 1) else buildRows(scratch, count, spaceW, maxW, 3)
        var blockW = 0f
        for (r in 0 until rows) blockW = max(blockW, rowWidth(scratch, r, spaceW))
        val fm = paint.fontMetrics
        val glyphH = (fm.descent - fm.ascent)
        val lineH = glyphH * 1.18f
        val blockH = rows * lineH
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val offsetX = if (count >= 3) ((frameState.activeLineIndex % 3) - 1) * widthPx * 0.05f else 0f
        val blockLeft = (cx + offsetX - blockW * 0.5f).coerceIn(minDim * 0.04f, max(minDim * 0.04f, widthPx - blockW - minDim * 0.04f))
        val blockTop = cy - blockH * 0.5f
        val timeSec = frameState.presentationTimeUs / 1_000_000f
        for (i in 0 until 14) {
            val seed = (i + 1) * 1.618034f
            val nx = ((seed * 37.3f + timeSec * (0.02f + (i % 4) * 0.01f)) % 1f).let { if (it < 0f) it + 1f else it }
            val ny = ((seed * 19.7f + sin(timeSec * 0.6f + seed) * 0.03f) % 1f).let { if (it < 0f) it + 1f else it }
            scratch.fxPaint.color = applyAlpha(if (darkScene) 0x55FFFFFF else 0x332F3A36, alpha * (0.35f + (i % 3) * 0.18f))
            canvas.drawCircle(nx * widthPx, ny * heightPx, minDim * (0.0016f + (i % 3) * 0.001f), scratch.fxPaint)
        }
        if (count >= 3) {
            var sideIdx = -1
            for (i in 0 until count) {
                val st = scratch.wordStates[i]
                if (st != null && st.displayText.length <= 4 && st.emphasis <= CONNECTOR_EMPHASIS) {
                    sideIdx = i
                    break
                }
            }
            if (sideIdx >= 0) {
                val st = scratch.wordStates[sideIdx]
                if (st != null) {
                    val edgePaint = scratch.fxPaint
                    edgePaint.typeface = geometricLightTypeface
                    edgePaint.textSize = fontPx * 0.40f
                    edgePaint.textAlign = Paint.Align.CENTER
                    edgePaint.color = applyAlpha(ink, alpha * 0.55f)
                    canvas.save()
                    canvas.rotate(-90f, widthPx * 0.055f, heightPx * 0.5f)
                    canvas.drawText(st.displayText, widthPx * 0.055f, heightPx * 0.5f, edgePaint)
                    canvas.restore()
                    edgePaint.textAlign = Paint.Align.LEFT
                }
            }
        }
        if (style.rainFontEnabled) {
            val padX = fontPx * 0.5f
            val padY = fontPx * 0.6f
            val sceneW = blockW + padX * 2f
            val sceneH = blockH + padY * 2f
            val scene = RainGlassRefractionEngine.acquireScene(sceneW, sceneH)
            val sceneCanvas = scene?.drawCanvas
            if (scene != null && sceneCanvas != null) {
                drawCollageBlock(sceneCanvas, scratch, rows, spaceW, blockW, lineH, fm, fontPx * scene.scale, ink, alpha, frameState, scene.scale, padX * scene.scale, padY * scene.scale, singleHero)
                RainGlassRefractionEngine.composite(
                    canvas = canvas,
                    scene = scene,
                    dstLeft = blockLeft - padX,
                    dstTop = blockTop - padY,
                    dstWidth = sceneW,
                    dstHeight = sceneH,
                    fontPxInScene = fontPx * scene.scale,
                    seed = frameState.activeLineIndex * 977 + 13,
                    timeUs = frameState.presentationTimeUs,
                    alpha = alpha,
                    darkScene = darkScene,
                )
                return
            }
        }
        drawCollageBlock(canvas, scratch, rows, spaceW, blockW, lineH, fm, fontPx, ink, alpha, frameState, 1f, blockLeft, blockTop, singleHero)
    }

    private fun drawCollageBlock(
        canvas: Canvas,
        scratch: RenderScratch,
        rows: Int,
        spaceW: Float,
        blockW: Float,
        lineH: Float,
        fm: Paint.FontMetrics,
        fontPx: Float,
        ink: Int,
        alpha: Float,
        frameState: CaptionFrameState,
        scale: Float,
        originX: Float,
        originY: Float,
        singleHero: Boolean,
    ) {
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(frameState.style.customFontPath)
            ?: if (frameState.style.rainFontEnabled) geometricLightTypeface else geometricRegularTypeface
        paint.textSize = fontPx
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0.01f
        paint.shader = null
        paint.clearShadowLayer()
        for (r in 0 until rows) {
            val rowW = rowWidth(scratch, r, spaceW) * scale
            val baselineY = originY + r * lineH - fm.ascent * scale
            var cursorX = originX + (blockW * scale - rowW) * 0.5f
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                val st = scratch.wordStates[i]
                val w = scratch.wordWidths[i] * scale
                if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                    val end = min(st.visibleCharCount, st.displayText.length)
                    val a = (alpha * st.alpha).coerceIn(0f, 1f)
                    val isHero = st.emphasis >= HERO_EMPHASIS
                    val wordCx = cursorX + w * 0.5f
                    val wordCy = baselineY + (fm.ascent + fm.descent) * 0.5f * scale
                    canvas.save()
                    val heroBoost = if (singleHero && isHero) 1.10f else 1f
                    canvas.scale(st.scale * heroBoost, st.scale * heroBoost, wordCx, wordCy)
                    paint.color = applyAlpha(ink, a * (if (st.emphasis <= CONNECTOR_EMPHASIS) 0.78f else 1f))
                    if (isHero) {
                        paint.setShadowLayer(max(2f, fontPx * 0.10f), 0f, fontPx * 0.02f, applyAlpha(0x33000000, a))
                    }
                    canvas.drawText(st.displayText, 0, end, cursorX, baselineY, paint)
                    paint.clearShadowLayer()
                    canvas.restore()
                }
                cursorX += w + spaceW * scale
            }
        }
    }

    private fun drawCrimsonZineFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val isCrimson = (frameState.activeLineIndex and 1) == 1
        val bg = if (isCrimson) ZINE_CRIMSON_DEEP else ZINE_CREAM
        val ribbon = if (isCrimson) ZINE_CREAM else ZINE_RIBBON
        val ink = if (isCrimson) 0xFFFFFFFF.toInt() else 0xFF111111.toInt()
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, bg, alpha)
            drawVignette(canvas, scratch, widthPx, heightPx, widthPx * 0.5f, heightPx * 0.5f, max(widthPx, heightPx) * 0.72f, 0x00000000, 0x4D2A1005, alpha, 0x21L)
        }
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val ribbonH = heightPx * 0.14f
        val tilt = ((frameState.activeLineIndex % 4) - 1) * 3.5f
        if (!style.transparentBackground) {
            canvas.save()
            canvas.rotate(tilt, cx, cy)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(ribbon, alpha)
            canvas.drawRect(-widthPx * 0.1f, cy - ribbonH * 0.5f, widthPx * 1.1f, cy + ribbonH * 0.5f, scratch.boxPaint)
            scratch.fxStrokePaint.color = applyAlpha(0xFF000000.toInt(), alpha)
            scratch.fxStrokePaint.strokeWidth = 2f
            canvas.drawLine(-widthPx * 0.1f, cy - ribbonH * 0.5f, widthPx * 1.1f, cy - ribbonH * 0.5f, scratch.fxStrokePaint)
            canvas.drawLine(-widthPx * 0.1f, cy + ribbonH * 0.5f, widthPx * 1.1f, cy + ribbonH * 0.5f, scratch.fxStrokePaint)
            canvas.restore()
            if (isCrimson) {
                val path = scratch.scribblePath
                path.reset()
                val left = widthPx * 0.10f
                val right = widthPx * 0.90f
                path.moveTo(left, cy + ribbonH * 0.1f)
                path.cubicTo(left + (right - left) * 0.3f, cy - ribbonH * 0.55f, left + (right - left) * 0.6f, cy + ribbonH * 0.65f, right, cy - ribbonH * 0.1f)
                scratch.pathMeasure.setPath(path, false)
                val len = scratch.pathMeasure.length
                val progress = frameState.lineProgressFraction
                scratch.segmentPath.reset()
                if (len > 1f && scratch.pathMeasure.getSegment(0f, len * progress, scratch.segmentPath, true)) {
                    scratch.fxStrokePaint.color = applyAlpha(ZINE_PINK, alpha * 0.85f)
                    scratch.fxStrokePaint.strokeWidth = max(2.5f, minDim * 0.006f)
                    canvas.drawPath(scratch.segmentPath, scratch.fxStrokePaint)
                }
            }
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
        paint.textSize = minDim * 0.075f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = -0.02f
        paint.shader = null
        paint.clearShadowLayer()
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val spaceW = paint.measureText(" ")
        val maxW = widthPx * 0.86f
        val rows = buildRows(scratch, count, spaceW, maxW, 2)
        val fm = paint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.14f
        val blockH = rows * lineH
        val entrance = (frameState.lineElapsedUs.toFloat() / 100_000f).coerceIn(0f, 1f)
        val inv = 1f - entrance
        val entranceScale = 0.92f + 0.08f * (1f - inv * inv * inv)
        if (count == 2 && !style.transparentBackground) {
            drawVignette(canvas, scratch, widthPx, heightPx, cx, cy, minDim * 0.62f, 0x00000000, 0x66000000, alpha * 0.8f, 0x22L)
        }
        canvas.save()
        canvas.scale(entranceScale, entranceScale, cx, cy)
        for (r in 0 until rows) {
            val rowW = rowWidth(scratch, r, spaceW)
            val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
            val y = cy - blockH * 0.5f + r * lineH - fm.ascent
            canvas.save()
            canvas.scale(fit, fit, cx, y)
            var cursorX = cx - rowW * 0.5f
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                val st = scratch.wordStates[i]
                val w = scratch.wordWidths[i]
                if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                    val end = min(st.visibleCharCount, st.displayText.length)
                    val a = (frameState.lineAlpha * st.alpha).coerceIn(0f, 1f)
                    val wordCx = cursorX + w * 0.5f
                    canvas.save()
                    canvas.scale(st.scale, st.scale, wordCx, y + (fm.ascent + fm.descent) * 0.5f)
                    drawZineWord(canvas, scratch, st, end, cursorX, y, w, fm, paint, ink, isCrimson, a, i)
                    canvas.restore()
                }
                cursorX += w + spaceW
            }
            canvas.restore()
        }
        canvas.restore()
        paint.letterSpacing = 0f
    }

    private fun drawZineWord(
        canvas: Canvas,
        scratch: RenderScratch,
        st: WordRenderState,
        end: Int,
        x: Float,
        y: Float,
        width: Float,
        fm: Paint.FontMetrics,
        paint: Paint,
        ink: Int,
        isCrimson: Boolean,
        alpha: Float,
        wordIndex: Int,
    ) {
        val text = st.displayText
        val isPeak = st.emphasis >= 0.85f
        val isHero = st.emphasis >= HERO_EMPHASIS
        val styleVariant = if (isPeak) 3 else if (isHero) 2 else (wordIndex and 1)
        when (styleVariant) {
            0 -> {
                paint.typeface = resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
                paint.color = applyAlpha(ink, alpha)
                canvas.drawText(text, 0, end, x, y, paint)
            }
            1 -> {
                paint.typeface = editorialItalicTypeface
                paint.setShadowLayer(max(2f, paint.textSize * 0.10f), 0f, paint.textSize * 0.03f, applyAlpha(0x99000000.toInt(), alpha))
                paint.color = applyAlpha(if (isCrimson) 0xFFFFFFFF.toInt() else ZINE_CREAM, alpha)
                canvas.drawText(text, 0, end, x, y + paint.textSize * 0.06f, paint)
                paint.clearShadowLayer()
            }
            2 -> {
                paint.typeface = ultraHeavyTypeface
                val boxTop = y + fm.ascent * 0.92f
                val boxBottom = y + fm.descent * 0.95f
                val padX = paint.textSize * 0.05f
                var charX = x
                for (idx in 0 until end) {
                    val chW = paint.measureText(text, idx, idx + 1)
                    val tilt = ((idx % 3) - 1) * 4.2f
                    val midX = charX + chW * 0.5f
                    val midY = (boxTop + boxBottom) * 0.5f
                    canvas.save()
                    canvas.rotate(tilt, midX, midY)
                    scratch.boxRect.set(charX - padX, boxTop, charX + chW + padX, boxBottom)
                    scratch.boxPaint.shader = null
                    scratch.boxPaint.color = applyAlpha(ZINE_CREAM, alpha)
                    canvas.drawRect(scratch.boxRect, scratch.boxPaint)
                    scratch.fxStrokePaint.color = applyAlpha(0xFF181818.toInt(), alpha)
                    scratch.fxStrokePaint.strokeWidth = 2f
                    canvas.drawRect(scratch.boxRect, scratch.fxStrokePaint)
                    paint.color = applyAlpha(0xFF111111.toInt(), alpha)
                    canvas.drawText(text, idx, idx + 1, charX, y, paint)
                    canvas.restore()
                    charX += chW + padX * 1.3f
                }
            }
            else -> {
                paint.typeface = editorialRegularTypeface
                paint.setShadowLayer(max(4f, paint.textSize * 0.22f), 0f, 0f, applyAlpha(ZINE_AMBER, alpha * 0.8f))
                paint.color = applyAlpha(ZINE_GOLD, alpha)
                canvas.drawText(text, 0, end, x, y, paint)
                paint.clearShadowLayer()
                scratch.fxStrokePaint.color = applyAlpha(ZINE_GOLD, alpha * 0.9f)
                scratch.fxStrokePaint.strokeWidth = max(2f, paint.textSize * 0.04f)
                val arcR = paint.textSize * 0.55f
                val midY = y + (fm.ascent + fm.descent) * 0.5f
                scratch.boxRect.set(x - arcR * 1.4f, midY - arcR, x - arcR * 0.2f, midY + arcR)
                canvas.drawArc(scratch.boxRect, 110f, 140f, false, scratch.fxStrokePaint)
                scratch.boxRect.set(x + width + arcR * 0.2f, midY - arcR, x + width + arcR * 1.4f, midY + arcR)
                canvas.drawArc(scratch.boxRect, -70f, 140f, false, scratch.fxStrokePaint)
            }
        }
    }

    private fun drawKnockoutMaskFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val paint = scratch.knockoutPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: ultraHeavyTypeface
        paint.textAlign = Paint.Align.CENTER
        paint.letterSpacing = 0.02f
        paint.shader = null
        paint.xfermode = null
        val count = collectWords(scratch, frameState, paint)
        val focus = activeOrLastIndex(scratch, count)
        val st = if (focus >= 0) scratch.wordStates[focus] else null
        val wordText = st?.displayText?.trim().orEmpty()
        var maskAlpha = frameState.lineAlpha.coerceIn(0f, 1f)
        if (frameState.hasStationaryBackdrop) maskAlpha = max(maskAlpha, 1f)
        val isFinalLine = frameState.totalLines > 0 && frameState.activeLineIndex >= frameState.totalLines - 1
        val remainingUs = frameState.lineEndUs - frameState.adjustedTimeUs
        if (isFinalLine && remainingUs in 0L..300_000L) {
            maskAlpha *= (remainingUs.toFloat() / 300_000f).coerceIn(0f, 1f)
        }
        if (style.transparentBackground) {
            if (wordText.isEmpty() || st == null) return
            val size = fitFont(paint, wordText, minDim * 0.17f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE), widthPx * 0.86f)
            val baseline = baselineFor(paint, cy)
            canvas.save()
            canvas.scale(st.scale, st.scale, cx, cy)
            scratch.fillPaint.typeface = paint.typeface
            scratch.fillPaint.textSize = size
            scratch.fillPaint.textAlign = Paint.Align.CENTER
            scratch.fillPaint.letterSpacing = 0.02f
            scratch.fillPaint.color = applyAlpha(0x38FFFFFF, maskAlpha)
            canvas.drawText(wordText, cx, baseline, scratch.fillPaint)
            scratch.strokePaint.typeface = paint.typeface
            scratch.strokePaint.textSize = size
            scratch.strokePaint.textAlign = Paint.Align.CENTER
            scratch.strokePaint.letterSpacing = 0.02f
            scratch.strokePaint.strokeWidth = max(3f, size * 0.04f)
            scratch.strokePaint.color = applyAlpha(0xFFFFFFFF.toInt(), maskAlpha)
            canvas.drawText(wordText, cx, baseline, scratch.strokePaint)
            canvas.restore()
            scratch.fillPaint.textAlign = Paint.Align.LEFT
            scratch.strokePaint.textAlign = Paint.Align.LEFT
            return
        }
        val layer = canvas.saveLayer(0f, 0f, widthPx, heightPx, null)
        try {
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(0xFF000000.toInt(), maskAlpha)
            canvas.drawRect(0f, 0f, widthPx, heightPx, scratch.boxPaint)
            if (wordText.isNotEmpty() && st != null) {
                val size = fitFont(paint, wordText, minDim * 0.17f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE), widthPx * 0.86f)
                val baseline = baselineFor(paint, cy)
                canvas.save()
                canvas.scale(st.scale, st.scale, cx, cy)
                paint.xfermode = dstOutXfermode
                paint.color = 0xFF000000.toInt()
                canvas.drawText(wordText, cx, baseline, paint)
                paint.xfermode = null
                canvas.restore()
            }
        } finally {
            paint.xfermode = null
            canvas.restoreToCount(layer)
        }
    }

    private fun drawColdInvertFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val isLight = (frameState.activeLineIndex and 1) == 0
        val bg = if (isLight) COLD_WHITE else COLD_NAVY
        val fg = if (isLight) 0xFF0A0A0C.toInt() else COLD_WHITE
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, bg, alpha)
            drawFilmGrain(canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 80_000L, 14, fg, alpha * 0.20f, minDim)
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
        paint.textAlign = Paint.Align.CENTER
        paint.letterSpacing = -0.02f
        paint.shader = null
        paint.clearShadowLayer()
        val count = collectWords(scratch, frameState, paint)
        val focus = activeOrLastIndex(scratch, count)
        if (focus < 0) return
        val st = scratch.wordStates[focus] ?: return
        val text = st.displayText.trim()
        if (text.isEmpty()) return
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val size = fitFont(paint, text, minDim * 0.21f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE), widthPx * 0.86f)
        val baseline = baselineFor(paint, cy)
        val stroke = scratch.strokePaint
        stroke.typeface = paint.typeface
        stroke.textSize = size
        stroke.textAlign = Paint.Align.CENTER
        stroke.letterSpacing = -0.02f
        stroke.strokeWidth = max(2f, size * 0.03f)
        canvas.save()
        canvas.scale(st.scale, st.scale, cx, cy)
        if (st.emphasis >= HERO_EMPHASIS) {
            stroke.color = applyAlpha(if (isLight) 0x6622D3EE else 0x66E0F2FE.toInt(), alpha * (0.5f + 0.4f * st.beatPulse))
            stroke.strokeWidth = max(3f, size * 0.055f)
            canvas.drawText(text, cx, baseline, stroke)
        }
        paint.color = applyAlpha(fg, alpha * st.alpha)
        canvas.drawText(text, cx, baseline, paint)
        canvas.restore()
        paint.letterSpacing = 0f
        stroke.textAlign = Paint.Align.LEFT
        stroke.letterSpacing = 0f
    }

    private fun drawCodePoemFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, TERMINAL_BG, alpha)
            scratch.fxStrokePaint.color = applyAlpha(0x10FFFFFF, alpha)
            scratch.fxStrokePaint.strokeWidth = 1f
            val step = max(5f, minDim * 0.008f)
            var y = 0f
            while (y < heightPx) {
                canvas.drawLine(0f, y, widthPx, y, scratch.fxStrokePaint)
                y += step
            }
        }
        val mono = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.MONOSPACE)
        val paint = scratch.fillPaint
        paint.typeface = mono
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        paint.clearShadowLayer()
        val fontPx = minDim * 0.044f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        paint.textSize = fontPx
        val cx = widthPx * 0.5f
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val count = collectWords(scratch, frameState, paint)
        val lineKey = "code:${frameState.activeLineId ?: "gap"}"
        if (scratch.cachedLineKey != lineKey) {
            scratch.textBuilder.setLength(0)
            scratch.textBuilder.append("const feel = \"")
            for (i in 0 until count) {
                val st = scratch.wordStates[i] ?: continue
                if (i > 0) scratch.textBuilder.append(' ')
                scratch.textBuilder.append(st.displayText.lowercase(Locale.US))
            }
            scratch.textBuilder.append("\";")
            scratch.cachedCodeLine = scratch.textBuilder.toString()
            scratch.cachedLineKey = lineKey
        }
        val line = scratch.cachedCodeLine
        if (count > 0 && line.isNotEmpty()) {
            val maxW = widthPx * 0.86f
            val size = fitFont(paint, line, fontPx, maxW)
            val fm = paint.fontMetrics
            val baseline = baselineFor(paint, cy)
            val startX = cx - paint.measureText(line) * 0.5f
            val revealed = max(1, ceil(frameState.lineElapsedUs.toDouble() / 34_000.0).toInt()).coerceAtMost(line.length)
            val quoteStart = line.indexOf('"')
            val quoteEnd = line.lastIndexOf('"')
            var cursorX = startX
            var i = 0
            while (i < revealed) {
                val ch = line[i]
                val tokenEnd = if (ch.isLetterOrDigit()) {
                    var j = i + 1
                    while (j < revealed && line[j].isLetterOrDigit()) j++
                    j
                } else {
                    i + 1
                }
                val inString = quoteStart >= 0 && i > quoteStart && i < quoteEnd
                val color = when {
                    inString -> TERMINAL_EMERALD
                    ch == '"' || ch == ';' || ch == '=' -> IDE_PUNCT
                    i < 5 -> 0xFFC084FC.toInt()
                    else -> TERMINAL_CYAN
                }
                paint.color = applyAlpha(color, alpha)
                canvas.drawText(line, i, tokenEnd, cursorX, baseline, paint)
                cursorX += paint.measureText(line, i, tokenEnd)
                i = tokenEnd
            }
            if (frameState.showCursor) {
                val blinkOn = ((frameState.presentationTimeUs / 480_000L) and 1L) == 0L
                if (blinkOn) {
                    scratch.boxPaint.color = applyAlpha(TERMINAL_EMERALD, alpha)
                    val caretW = max(3f, size * 0.14f)
                    canvas.drawRect(cursorX + 2f, baseline + fm.ascent, cursorX + 2f + caretW, baseline + fm.descent * 0.6f, scratch.boxPaint)
                }
            }
        }
        val barW = widthPx * 0.62f
        val barLeft = cx - barW * 0.5f
        val barY = heightPx * 0.90f
        val barH = max(2.5f, minDim * 0.004f)
        scratch.boxRect.set(barLeft, barY, barLeft + barW, barY + barH)
        scratch.boxPaint.color = applyAlpha(0xFF1F2937.toInt(), alpha)
        canvas.drawRoundRect(scratch.boxRect, barH, barH, scratch.boxPaint)
        val p = frameState.songProgressFraction.coerceIn(0f, 1f)
        scratch.boxRect.set(barLeft, barY, barLeft + barW * p, barY + barH)
        scratch.boxPaint.color = applyAlpha(TERMINAL_CYAN, alpha * 0.9f)
        canvas.drawRoundRect(scratch.boxRect, barH, barH, scratch.boxPaint)
    }

    private fun drawBlackoutKineticFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val isWhite = (frameState.activeLineIndex and 1) == 1
        val stripH = heightPx * 0.38f
        val stripTop = (heightPx - stripH) * 0.5f
        val stripBottom = stripTop + stripH
        val bg = if (isWhite) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val fg = if (isWhite) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, 0xFF000000.toInt(), alpha)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(bg, alpha)
            canvas.drawRect(0f, stripTop, widthPx, stripBottom, scratch.boxPaint)
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
        paint.textAlign = Paint.Align.LEFT
        paint.shader = null
        paint.clearShadowLayer()
        val tick = frameState.presentationTimeUs / 83_333L
        if (!style.transparentBackground) {
            drawVerticalScratches(canvas, scratch, widthPx, heightPx, tick, 3, fg, alpha * 0.8f)
        }
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val climax = count <= 2
        if (climax) {
            val focus = activeOrLastIndex(scratch, count)
            val st = scratch.wordStates[focus] ?: return
            val text = st.displayText
            val end = min(st.visibleCharCount, text.length)
            if (end <= 0) return
            paint.letterSpacing = -0.01f
            paint.textScaleX = 0.82f
            val size = fitFont(paint, text, minDim * 0.26f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE), widthPx * 0.88f)
            paint.textAlign = Paint.Align.CENTER
            val baseline = baselineFor(paint, cy)
            val breathe = 1f + 0.05f * frameState.lineProgressFraction
            canvas.save()
            canvas.scale(st.scale * breathe, st.scale * breathe, cx, cy)
            paint.color = applyAlpha(fg, alpha * st.alpha)
            canvas.drawText(text, 0, end, cx, baseline, paint)
            canvas.restore()
            val w = paint.measureText(text, 0, end)
            for (i in 0 until 16) {
                val h = ((tick * 7919L + i * 104729L) and 0x7FFFFFFFL).toInt()
                val sx = cx + (((h and 0xFF) / 255f) - 0.5f) * w * 1.2f
                val sy = cy + ((((h ushr 8) and 0xFF) / 255f) - 0.5f) * size * 1.4f
                scratch.fxPaint.color = applyAlpha(fg, alpha * (0.25f + (i % 4) * 0.12f))
                canvas.drawCircle(sx, sy, max(1f, minDim * 0.0018f), scratch.fxPaint)
            }
            paint.textScaleX = 1f
            paint.textAlign = Paint.Align.LEFT
            paint.letterSpacing = 0f
        } else {
            paint.letterSpacing = 0f
            paint.textScaleX = 1f
            val fontPx = minDim * 0.045f * style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
            paint.textSize = fontPx
            val recount = collectWords(scratch, frameState, paint)
            val spaceW = paint.measureText(" ")
            val rowW = singleRowWidth(scratch, recount, spaceW)
            val maxW = widthPx * 0.86f
            val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
            val baseline = baselineFor(paint, cy)
            canvas.save()
            canvas.scale(fit, fit, cx, baseline)
            var cursorX = cx - rowW * 0.5f
            for (i in 0 until recount) {
                val st = scratch.wordStates[i]
                val w = scratch.wordWidths[i]
                if (st != null && st.visibleCharCount > 0) {
                    val end = min(st.visibleCharCount, st.displayText.length)
                    val a = alpha * if (st.isActive || st.isSpoken) 1f else 0.35f
                    paint.color = applyAlpha(fg, a)
                    canvas.drawText(st.displayText, 0, end, cursorX, baseline, paint)
                }
                cursorX += w + spaceW
            }
            canvas.restore()
        }
    }

    private fun drawMonitorContrastFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val mode = ((frameState.activeLineIndex % 4) + 4) % 4
        val isLight = mode == 0 || mode == 3
        val bg = if (isLight) MONITOR_WHITE else MONITOR_BLACK
        val fg = if (isLight) 0xFF181818.toInt() else 0xFFFFFFFF.toInt()
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, bg, alpha)
            if (mode == 2) {
                scratch.fxStrokePaint.color = applyAlpha(fg, alpha * 0.10f)
                scratch.fxStrokePaint.strokeWidth = 1f
                var y = 0f
                val step = max(4f, minDim * 0.006f)
                while (y < heightPx) {
                    canvas.drawLine(0f, y, widthPx, y, scratch.fxStrokePaint)
                    y += step
                }
            }
        }
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val paint = scratch.fillPaint
        val stroke = scratch.strokePaint
        paint.shader = null
        paint.clearShadowLayer()
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.textScaleX = 1f
        val custom = resolveCustomTypeface(style.customFontPath)
        when (mode) {
            0 -> {
                paint.typeface = custom ?: geometricRegularTypeface
                paint.textSize = minDim * 0.048f * fontScale
                val count = collectWords(scratch, frameState, paint)
                if (count > 0) {
                    val spaceW = paint.measureText(" ")
                    val rowW = singleRowWidth(scratch, count, spaceW)
                    val maxW = widthPx * MAX_LINE_WIDTH_RATIO
                    val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                    val baseline = baselineFor(paint, cy)
                    canvas.save()
                    canvas.scale(fit, fit, cx, baseline)
                    var cursorX = cx - rowW * 0.5f
                    for (i in 0 until count) {
                        val st = scratch.wordStates[i]
                        val w = scratch.wordWidths[i]
                        if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                            val end = min(st.visibleCharCount, st.displayText.length)
                            paint.color = applyAlpha(fg, alpha * st.alpha)
                            canvas.drawText(st.displayText, 0, end, cursorX, baseline, paint)
                        }
                        cursorX += w + spaceW
                    }
                    canvas.restore()
                }
            }
            1 -> {
                paint.typeface = custom ?: editorialRegularTypeface
                paint.textSize = minDim * 0.082f * fontScale
                val count = collectWords(scratch, frameState, paint)
                if (count > 0) {
                    val spaceW = paint.measureText(" ")
                    val rows = buildBalancedRows(scratch, count, spaceW, 3)
                    val lineH = paint.textSize * 1.10f
                    val blockH = rows * lineH
                    val fm = paint.fontMetrics
                    for (r in 0 until rows) {
                        val rowW = rowWidth(scratch, r, spaceW)
                        val maxW = widthPx * MAX_LINE_WIDTH_RATIO
                        val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                        val y = cy - blockH * 0.5f + r * lineH - fm.ascent
                        canvas.save()
                        canvas.scale(fit, fit, cx, y)
                        var cursorX = cx - rowW * 0.5f
                        for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                            val st = scratch.wordStates[i]
                            val w = scratch.wordWidths[i]
                            if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                                val end = min(st.visibleCharCount, st.displayText.length)
                                paint.color = applyAlpha(fg, alpha * st.alpha)
                                canvas.drawText(st.displayText, 0, end, cursorX, y, paint)
                            }
                            cursorX += w + spaceW
                        }
                        canvas.restore()
                    }
                    drawFilmGrain(canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 120_000L, 8, fg, alpha * 0.5f, minDim)
                }
            }
            2 -> {
                paint.typeface = custom ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
                paint.textSize = minDim * 0.145f * fontScale
                val count = collectWords(scratch, frameState, paint)
                val focus = activeOrLastIndex(scratch, count)
                if (focus >= 0) {
                    val st = scratch.wordStates[focus]
                    if (st != null) {
                        val text = st.displayText.uppercase(Locale.US)
                        paint.textAlign = Paint.Align.CENTER
                        val maxW = widthPx * MAX_LINE_WIDTH_RATIO
                        val rawW = paint.measureText(text).coerceAtLeast(1f)
                        val fitX = min(1f, (maxW / 0.65f) / rawW)
                        val baseline = baselineFor(paint, cy)
                        canvas.save()
                        canvas.scale(0.65f * fitX * st.scale, 1.85f * st.scale, cx, cy)
                        paint.color = applyAlpha(fg, alpha)
                        canvas.drawText(text, cx, baseline, paint)
                        canvas.restore()
                        paint.textAlign = Paint.Align.LEFT
                    }
                }
            }
            else -> {
                paint.typeface = custom ?: resolveTypeface(CaptionFontFamily.SANS_BOLD)
                paint.textSize = minDim * 0.068f * fontScale
                val count = collectWords(scratch, frameState, paint)
                if (count > 0) {
                    val spaceW = paint.measureText(" ")
                    val rows = buildBalancedRows(scratch, count, spaceW, 2)
                    val lineH = paint.textSize * LINE_SPACING_MULTIPLIER
                    val blockH = rows * lineH
                    val fm = paint.fontMetrics
                    stroke.typeface = paint.typeface
                    stroke.textSize = paint.textSize
                    stroke.textAlign = Paint.Align.LEFT
                    stroke.strokeWidth = 2.5f
                    for (r in 0 until rows) {
                        val rowW = rowWidth(scratch, r, spaceW)
                        val maxW = widthPx * MAX_LINE_WIDTH_RATIO
                        val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                        val y = cy - blockH * 0.5f + r * lineH - fm.ascent
                        canvas.save()
                        canvas.scale(fit, fit, cx, y)
                        var cursorX = cx - rowW * 0.5f
                        for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                            val st = scratch.wordStates[i]
                            val w = scratch.wordWidths[i]
                            if (st != null) {
                                if (st.isActive || st.isSpoken) {
                                    paint.color = applyAlpha(fg, alpha)
                                    canvas.drawText(st.displayText, cursorX, y, paint)
                                } else {
                                    stroke.color = applyAlpha(fg, alpha * 0.85f)
                                    canvas.drawText(st.displayText, cursorX, y, stroke)
                                }
                            }
                            cursorX += w + spaceW
                        }
                        canvas.restore()
                    }
                }
            }
        }
        paint.typeface = resolveTypeface(CaptionFontFamily.MONOSPACE)
        paint.textSize = minDim * 0.020f
        paint.textAlign = Paint.Align.CENTER
        paint.color = applyAlpha(fg, alpha * 0.38f)
        canvas.drawText(".mp4", widthPx * 0.5f, heightPx * 0.86f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /**
     * POV_CRIMSON_MASK: State A draws the crimson wash INSIDE saveLayer before DST_OUT
     * so letters punch clean transparent holes revealing full-color video underneath.
     */
    private fun drawPovCrimsonMaskFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * style.position.yFraction.coerceIn(CaptionStyleBounds.POSITION_Y_RANGE)
        val stateA = ((frameState.activeLineIndex / 2) % 2) == 0
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val washAlpha = if (style.transparentBackground) 0.45f else 0.68f
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = -0.03f
        paint.shader = null
        paint.clearShadowLayer()
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) {
            if (stateA) {
                drawFullFrame(canvas, scratch, widthPx, heightPx, POV_WASH, alpha * washAlpha)
            }
            paint.letterSpacing = 0f
            return
        }
        val popT = (frameState.lineElapsedUs.toFloat() / 140_000f).coerceIn(0f, 1f)
        val shifted = popT - 1f
        val popEase = 1f + 2.56f * shifted * shifted * shifted + 1.56f * shifted * shifted
        val pushIn = 1f + 0.12f * frameState.lineProgressFraction
        val combined = (0.82f + 0.18f * popEase) * pushIn
        if (count <= 2) {
            val focus = activeOrLastIndex(scratch, count)
            val st = scratch.wordStates[focus]
            if (st == null) {
                if (stateA) drawFullFrame(canvas, scratch, widthPx, heightPx, POV_WASH, alpha * washAlpha)
                paint.letterSpacing = 0f
                return
            }
            val text = st.displayText.uppercase(Locale.US)
            val end = min(st.visibleCharCount, text.length)
            paint.textAlign = Paint.Align.CENTER
            val size = fitFont(paint, text, minDim * 0.24f * fontScale, widthPx * 0.88f)
            val baseline = baselineFor(paint, cy)
            if (stateA) {
                val layer = canvas.saveLayer(0f, 0f, widthPx, heightPx, null)
                try {
                    drawFullFrame(canvas, scratch, widthPx, heightPx, POV_WASH, alpha * washAlpha)
                    if (end > 0) {
                        scratch.knockoutPaint.typeface = paint.typeface
                        scratch.knockoutPaint.textSize = size
                        scratch.knockoutPaint.letterSpacing = -0.03f
                        scratch.knockoutPaint.textAlign = Paint.Align.CENTER
                        scratch.knockoutPaint.xfermode = dstOutXfermode
                        scratch.knockoutPaint.color = 0xFF000000.toInt()
                        canvas.save()
                        canvas.scale(combined * st.scale, combined * st.scale, cx, cy)
                        canvas.drawText(text, 0, end, cx, baseline, scratch.knockoutPaint)
                        canvas.restore()
                    }
                } finally {
                    scratch.knockoutPaint.xfermode = null
                    canvas.restoreToCount(layer)
                }
            } else if (end > 0) {
                paint.color = applyAlpha(POV_TEXT, alpha * 0.80f * st.alpha)
                canvas.save()
                canvas.scale(combined * st.scale, combined * st.scale, cx, cy)
                canvas.drawText(text, 0, end, cx, baseline, paint)
                canvas.restore()
            }
            paint.textAlign = Paint.Align.LEFT
            paint.letterSpacing = 0f
            return
        }
        val hero = heroIndex(scratch, count)
        val baseFont = minDim * 0.075f * fontScale
        paint.textSize = baseFont
        val recount = collectWords(scratch, frameState, paint)
        val spaceW = paint.measureText(" ")
        val rows = buildBalancedRows(scratch, recount, spaceW, 3)
        var totalH = 0f
        for (r in 0 until rows) {
            var rowHasHero = false
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) if (i == hero) rowHasHero = true
            scratch.fittedSizes[r] = if (rowHasHero) baseFont * 1.8f else baseFont
            totalH += scratch.fittedSizes[r] * 0.88f
        }
        val layer = if (stateA) canvas.saveLayer(0f, 0f, widthPx, heightPx, null) else -1
        try {
            if (stateA) {
                drawFullFrame(canvas, scratch, widthPx, heightPx, POV_WASH, alpha * washAlpha)
            }
            var cursorY = cy - totalH * 0.5f
            for (r in 0 until rows) {
                val rowFont = scratch.fittedSizes[r]
                paint.textSize = rowFont
                val rowSpace = paint.measureText(" ")
                var rowW = 0f
                for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                    val st = scratch.wordStates[i] ?: continue
                    val w = paint.measureText(st.displayText)
                    scratch.wordWidths[i] = w
                    rowW += w + if (i > scratch.rowStart[r]) rowSpace else 0f
                }
                val maxW = widthPx * 0.88f
                val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                val fm = paint.fontMetrics
                val baseline = cursorY - fm.ascent
                canvas.save()
                canvas.scale(fit * combined, fit * combined, cx, baseline)
                var cursorX = cx - rowW * 0.5f
                for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                    val st = scratch.wordStates[i]
                    val w = scratch.wordWidths[i]
                    if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                        val end = min(st.visibleCharCount, st.displayText.length)
                        if (stateA) {
                            scratch.knockoutPaint.typeface = paint.typeface
                            scratch.knockoutPaint.textSize = rowFont
                            scratch.knockoutPaint.letterSpacing = -0.03f
                            scratch.knockoutPaint.textAlign = Paint.Align.LEFT
                            scratch.knockoutPaint.xfermode = dstOutXfermode
                            scratch.knockoutPaint.color = 0xFF000000.toInt()
                            canvas.drawText(st.displayText, 0, end, cursorX, baseline, scratch.knockoutPaint)
                        } else {
                            paint.color = applyAlpha(POV_TEXT, alpha * st.alpha * 0.80f)
                            canvas.drawText(st.displayText, 0, end, cursorX, baseline, paint)
                        }
                    }
                    cursorX += w + rowSpace
                }
                canvas.restore()
                cursorY += rowFont * 0.88f
            }
        } finally {
            scratch.knockoutPaint.xfermode = null
            if (layer >= 0) canvas.restoreToCount(layer)
        }
        paint.letterSpacing = 0f
    }

    private fun drawDarkAgeIdeFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val mono = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.MONOSPACE)
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, IDE_BG, alpha)
            drawFilmGrain(canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 83_333L, 12, 0xFFFFFFFF.toInt(), alpha * 0.10f, minDim)
            val tabW = minDim * 0.42f
            val tabH = minDim * 0.058f
            val tabLeft = widthPx * 0.06f
            val tabTop = heightPx * 0.05f
            scratch.boxRect.set(tabLeft, tabTop, tabLeft + tabW, tabTop + tabH)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(IDE_TAB, alpha)
            canvas.drawRoundRect(scratch.boxRect, tabH * 0.3f, tabH * 0.3f, scratch.boxPaint)
            scratch.boxPaint.color = applyAlpha(IDE_RED, alpha)
            canvas.drawRect(tabLeft, tabTop, tabLeft + tabW, tabTop + max(2f, minDim * 0.003f), scratch.boxPaint)
            scratch.fxPaint.typeface = mono
            scratch.fxPaint.textSize = tabH * 0.46f
            scratch.fxPaint.textAlign = Paint.Align.LEFT
            scratch.fxPaint.color = applyAlpha(IDE_IDENT, alpha * 0.8f)
            canvas.drawText("dark_age.js", tabLeft + tabH * 0.4f, tabTop + tabH * 0.66f, scratch.fxPaint)
        }
        val paint = scratch.fillPaint
        paint.typeface = mono
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        paint.clearShadowLayer()
        paint.textSize = minDim * 0.044f * fontScale
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val lineKey = "ide:${frameState.activeLineId ?: "gap"}"
        if (scratch.cachedLineKey != lineKey) {
            scratch.textBuilder.setLength(0)
            for (i in 0 until count) {
                val st = scratch.wordStates[i] ?: continue
                if (i > 0) scratch.textBuilder.append(' ')
                scratch.textBuilder.append(st.displayText)
            }
            val raw = scratch.textBuilder.toString()
            val words = raw.split(' ')
            scratch.cachedCodeLine = formatDarkAgeCodeLine(words)
            scratch.cachedPrevCode = frameState.previousLineText?.let { formatDarkAgeCodeLine(it.split(' ')) }.orEmpty()
            scratch.cachedNextCode = frameState.nextLineText?.let { formatDarkAgeCodeLine(it.split(' ')) }.orEmpty()
            tokenizeDarkAge(scratch, scratch.cachedCodeLine)
            scratch.cachedLineKey = lineKey
            val base = frameState.activeLineIndex + 10
            scratch.cachedLineNum0 = base.toString()
            scratch.cachedLineNum1 = (base + 1).toString()
            scratch.cachedLineNum2 = (base + 2).toString()
        }
        val line = scratch.cachedCodeLine
        if (line.isEmpty()) return
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val cy = heightPx * 0.50f
        val gutterW = minDim * 0.10f
        val maxCodeW = (widthPx * 0.84f - gutterW).coerceAtLeast(minDim * 0.35f)
        val size = fitFont(paint, line, minDim * 0.044f * fontScale, maxCodeW)
        val fm = paint.fontMetrics
        val lineStep = size * 1.55f
        val startX = widthPx * 0.08f
        val codeX = startX + gutterW
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        val revealed = max(1, ceil(frameState.lineElapsedUs.toDouble() / 38_000.0).toInt()).coerceAtMost(line.length)
        canvas.save()
        canvas.rotate(-4.5f, cx, cy)
        val gutter = scratch.fxPaint
        gutter.typeface = mono
        gutter.textSize = size * 0.72f
        gutter.textAlign = Paint.Align.RIGHT
        gutter.color = applyAlpha(IDE_GUTTER, alpha)
        canvas.drawText(scratch.cachedLineNum0, codeX - minDim * 0.02f, baseline - lineStep, gutter)
        canvas.drawText(scratch.cachedLineNum1, codeX - minDim * 0.02f, baseline, gutter)
        canvas.drawText(scratch.cachedLineNum2, codeX - minDim * 0.02f, baseline + lineStep, gutter)
        gutter.textAlign = Paint.Align.LEFT
        paint.color = applyAlpha(IDE_COMMENT, alpha * 0.42f)
        if (scratch.cachedPrevCode.isNotEmpty()) {
            canvas.drawText(ellipsizeToWidth(scratch.cachedPrevCode, paint, maxCodeW), codeX, baseline - lineStep, paint)
        }
        paint.color = applyAlpha(IDE_COMMENT, alpha * 0.30f)
        if (scratch.cachedNextCode.isNotEmpty()) {
            canvas.drawText(ellipsizeToWidth(scratch.cachedNextCode, paint, maxCodeW), codeX, baseline + lineStep, paint)
        }
        var cursorX = codeX
        var methodStartX = -1f
        var methodEndX = -1f
        var dripCount = 0
        for (t in 0 until scratch.tokenCount) {
            val ts = scratch.tokenStart[t]
            if (ts >= revealed) break
            val te = min(scratch.tokenEnd[t], revealed)
            val kind = scratch.tokenKind[t]
            val color = when (kind) {
                1 -> IDE_PUNCT
                2 -> IDE_RED_GLOW
                else -> IDE_IDENT
            }
            if (kind == 2) {
                paint.setShadowLayer(max(3f, size * 0.22f), 0f, 0f, applyAlpha(IDE_RED_GLOW, alpha * 0.8f))
            } else if (kind == 3) {
                paint.setShadowLayer(max(2f, size * 0.10f), 0f, 0f, applyAlpha(0x66FFFFFF, alpha * 0.5f))
            }
            paint.color = applyAlpha(color, alpha)
            canvas.drawText(line, ts, te, cursorX, baseline, paint)
            paint.clearShadowLayer()
            val w = paint.measureText(line, ts, te)
            if (kind == 3) {
                if (methodStartX < 0f) methodStartX = cursorX
                methodEndX = cursorX + w
            }
            if (kind == 2 && dripCount < 2) {
                val dripLen = size * 1.3f * frameState.lineProgressFraction
                if (dripLen > 2f) {
                    val dripX = cursorX + w * (if (dripCount == 0) 0.35f else 0.72f)
                    val dripY = baseline + fm.descent * 0.4f
                    scratch.fxStrokePaint.color = applyAlpha(IDE_RED_GLOW, alpha * 0.85f)
                    scratch.fxStrokePaint.strokeWidth = 2f
                    canvas.drawLine(dripX, dripY, dripX, dripY + dripLen, scratch.fxStrokePaint)
                    scratch.fxPaint.color = applyAlpha(IDE_RED_GLOW, alpha * 0.85f)
                    canvas.drawCircle(dripX, dripY + dripLen, max(2f, minDim * 0.003f), scratch.fxPaint)
                }
                dripCount++
            }
            cursorX += w
        }
        if (methodStartX >= 0f && methodEndX > methodStartX) {
            scratch.fxStrokePaint.color = applyAlpha(IDE_AMBER, alpha)
            scratch.fxStrokePaint.strokeWidth = max(2.5f, minDim * 0.003f)
            val underY = baseline + fm.descent * 0.85f
            canvas.drawLine(methodStartX, underY, methodEndX, underY, scratch.fxStrokePaint)
        }
        if (frameState.showCursor) {
            val cursorW = size * 0.38f
            val cursorH = size * 1.05f
            val cursorTop = baseline + fm.ascent
            scratch.boxPaint.color = applyAlpha(IDE_RED, alpha * 0.28f)
            scratch.boxRect.set(cursorX + 2f - size * 0.14f, cursorTop - size * 0.14f, cursorX + 2f + cursorW + size * 0.14f, cursorTop + cursorH + size * 0.14f)
            canvas.drawRoundRect(scratch.boxRect, size * 0.14f, size * 0.14f, scratch.boxPaint)
            scratch.boxPaint.color = applyAlpha(IDE_RED, alpha)
            scratch.boxRect.set(cursorX + 2f, cursorTop, cursorX + 2f + cursorW, cursorTop + cursorH)
            canvas.drawRect(scratch.boxRect, scratch.boxPaint)
            val badge = scratch.fxPaint
            badge.typeface = resolveTypeface(CaptionFontFamily.SANS_BOLD)
            badge.textSize = max(10f, size * 0.42f)
            badge.textAlign = Paint.Align.CENTER
            val badgeW = badge.measureText("me") + badge.textSize * 0.9f
            val badgeH = badge.textSize * 1.35f
            val badgeLeft = cursorX + 2f
            val badgeBottom = cursorTop - 2f
            scratch.boxRect.set(badgeLeft, badgeBottom - badgeH, badgeLeft + badgeW, badgeBottom)
            scratch.boxPaint.color = applyAlpha(IDE_RED, alpha)
            canvas.drawRoundRect(scratch.boxRect, badgeH * 0.35f, badgeH * 0.35f, scratch.boxPaint)
            val bfm = badge.fontMetrics
            badge.color = applyAlpha(0xFFFFFFFF.toInt(), alpha)
            canvas.drawText("me", badgeLeft + badgeW * 0.5f, badgeBottom - badgeH * 0.5f - (bfm.ascent + bfm.descent) * 0.5f, badge)
            val braceIdx = line.indexOf('{')
            if (braceIdx >= 0 && braceIdx < revealed) {
                val afterBraceX = codeX + paint.measureText(line, 0, braceIdx + 1)
                val youW = badge.measureText("you") + badge.textSize * 0.9f
                scratch.boxRect.set(afterBraceX, badgeBottom - badgeH, afterBraceX + youW, badgeBottom)
                scratch.boxPaint.color = applyAlpha(0xFFD1D5DB.toInt(), alpha * 0.85f)
                canvas.drawRoundRect(scratch.boxRect, badgeH * 0.35f, badgeH * 0.35f, scratch.boxPaint)
                badge.color = applyAlpha(0xFF111827.toInt(), alpha)
                canvas.drawText("you", afterBraceX + youW * 0.5f, badgeBottom - badgeH * 0.5f - (bfm.ascent + bfm.descent) * 0.5f, badge)
            }
            badge.textAlign = Paint.Align.LEFT
        }
        canvas.restore()
    }

    private fun tokenizeDarkAge(scratch: RenderScratch, line: String) {
        scratch.tokenCount = 0
        var i = 0
        while (i < line.length && scratch.tokenCount < MAX_TOKENS) {
            val ch = line[i]
            val end = if (ch.isLetterOrDigit()) {
                var j = i + 1
                while (j < line.length && line[j].isLetterOrDigit()) j++
                j
            } else {
                i + 1
            }
            val isPunct = end - i == 1 && ch in ".(){};: "
            val tokenLower = line.substring(i, end).lowercase(Locale.US)
            val kind = when {
                isPunct -> 1
                tokenLower in DARK_AGE_RED_TOKENS -> 2
                i > 0 && line[i - 1] == '.' -> 3
                else -> 0
            }
            scratch.tokenStart[scratch.tokenCount] = i
            scratch.tokenEnd[scratch.tokenCount] = end
            scratch.tokenKind[scratch.tokenCount] = kind
            scratch.tokenCount++
            i = end
        }
    }

    private fun drawAcidWaterReflectFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val cx = widthPx * style.position.xFraction.coerceIn(CaptionStyleBounds.POSITION_X_RANGE)
        val textCy = heightPx * 0.42f
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, ACID_BG, alpha)
            drawVignette(canvas, scratch, widthPx, heightPx, cx, textCy, minDim * 0.62f, 0x24C8FF00, 0x00000000, alpha, 0x31L)
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.CONDENSED_DISPLAY)
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        val fontPx = minDim * 0.088f * fontScale
        paint.textSize = fontPx
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val spaceW = paint.measureText(" ")
        val rows = buildBalancedRows(scratch, count, spaceW, 3)
        val lineH = fontPx * 1.06f
        val blockH = rows * lineH
        val bmpW = widthPx.toInt().coerceIn(64, 1080)
        val bmpH = (blockH + fontPx * 1.4f).toInt().coerceIn(64, 720)
        if (scratch.reflectBitmap == null || scratch.reflectWidth != bmpW || scratch.reflectHeight != bmpH) {
            scratch.reflectBitmap?.let { if (!it.isRecycled) it.recycle() }
            val created = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            scratch.reflectBitmap = created
            scratch.reflectCanvas = Canvas(created)
            scratch.reflectWidth = bmpW
            scratch.reflectHeight = bmpH
        }
        val bmp = scratch.reflectBitmap ?: return
        val bmpCanvas = scratch.reflectCanvas ?: return
        bmpCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
        val scaleToBmp = bmpW.toFloat() / widthPx.coerceAtLeast(1f)
        paint.textSize = fontPx * scaleToBmp
        val fm = paint.fontMetrics
        val bmpLineH = lineH * scaleToBmp
        val bmpBlockH = rows * bmpLineH
        val maxW = widthPx * MAX_LINE_WIDTH_RATIO * scaleToBmp
        for (r in 0 until rows) {
            val rowW = rowWidth(scratch, r, spaceW) * scaleToBmp
            val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
            val y = bmpH * 0.5f - bmpBlockH * 0.5f + r * bmpLineH - fm.ascent
            bmpCanvas.save()
            bmpCanvas.scale(fit, fit, bmpW * 0.5f, y)
            var cursorX = bmpW * 0.5f - rowW * 0.5f
            for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                val st = scratch.wordStates[i]
                val w = scratch.wordWidths[i] * scaleToBmp
                if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                    val end = min(st.visibleCharCount, st.displayText.length)
                    val a = (frameState.lineAlpha * st.alpha).coerceIn(0f, 1f)
                    val silver = st.emphasis >= HERO_EMPHASIS
                    val core = if (silver) ACID_SILVER else ACID_LIME
                    val glow = if (silver) 0x88E2E8F0.toInt() else 0xCCC8FF00.toInt()
                    paint.setShadowLayer(fontPx * scaleToBmp * (0.28f + 0.22f * st.beatPulse), 0f, 0f, applyAlpha(glow, a))
                    paint.color = applyAlpha(core, a)
                    val wordCx = cursorX + w * 0.5f
                    bmpCanvas.save()
                    bmpCanvas.scale(st.scale, st.scale, wordCx, y + (fm.ascent + fm.descent) * 0.5f)
                    bmpCanvas.drawText(st.displayText, 0, end, cursorX, y, paint)
                    bmpCanvas.restore()
                    paint.clearShadowLayer()
                }
                cursorX += w + spaceW * scaleToBmp
            }
            bmpCanvas.restore()
        }
        val halfH = (bmpH / scaleToBmp) * 0.5f
        scratch.srcRect.set(0, 0, bmpW, bmpH)
        scratch.dstRect.set(cx - widthPx * 0.5f, textCy - halfH, cx + widthPx * 0.5f, textCy + halfH)
        scratch.bitmapPaint.alpha = 255
        canvas.drawBitmap(bmp, scratch.srcRect, scratch.dstRect, scratch.bitmapPaint)
        RainGlassRefractionEngine.compositeBitmap(
            canvas = canvas,
            source = bmp,
            sourceWidth = bmpW,
            sourceHeight = bmpH,
            dstLeft = cx - widthPx * 0.5f,
            dstTop = textCy - halfH,
            dstWidth = widthPx,
            dstHeight = halfH * 2f,
            fontPxInSource = fontPx * scaleToBmp,
            seed = frameState.activeLineIndex * 613 + 7,
            timeUs = frameState.presentationTimeUs,
            alpha = frameState.lineAlpha.coerceIn(0f, 1f),
            darkScene = true,
        )
        val waterTop = heightPx * 0.72f
        val waterH = heightPx * 0.22f
        val slices = 7
        val srcSliceH = bmpH.toFloat() / slices
        val dstSliceH = waterH / slices
        val timeSec = frameState.presentationTimeUs / 1_000_000f
        for (s in 0 until slices) {
            val srcBottom = (bmpH - (s * srcSliceH).toInt()).coerceIn(1, bmpH)
            val srcTop = (bmpH - ((s + 1) * srcSliceH).toInt()).coerceIn(0, srcBottom - 1)
            val frac = s.toFloat() / (slices - 1).toFloat()
            val waveX = sin(s * 1.4f + timeSec * 5.2f) * (widthPx * 0.018f)
            val sliceAlpha = (0.42f * (1f - frac) + 0.05f * frac) * frameState.lineAlpha
            scratch.srcRect.set(0, srcTop, bmpW, srcBottom)
            scratch.dstRect.set(cx - widthPx * 0.5f + waveX, waterTop + s * dstSliceH, cx + widthPx * 0.5f + waveX, waterTop + (s + 1) * dstSliceH + 1f)
            scratch.bitmapPaint.alpha = (255 * sliceAlpha).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bmp, scratch.srcRect, scratch.dstRect, scratch.bitmapPaint)
        }
        scratch.bitmapPaint.alpha = 255
        if (frameState.lineElapsedUs < 90_000L) {
            val flareA = 1f - frameState.lineElapsedUs.toFloat() / 90_000f
            scratch.fxPaint.color = applyAlpha(ACID_LIME, flareA * 0.7f)
            canvas.drawRect(cx - widthPx * 0.3f, textCy - blockH * 0.5f - 1.5f, cx + widthPx * 0.3f, textCy - blockH * 0.5f + 1.5f, scratch.fxPaint)
        }
    }

    private fun drawWineCreamSerifFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val isCream = (frameState.activeLineIndex % 2) == 0
        val cardH = widthPx * 9f / 16f
        val cardTop = ((heightPx - cardH) * 0.5f).coerceAtLeast(0f)
        val cardBottom = (cardTop + cardH).coerceAtMost(heightPx)
        if (!style.transparentBackground) {
            drawFullFrame(canvas, scratch, widthPx, heightPx, 0xFF000000.toInt(), alpha)
            val center = if (isCream) CREAM_CENTER else WINE_CENTER
            val edge = if (isCream) CREAM_EDGE else WINE_EDGE
            val key = (widthPx.toInt().toLong() shl 32) or (heightPx.toInt().toLong() and 0xFFFFFFFFL) xor (if (isCream) 0x41L else 0x42L)
            val shader = cachedRadial(scratch, key, widthPx * 0.5f, (cardTop + cardBottom) * 0.5f, max(widthPx, cardH) * 0.72f, center, edge)
            scratch.boxPaint.shader = shader
            scratch.boxPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, cardTop, widthPx, cardBottom, scratch.boxPaint)
            scratch.boxPaint.shader = null
            scratch.boxPaint.alpha = 255
        }
        val paint = scratch.fillPaint
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: editorialRegularTypeface
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        val fontPx = minDim * 0.078f * fontScale
        paint.textSize = fontPx
        val count = collectWords(scratch, frameState, paint)
        val textColor = if (isCream) CREAM_TEXT else WINE_TEXT
        if (count > 0) {
            val spaceW = paint.measureText(" ")
            val rows = buildBalancedRows(scratch, count, spaceW, 3)
            val lineH = fontPx * 1.10f
            val blockH = rows * lineH
            val cy = (cardTop + cardBottom) * 0.5f
            val cx = widthPx * 0.5f
            val fm = paint.fontMetrics
            val maxW = widthPx * MAX_LINE_WIDTH_RATIO
            for (r in 0 until rows) {
                val rowW = rowWidth(scratch, r, spaceW)
                val fit = if (rowW > maxW && rowW > 0f) maxW / rowW else 1f
                val y = cy - blockH * 0.5f + r * lineH - fm.ascent
                canvas.save()
                canvas.scale(fit, fit, cx, y)
                var cursorX = cx - rowW * 0.5f
                for (i in scratch.rowStart[r] until scratch.rowEnd[r]) {
                    val st = scratch.wordStates[i]
                    val w = scratch.wordWidths[i]
                    if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                        val end = min(st.visibleCharCount, st.displayText.length)
                        val a = (frameState.lineAlpha * st.alpha).coerceIn(0f, 1f)
                        val glow = if (isCream) 0x382A1E14 else 0x66F5D0A9
                        paint.setShadowLayer(fontPx * (if (isCream) 0.08f else 0.22f + 0.10f * st.beatPulse), 0f, fontPx * 0.03f, applyAlpha(glow, a))
                        paint.color = applyAlpha(textColor, a)
                        val wordCx = cursorX + w * 0.5f
                        canvas.save()
                        canvas.scale(st.scale, st.scale, wordCx, y + (fm.ascent + fm.descent) * 0.5f)
                        canvas.drawText(st.displayText, 0, end, cursorX, y, paint)
                        canvas.restore()
                        paint.clearShadowLayer()
                    }
                    cursorX += w + spaceW
                }
                canvas.restore()
            }
        }
        drawVerticalScratches(canvas, scratch, widthPx, heightPx, frameState.presentationTimeUs / 42_000L, 3, textColor, alpha * 0.5f)
    }

    private fun drawMauveZineSplitFrame(
        canvas: Canvas,
        scratch: RenderScratch,
        widthPx: Float,
        heightPx: Float,
        frameState: CaptionFrameState,
    ) {
        val style = frameState.style
        val minDim = min(widthPx, heightPx)
        val fontScale = style.fontSizeScale.coerceIn(CaptionStyleBounds.FONT_SCALE_RANGE)
        val alpha = if (frameState.hasStationaryBackdrop) 1f else frameState.lineAlpha.coerceIn(0f, 1f)
        val bandH = widthPx * 9f / 16f
        val bandTop = ((heightPx - bandH) * 0.5f).coerceAtLeast(0f)
        val bandBottom = (bandTop + bandH).coerceAtMost(heightPx)
        val bandCy = (bandTop + bandBottom) * 0.5f
        val cx = widthPx * 0.5f
        val invert = (frameState.activeLineIndex and 1) == 1
        val bg = if (invert) MAUVE else PLUM
        val fg = if (invert) PLUM else MAUVE_DUSTY
        if (!style.transparentBackground) {
            drawBars(canvas, scratch, widthPx, heightPx, bandTop, bandBottom)
            scratch.boxPaint.shader = null
            scratch.boxPaint.color = applyAlpha(bg, alpha)
            canvas.drawRect(0f, bandTop, widthPx, bandBottom, scratch.boxPaint)
            if (frameState.activeLineIndex % 4 == 2) {
                scratch.boxPaint.color = applyAlpha(MAUVE, alpha)
                canvas.drawRect(0f, bandCy, widthPx, bandBottom, scratch.boxPaint)
                val cloud = scratch.cloudPath
                cloud.reset()
                val scallops = 6
                val step = widthPx / scallops
                cloud.moveTo(0f, bandTop)
                for (i in 0 until scallops) {
                    val left = i * step
                    cloud.cubicTo(left + step * 0.25f, bandTop - bandH * 0.06f, left + step * 0.75f, bandTop - bandH * 0.06f, left + step, bandTop)
                }
                cloud.lineTo(widthPx, bandTop + bandH * 0.10f)
                cloud.lineTo(0f, bandTop + bandH * 0.10f)
                cloud.close()
                scratch.fxPaint.shader = null
                scratch.fxPaint.color = applyAlpha(MAUVE, alpha * 0.9f)
                canvas.drawPath(cloud, scratch.fxPaint)
            }
        }
        val paint = scratch.fillPaint
        paint.textAlign = Paint.Align.LEFT
        paint.letterSpacing = 0f
        paint.shader = null
        paint.clearShadowLayer()
        paint.typeface = resolveCustomTypeface(style.customFontPath) ?: resolveTypeface(CaptionFontFamily.SANS_BOLD)
        paint.textSize = minDim * 0.044f * fontScale
        val count = collectWords(scratch, frameState, paint)
        if (count == 0) return
        val hero = heroIndex(scratch, count)
        val heroSt = if (hero >= 0) scratch.wordStates[hero] else null
        val lastSt = scratch.wordStates[count - 1]
        val ghostFade = if (count >= 4 && lastSt != null && lastSt.isActive) 0.28f else 1f
        val leadEnd = if (hero > 0) hero else count
        val spaceW = paint.measureText(" ")
        var leadW = 0f
        for (i in 0 until leadEnd) leadW += scratch.wordWidths[i] + if (i > 0) spaceW else 0f
        val maxW = widthPx * 0.86f
        val leadFit = if (leadW > maxW && leadW > 0f) maxW / leadW else 1f
        val leadY = bandTop + bandH * 0.24f
        canvas.save()
        canvas.scale(leadFit, leadFit, cx, leadY)
        var cursorX = cx - leadW * 0.5f
        for (i in 0 until leadEnd) {
            val st = scratch.wordStates[i]
            val w = scratch.wordWidths[i]
            if (st != null && st.alpha > 0.005f && st.visibleCharCount > 0) {
                val end = min(st.visibleCharCount, st.displayText.length)
                paint.color = applyAlpha(fg, alpha * st.alpha)
                canvas.drawText(st.displayText, 0, end, cursorX, leadY, paint)
            }
            cursorX += w + spaceW
        }
        canvas.restore()
        if (heroSt != null && heroSt.alpha > 0.005f && heroSt.visibleCharCount > 0) {
            paint.typeface = editorialRegularTypeface
            val heroFont = minDim * 0.13f * fontScale
            paint.textSize = heroFont
            val text = heroSt.displayText.uppercase(Locale.US)
            val end = min(heroSt.visibleCharCount, text.length)
            val rawW = paint.measureText(text, 0, end).coerceAtLeast(1f)
            val fitX = min(1f, (widthPx * 0.88f / 0.72f) / rawW)
            paint.textAlign = Paint.Align.CENTER
            paint.color = applyAlpha(fg, alpha * heroSt.alpha * ghostFade)
            val baseline = baselineFor(paint, bandCy)
            canvas.save()
            canvas.scale(0.72f * fitX * heroSt.scale, 1.45f * heroSt.scale, cx, bandCy)
            canvas.drawText(text, 0, end, cx, baseline, paint)
            canvas.restore()
            paint.textAlign = Paint.Align.LEFT
        }
        if (count >= 4 && lastSt != null && lastSt.alpha > 0.005f && lastSt.visibleCharCount > 0) {
            paint.typeface = editorialItalicTypeface
            val accFont = minDim * 0.085f * fontScale
            paint.textSize = accFont
            val end = min(lastSt.visibleCharCount, lastSt.displayText.length)
            val text = lastSt.displayText.lowercase(Locale.US)
            val rawW = paint.measureText(text, 0, end).coerceAtLeast(1f)
            val fit = min(1f, (widthPx * 0.82f) / rawW)
            paint.textAlign = Paint.Align.CENTER
            paint.color = applyAlpha(if (invert) PLUM else 0xFFF2E8EE.toInt(), alpha * lastSt.alpha)
            val baseline = baselineFor(paint, bandCy + bandH * 0.10f)
            canvas.save()
            canvas.rotate(-4f, cx, bandCy)
            canvas.scale(fit, fit, cx, bandCy)
            canvas.drawText(text, 0, end, cx, baseline, paint)
            canvas.restore()
            scratch.fxStrokePaint.color = applyAlpha(fg, alpha * 0.7f)
            scratch.fxStrokePaint.strokeWidth = max(1f, minDim * 0.0015f)
            val hairY = bandCy - bandH * 0.16f
            canvas.drawLine(cx - rawW * fit * 0.5f, hairY, cx + rawW * fit * 0.5f, hairY, scratch.fxStrokePaint)
            paint.textAlign = Paint.Align.LEFT
        }
    }

    private fun ellipsizeToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisW = paint.measureText(ellipsis)
        val avail = (maxWidth - ellipsisW).coerceAtLeast(0f)
        var lo = 1
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (paint.measureText(text, 0, mid) <= avail) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo) + ellipsis
    }

    private fun resolveCustomTypeface(path: String?): Typeface? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        return synchronized(customTypefaceCache) {
            customTypefaceCache[path] ?: runCatching { Typeface.createFromFile(file) }.getOrNull()?.also { loaded ->
                if (customTypefaceCache.size >= 12) {
                    val eldest = customTypefaceCache.entries.iterator().next().key
                    customTypefaceCache.remove(eldest)
                }
                customTypefaceCache[path] = loaded
            }
        }
    }

    private fun resolveTypeface(family: CaptionFontFamily): Typeface =
        synchronized(typefaceCache) {
            typefaceCache.getOrPut(family) {
                when (family) {
                    CaptionFontFamily.SANS_BOLD -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    CaptionFontFamily.CONDENSED_DISPLAY -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
                    CaptionFontFamily.MONOSPACE -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    CaptionFontFamily.SERIF_EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
                    CaptionFontFamily.RAIN_GLASS -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                }
            }
        }

    private fun applyAlpha(argb: Int, alphaMultiplier: Float): Int {
        val baseAlpha = (argb ushr 24) and 0xFF
        val scaled = (baseAlpha * alphaMultiplier.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (scaled shl 24) or (argb and 0x00FFFFFF)
    }

    private fun isLightColor(argb: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000 >= 175
    }
}

internal fun formatDarkAgeCodeLine(rawWords: List<String>): String {
    val cleaned = rawWords.mapNotNull { raw ->
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
            }
        }
        sb.toString().takeIf { it.isNotEmpty() }
    }
    if (cleaned.isEmpty()) return ""
    if (cleaned.size == 1) return "${cleaned[0]}();"
    val first = cleaned[0]
    if ((first == "if" || first == "when") && cleaned.size >= 3) {
        val target = cleaned[1]
        val method = toDarkAgeCamelCase(cleaned.subList(2, cleaned.size))
        return "$first ($target.$method()) {"
    }
    val method = toDarkAgeCamelCase(cleaned.subList(1, cleaned.size))
    return "$first.$method();"
}

private fun toDarkAgeCamelCase(parts: List<String>): String {
    if (parts.isEmpty()) return ""
    val sb = StringBuilder()
    for (idx in parts.indices) {
        val word = parts[idx]
        if (idx == 0) {
            sb.append(word)
        } else {
            sb.append(word[0].uppercaseChar())
            if (word.length > 1) {
                sb.append(word.substring(1))
            }
        }
    }
    return sb.toString()
}
