package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal enum class SpeechCadenceMode {
    RAPID_BURST,
    EMPHASIS,
    DOCUMENTARY_FLOW,
}

/**
 * Pure-Kotlin cadence classification, slow push-in drift, and word focus math for
 * [SpeechCadenceEssayTemplate] (Engine #42). Kept Android-free for JVM unit testing.
 */
internal object EditorialCadenceMath {

    const val RAPID_WORD_THRESHOLD_MS: Long = 220L
    const val EMPHASIS_DURATION_RATIO: Float = 1.45f
    const val MAX_DRIFT_SCALE: Float = 1.035f
    const val EMPHASIS_POP_SCALE: Float = 1.14f

    fun medianWordDurationMs(words: List<CaptionWord>): Long {
        if (words.isEmpty()) return 320L
        val durs = LongArray(words.size) { idx ->
            (words[idx].endUs - words[idx].startUs).coerceAtLeast(1L) / 1_000L
        }
        durs.sort()
        return durs[durs.size / 2].coerceAtLeast(120L)
    }

    fun isWordEmphatic(word: CaptionWord, medianDurMs: Long): Boolean {
        val trimmed = word.text.trim()
        if (trimmed.isEmpty()) return false
        val durMs = (word.endUs - word.startUs).coerceAtLeast(0L) / 1_000L
        val hasPunchPunct = trimmed.endsWith("!") || trimmed.endsWith("?")
        val isAllCapsEmphasis = trimmed.length >= 3 &&
            trimmed.any { it.isLetter() } &&
            trimmed.all { !it.isLetter() || it.isUpperCase() }
        val isSustained = medianDurMs > 0L && durMs.toFloat() >= medianDurMs.toFloat() * EMPHASIS_DURATION_RATIO
        return hasPunchPunct || isAllCapsEmphasis || isSustained
    }

    fun classifyCadence(
        activeWord: CaptionWord?,
        medianDurMs: Long,
    ): SpeechCadenceMode {
        if (activeWord == null) return SpeechCadenceMode.DOCUMENTARY_FLOW
        if (isWordEmphatic(activeWord, medianDurMs)) return SpeechCadenceMode.EMPHASIS
        val durMs = (activeWord.endUs - activeWord.startUs).coerceAtLeast(0L) / 1_000L
        return if (durMs in 1L until RAPID_WORD_THRESHOLD_MS) {
            SpeechCadenceMode.RAPID_BURST
        } else {
            SpeechCadenceMode.DOCUMENTARY_FLOW
        }
    }

    /** Gentle documentary push-in from 1.00x to 1.035x across the line's lifetime. */
    fun documentaryDriftScale(lineProgress: Float): Float {
        val t = if (lineProgress.isFinite()) lineProgress.coerceIn(0f, 1f) else 0f
        val smooth = t * t * (3f - 2f * t)
        return 1f + (MAX_DRIFT_SCALE - 1f) * smooth
    }

    /** Finds the active word index at `localUs`, clamping cleanly to the last spoken word. */
    fun activeWordIndex(words: List<CaptionWord>, localUs: Long): Int {
        if (words.isEmpty()) return -1
        for (i in words.indices) {
            val w = words[i]
            if (localUs >= w.startUs && localUs <= w.endUs) return i
        }
        var lastStarted = -1
        for (i in words.indices) {
            if (words[i].startUs <= localUs) lastStarted = i else break
        }
        return lastStarted.coerceAtLeast(0)
    }

    fun smoothstep(t: Float): Float {
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        return c * c * (3f - 2f * c)
    }
}

/**
 * Pure-Kotlin specular sweep and optical lens highlight math for [RefractGlassLyricTemplate]
 * (Engine #43). Driven strictly by timeline milliseconds (never wall clock).
 */
internal object RefractGlassMath {

    private const val PAUSE_ALPHA_FLOOR: Float = 0.28f

    /** Returns normalized specular sweep position in `[-0.35, 1.35]` repeating every 2.8 seconds. */
    fun specularSweepPosition(localMs: Long): Float {
        val periodMs = 2_800L
        val mod = ((localMs % periodMs) + periodMs) % periodMs
        val raw = mod.toFloat() / periodMs.toFloat()
        return -0.35f + 1.70f * EditorialCadenceMath.smoothstep(raw)
    }

    /** Smoothly interpolates lens highlight center toward active word center with micro-shimmer. */
    fun lensFocusX(
        wordCenterX: Float,
        plaqueLeft: Float,
        plaqueRight: Float,
        localMs: Long,
    ): Float {
        val lo = min(plaqueLeft, plaqueRight)
        val hi = max(plaqueLeft, plaqueRight)
        if (!lo.isFinite() || !hi.isFinite()) return 0f
        val safeCenter = if (wordCenterX.isFinite()) wordCenterX else (lo + hi) * 0.5f
        val span = (hi - lo).coerceAtLeast(1f)
        val shimmer = sin((localMs % 6_000L).toDouble() * 0.0042).toFloat() * (span * 0.015f)
        return (safeCenter + shimmer).coerceIn(lo, hi)
    }

    /**
     * Computes alpha envelope with a paused-seek floor (`0.28f` at `elapsedMs == 0f`) so tapping
     * a transcript line to seek while paused still renders the cue visibly, including zero-length cues.
     */
    fun lineEnvelope(elapsedMs: Float, remainingMs: Float): Float {
        if (!elapsedMs.isFinite() || !remainingMs.isFinite()) return 0f
        if (elapsedMs < 0f || remainingMs < 0f) return 0f
        if (elapsedMs == 0f && remainingMs == 0f) return PAUSE_ALPHA_FLOOR
        val enter = PAUSE_ALPHA_FLOOR + (1f - PAUSE_ALPHA_FLOOR) * EditorialCadenceMath.smoothstep(elapsedMs / 165f)
        val exit = EditorialCadenceMath.smoothstep(remainingMs / 132f)
        return (enter * exit).coerceIn(0f, 1f)
    }
}

/**
 * Engine #42 — `SPEECH_CADENCE_ESSAY`
 * Cadence-driven talking-head & documentary editorial template:
 * - Rapid words snap into tight centered emphasis bursts with an animated underline rule.
 * - Stressed/emphatic words scale up cleanly with warm accent ink and a soft radial scrim.
 * - Calm narration flows with a refined left editorial hairline, live progress rail, and subtle
 *   documentary push-in drift.
 * Zero per-frame Paint/RectF/Array allocations (60 Hz allocation-diet safe).
 */
internal class SpeechCadenceEssayTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.SPEECH_CADENCE_ESSAY)
    private val serifFace: Typeface = Typeface.create("serif", Typeface.BOLD)
    private val sansBoldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val sansMediumFace: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ruleTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private val wordWidths = FloatArray(64)
    private val displayWords = Array(64) { "" }

    private var cachedLineRef: CaptionLine? = null
    private var cachedMedianDurMs: Long = 320L
    private var cachedScrimW: Int = -1
    private var cachedScrimH: Int = -1
    private var cachedScrimY: Float = -1f
    private var cachedScrimShader: RadialGradient? = null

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
        val lineDurMs = max(120f, (line.endTimeUs - line.startTimeUs) / 1_000f)
        val elapsedMs = (localUs - line.startTimeUs) / 1_000f
        val remainingMs = (line.endTimeUs - localUs) / 1_000f
        val env = RefractGlassMath.lineEnvelope(elapsedMs, remainingMs)
        if (env <= 0.004f) return false

        val words = line.words
        val activeIdx = EditorialCadenceMath.activeWordIndex(words, localUs)
        val activeWord = words.getOrNull(activeIdx)
        val medianDurMs = if (cachedLineRef === line) {
            cachedMedianDurMs
        } else {
            EditorialCadenceMath.medianWordDurationMs(words).also {
                cachedLineRef = line
                cachedMedianDurMs = it
            }
        }
        val cadence = EditorialCadenceMath.classifyCadence(activeWord, medianDurMs)

        val lineProgress = (elapsedMs / lineDurMs).coerceIn(0f, 1f)
        val driftScale = EditorialCadenceMath.documentaryDriftScale(lineProgress)
        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.4f, 2.5f)
        val yFraction = (if (style.yFraction.isFinite()) style.yFraction else 0.76f).coerceIn(0.12f, 0.90f)
        var baseSize = min(widthPx, heightPx) * 0.056f * fontScale
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)
        val centerX = widthPx * 0.5f
        val centerY = heightPx * yFraction

        // Soft radial scrim: stronger on emphasis, subtle baseline in calm flow so bright video stays readable
        ensureScrimShader(widthPx, heightPx, centerY)
        val scrimStrength = when {
            cadence == SpeechCadenceMode.EMPHASIS -> 0.24f
            beatGlow > 0.35f -> 0.16f
            else -> 0.11f
        }
        val bgAlphaScale = if (style.backgroundAlpha.isFinite() && style.backgroundAlpha > 0f) style.backgroundAlpha.coerceIn(0f, 1f) else 1f
        scrimPaint.shader = cachedScrimShader
        scrimPaint.alpha = (255f * scrimStrength * bgAlphaScale * env).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, widthPx.toFloat(), heightPx.toFloat(), scrimPaint)

        val maxWindow = when (cadence) {
            SpeechCadenceMode.RAPID_BURST -> 3
            SpeechCadenceMode.EMPHASIS -> 4
            SpeechCadenceMode.DOCUMENTARY_FLOW -> if (pacingMode == LyricsPacingMode.FAST) 4 else 6
        }
        val windowStart = if (words.size <= maxWindow) {
            0
        } else {
            (activeIdx / maxWindow) * maxWindow
        }
        val windowEnd = min(words.size, windowStart + maxWindow)
        val count = (windowEnd - windowStart).coerceAtMost(wordWidths.size)
        if (count <= 0) return false

        textPaint.typeface = customFace ?: when (cadence) {
            SpeechCadenceMode.RAPID_BURST -> sansBoldFace
            SpeechCadenceMode.EMPHASIS -> serifFace
            SpeechCadenceMode.DOCUMENTARY_FLOW -> sansMediumFace
        }
        val maxRowW = widthPx * 0.82f

        for (i in 0 until count) {
            val raw = words[windowStart + i].text
            displayWords[i] = if (style.uppercase) raw.uppercase(Locale.ROOT) else raw
        }

        var spaceW: Float
        var totalWidth: Float
        var splitIdx: Int
        var rowCount: Int
        var widestRow: Float

        // Measure + shrink-to-fit once if an emphatic or long word would overflow the frame width
        textPaint.textSize = baseSize
        spaceW = textPaint.measureText(" ")
        totalWidth = 0f
        for (i in 0 until count) {
            val w = textPaint.measureText(displayWords[i])
            wordWidths[i] = w
            totalWidth += w
            if (i > 0) totalWidth += spaceW
        }
        splitIdx = computeBalancedSplit(totalWidth, maxRowW, count, spaceW)
        rowCount = if (splitIdx < count) 2 else 1
        widestRow = max(
            measureRowWidth(0, splitIdx, spaceW),
            if (rowCount == 2) measureRowWidth(splitIdx, count, spaceW) else 0f,
        )
        val safetyHeadroom = if (cadence == SpeechCadenceMode.EMPHASIS) 1.15f else 1.05f
        if (widestRow * safetyHeadroom > maxRowW && widestRow > 0f) {
            val shrink = (maxRowW / (widestRow * safetyHeadroom)).coerceIn(0.45f, 1f)
            baseSize *= shrink
            textPaint.textSize = baseSize
            spaceW = textPaint.measureText(" ")
            for (i in 0 until count) {
                wordWidths[i] = textPaint.measureText(displayWords[i])
            }
            widestRow = max(
                measureRowWidth(0, splitIdx, spaceW),
                if (rowCount == 2) measureRowWidth(splitIdx, count, spaceW) else 0f,
            )
        }

        val lineHeight = baseSize * 1.28f
        val blockHeight = rowCount * lineHeight
        val safeCenterY = centerY.coerceIn(blockHeight * 0.5f + baseSize * 0.4f, (heightPx - blockHeight * 0.5f - baseSize * 0.4f).coerceAtLeast(blockHeight * 0.5f + baseSize * 0.4f))
        val startY = safeCenterY - blockHeight * 0.5f + baseSize * 0.85f

        canvas.save()
        val speedDamp = playbackSpeed.coerceIn(0.5f, 2f)
        val enterOffsetY = (1f - EditorialCadenceMath.smoothstep((elapsedMs * speedDamp) / 165f)) * (baseSize * 0.28f)
        canvas.translate(centerX, centerY + enterOffsetY)
        canvas.scale(driftScale, driftScale)
        canvas.translate(-centerX, -centerY)

        // Documentary left vertical rule + live reading-progress fill in calm/essay cadence
        if (cadence == SpeechCadenceMode.DOCUMENTARY_FLOW) {
            val ruleX = (centerX - widestRow * 0.5f - baseSize * 0.45f).coerceAtLeast(widthPx * 0.04f)
            val ruleTop = centerY - blockHeight * 0.48f
            val ruleBottom = centerY + blockHeight * 0.48f
            val ruleW = max(3f, baseSize * 0.065f)

            ruleTrackPaint.color = withAlpha(primaryArgb, (0.25f * env).coerceIn(0f, 1f))
            pillRect.set(ruleX, ruleTop, ruleX + ruleW, ruleBottom)
            canvas.drawRoundRect(pillRect, ruleW, ruleW, ruleTrackPaint)

            val fillBottom = ruleTop + (ruleBottom - ruleTop) * lineProgress
            rulePaint.color = withAlpha(accentArgb, (0.95f * env).coerceIn(0f, 1f))
            pillRect.set(ruleX, ruleTop, ruleX + ruleW, fillBottom)
            canvas.drawRoundRect(pillRect, ruleW, ruleW, rulePaint)
        }

        for (row in 0 until rowCount) {
            val rStart = if (row == 0) 0 else splitIdx
            val rEnd = if (row == 0) splitIdx else count
            val rowW = measureRowWidth(rStart, rEnd, spaceW)
            var x = centerX - rowW * 0.5f
            val y = startY + row * lineHeight

            for (i in rStart until rEnd) {
                val wordIdx = windowStart + i
                val word = words[wordIdx]
                val display = displayWords[i]
                val w = wordWidths[i]
                val isActive = wordIdx == activeIdx
                val isPast = wordIdx < activeIdx
                val emphatic = isActive && cadence == SpeechCadenceMode.EMPHASIS

                val wordAlpha = when {
                    isActive -> 1f
                    isPast -> 0.86f
                    else -> 0.45f
                } * env

                val wordScale = if (emphatic) {
                    val wordDur = max(80f, (word.endUs - word.startUs) / 1_000f)
                    val wp = ((localUs - word.startUs) / 1_000f / wordDur).coerceIn(0f, 1f)
                    1f + (EditorialCadenceMath.EMPHASIS_POP_SCALE - 1f) * EditorialCadenceMath.smoothstep(min(1f, wp * 2.5f))
                } else if (isActive && cadence == SpeechCadenceMode.RAPID_BURST) {
                    1.06f
                } else {
                    1f
                }

                val ink = if (emphatic || (isActive && cadence == SpeechCadenceMode.RAPID_BURST)) {
                    accentArgb
                } else {
                    primaryArgb
                }

                canvas.save()
                if (abs(wordScale - 1f) > 0.001f) {
                    val cx = x + w * 0.5f
                    val cy = y - baseSize * 0.30f
                    canvas.scale(wordScale, wordScale, cx, cy)
                }

                shadowPaint.typeface = textPaint.typeface
                shadowPaint.textSize = baseSize
                shadowPaint.color = withAlpha(0xFF020617.toInt(), (0.72f * wordAlpha).coerceIn(0f, 1f))
                canvas.drawText(display, x, y + baseSize * 0.06f, shadowPaint)

                textPaint.color = withAlpha(ink, wordAlpha)
                canvas.drawText(display, x, y, textPaint)

                if (isActive && cadence != SpeechCadenceMode.DOCUMENTARY_FLOW) {
                    val wordDur = max(60f, (word.endUs - word.startUs) / 1_000f)
                    val sweep = EditorialCadenceMath.smoothstep(((localUs - word.startUs) / 1_000f / wordDur).coerceIn(0f, 1f))
                    val barH = max(2.5f, baseSize * 0.06f)
                    val barY = y + baseSize * 0.16f
                    rulePaint.color = withAlpha(accentArgb, (0.92f * env).coerceIn(0f, 1f))
                    pillRect.set(x, barY, x + w * (0.25f + 0.75f * sweep), barY + barH)
                    canvas.drawRoundRect(pillRect, barH, barH, rulePaint)
                }

                canvas.restore()
                x += w + spaceW
            }
        }

        canvas.restore()
        return true
    }

    fun release() {
        cachedLineRef = null
        cachedScrimShader = null
        cachedScrimW = -1
        cachedScrimH = -1
        cachedScrimY = -1f
        scrimPaint.shader = null
    }

    private fun computeBalancedSplit(totalWidth: Float, maxRowW: Float, count: Int, spaceW: Float): Int {
        if (totalWidth <= maxRowW || count <= 1) return count
        var acc = 0f
        val halfTarget = totalWidth * 0.5f
        for (i in 0 until count) {
            acc += wordWidths[i] + if (i > 0) spaceW else 0f
            if (acc >= halfTarget) {
                return (i + 1).coerceIn(1, count - 1)
            }
        }
        return count / 2
    }

    private fun measureRowWidth(start: Int, end: Int, spaceW: Float): Float {
        var total = 0f
        for (i in start until end) {
            total += wordWidths[i]
            if (i > start) total += spaceW
        }
        return total
    }

    private fun ensureScrimShader(widthPx: Int, heightPx: Int, centerY: Float) {
        if (cachedScrimShader != null &&
            cachedScrimW == widthPx &&
            cachedScrimH == heightPx &&
            abs(cachedScrimY - centerY) < 1f
        ) {
            return
        }
        val radius = max(widthPx, heightPx) * 0.55f
        cachedScrimShader = RadialGradient(
            widthPx * 0.5f,
            centerY,
            radius.coerceAtLeast(1f),
            intArrayOf(0xFF020617.toInt(), 0x88020617.toInt(), 0x00020617),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        cachedScrimW = widthPx
        cachedScrimH = heightPx
        cachedScrimY = centerY
    }
}

/**
 * Engine #43 — `REFRACT_GLASS_LYRIC`
 * Translucent frosted-acrylic lyric plaque with chromatic glass bevel highlights, deterministic
 * diagonal specular sweep, word-locked internal optical lens glow, and subtle projected-type depth.
 * Zero per-frame Paint/RectF/Shader allocations (60 Hz allocation-diet safe).
 */
internal class RefractGlassLyricTemplate {

    private val templateSpec: KineticTemplateSpec =
        KineticLyricTemplates.specFor(CaptionTemplateId.REFRACT_GLASS_LYRIC)
    private val sansFace: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val sansBoldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimCoolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val rimWarmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }

    private val plaqueRect = RectF()
    private val shadowRect = RectF()
    private val rimRect = RectF()
    private val plaqueClipPath = Path()
    private val wordWidths = FloatArray(64)
    private val displayWords = Array(64) { "" }

    private var cachedBodyLeft: Float = Float.NaN
    private var cachedBodyTop: Float = Float.NaN
    private var cachedBodyRight: Float = Float.NaN
    private var cachedBodyBottom: Float = Float.NaN
    private var cachedBodyShader: LinearGradient? = null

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
        val speedScale = if (playbackSpeed.isFinite()) playbackSpeed.coerceIn(0.25f, 4f) else 1f
        val elapsedMs = ((localUs - line.startTimeUs) / 1_000f) * speedScale
        val remainingMs = ((line.endTimeUs - localUs) / 1_000f) * speedScale
        val env = RefractGlassMath.lineEnvelope(elapsedMs, remainingMs)
        if (env <= 0.004f) return false

        val words = line.words
        val rawActiveIdx = EditorialCadenceMath.activeWordIndex(words, localUs).coerceIn(0, words.lastIndex)
        val maxWindow = if (pacingMode == LyricsPacingMode.FAST) 5 else 8
        val windowStart = if (words.size <= maxWindow) 0 else (rawActiveIdx / maxWindow) * maxWindow
        val windowEnd = min(words.size, windowStart + maxWindow)
        val count = (windowEnd - windowStart).coerceAtMost(wordWidths.size)
        if (count <= 0) return false
        val activeIdx = (rawActiveIdx - windowStart).coerceIn(0, count - 1)

        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.4f, 2.5f)
        val yFraction = (if (style.yFraction.isFinite()) style.yFraction else 0.78f).coerceIn(0.14f, 0.90f)
        var baseSize = min(widthPx, heightPx) * 0.048f * fontScale
        val primaryArgb = KineticLyricTemplates.resolvePrimaryArgb(templateSpec, style)
        val accentArgb = KineticLyricTemplates.resolveAccentArgb(templateSpec, style)

        val boldFace = customFace ?: sansBoldFace
        val regularFace = customFace ?: sansFace

        for (i in 0 until count) {
            val raw = words[windowStart + i].text
            displayWords[i] = if (style.uppercase) raw.uppercase(Locale.ROOT) else raw
        }

        val maxContentW = widthPx * 0.78f
        textPaint.typeface = boldFace
        textPaint.textSize = baseSize
        var spaceW = textPaint.measureText(" ")

        var totalW = 0f
        for (i in 0 until count) {
            val w = textPaint.measureText(displayWords[i])
            wordWidths[i] = w
            totalW += w
            if (i > 0) totalW += spaceW
        }

        val splitIdx = if (totalW > maxContentW && count > 1) {
            var acc = 0f
            var split = count / 2
            val half = totalW * 0.5f
            for (i in 0 until count) {
                acc += wordWidths[i] + if (i > 0) spaceW else 0f
                if (acc >= half) {
                    split = (i + 1).coerceIn(1, count - 1)
                    break
                }
            }
            split
        } else {
            count
        }

        val rowCount = if (splitIdx < count) 2 else 1
        var row0W = measureRowWidth(0, splitIdx, spaceW)
        var row1W = if (rowCount == 2) measureRowWidth(splitIdx, count, spaceW) else 0f
        var widestRow = max(row0W, row1W)

        // Shrink-to-fit so long words or large fontScale never spill past the glass plaque edges
        if (widestRow > maxContentW && widestRow > 0f) {
            val shrink = (maxContentW / widestRow).coerceIn(0.45f, 1f)
            baseSize *= shrink
            textPaint.textSize = baseSize
            spaceW = textPaint.measureText(" ")
            for (i in 0 until count) {
                wordWidths[i] = textPaint.measureText(displayWords[i])
            }
            row0W = measureRowWidth(0, splitIdx, spaceW)
            row1W = if (rowCount == 2) measureRowWidth(splitIdx, count, spaceW) else 0f
            widestRow = max(row0W, row1W)
        }

        val contentW = min(maxContentW, widestRow)
        val lineHeight = baseSize * 1.32f
        val contentH = rowCount * lineHeight

        val padX = baseSize * 0.72f
        val padY = baseSize * 0.44f
        val centerX = widthPx * 0.5f
        val centerY = heightPx * yFraction

        val plaqueW = (contentW + padX * 2f).coerceAtMost(widthPx * 0.92f)
        val plaqueH = contentH + padY * 2f
        val corner = baseSize * 0.52f

        // Keep plaqueRect stationary at centerY so cachedBodyShader stays warm across entrance frames;
        // apply entrance lift purely via canvas.translate(0f, liftY).
        val liftY = (1f - EditorialCadenceMath.smoothstep(elapsedMs / 168f)) * (baseSize * 0.22f)
        plaqueRect.set(
            centerX - plaqueW * 0.5f,
            centerY - plaqueH * 0.5f,
            centerX + plaqueW * 0.5f,
            centerY + plaqueH * 0.5f,
        )

        canvas.save()
        canvas.translate(0f, liftY)

        // 1. Soft ambient contact shadow
        shadowRect.set(
            plaqueRect.left,
            plaqueRect.top + baseSize * 0.14f,
            plaqueRect.right,
            plaqueRect.bottom + baseSize * 0.22f,
        )
        shadowPaint.color = withAlpha(0xFF020617.toInt(), (0.36f * env).coerceIn(0f, 1f))
        canvas.drawRoundRect(shadowRect, corner, corner, shadowPaint)

        // 2. Frosted smoked-acrylic body
        ensureBodyShader(plaqueRect)
        bodyPaint.shader = cachedBodyShader
        bodyPaint.alpha = (255f * env).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(plaqueRect, corner, corner, bodyPaint)

        // 3. Specular light sweep + word-locked internal lens highlight (clipped strictly to rounded plaque)
        plaqueClipPath.rewind()
        plaqueClipPath.addRoundRect(plaqueRect, corner, corner, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(plaqueClipPath)

        val sweepPos = RefractGlassMath.specularSweepPosition(localMs)
        val sweepX = plaqueRect.left + plaqueW * sweepPos
        val sweepBand = plaqueW * 0.22f
        sweepPaint.color = withAlpha(0xFFFFFFFF.toInt(), ((0.11f + beatGlow * 0.06f) * env).coerceIn(0f, 0.24f))
        canvas.save()
        canvas.rotate(-16f, sweepX, plaqueRect.centerY())
        canvas.drawRect(
            sweepX - sweepBand * 0.5f,
            plaqueRect.top - plaqueH,
            sweepX + sweepBand * 0.5f,
            plaqueRect.bottom + plaqueH,
            sweepPaint,
        )
        canvas.restore()

        val activeRow = if (activeIdx < splitIdx) 0 else 1
        val rStart = if (activeRow == 0) 0 else splitIdx
        val rW = if (activeRow == 0) row0W else row1W
        var activeWordX = centerX - rW * 0.5f
        for (i in rStart until activeIdx) {
            activeWordX += wordWidths[i] + spaceW
        }
        val activeCenterX = RefractGlassMath.lensFocusX(
            wordCenterX = activeWordX + wordWidths[activeIdx] * 0.5f,
            plaqueLeft = plaqueRect.left + padX * 0.5f,
            plaqueRight = plaqueRect.right - padX * 0.5f,
            localMs = localMs,
        )
        val activeCenterY = plaqueRect.top + padY + (activeRow + 0.5f) * lineHeight
        lensPaint.color = withAlpha(accentArgb, ((0.22f + beatGlow * 0.12f) * env).coerceIn(0f, 0.42f))
        canvas.drawCircle(activeCenterX, activeCenterY, baseSize * 1.15f, lensPaint)

        canvas.restore()

        // 4. Chromatic beveled glass rim (cool top-left dispersion + warm bottom-right dispersion)
        val rimStroke = max(1.5f, baseSize * 0.036f)
        rimCoolPaint.strokeWidth = rimStroke
        rimCoolPaint.color = withAlpha(0xFF67E8F9.toInt(), (0.42f * env).coerceIn(0f, 1f))
        rimRect.set(
            plaqueRect.left + rimStroke * 0.5f,
            plaqueRect.top + rimStroke * 0.5f,
            plaqueRect.right - rimStroke * 0.5f,
            plaqueRect.bottom - rimStroke * 0.5f,
        )
        canvas.drawRoundRect(rimRect, corner, corner, rimCoolPaint)

        rimWarmPaint.strokeWidth = rimStroke * 0.85f
        rimWarmPaint.color = withAlpha(0xFFFDE68A.toInt(), (0.24f * env).coerceIn(0f, 1f))
        rimRect.offset(rimStroke * 0.45f, rimStroke * 0.45f)
        canvas.drawRoundRect(rimRect, corner, corner, rimWarmPaint)

        // 5. Crisp word-locked typography + subtle projected-type chromatic depth echo
        val startY = plaqueRect.top + padY + baseSize * 0.92f
        for (row in 0 until rowCount) {
            val rowStart = if (row == 0) 0 else splitIdx
            val rowEnd = if (row == 0) splitIdx else count
            val rowW = if (row == 0) row0W else row1W
            var x = centerX - rowW * 0.5f
            val y = startY + row * lineHeight

            for (i in rowStart until rowEnd) {
                val display = displayWords[i]
                val w = wordWidths[i]
                val isActive = i == activeIdx
                val isPast = i < activeIdx

                val alpha = when {
                    isActive -> 1f
                    isPast -> 0.85f
                    else -> 0.52f
                } * env

                textPaint.typeface = if (isActive) boldFace else regularFace
                textPaint.textSize = baseSize

                if (isActive) {
                    ghostPaint.typeface = boldFace
                    ghostPaint.textSize = baseSize
                    ghostPaint.color = withAlpha(accentArgb, (0.38f * env).coerceIn(0f, 1f))
                    canvas.drawText(display, x + baseSize * 0.045f, y + baseSize * 0.045f, ghostPaint)
                }

                textPaint.color = withAlpha(primaryArgb, alpha)
                canvas.drawText(display, x, y, textPaint)
                x += w + spaceW
            }
        }

        canvas.restore()
        return true
    }

    fun release() {
        cachedBodyShader = null
        cachedBodyLeft = Float.NaN
        bodyPaint.shader = null
    }

    private fun measureRowWidth(start: Int, end: Int, spaceW: Float): Float {
        var total = 0f
        for (i in start until end) {
            total += wordWidths[i]
            if (i > start) total += spaceW
        }
        return total
    }

    private fun ensureBodyShader(rect: RectF) {
        if (cachedBodyShader != null &&
            cachedBodyLeft == rect.left &&
            cachedBodyTop == rect.top &&
            cachedBodyRight == rect.right &&
            cachedBodyBottom == rect.bottom
        ) {
            return
        }
        cachedBodyShader = LinearGradient(
            rect.left,
            rect.top,
            rect.left,
            rect.bottom,
            intArrayOf(0xB81E293B.toInt(), 0xA40F172A.toInt(), 0xC2090D16.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        cachedBodyLeft = rect.left
        cachedBodyTop = rect.top
        cachedBodyRight = rect.right
        cachedBodyBottom = rect.bottom
    }
}

private fun withAlpha(argb: Int, alphaFraction: Float): Int {
    val safe = if (alphaFraction.isFinite()) alphaFraction.coerceIn(0f, 1f) else 0f
    val a = (255f * safe).toInt().coerceIn(0, 255)
    return Color.argb(a, Color.red(argb), Color.green(argb), Color.blue(argb))
}
