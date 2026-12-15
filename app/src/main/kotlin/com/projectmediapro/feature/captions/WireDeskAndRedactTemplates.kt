package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure-Kotlin deterministic timing, wipe, paging, and zero-allocation formatting math for
 * [WireDeskDispatchTemplate] (Engine #44). Driven strictly by timeline microseconds/milliseconds
 * so paused scrubbing and Media3 export render identical frames.
 */
internal object WireDeskMath {

    private const val PAUSE_ALPHA_FLOOR: Float = 0.28f
    private const val PAUSE_WIPE_FLOOR: Float = 0.35f
    private const val WIPE_DURATION_MS: Float = 150f

    /**
     * Writes `MM:SS.d` (7 ASCII chars) into [dst] starting at index 0 with zero heap allocation.
     * Negative timestamps clamp to `00:00.0`; minutes wrap cleanly past 99 to keep width fixed.
     */
    fun writeTimecode(localMs: Long, dst: CharArray): Int {
        require(dst.size >= 7) { "dst must hold at least 7 chars" }
        val safeMs = if (localMs < 0L) 0L else localMs
        val tenths = ((safeMs / 100L) % 10L).toInt()
        val totalSeconds = safeMs / 1_000L
        val seconds = (totalSeconds % 60L).toInt()
        val minutes = ((totalSeconds / 60L) % 100L).toInt()
        dst[0] = ('0'.code + (minutes / 10)).toChar()
        dst[1] = ('0'.code + (minutes % 10)).toChar()
        dst[2] = ':'
        dst[3] = ('0'.code + (seconds / 10)).toChar()
        dst[4] = ('0'.code + (seconds % 10)).toChar()
        dst[5] = '.'
        dst[6] = ('0'.code + tenths).toChar()
        return 7
    }

    /** Convenience String wrapper for unit tests. */
    fun formatTimecode(localMs: Long): String {
        val buf = CharArray(7)
        writeTimecode(localMs, buf)
        return String(buf)
    }

    /**
     * Writes `DISPATCH · 02/06` into [dst] with zero allocations. Counts clamp to `0..99`.
     */
    fun writeSlug(activeWordOneBased: Int, totalWords: Int, dst: CharArray): Int {
        require(dst.size >= 16) { "dst must hold at least 16 chars" }
        val cur = activeWordOneBased.coerceIn(0, 99)
        val tot = totalWords.coerceIn(0, 99)
        val prefix = "DISPATCH · "
        for (i in prefix.indices) {
            dst[i] = prefix[i]
        }
        var p = prefix.length
        dst[p++] = ('0'.code + (cur / 10)).toChar()
        dst[p++] = ('0'.code + (cur % 10)).toChar()
        dst[p++] = '/'
        dst[p++] = ('0'.code + (tot / 10)).toChar()
        dst[p++] = ('0'.code + (tot % 10)).toChar()
        return p
    }

    fun smoothstep(t: Float): Float {
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        return c * c * (3f - 2f * c)
    }

    fun easeOutCubic(t: Float): Float {
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        val inv = 1f - c
        return 1f - inv * inv * inv
    }

    fun pacingScale(pacingMode: LyricsPacingMode): Float = when (pacingMode) {
        LyricsPacingMode.FAST -> 0.75f
        LyricsPacingMode.SPEECH -> 1.0f
        LyricsPacingMode.MELODIC -> 1.35f
    }

    fun lineProgress(localUs: Long, startUs: Long, endUs: Long): Float {
        val span = endUs - startUs
        if (span <= 0L) return if (localUs >= startUs) 1f else 0f
        return ((localUs - startUs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Computes left-to-right editorial highlighter wipe progress `[0f..1f]` for a word.
     * At `localUs == wordStartUs`, returns [PAUSE_WIPE_FLOOR] so paused seeks on word boundaries
     * immediately show the active word highlight.
     */
    fun wordWipeProgress(
        localUs: Long,
        wordStartUs: Long,
        wordEndUs: Long,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Float {
        if (localUs < wordStartUs) return 0f
        val safeSpeed = if (playbackSpeed.isFinite()) playbackSpeed.coerceIn(0.25f, 4f) else 1f
        val elapsedMs = (localUs - wordStartUs) / 1_000f
        val wordDurMs = max(60f, (wordEndUs - wordStartUs) / 1_000f)
        val wipeWindowMs = min((WIPE_DURATION_MS * pacingScale(pacingMode)) / safeSpeed, wordDurMs)
        val raw = (elapsedMs / wipeWindowMs).coerceIn(0f, 1f)
        return (PAUSE_WIPE_FLOOR + (1f - PAUSE_WIPE_FLOOR) * easeOutCubic(raw)).coerceIn(0f, 1f)
    }

    /** Deterministic live-signal dot alpha in `[0.35f..1.0f]` driven by timeline + beat. */
    fun livePulseAlpha(localMs: Long, beatGlow: Float): Float {
        val safeBeat = if (beatGlow.isFinite()) beatGlow.coerceIn(0f, 1f) else 0f
        val phase = ((localMs % 1_200L) + 1_200L) % 1_200L
        val wave = 0.5f + 0.5f * sin(phase.toDouble() * (2.0 * Math.PI / 1_200.0)).toFloat()
        return (0.35f + 0.48f * wave + 0.17f * safeBeat).coerceIn(0.35f, 1f)
    }

    /**
     * Computes alpha envelope with a paused-seek floor (`0.28f` at `elapsedMs == 0f`) so seeking
     * while paused renders the dispatch card visibly, including zero-length cues.
     */
    fun lineEnvelope(elapsedMs: Float, remainingMs: Float): Float {
        if (!elapsedMs.isFinite() || !remainingMs.isFinite()) return 0f
        if (elapsedMs < 0f || remainingMs < 0f) return 0f
        if (elapsedMs == 0f && remainingMs == 0f) return PAUSE_ALPHA_FLOOR
        val enter = PAUSE_ALPHA_FLOOR + (1f - PAUSE_ALPHA_FLOOR) * smoothstep(elapsedMs / 164f)
        val exit = smoothstep(remainingMs / 134f)
        return (enter * exit).coerceIn(0f, 1f)
    }

    /** Primitive start index of the active page (zero heap allocations in the 60 Hz draw path). */
    fun windowStart(totalWords: Int, activeIndex: Int, maxWordsPerPage: Int = 8): Int {
        if (totalWords <= 0) return 0
        val pageCap = maxWordsPerPage.coerceAtLeast(1)
        val clampedActive = activeIndex.coerceIn(0, totalWords - 1)
        return (clampedActive / pageCap) * pageCap
    }

    /** Primitive exclusive end index of the active page (zero heap allocations). */
    fun windowEndExclusive(totalWords: Int, start: Int, maxWordsPerPage: Int = 8): Int {
        if (totalWords <= 0) return 0
        val pageCap = maxWordsPerPage.coerceAtLeast(1)
        return min(totalWords, start.coerceAtLeast(0) + pageCap)
    }

    /** Convenience IntRange wrapper for unit tests. */
    fun windowRange(totalWords: Int, activeIndex: Int, maxWordsPerPage: Int = 8): IntRange {
        if (totalWords <= 0) return IntRange.EMPTY
        val start = windowStart(totalWords, activeIndex, maxWordsPerPage)
        val endExclusive = windowEndExclusive(totalWords, start, maxWordsPerPage)
        return start until endExclusive
    }

    /** Picks dark ink on bright accents or crisp white on dark accents for guaranteed contrast. */
    fun pickContrastInk(accentArgb: Int): Int {
        val r = (accentArgb ushr 16) and 0xFF
        val g = (accentArgb ushr 8) and 0xFF
        val b = accentArgb and 0xFF
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        return if (luma >= 148f) 0xFF0A0D12.toInt() else 0xFFFFFFFF.toInt()
    }
}

/**
 * Pure-Kotlin deterministic un-redaction, stress-stamp, and flash math for
 * [KineticRedactRevealTemplate] (Engine #45).
 */
internal object RedactRevealMath {

    private const val UNREDACT_DURATION_MS: Float = 140f
    private const val PAUSE_UNREDACT_FLOOR: Float = 0.18f

    /**
     * Returns `0f` while a word is still upcoming (`localUs < wordStartUs`), and snaps smoothly
     * from `0.18f` to `1.0f` via `easeOutExpo` once spoken so the ink bar wipes away cleanly.
     */
    fun unredactProgress(
        localUs: Long,
        wordStartUs: Long,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Float {
        if (localUs < wordStartUs) return 0f
        val safeSpeed = if (playbackSpeed.isFinite()) playbackSpeed.coerceIn(0.25f, 4f) else 1f
        val elapsedMs = (localUs - wordStartUs) / 1_000f
        val windowMs = (UNREDACT_DURATION_MS * WireDeskMath.pacingScale(pacingMode)) / safeSpeed
        val t = (elapsedMs / windowMs).coerceIn(0f, 1f)
        val eased = if (t >= 1f) 1f else (1f - 2.0.pow((-9.0 * t)).toFloat()).coerceIn(0f, 1f)
        return (PAUSE_UNREDACT_FLOOR + (1f - PAUSE_UNREDACT_FLOOR) * eased).coerceIn(0f, 1f)
    }

    /** Accent edge flash intensity peaking mid-wipe and decaying cleanly to 0 at rest. */
    fun trailingFlashAlpha(unredactProgress: Float): Float {
        if (!unredactProgress.isFinite()) return 0f
        val p = unredactProgress.coerceIn(0f, 1f)
        if (p <= 0f || p >= 1f) return 0f
        val peak = sin(p.toDouble() * Math.PI).toFloat()
        return (peak * (1f - 0.35f * p)).coerceIn(0f, 1f)
    }

    /** Computes median word duration in ms using a caller-owned [scratch] array (0 allocations). */
    fun medianWordDurationMs(words: List<CaptionWord>, scratch: LongArray): Float {
        val count = min(words.size, scratch.size)
        if (count <= 0) return 260f
        for (i in 0 until count) {
            scratch[i] = max(40L, (words[i].endUs - words[i].startUs) / 1_000L)
        }
        for (i in 1 until count) {
            val key = scratch[i]
            var j = i - 1
            while (j >= 0 && scratch[j] > key) {
                scratch[j + 1] = scratch[j]
                j--
            }
            scratch[j + 1] = key
        }
        return if (count % 2 == 1) {
            scratch[count / 2].toFloat()
        } else {
            (scratch[count / 2 - 1] + scratch[count / 2]) * 0.5f
        }
    }

    /** Flags key investigative/hook words for persistent inverted accent framing once revealed. */
    fun isStressedWord(word: CaptionWord, medianDurMs: Float): Boolean {
        val trimmed = word.text.trim()
        if (trimmed.isEmpty()) return false
        val durMs = max(0f, (word.endUs - word.startUs) / 1_000f)
        val safeMedian = if (medianDurMs.isFinite() && medianDurMs > 0f) medianDurMs else 260f
        if (durMs >= safeMedian * 1.35f && durMs >= 300f) return true
        val last = trimmed[trimmed.length - 1]
        if (last == '!' || last == '?') return true
        if (trimmed.length >= 3) {
            var hasLetter = false
            var allUpper = true
            for (i in trimmed.indices) {
                val ch = trimmed[i]
                if (ch.isLetter()) {
                    hasLetter = true
                    if (!ch.isUpperCase()) {
                        allUpper = false
                        break
                    }
                }
            }
            if (hasLetter && allUpper) return true
        }
        return false
    }
}

/**
 * Engine #44 — `WIRE_DESK_DISPATCH`
 * Modern investigative-journalism & explainer lower-third dispatch card:
 * - Deep obsidian translucent plinth with an architectural left accent rail and crisp hairline.
 * - Live deterministic `MM:SS.d` timecode + `DISPATCH · XX/YY` word-index slug + progress rail.
 * - Active spoken word receives a left-to-right editorial highlighter wipe with WCAG contrast ink.
 * Zero per-frame Paint/FontMetrics/RectF/Path/IntRange/String/Array allocations (60 Hz safe).
 */
internal class WireDeskDispatchTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.WIRE_DESK_DISPATCH)
    private val sansBoldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val monoBoldFace: Typeface = Typeface.create("monospace", Typeface.BOLD)

    private val plinthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBoldFace
        textAlign = Paint.Align.LEFT
    }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansBoldFace
        textAlign = Paint.Align.LEFT
    }

    private val fm = Paint.FontMetrics()
    private val plinthRect = RectF()
    private val wipeRect = RectF()
    private val plinthClipPath = Path()

    // Pre-allocated scratch buffers (zero per-frame heap allocations).
    private val timecodeChars = CharArray(7)
    private val slugChars = CharArray(24)
    private val displayWords = Array(MAX_WORDS) { "" }
    private val wordWidths = FloatArray(MAX_WORDS)
    private val wordX = FloatArray(MAX_WORDS)
    private val wordRow = IntArray(MAX_WORDS)

    private var cachedLineRef: CaptionLine? = null
    private var cachedUppercase: Boolean = false
    private var cachedWordCount: Int = 0

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        localMs: Long,
        beatGlow: Float,
        line: CaptionLine,
        style: CaptionStyle,
        customFace: Typeface?,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line.words.isEmpty()) return false
        val localUs = localMs * 1_000L
        val rawElapsedMs = (localUs - line.startTimeUs) / 1_000f
        // Guard sub-ms truncation at cue start when line.startTimeUs is not ms-aligned.
        val elapsedMs = if (rawElapsedMs < 0f && localMs == line.startTimeUs / 1_000L) 0f else rawElapsedMs
        val remainingMs = (line.endTimeUs - localUs) / 1_000f
        val env = WireDeskMath.lineEnvelope(elapsedMs, remainingMs)
        if (env <= 0.004f) return false

        val words = line.words
        val totalWords = min(words.size, MAX_WORDS)
        val forceUpper = style.uppercase || templateSpec.forceUppercase
        if (cachedLineRef !== line || cachedUppercase != forceUpper || cachedWordCount != totalWords) {
            for (i in 0 until totalWords) {
                val raw = words[i].text.trim()
                displayWords[i] = if (forceUpper) raw.uppercase(Locale.ROOT) else raw
            }
            cachedLineRef = line
            cachedUppercase = forceUpper
            cachedWordCount = totalWords
        }

        val activeIdx = EditorialCadenceMath.activeWordIndex(words, localUs).coerceIn(0, totalWords - 1)
        val pageStart = WireDeskMath.windowStart(totalWords, activeIdx, MAX_WORDS_PER_PAGE)
        val pageEnd = WireDeskMath.windowEndExclusive(totalWords, pageStart, MAX_WORDS_PER_PAGE)
        val pageCount = pageEnd - pageStart
        if (pageCount <= 0) return false

        val minDim = min(widthPx, heightPx).toFloat()
        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.65f, 1.85f)
        val safeYFrac = (if (style.yFraction.isFinite()) style.yFraction else 0.80f).coerceIn(0.18f, 0.88f)
        val safeBgAlpha = (if (style.backgroundAlpha.isFinite()) style.backgroundAlpha else 0f).coerceIn(0f, 1f)
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)
        val contrastInkArgb = WireDeskMath.pickContrastInk(accentArgb)

        val marginX = widthPx * 0.055f
        val maxCardW = widthPx - marginX * 2f
        val padLeft = minDim * 0.036f
        val padRight = minDim * 0.028f
        val railW = max(3.5f, minDim * 0.0065f)
        val innerMaxW = max(60f, maxCardW - padLeft - padRight - railW)

        wordPaint.typeface = customFace ?: sansBoldFace
        wordPaint.letterSpacing = templateSpec.letterSpacingEm

        var textSize = minDim * templateSpec.sizeFraction * fontScale
        val minTextSize = minDim * 0.024f
        wordPaint.textSize = textSize
        var spaceW = wordPaint.measureText(" ")
        var padWordX = textSize * 0.18f

        // Shrink-to-fit if any single word exceeds the inner card width.
        var widestWord = 0f
        for (k in 0 until pageCount) {
            val w = wordPaint.measureText(displayWords[pageStart + k]) + padWordX * 2f
            if (w > widestWord) widestWord = w
        }
        if (widestWord > innerMaxW && widestWord > 1f) {
            textSize = max(minTextSize, textSize * (innerMaxW / widestWord) * 0.96f)
            wordPaint.textSize = textSize
            spaceW = wordPaint.measureText(" ")
            padWordX = textSize * 0.18f
        }

        // Greedy left-aligned multi-row wrap inside the dispatch plinth.
        var curX = 0f
        var row = 0
        var maxUsedRowW = 0f
        for (k in 0 until pageCount) {
            val w = wordPaint.measureText(displayWords[pageStart + k])
            wordWidths[k] = w
            val needed = if (curX == 0f) w else curX + spaceW + w
            if (curX > 0f && needed > innerMaxW) {
                val finishedRowW = (curX - spaceW).coerceAtLeast(0f)
                if (finishedRowW > maxUsedRowW) maxUsedRowW = finishedRowW
                row++
                curX = 0f
            }
            wordX[k] = curX
            wordRow[k] = row
            curX += w + spaceW
        }
        val lastRowUsed = (curX - spaceW).coerceAtLeast(0f)
        if (lastRowUsed > maxUsedRowW) maxUsedRowW = lastRowUsed
        val rowCount = row + 1

        wordPaint.getFontMetrics(fm)
        val lineH = (fm.descent - fm.ascent) * 1.24f
        var metaSize = max(11f, textSize * 0.42f)
        metaPaint.textSize = metaSize
        metaPaint.letterSpacing = 0.08f

        val slugLen = WireDeskMath.writeSlug(activeIdx + 1, totalWords, slugChars)
        val tcLen = WireDeskMath.writeTimecode(localMs, timecodeChars)
        var metaMinW = metaPaint.measureText(slugChars, 0, slugLen) +
            metaPaint.measureText(timecodeChars, 0, tcLen) + metaSize * 3.2f
        if (metaMinW > innerMaxW && metaMinW > 1f) {
            metaSize = max(7f, metaSize * (innerMaxW / metaMinW) * 0.96f)
            metaPaint.textSize = metaSize
            metaMinW = innerMaxW
        }

        val metaRowH = metaSize * 1.65f
        val padTop = minDim * 0.020f
        val padBottom = minDim * 0.022f

        val contentW = max(maxUsedRowW + padWordX * 2f, metaMinW).coerceAtMost(innerMaxW)
        val cardW = (railW + padLeft + contentW + padRight).coerceAtMost(maxCardW)
        val cardH = padTop + metaRowH + rowCount * lineH + padBottom

        val centerY = heightPx * safeYFrac
        val minTop = heightPx * 0.06f
        val maxTop = max(minTop, heightPx - cardH - heightPx * 0.05f)
        val cardLeft = marginX
        val cardTop = (centerY - cardH * 0.5f).coerceIn(minTop, maxTop)
        val cardRight = cardLeft + cardW
        val cardBottom = cardTop + cardH
        val cornerR = minDim * 0.014f

        val enterSlideY = (1f - WireDeskMath.easeOutCubic((elapsedMs / 164f).coerceIn(0f, 1f))) * (minDim * 0.022f)
        val progress = WireDeskMath.lineProgress(localUs, line.startTimeUs, line.endTimeUs)
        val liveDotAlpha = WireDeskMath.livePulseAlpha(localMs, beatGlow)

        plinthRect.set(cardLeft, cardTop, cardRight, cardBottom)
        plinthClipPath.rewind()
        plinthClipPath.addRoundRect(plinthRect, cornerR, cornerR, Path.Direction.CW)

        canvas.save()
        canvas.translate(0f, enterSlideY)

        // 1. Translucent obsidian dispatch plinth + clipped accent rail & progress hairline.
        val basePlinthAlpha = max(0xD8, (safeBgAlpha * 255f).toInt())
        val plinthAlpha = (basePlinthAlpha * env).toInt().coerceIn(0, 255)
        plinthPaint.color = Color.argb(plinthAlpha, 13, 17, 23)
        canvas.drawPath(plinthClipPath, plinthPaint)

        canvas.save()
        canvas.clipPath(plinthClipPath)

        // Left architectural accent rail
        accentPaint.color = withAlpha(accentArgb, env)
        canvas.drawRect(cardLeft, cardTop, cardLeft + railW, cardBottom, accentPaint)

        // Top hairline + bottom live scrub progress rail
        hairlinePaint.color = Color.argb((0x38 * env).toInt().coerceIn(0, 255), 248, 250, 252)
        val ruleH = max(1.5f, minDim * 0.0022f)
        canvas.drawRect(cardLeft + railW, cardTop, cardRight, cardTop + ruleH, hairlinePaint)

        val progH = max(2.5f, minDim * 0.0038f)
        hairlinePaint.color = Color.argb((0x28 * env).toInt().coerceIn(0, 255), 248, 250, 252)
        canvas.drawRect(cardLeft + railW, cardBottom - progH, cardRight, cardBottom, hairlinePaint)
        val progW = (cardW - railW) * progress
        canvas.drawRect(cardLeft + railW, cardBottom - progH, cardLeft + railW + progW, cardBottom, accentPaint)

        // 2. Meta header row: pulsing live dot + DISPATCH · XX/YY + right-aligned MM:SS.d timecode
        val contentLeft = cardLeft + railW + padLeft
        val metaBaseline = cardTop + padTop + metaSize * 0.95f
        val dotR = metaSize * 0.28f
        val dotCx = contentLeft + dotR
        val dotCy = metaBaseline - metaSize * 0.34f
        accentPaint.color = withAlpha(accentArgb, env * liveDotAlpha)
        canvas.drawCircle(dotCx, dotCy, dotR, accentPaint)

        metaPaint.textAlign = Paint.Align.LEFT
        metaPaint.color = Color.argb((0xCC * env).toInt().coerceIn(0, 255), 226, 232, 240)
        canvas.drawText(slugChars, 0, slugLen, dotCx + dotR * 2.4f, metaBaseline, metaPaint)

        metaPaint.textAlign = Paint.Align.RIGHT
        metaPaint.color = withAlpha(accentArgb, env * 0.92f)
        canvas.drawText(timecodeChars, 0, tcLen, cardRight - padRight, metaBaseline, metaPaint)

        // 3. Caption body rows with horizontal editorial highlighter wipe on active word
        val textTop = cardTop + padTop + metaRowH
        val wipeRadius = textSize * 0.14f
        for (k in 0 until pageCount) {
            val idx = pageStart + k
            val w = words[idx]
            val text = displayWords[idx]
            val drawX = contentLeft + wordX[k]
            val baseline = textTop + wordRow[k] * lineH - fm.ascent

            if (idx == activeIdx) {
                val wipeP = WireDeskMath.wordWipeProgress(localUs, w.startUs, w.endUs, playbackSpeed, pacingMode)
                val fullW = wordWidths[k] + padWordX * 2f
                val leftEdge = drawX - padWordX
                val topEdge = baseline + fm.ascent - textSize * 0.04f
                val bottomEdge = baseline + fm.descent + textSize * 0.04f

                wordPaint.color = withAlpha(primaryArgb, env)
                canvas.drawText(text, drawX, baseline, wordPaint)

                val wipeRight = leftEdge + fullW * wipeP
                if (wipeRight > leftEdge + 1f) {
                    wipeRect.set(leftEdge, topEdge, wipeRight, bottomEdge)
                    canvas.save()
                    canvas.clipRect(wipeRect)
                    accentPaint.color = withAlpha(accentArgb, env)
                    canvas.drawRoundRect(leftEdge, topEdge, leftEdge + fullW, bottomEdge, wipeRadius, wipeRadius, accentPaint)
                    wordPaint.color = withAlpha(contrastInkArgb, env)
                    canvas.drawText(text, drawX, baseline, wordPaint)
                    canvas.restore()
                }
            } else {
                val alphaFactor = if (idx < activeIdx) templateSpec.pastAlpha else templateSpec.upcomingAlpha
                wordPaint.color = withAlpha(primaryArgb, env * alphaFactor)
                canvas.drawText(text, drawX, baseline, wordPaint)
            }
        }

        canvas.restore() // clipPath
        canvas.restore() // translate
        return true
    }

    fun release() {
        cachedLineRef = null
        cachedWordCount = 0
    }

    companion object {
        private const val MAX_WORDS: Int = 64
        private const val MAX_WORDS_PER_PAGE: Int = 8

        private fun withAlpha(argb: Int, alphaFraction: Float): Int {
            val baseA = (argb ushr 24) and 0xFF
            val finalA = (baseA * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            return (argb and 0x00FFFFFF) or (finalA shl 24)
        }
    }
}

/**
 * Engine #45 — `KINETIC_REDACT_REVEAL`
 * High-retention investigative & hook caption engine:
 * - Upcoming words sit occluded under solid geometric ink redaction bars sized to each word's true width.
 * - On the exact spoken millisecond, each bar wipes away left-to-right with an accent trailing flash.
 * - Stressed/emphatic words lock into an inverted accent contrast stamp once revealed.
 * Zero per-frame Paint/FontMetrics/RectF/Path/IntRange/String/Array allocations (60 Hz safe).
 */
internal class KineticRedactRevealTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.KINETIC_REDACT_REVEAL)
    private val condensedBoldFace: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedBoldFace
        textAlign = Paint.Align.LEFT
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedBoldFace
        textAlign = Paint.Align.LEFT
    }

    private val fm = Paint.FontMetrics()
    private val displayWords = Array(MAX_WORDS) { "" }
    private val wordWidths = FloatArray(MAX_WORDS)
    private val wordX = FloatArray(MAX_WORDS)
    private val wordRow = IntArray(MAX_WORDS)
    private val rowWidths = FloatArray(MAX_ROWS)
    private val stressedFlags = BooleanArray(MAX_WORDS)
    private val durationScratch = LongArray(MAX_WORDS)
    private val barRect = RectF()

    private var cachedLineRef: CaptionLine? = null
    private var cachedUppercase: Boolean = true
    private var cachedWordCount: Int = 0

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        localMs: Long,
        beatGlow: Float,
        line: CaptionLine,
        style: CaptionStyle,
        customFace: Typeface?,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line.words.isEmpty()) return false
        val localUs = localMs * 1_000L
        val rawElapsedMs = (localUs - line.startTimeUs) / 1_000f
        val elapsedMs = if (rawElapsedMs < 0f && localMs == line.startTimeUs / 1_000L) 0f else rawElapsedMs
        val remainingMs = (line.endTimeUs - localUs) / 1_000f
        val env = WireDeskMath.lineEnvelope(elapsedMs, remainingMs)
        if (env <= 0.004f) return false

        val words = line.words
        val totalWords = min(words.size, MAX_WORDS)
        val forceUpper = style.uppercase || templateSpec.forceUppercase
        if (cachedLineRef !== line || cachedUppercase != forceUpper || cachedWordCount != totalWords) {
            val medianMs = RedactRevealMath.medianWordDurationMs(words, durationScratch)
            for (i in 0 until totalWords) {
                val raw = words[i].text.trim()
                displayWords[i] = if (forceUpper) raw.uppercase(Locale.ROOT) else raw
                stressedFlags[i] = RedactRevealMath.isStressedWord(words[i], medianMs)
            }
            cachedLineRef = line
            cachedUppercase = forceUpper
            cachedWordCount = totalWords
        }

        val activeIdx = EditorialCadenceMath.activeWordIndex(words, localUs).coerceIn(0, totalWords - 1)
        val pageStart = WireDeskMath.windowStart(totalWords, activeIdx, MAX_WORDS_PER_PAGE)
        val pageEnd = WireDeskMath.windowEndExclusive(totalWords, pageStart, MAX_WORDS_PER_PAGE)
        val pageCount = pageEnd - pageStart
        if (pageCount <= 0) return false

        val minDim = min(widthPx, heightPx).toFloat()
        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.65f, 1.85f)
        val safeYFrac = (if (style.yFraction.isFinite()) style.yFraction else 0.74f).coerceIn(0.18f, 0.86f)
        val safeBgAlpha = (if (style.backgroundAlpha.isFinite()) style.backgroundAlpha else 0f).coerceIn(0f, 1f)
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)
        val contrastInkArgb = WireDeskMath.pickContrastInk(accentArgb)

        val maxRowW = widthPx * 0.86f
        val maxBlockH = heightPx * 0.80f
        val face = customFace ?: condensedBoldFace
        textPaint.typeface = face
        textPaint.letterSpacing = templateSpec.letterSpacingEm
        shadowPaint.typeface = face
        shadowPaint.letterSpacing = templateSpec.letterSpacingEm

        var textSize = minDim * templateSpec.sizeFraction * fontScale
        val minTextSize = minDim * 0.024f
        textPaint.textSize = textSize
        var padWordX = textSize * 0.20f
        var gapX = textSize * 0.34f

        // Shrink-to-fit any oversized single word before wrapping.
        var maxSingle = 0f
        for (k in 0 until pageCount) {
            val w = textPaint.measureText(displayWords[pageStart + k]) + padWordX * 2f
            if (w > maxSingle) maxSingle = w
        }
        if (maxSingle > maxRowW && maxSingle > 1f) {
            textSize = max(minTextSize, textSize * (maxRowW / maxSingle) * 0.95f)
            textPaint.textSize = textSize
            padWordX = textSize * 0.20f
            gapX = textSize * 0.34f
        }

        // Greedy centered wrap into up to MAX_ROWS (= MAX_WORDS_PER_PAGE) rows so no row overflows horizontally.
        var rowCount = wrapRows(pageStart, pageCount, maxRowW, padWordX, gapX)
        textPaint.getFontMetrics(fm)
        var boxH = (fm.descent - fm.ascent) * 1.18f
        var rowGap = textSize * 0.24f
        var totalH = rowCount * boxH + (rowCount - 1) * rowGap

        // One-pass vertical shrink-to-fit if tall wrapped captions exceed viewport height budget.
        if (totalH > maxBlockH && totalH > 1f) {
            textSize = max(minTextSize, textSize * (maxBlockH / totalH) * 0.96f)
            textPaint.textSize = textSize
            padWordX = textSize * 0.20f
            gapX = textSize * 0.34f
            rowCount = wrapRows(pageStart, pageCount, maxRowW, padWordX, gapX)
            textPaint.getFontMetrics(fm)
            boxH = (fm.descent - fm.ascent) * 1.18f
            rowGap = textSize * 0.24f
            totalH = rowCount * boxH + (rowCount - 1) * rowGap
        }
        shadowPaint.textSize = textSize

        val centerX = widthPx * 0.5f
        val centerY = heightPx * safeYFrac
        val minTop = heightPx * 0.08f
        val maxTop = max(minTop, heightPx - totalH - heightPx * 0.06f)
        val topY = (centerY - totalH * 0.5f).coerceIn(minTop, maxTop)
        val cornerR = textSize * 0.08f
        val shadowOff = max(2f, textSize * 0.055f)
        val safeBeat = if (beatGlow.isFinite()) beatGlow.coerceIn(0f, 1f) else 0f

        canvas.save()
        for (k in 0 until pageCount) {
            val idx = pageStart + k
            val w = words[idx]
            val text = displayWords[idx]
            val r = wordRow[k]
            val rowLeft = centerX - rowWidths[r] * 0.5f
            val boxLeft = rowLeft + wordX[k]
            val boxTop = topY + r * (boxH + rowGap)
            val boxW = wordWidths[k] + padWordX * 2f
            val boxRight = boxLeft + boxW
            val boxBottom = boxTop + boxH
            val baseline = boxTop + (boxH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent

            val unredact = RedactRevealMath.unredactProgress(localUs, w.startUs, playbackSpeed, pacingMode)
            val isStressed = stressedFlags[idx]

            // 1. Matte plate behind revealed words for guaranteed readability on bright video.
            if (unredact > 0f) {
                if (isStressed) {
                    backdropPaint.color = withAlpha(accentArgb, env * (0.94f + 0.06f * safeBeat))
                    barRect.set(boxLeft, boxTop, boxRight, boxBottom)
                    canvas.drawRoundRect(barRect, cornerR, cornerR, backdropPaint)
                    textPaint.color = withAlpha(contrastInkArgb, env)
                    canvas.drawText(text, boxLeft + padWordX, baseline, textPaint)
                } else {
                    val basePlate = if (idx == activeIdx) 0xCC else 0x8C
                    val plateAlpha = max(basePlate, (safeBgAlpha * 255f).toInt())
                    backdropPaint.color = Color.argb((plateAlpha * env).toInt().coerceIn(0, 255), 11, 14, 20)
                    barRect.set(boxLeft, boxTop, boxRight, boxBottom)
                    canvas.drawRoundRect(barRect, cornerR, cornerR, backdropPaint)

                    val textAlpha = if (idx == activeIdx) 1f else templateSpec.pastAlpha
                    shadowPaint.color = Color.argb((0xB0 * env * textAlpha).toInt().coerceIn(0, 255), 0, 0, 0)
                    canvas.drawText(text, boxLeft + padWordX + shadowOff, baseline + shadowOff, shadowPaint)

                    textPaint.color = withAlpha(primaryArgb, env * textAlpha)
                    canvas.drawText(text, boxLeft + padWordX, baseline, textPaint)
                }
            }

            // 2. Remaining ink redaction bar (full cover while upcoming; wipes left-to-right on reveal).
            if (unredact < 0.999f) {
                val barLeft = boxLeft + boxW * unredact
                barRect.set(barLeft, boxTop, boxRight, boxBottom)
                val barAlpha = if (unredact == 0f) (0xE8 * env).toInt() else (0xF2 * env).toInt()
                barPaint.color = Color.argb(barAlpha.coerceIn(0, 255), 15, 18, 25)
                canvas.drawRoundRect(barRect, cornerR, cornerR, barPaint)

                val trimH = max(1.5f, textSize * 0.04f)
                flashPaint.color = withAlpha(accentArgb, env * (if (unredact == 0f) 0.40f else 0.95f))
                canvas.drawRect(barLeft, boxTop, boxRight, boxTop + trimH, flashPaint)

                val flashAlpha = RedactRevealMath.trailingFlashAlpha(unredact)
                if (flashAlpha > 0.01f) {
                    val edgeW = max(3f, textSize * 0.11f)
                    val edgeLeft = max(boxLeft, barLeft - edgeW * 0.5f)
                    val edgeRight = min(boxRight, barLeft + edgeW * 0.5f)
                    flashPaint.color = withAlpha(accentArgb, env * flashAlpha)
                    canvas.drawRect(edgeLeft, boxTop, edgeRight, boxBottom, flashPaint)
                }
            }
        }
        canvas.restore()
        return true
    }

    private fun wrapRows(
        pageStart: Int,
        pageCount: Int,
        maxRowW: Float,
        padWordX: Float,
        gapX: Float,
    ): Int {
        var row = 0
        var curX = 0f
        for (r in 0 until MAX_ROWS) rowWidths[r] = 0f
        for (k in 0 until pageCount) {
            val w = textPaint.measureText(displayWords[pageStart + k])
            wordWidths[k] = w
            val boxW = w + padWordX * 2f
            if (curX > 0f && curX + gapX + boxW > maxRowW && row + 1 < MAX_ROWS) {
                rowWidths[row] = curX
                row++
                curX = 0f
            }
            val startX = if (curX == 0f) 0f else curX + gapX
            wordX[k] = startX
            wordRow[k] = row
            curX = startX + boxW
        }
        rowWidths[row] = curX
        return row + 1
    }

    fun release() {
        cachedLineRef = null
        cachedWordCount = 0
    }

    companion object {
        private const val MAX_WORDS: Int = 64
        private const val MAX_WORDS_PER_PAGE: Int = 8
        private const val MAX_ROWS: Int = MAX_WORDS_PER_PAGE

        private fun withAlpha(argb: Int, alphaFraction: Float): Int {
            val baseA = (argb ushr 24) and 0xFF
            val finalA = (baseA * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            return (argb and 0x00FFFFFF) or (finalA shl 24)
        }
    }
}
