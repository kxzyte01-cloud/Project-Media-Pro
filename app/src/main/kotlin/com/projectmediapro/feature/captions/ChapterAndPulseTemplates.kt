package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin deterministic math for [ChapterIndexCardTemplate] (Engine #46).
 * Computes zero-allocation beat index stamps, key-content word emphasis, and continuous
 * word-to-word sliding underline interpolation strictly from timeline timestamps.
 */
internal object ChapterIndexMath {

    private const val SLIDE_DURATION_MS: Float = 135f

    /**
     * Writes `02/08` (5 ASCII chars) into [dst] starting at index 0 with zero heap allocation.
     */
    fun writeBeatIndex(activeWordOneBased: Int, totalWords: Int, dst: CharArray): Int {
        require(dst.size >= 5) { "dst must hold at least 5 chars" }
        val cur = activeWordOneBased.coerceIn(0, 99)
        val tot = totalWords.coerceIn(0, 99)
        dst[0] = ('0'.code + (cur / 10)).toChar()
        dst[1] = ('0'.code + (cur % 10)).toChar()
        dst[2] = '/'
        dst[3] = ('0'.code + (tot / 10)).toChar()
        dst[4] = ('0'.code + (tot % 10)).toChar()
        return 5
    }

    /** Convenience String wrapper for unit tests. */
    fun formatBeatIndex(activeWordOneBased: Int, totalWords: Int): String {
        val buf = CharArray(5)
        writeBeatIndex(activeWordOneBased, totalWords, buf)
        return String(buf)
    }

    /**
     * Identifies high-information tokens (numbers, currency, percentages, or long content words)
     * that merit bold weight in the two-weight documentary typographic hierarchy.
     */
    fun isKeyContentWord(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return false
        var digitCount = 0
        var letterCount = 0
        for (i in trimmed.indices) {
            val ch = trimmed[i]
            if (ch.isDigit()) digitCount++
            else if (ch.isLetter()) letterCount++
            else if (ch == '%' || ch == '$' || ch == '€' || ch == '£' || ch == '₹') return true
        }
        if (digitCount > 0) return true
        return letterCount >= 7
    }

    /**
     * Smooth `[0f..1f]` interpolation factor for sliding the active underline bar from the
     * previous word to the current active word.
     */
    fun underlineSlideProgress(
        localUs: Long,
        wordStartUs: Long,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Float {
        if (localUs <= wordStartUs) return 0f
        val safeSpeed = if (playbackSpeed.isFinite()) playbackSpeed.coerceIn(0.25f, 4f) else 1f
        val elapsedMs = (localUs - wordStartUs) / 1_000f
        val windowMs = (SLIDE_DURATION_MS * WireDeskMath.pacingScale(pacingMode)) / safeSpeed
        return WireDeskMath.easeOutCubic((elapsedMs / windowMs).coerceIn(0f, 1f))
    }

    /** Linear interpolation with finite guard. */
    fun lerp(a: Float, b: Float, t: Float): Float {
        if (!a.isFinite() || !b.isFinite()) return 0f
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        return a + (b - a) * c
    }
}

/**
 * Pure-Kotlin deterministic audio-reactive waveform ribbon math for [PulseWaveLyricTemplate]
 * (Engine #47). Every bar height is driven strictly by `(localMs, beatGlow, barNormX, focusNormX)`
 * so paused seeks and Media3 export render identical frames with zero heap allocations.
 */
internal object PulseWaveMath {

    /**
     * Computes normalized height `[0.14f..1.0f]` for a single waveform bar at [barNormX] in `[0..1]`,
     * peaking smoothly underneath [focusNormX] (the active spoken word's horizontal center).
     */
    fun barHeightFraction(
        barIndex: Int,
        barCount: Int,
        focusNormX: Float,
        localMs: Long,
        beatGlow: Float,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Float {
        if (barCount <= 0) return 0.14f
        val safeFocus = if (focusNormX.isFinite()) focusNormX.coerceIn(0f, 1f) else 0.5f
        val safeBeat = if (beatGlow.isFinite()) beatGlow.coerceIn(0f, 1f) else 0f
        val denom = max(1, barCount - 1).toFloat()
        val barNormX = (barIndex.coerceIn(0, barCount - 1).toFloat() / denom)

        // Gaussian spatial spotlight centered directly under the currently spoken word.
        val dist = abs(barNormX - safeFocus)
        val spotlight = exp((-dist * dist * 16.0)).toFloat()

        // Multi-harmonic deterministic voice/beat oscillation (never reads wall clock).
        val freqScale = when (pacingMode) {
            LyricsPacingMode.FAST -> 1.35
            LyricsPacingMode.SPEECH -> 1.0
            LyricsPacingMode.MELODIC -> 0.72
        }
        val tSec = localMs.coerceIn(-3_600_000_000L, 3_600_000_000L).toDouble() * 0.001 * freqScale
        val h1 = 0.5 + 0.5 * sin(tSec * 9.5 + barIndex * 0.72)
        val h2 = 0.5 + 0.5 * sin(tSec * 15.2 - barIndex * 1.18)
        val harmonic = (0.62 * h1 + 0.38 * h2).toFloat()

        // Edge taper keeps outer bars sleek and prevents blocky ends.
        val edgeTaper = sin(barNormX.toDouble() * Math.PI).toFloat().coerceIn(0.22f, 1f)
        val base = 0.14f + 0.18f * harmonic * edgeTaper
        val focusBoost = (0.44f * harmonic + 0.24f * safeBeat) * spotlight
        return (base + focusBoost).coerceIn(0.14f, 1f)
    }

    /** Normalized upward lift `[0f..1f]` on the active word synced with word arrival and beat. */
    fun activeWordLift(
        localUs: Long,
        wordStartUs: Long,
        beatGlow: Float,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Float {
        val safeBeat = if (beatGlow.isFinite()) beatGlow.coerceIn(0f, 1f) else 0f
        if (localUs < wordStartUs) return 0f
        val safeSpeed = if (playbackSpeed.isFinite()) playbackSpeed.coerceIn(0.25f, 4f) else 1f
        val elapsedMs = (localUs - wordStartUs) / 1_000f
        val windowMs = (120f * WireDeskMath.pacingScale(pacingMode)) / safeSpeed
        val arrive = WireDeskMath.easeOutCubic((elapsedMs / windowMs).coerceIn(0f, 1f))
        return (0.35f + 0.45f * arrive + 0.20f * safeBeat).coerceIn(0f, 1f)
    }
}

/**
 * Engine #46 — `CHAPTER_INDEX_CARD`
 * Floating two-weight documentary & explainer caption engine:
 * - Architectural left vertical progress spine + tabular beat index (`02/08`) that never blocks the frame.
 * - Dual-weight typography (`sans-serif-light` for connective words, `sans-serif` bold for active & key content words).
 * - Smooth word-to-word sliding accent underline cursor directly beneath the active word.
 * Zero per-frame Paint/FontMetrics/RectF/IntRange/String/Array allocations (60 Hz safe).
 */
internal class ChapterIndexCardTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.CHAPTER_INDEX_CARD)
    private val lightFace: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val boldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val monoBoldFace: Typeface = Typeface.create("monospace", Typeface.BOLD)

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val spineBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBoldFace
        textAlign = Paint.Align.CENTER
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }

    private val fm = Paint.FontMetrics()
    private val badgeRect = RectF()
    private val scrimRect = RectF()

    private val indexChars = CharArray(5)
    private val displayWords = Array(MAX_WORDS) { "" }
    private val keyContentFlags = BooleanArray(MAX_WORDS)
    private val wordWidths = FloatArray(MAX_WORDS)
    private val wordX = FloatArray(MAX_WORDS)
    private val wordRow = IntArray(MAX_WORDS)

    private var cachedLineRef: CaptionLine? = null
    private var cachedUppercase: Boolean = false
    private var cachedWordCount: Int = 0
    private var cachedCustomSrc: Typeface? = null
    private var cachedCustomBold: Typeface? = null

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
            for (i in 0 until totalWords) {
                val raw = words[i].text.trim()
                displayWords[i] = if (forceUpper) raw.uppercase(Locale.ROOT) else raw
                keyContentFlags[i] = ChapterIndexMath.isKeyContentWord(raw)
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
        val safeYFrac = (if (style.yFraction.isFinite()) style.yFraction else 0.76f).coerceIn(0.18f, 0.86f)
        val safeBgAlpha = (if (style.backgroundAlpha.isFinite()) style.backgroundAlpha else 0f).coerceIn(0f, 1f)
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)
        val contrastInkArgb = WireDeskMath.pickContrastInk(accentArgb)

        val marginX = widthPx * 0.07f
        val spineW = max(3f, minDim * 0.0045f)
        val spineGap = minDim * 0.028f
        val innerMaxW = max(60f, widthPx - marginX * 2f - spineW - spineGap)
        val maxBlockH = heightPx * 0.78f

        if (cachedCustomSrc !== customFace) {
            cachedCustomSrc = customFace
            cachedCustomBold = customFace?.let { Typeface.create(it, Typeface.BOLD) }
        }
        val activeFace = cachedCustomBold ?: boldFace
        val idleFace = customFace ?: lightFace
        textPaint.letterSpacing = templateSpec.letterSpacingEm
        shadowPaint.letterSpacing = templateSpec.letterSpacingEm

        var textSize = minDim * templateSpec.sizeFraction * fontScale
        val minTextSize = minDim * 0.024f

        // Shrink-to-fit widest word using bold face (worst-case width).
        textPaint.typeface = activeFace
        textPaint.textSize = textSize
        var widest = 0f
        for (k in 0 until pageCount) {
            val w = textPaint.measureText(displayWords[pageStart + k])
            if (w > widest) widest = w
        }
        if (widest > innerMaxW && widest > 1f) {
            textSize = max(minTextSize, textSize * (innerMaxW / widest) * 0.95f)
            textPaint.textSize = textSize
        }

        var rowCount = layoutRows(pageStart, pageCount, activeFace, textSize, innerMaxW)
        textPaint.typeface = activeFace
        textPaint.textSize = textSize
        textPaint.getFontMetrics(fm)
        var lineH = (fm.descent - fm.ascent) * 1.30f
        var badgeH = max(16f, textSize * 0.56f)
        var badgeGap = textSize * 0.28f
        var blockH = badgeH + badgeGap + rowCount * lineH

        if (blockH > maxBlockH && blockH > 1f) {
            textSize = max(minTextSize, textSize * (maxBlockH / blockH) * 0.95f)
            rowCount = layoutRows(pageStart, pageCount, activeFace, textSize, innerMaxW)
            textPaint.typeface = activeFace
            textPaint.textSize = textSize
            textPaint.getFontMetrics(fm)
            lineH = (fm.descent - fm.ascent) * 1.30f
            badgeH = max(14f, textSize * 0.56f)
            badgeGap = textSize * 0.28f
            blockH = badgeH + badgeGap + rowCount * lineH
        }
        shadowPaint.textSize = textSize

        val centerY = heightPx * safeYFrac
        val minTop = heightPx * 0.08f
        val maxTop = max(minTop, heightPx - blockH - heightPx * 0.06f)
        val blockTop = (centerY - blockH * 0.5f).coerceIn(minTop, maxTop)
        val spineLeft = marginX
        val contentLeft = spineLeft + spineW + spineGap

        val enterSlideX = (1f - WireDeskMath.easeOutCubic((elapsedMs / 166f).coerceIn(0f, 1f))) * (-minDim * 0.018f)
        val progress = WireDeskMath.lineProgress(localUs, line.startTimeUs, line.endTimeUs)
        val safeBeat = if (beatGlow.isFinite()) beatGlow.coerceIn(0f, 1f) else 0f

        canvas.save()
        canvas.translate(enterSlideX, 0f)

        // Optional subtle floating scrim when user raises backgroundAlpha (or minimal baseline 0.22f for readability).
        val scrimAlphaFrac = max(0.22f, safeBgAlpha) * env
        scrimPaint.color = Color.argb((scrimAlphaFrac * 255f).toInt().coerceIn(0, 255), 8, 12, 18)
        val padScrim = minDim * 0.018f
        scrimRect.set(
            (spineLeft - padScrim).coerceAtLeast(0f),
            (blockTop - padScrim * 0.8f).coerceAtLeast(0f),
            (widthPx - marginX + padScrim * 0.6f).coerceAtMost(widthPx.toFloat()),
            (blockTop + blockH + padScrim * 0.8f).coerceAtMost(heightPx.toFloat()),
        )
        canvas.drawRoundRect(scrimRect, minDim * 0.014f, minDim * 0.014f, scrimPaint)

        // 1. Vertical progress spine along left edge
        val spineR = spineW * 0.5f
        spineBgPaint.color = Color.argb((0x44 * env).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(spineLeft, blockTop, spineLeft + spineW, blockTop + blockH, spineR, spineR, spineBgPaint)
        accentPaint.color = withAlpha(accentArgb, env)
        val filledH = max(spineW, blockH * progress)
        canvas.drawRoundRect(spineLeft, blockTop, spineLeft + spineW, blockTop + filledH, spineR, spineR, accentPaint)

        // 2. Minimalist tabular beat-index pill (`02/08`) + horizontal hairline rule
        val badgeTextSize = max(10f, badgeH * 0.62f)
        badgePaint.textSize = badgeTextSize
        val indexLen = ChapterIndexMath.writeBeatIndex(activeIdx + 1, totalWords, indexChars)
        val badgeW = badgePaint.measureText(indexChars, 0, indexLen) + badgeH * 0.9f
        badgeRect.set(contentLeft, blockTop, contentLeft + badgeW, blockTop + badgeH)
        accentPaint.color = withAlpha(accentArgb, env * (0.92f + 0.08f * safeBeat))
        canvas.drawRoundRect(badgeRect, badgeH * 0.28f, badgeH * 0.28f, accentPaint)

        badgePaint.color = withAlpha(contrastInkArgb, env)
        badgePaint.getFontMetrics(fm)
        val badgeBaseline = blockTop + (badgeH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
        canvas.drawText(indexChars, 0, indexLen, badgeRect.centerX(), badgeBaseline, badgePaint)

        val ruleY = blockTop + badgeH * 0.5f
        val ruleH = max(1.5f, minDim * 0.002f)
        spineBgPaint.color = Color.argb((0x48 * env).toInt().coerceIn(0, 255), 248, 250, 252)
        val ruleLeft = badgeRect.right + minDim * 0.018f
        val ruleRight = contentLeft + innerMaxW
        if (ruleRight > ruleLeft + 8f) {
            canvas.drawRect(ruleLeft, ruleY - ruleH * 0.5f, ruleRight, ruleY + ruleH * 0.5f, spineBgPaint)
        }

        // Restore body FontMetrics
        textPaint.typeface = activeFace
        textPaint.textSize = textSize
        textPaint.getFontMetrics(fm)

        // 3. Two-weight caption words + continuous sliding underline cursor on active word
        val wordsTop = blockTop + badgeH + badgeGap
        val shadowOff = max(2f, textSize * 0.055f)
        var activeK = -1
        for (k in 0 until pageCount) {
            val idx = pageStart + k
            val text = displayWords[idx]
            val isActive = idx == activeIdx
            val isKey = keyContentFlags[idx]
            val face = if (isActive || isKey) activeFace else idleFace
            val drawX = contentLeft + wordX[k]
            val baseline = wordsTop + wordRow[k] * lineH - fm.ascent

            val alpha = when {
                isActive -> 1f
                idx < activeIdx -> templateSpec.pastAlpha
                else -> templateSpec.upcomingAlpha
            }

            textPaint.typeface = face
            shadowPaint.typeface = face
            shadowPaint.color = Color.argb((0xB8 * env * alpha).toInt().coerceIn(0, 255), 0, 0, 0)
            canvas.drawText(text, drawX + shadowOff, baseline + shadowOff, shadowPaint)

            textPaint.color = withAlpha(primaryArgb, env * alpha)
            canvas.drawText(text, drawX, baseline, textPaint)
            if (isActive) activeK = k
        }

        // Sliding underline cursor (interpolates smoothly from previous word on same row)
        if (activeK >= 0) {
            val curWord = words[pageStart + activeK]
            val slideP = ChapterIndexMath.underlineSlideProgress(localUs, curWord.startUs, playbackSpeed, pacingMode)
            val targetLeft = contentLeft + wordX[activeK]
            val targetW = wordWidths[activeK]
            val sameRowPrev = activeK > 0 && wordRow[activeK - 1] == wordRow[activeK]
            val fromLeft = if (sameRowPrev) contentLeft + wordX[activeK - 1] else targetLeft
            val fromW = if (sameRowPrev) wordWidths[activeK - 1] else targetW * 0.35f

            val uLeft = ChapterIndexMath.lerp(fromLeft, targetLeft, slideP)
            val uW = ChapterIndexMath.lerp(fromW, targetW, slideP)
            val uTop = wordsTop + wordRow[activeK] * lineH - fm.ascent + fm.descent * 0.55f
            val uH = max(2.5f, textSize * 0.075f)
            accentPaint.color = withAlpha(accentArgb, env)
            canvas.drawRoundRect(uLeft, uTop, uLeft + uW, uTop + uH, uH * 0.5f, uH * 0.5f, accentPaint)
        }

        canvas.restore()
        return true
    }

    private fun layoutRows(
        pageStart: Int,
        pageCount: Int,
        activeFace: Typeface,
        textSize: Float,
        innerMaxW: Float,
    ): Int {
        // Measure all slots with activeFace (worst-case bold width) so words never reflow or
        // jitter horizontally as activeIdx advances across the page.
        textPaint.textSize = textSize
        textPaint.typeface = activeFace
        val spaceW = textPaint.measureText(" ")
        var curX = 0f
        var row = 0
        for (k in 0 until pageCount) {
            val idx = pageStart + k
            val w = textPaint.measureText(displayWords[idx])
            wordWidths[k] = w
            if (curX > 0f && curX + spaceW + w > innerMaxW && row + 1 < MAX_ROWS) {
                row++
                curX = 0f
            }
            val startX = if (curX == 0f) 0f else curX + spaceW
            wordX[k] = startX
            wordRow[k] = row
            curX = startX + w
        }
        return row + 1
    }

    fun release() {
        cachedLineRef = null
        cachedWordCount = 0
        cachedCustomSrc = null
        cachedCustomBold = null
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

/**
 * Engine #47 — `PULSE_WAVE_LYRIC`
 * Audio-reactive travelling waveform-ribbon caption engine for podcasts, voiceovers, and lyrics:
 * - Centered geometric captions over a soft feathered pill scrim.
 * - Active spoken word receives an upward micro-lift + accent glow synchronized to the travelling wave.
 * - 19-bar symmetric waveform ribbon directly beneath the text whose amplitude peak physically
 *   follows the active word's horizontal center across the line.
 * Zero per-frame Paint/FontMetrics/RectF/IntRange/String/Array allocations (60 Hz safe).
 */
internal class PulseWaveLyricTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.PULSE_WAVE_LYRIC)
    private val roundedBoldFace: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = roundedBoldFace
        textAlign = Paint.Align.LEFT
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = roundedBoldFace
        textAlign = Paint.Align.LEFT
    }

    private val fm = Paint.FontMetrics()
    private val scrimRect = RectF()
    private val barRect = RectF()

    private val displayWords = Array(MAX_WORDS) { "" }
    private val wordWidths = FloatArray(MAX_WORDS)
    private val wordX = FloatArray(MAX_WORDS)
    private val wordRow = IntArray(MAX_WORDS)
    private val rowWidths = FloatArray(MAX_ROWS)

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
        val safeYFrac = (if (style.yFraction.isFinite()) style.yFraction else 0.78f).coerceIn(0.18f, 0.86f)
        val safeBgAlpha = (if (style.backgroundAlpha.isFinite()) style.backgroundAlpha else 0f).coerceIn(0f, 1f)
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)

        val maxRowW = widthPx * 0.84f
        val maxBlockH = heightPx * 0.78f
        val face = customFace ?: roundedBoldFace
        textPaint.typeface = face
        textPaint.letterSpacing = templateSpec.letterSpacingEm
        shadowPaint.typeface = face
        shadowPaint.letterSpacing = templateSpec.letterSpacingEm

        var textSize = minDim * templateSpec.sizeFraction * fontScale
        val minTextSize = minDim * 0.024f
        textPaint.textSize = textSize

        var widest = 0f
        for (k in 0 until pageCount) {
            val w = textPaint.measureText(displayWords[pageStart + k])
            if (w > widest) widest = w
        }
        if (widest > maxRowW && widest > 1f) {
            textSize = max(minTextSize, textSize * (maxRowW / widest) * 0.95f)
            textPaint.textSize = textSize
        }

        var rowCount = wrapRows(pageStart, pageCount, maxRowW)
        textPaint.getFontMetrics(fm)
        var lineH = (fm.descent - fm.ascent) * 1.24f
        var waveGap = textSize * 0.34f
        var waveMaxH = max(14f, textSize * 0.62f)
        var totalH = rowCount * lineH + waveGap + waveMaxH

        if (totalH > maxBlockH && totalH > 1f) {
            textSize = max(minTextSize, textSize * (maxBlockH / totalH) * 0.95f)
            textPaint.textSize = textSize
            rowCount = wrapRows(pageStart, pageCount, maxRowW)
            textPaint.getFontMetrics(fm)
            lineH = (fm.descent - fm.ascent) * 1.24f
            waveGap = textSize * 0.34f
            waveMaxH = max(12f, textSize * 0.62f)
            totalH = rowCount * lineH + waveGap + waveMaxH
        }
        shadowPaint.textSize = textSize

        var widestRow = 0f
        for (r in 0 until rowCount) {
            if (rowWidths[r] > widestRow) widestRow = rowWidths[r]
        }

        val centerX = widthPx * 0.5f
        val centerY = heightPx * safeYFrac
        val minTop = heightPx * 0.08f
        val maxTop = max(minTop, heightPx - totalH - heightPx * 0.06f)
        val topY = (centerY - totalH * 0.5f).coerceIn(minTop, maxTop)
        val padX = minDim * 0.036f
        val padY = minDim * 0.020f

        val ribbonW = max(minDim * 0.34f, min(maxRowW, widestRow)).coerceAtMost(maxRowW)
        val ribbonLeft = centerX - ribbonW * 0.5f
        val scrimHalfW = max(widestRow, ribbonW) * 0.5f + padX

        // 1. Soft dark capsule scrim behind text + waveform
        val baseScrim = max(0x6E, (safeBgAlpha * 255f).toInt())
        scrimPaint.color = Color.argb((baseScrim * env).toInt().coerceIn(0, 255), 10, 14, 22)
        scrimRect.set(
            (centerX - scrimHalfW).coerceAtLeast(widthPx * 0.03f),
            (topY - padY).coerceAtLeast(0f),
            (centerX + scrimHalfW).coerceAtMost(widthPx * 0.97f),
            (topY + totalH + padY).coerceAtMost(heightPx.toFloat()),
        )
        canvas.drawRoundRect(scrimRect, minDim * 0.026f, minDim * 0.026f, scrimPaint)

        // 2. Centered caption words with micro-lift on active spoken word
        val shadowOff = max(2f, textSize * 0.055f)
        var focusNormX = 0.5f
        for (k in 0 until pageCount) {
            val idx = pageStart + k
            val w = words[idx]
            val text = displayWords[idx]
            val r = wordRow[k]
            val rowLeft = centerX - rowWidths[r] * 0.5f
            val drawX = rowLeft + wordX[k]
            var baseline = topY + r * lineH - fm.ascent

            if (idx == activeIdx) {
                val lift = PulseWaveMath.activeWordLift(localUs, w.startUs, beatGlow, playbackSpeed, pacingMode)
                baseline -= lift * (textSize * 0.09f)
                val wordCx = drawX + wordWidths[k] * 0.5f
                focusNormX = ((wordCx - ribbonLeft) / max(1f, ribbonW)).coerceIn(0f, 1f)

                shadowPaint.color = Color.argb((0xC8 * env).toInt().coerceIn(0, 255), 0, 0, 0)
                canvas.drawText(text, drawX + shadowOff, baseline + shadowOff, shadowPaint)
                textPaint.color = withAlpha(accentArgb, env)
                canvas.drawText(text, drawX, baseline, textPaint)
            } else {
                val alphaFactor = if (idx < activeIdx) templateSpec.pastAlpha else templateSpec.upcomingAlpha
                shadowPaint.color = Color.argb((0x96 * env * alphaFactor).toInt().coerceIn(0, 255), 0, 0, 0)
                canvas.drawText(text, drawX + shadowOff, baseline + shadowOff, shadowPaint)
                textPaint.color = withAlpha(primaryArgb, env * alphaFactor)
                canvas.drawText(text, drawX, baseline, textPaint)
            }
        }

        // 3. 19-bar symmetric travelling waveform ribbon directly beneath the text
        val waveCenterY = topY + rowCount * lineH + waveGap + waveMaxH * 0.5f
        val step = ribbonW / WAVE_BAR_COUNT.toFloat()
        val barW = max(2.5f, step * 0.44f)
        val barR = barW * 0.5f
        for (i in 0 until WAVE_BAR_COUNT) {
            val frac = PulseWaveMath.barHeightFraction(i, WAVE_BAR_COUNT, focusNormX, localMs, beatGlow, pacingMode)
            val h = waveMaxH * frac
            val cx = ribbonLeft + (i + 0.5f) * step
            val barNormX = i.toFloat() / (WAVE_BAR_COUNT - 1).toFloat()
            val nearFocus = (1f - abs(barNormX - focusNormX) * 2.4f).coerceIn(0f, 1f)

            val barColor = if (nearFocus > 0.25f) {
                withAlpha(accentArgb, env * (0.55f + 0.45f * nearFocus))
            } else {
                withAlpha(primaryArgb, env * 0.42f)
            }
            barPaint.color = barColor
            barRect.set(cx - barW * 0.5f, waveCenterY - h * 0.5f, cx + barW * 0.5f, waveCenterY + h * 0.5f)
            canvas.drawRoundRect(barRect, barR, barR, barPaint)
        }

        return true
    }

    private fun wrapRows(pageStart: Int, pageCount: Int, maxRowW: Float): Int {
        val spaceW = textPaint.measureText(" ")
        var row = 0
        var curX = 0f
        for (r in 0 until MAX_ROWS) rowWidths[r] = 0f
        for (k in 0 until pageCount) {
            val w = textPaint.measureText(displayWords[pageStart + k])
            wordWidths[k] = w
            if (curX > 0f && curX + spaceW + w > maxRowW && row + 1 < MAX_ROWS) {
                rowWidths[row] = curX
                row++
                curX = 0f
            }
            val startX = if (curX == 0f) 0f else curX + spaceW
            wordX[k] = startX
            wordRow[k] = row
            curX = startX + w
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
        private const val WAVE_BAR_COUNT: Int = 19

        private fun withAlpha(argb: Int, alphaFraction: Float): Int {
            val baseA = (argb ushr 24) and 0xFF
            val finalA = (baseA * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            return (argb and 0x00FFFFFF) or (finalA shl 24)
        }
    }
}
