package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import com.projectmediapro.core.model.MotionCurves
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Apple Music Sing-style vertical scrolling lyric renderer.
 *
 * Pure function of [localUs] (zero frame-to-frame mutable state), guaranteeing deterministic
 * seeking in live preview and 1:1 parity in Media3 video export:
 * - Shows up to 2 past lines above and 3 upcoming lines below the active focal band.
 * - Glides vertically using a strictly monotonic, C0-continuous sum of tempo-locked ramps.
 * - Sweeps each active word left-to-right with a zero-allocation cached feathered gradient
 *   repositioned via [Matrix] and locked 1:1 to the word's exact [CaptionWord.startUs]..[CaptionWord.endUs].
 */
internal class SingScrollLyricRenderer {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val metrics = Paint.FontMetrics()
    private val gradMatrix = Matrix()

    // Cached unit LinearGradient (0..1) repositioned per word via Matrix (zero per-frame Skia allocs)
    private var cachedGradFullColor: Int = 0
    private var cachedGradZeroColor: Int = 0
    private var cachedUnitGradient: LinearGradient? = null

    private class WrappedLine(
        val words: List<CaptionWord>,
        val texts: Array<String>,
        val widths: FloatArray,
        val rowOfWord: IntArray,
        val xOfWord: FloatArray,
        val fitScale: Float,
        val heightPx: Float,
    )

    private var cachedDocLines: List<CaptionLine>? = null
    private var cachedWidthPx: Int = 0
    private var cachedHeightPx: Int = 0
    private var cachedTextSize: Float = 0f
    private var cachedUpper: Boolean = false
    private var cachedFace: Typeface? = null
    private var cachedLetterSpacingEm: Float = 0f
    private var cachedWrapped: Array<WrappedLine>? = null
    private var cachedCumY: FloatArray? = null
    private var cachedLineStepPx: Float = 0f
    private var cachedAscent: Float = 0f

    fun release() {
        cachedDocLines = null
        cachedWrapped = null
        cachedCumY = null
        cachedFace = null
        cachedUnitGradient = null
    }

    fun draw(
        canvas: Canvas,
        lines: List<CaptionLine>,
        style: CaptionStyle,
        spec: KineticTemplateSpec,
        face: Typeface,
        widthPx: Int,
        heightPx: Int,
        localUs: Long,
        tempoScale: Float,
        beatGlow: Float,
        danceGain: Float,
    ): Boolean {
        if (lines.isEmpty() || widthPx <= 0 || heightPx <= 0) return false

        // Keep lyrics visible briefly before first line (up to 1.8s) and after last line (up to 1.2s)
        val firstStartUs = lines.first().startTimeUs
        val lastEndUs = lines.last().endTimeUs
        if (localUs < firstStartUs - PRE_INTRO_WINDOW_US || localUs > lastEndUs + POST_OUTRO_WINDOW_US) {
            return false
        }

        val minDim = min(widthPx, heightPx).toFloat()
        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.4f, 2.5f)
        val maxTextSize = (minDim * 0.14f).coerceAtLeast(1f)
        val minTextSize = min(20f, maxTextSize)
        val textSize = (minDim * spec.sizeFraction * fontScale).coerceIn(minTextSize, maxTextSize)
        val upper = style.uppercase || spec.forceUppercase

        val wrapped = ensureWrapped(lines, widthPx, heightPx, textSize, upper, face, spec.letterSpacingEm)
        val cumY = cachedCumY ?: return false
        val leftMargin = widthPx * SAFE_LEFT_FRAC
        val focalY = heightPx * (if (style.yFraction.isFinite()) style.yFraction else 0.42f).coerceIn(0.18f, 0.78f)

        // Resolve smooth, strictly monotonic deterministic scroll position
        val scrollPos = computeSmoothScrollPosition(lines, localUs, tempoScale)

        // Interpolate focal Y offset along cached cumY using scrollPos
        val baseIdx = scrollPos.toInt().coerceIn(0, wrapped.lastIndex)
        val nextIdx = (baseIdx + 1).coerceAtMost(wrapped.lastIndex)
        val frac = (scrollPos - baseIdx).coerceIn(0f, 1f)
        val focalContentY = cumY[baseIdx] + (cumY[nextIdx] - cumY[baseIdx]) * frac

        // Global intro/outro envelope so the stack fades in/out gracefully at track boundaries
        val introAlpha = if (localUs < firstStartUs) {
            MotionCurves.smoothstep(KineticMotion.clamp01(1f - (firstStartUs - localUs).toFloat() / PRE_INTRO_WINDOW_US))
        } else {
            1f
        }
        val outroAlpha = if (localUs > lastEndUs) {
            1f - MotionCurves.smoothstep(KineticMotion.clamp01((localUs - lastEndUs).toFloat() / POST_OUTRO_WINDOW_US))
        } else {
            1f
        }
        val globalAlpha = (introAlpha * outroAlpha).coerceIn(0f, 1f)
        if (globalAlpha <= 0.01f) return false

        val primaryColor = KineticLyricTemplates.resolvePrimaryArgb(spec, style)
        val accentColor = KineticLyricTemplates.resolveAccentArgb(spec, style)
        val activeGlowColor = if (accentColor != primaryColor) accentColor else primaryColor

        val minVisible = max(0, baseIdx - MAX_PAST_LINES)
        val maxVisible = min(wrapped.lastIndex, baseIdx + MAX_UPCOMING_LINES + 1)

        basePaint.typeface = face
        basePaint.textSize = textSize
        basePaint.letterSpacing = spec.letterSpacingEm
        sweepPaint.typeface = face
        sweepPaint.textSize = textSize
        sweepPaint.letterSpacing = spec.letterSpacingEm

        var drewAny = false
        for (i in minVisible..maxVisible) {
            val wl = wrapped[i]
            if (wl.words.isEmpty()) continue

            val dist = i.toFloat() - scrollPos
            val absDist = abs(dist)
            val lineTopY = focalY + (cumY[i] - focalContentY)

            // Skip lines fully outside viewport
            if (lineTopY + wl.heightPx < -textSize || lineTopY > heightPx + textSize) continue

            // Apple Music Sing visual hierarchy: crisp full-scale active line, softly recessed past/upcoming
            val focusWeight = 1f - MotionCurves.smoothstep(KineticMotion.clamp01(absDist / 0.85f))
            val lineScale = KineticMotion.lerp(INACTIVE_SCALE, 1.0f, focusWeight) * wl.fitScale
            val inactiveAlpha = if (dist < 0f) {
                KineticMotion.lerp(0.28f, 0.08f, KineticMotion.clamp01((absDist - 0.5f) / 1.8f))
            } else {
                KineticMotion.lerp(0.40f, 0.10f, KineticMotion.clamp01((absDist - 0.5f) / 2.6f))
            }

            // Soft dark legibility shadow behind every line (no opaque card)
            val shadowRadius = min(MAX_SHADOW_PX, textSize * 0.14f)
            val shadowDy = textSize * 0.05f

            canvas.save()
            canvas.translate(leftMargin, lineTopY)
            if (lineScale < 0.999f) {
                canvas.scale(lineScale, lineScale, 0f, wl.heightPx * 0.35f)
            }

            val isActiveBand = absDist < 0.72f
            for (wIdx in wl.words.indices) {
                val wordText = wl.texts[wIdx]
                if (wordText.isEmpty()) continue
                val word = wl.words[wIdx]
                val wordW = wl.widths[wIdx]
                val wx = wl.xOfWord[wIdx]
                val wy = wl.rowOfWord[wIdx] * cachedLineStepPx - cachedAscent

                if (!isActiveBand) {
                    val alpha = (inactiveAlpha * globalAlpha).coerceIn(0f, 1f)
                    if (alpha <= 0.01f) continue
                    basePaint.shader = null
                    basePaint.color = KineticMotion.withAlpha(primaryColor, alpha)
                    basePaint.setShadowLayer(
                        shadowRadius,
                        0f,
                        shadowDy,
                        KineticMotion.withAlpha(ARGB_BLACK, alpha * 0.45f),
                    )
                    canvas.drawText(wordText, wx, wy, basePaint)
                    basePaint.clearShadowLayer()
                    drewAny = true
                    continue
                }

                // Active focal line: word-by-word feathered fill sweep + gentle vertical buoyancy
                val wordDurUs = max(60_000L, word.endUs - word.startUs)
                val wordProgress = KineticMotion.clamp01((localUs - word.startUs).toFloat() / wordDurUs.toFloat())
                val isUpcomingWord = localUs < word.startUs
                val isPastWord = localUs >= word.endUs
                val isSpeakingWord = !isUpcomingWord && !isPastWord

                // Smooth vertical lift: rises gently as the word is sung, settles softly after
                val liftFactor = when {
                    isUpcomingWord -> 0f
                    isSpeakingWord -> {
                        val rise = MotionCurves.smoothstep(KineticMotion.clamp01(wordProgress * 2.2f))
                        val hold = 1f - 0.25f * MotionCurves.smoothstep(KineticMotion.clamp01((wordProgress - 0.7f) / 0.3f))
                        rise * hold
                    }
                    else -> {
                        val sinceEndMs = (localUs - word.endUs) / 1000f
                        val settleMs = KineticMotion.adaptiveWordWindowMs(
                            baseMs = 260f,
                            tempoScale = tempoScale,
                            wordDurationMs = wordDurUs / 1000f,
                            maxFrac = 0.85f,
                            minMs = 40f,
                        )
                        (1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / settleMs))) * 0.75f
                    }
                }

                val liftDy = -textSize * 0.065f * liftFactor * focusWeight
                val wordScale = 1f + 0.04f * liftFactor * focusWeight
                val wordAlpha = KineticMotion.lerp(inactiveAlpha, 1f, focusWeight) * globalAlpha

                canvas.save()
                canvas.translate(wx, wy + liftDy)
                if (wordScale > 1.001f) {
                    canvas.scale(wordScale, wordScale, wordW * 0.5f, cachedAscent * 0.35f)
                }

                // 1. Base dimmed layer for upcoming/unfilled portion
                val baseDimAlpha = (wordAlpha * 0.38f).coerceIn(0f, 1f)
                basePaint.shader = null
                basePaint.color = KineticMotion.withAlpha(primaryColor, baseDimAlpha)
                basePaint.setShadowLayer(
                    shadowRadius,
                    0f,
                    shadowDy,
                    KineticMotion.withAlpha(ARGB_BLACK, wordAlpha * 0.42f),
                )
                canvas.drawText(wordText, 0f, 0f, basePaint)
                basePaint.clearShadowLayer()

                // 2. Luminous swept foreground layer locked 1:1 to wordProgress
                if (wordProgress > 0.001f && wordW > 0.5f) {
                    val litColor = if (isSpeakingWord || isPastWord) {
                        KineticMotion.lerpColor(primaryColor, activeGlowColor, 0.35f)
                    } else {
                        primaryColor
                    }
                    val litAlpha = (wordAlpha * if (isPastWord) 0.94f else 1.0f).coerceIn(0f, 1f)
                    val glowRadius = min(
                        MAX_SHADOW_PX,
                        textSize * (0.14f + 0.10f * liftFactor + 0.08f * beatGlow * danceGain),
                    )
                    if (isSpeakingWord && glowRadius >= 1f) {
                        sweepPaint.setShadowLayer(
                            glowRadius,
                            0f,
                            0f,
                            KineticMotion.withAlpha(activeGlowColor, litAlpha * (0.48f + 0.22f * beatGlow * danceGain)),
                        )
                    } else {
                        sweepPaint.clearShadowLayer()
                    }

                    if (isPastWord || wordProgress >= 0.995f) {
                        sweepPaint.shader = null
                        sweepPaint.color = KineticMotion.withAlpha(litColor, litAlpha)
                        canvas.drawText(wordText, 0f, 0f, sweepPaint)
                    } else {
                        // Zero-allocation cached unit gradient repositioned with Matrix
                        val feather = max(8f, wordW * 0.20f)
                        val edgeX = wordW * wordProgress
                        val gradStart = edgeX - feather * 0.5f
                        val fullCol = KineticMotion.withAlpha(litColor, litAlpha)
                        val zeroCol = KineticMotion.withAlpha(litColor, 0f)
                        val grad = getOrUpdateUnitGradient(fullCol, zeroCol)
                        gradMatrix.setScale(max(1f, feather), 1f)
                        gradMatrix.postTranslate(gradStart, 0f)
                        grad.setLocalMatrix(gradMatrix)
                        sweepPaint.color = ARGB_WHITE
                        sweepPaint.shader = grad
                        canvas.drawText(wordText, 0f, 0f, sweepPaint)
                        sweepPaint.shader = null
                    }
                    sweepPaint.clearShadowLayer()
                }

                canvas.restore()
                drewAny = true
            }

            canvas.restore()
        }
        return drewAny
    }

    private fun getOrUpdateUnitGradient(fullCol: Int, zeroCol: Int): LinearGradient {
        val existing = cachedUnitGradient
        if (existing != null && cachedGradFullColor == fullCol && cachedGradZeroColor == zeroCol) {
            return existing
        }
        val created = LinearGradient(0f, 0f, 1f, 0f, fullCol, zeroCol, Shader.TileMode.CLAMP)
        cachedGradFullColor = fullCol
        cachedGradZeroColor = zeroCol
        cachedUnitGradient = created
        return created
    }

    /**
     * Strictly monotonic, C0-continuous scroll coordinate across [0f, lines.lastIndex.toFloat()].
     * Accumulates each transition k -> k+1 as an independent [0, 1] easeOutCubic ramp, so even
     * overlapping or zero-duration lines can never snap or jump backward.
     */
    internal fun computeSmoothScrollPosition(
        lines: List<CaptionLine>,
        localUs: Long,
        tempoScale: Float,
    ): Float {
        if (lines.size <= 1) return 0f
        val baseScrollUs = (SCROLL_TRANSITION_MS * tempoScale * 1_000f).toLong().coerceIn(140_000L, 520_000L)
        var pos = 0f
        for (k in 0 until lines.lastIndex) {
            val curr = lines[k]
            val next = lines[k + 1]
            val gapUs = max(0L, next.startTimeUs - curr.endTimeUs)
            val preLeadUs = min(baseScrollUs, gapUs)
            val nextDurUs = max(0L, next.endTimeUs - next.startTimeUs)
            val postTailCap = max(80_000L, nextDurUs / 2L)
            val postTailUs = min(baseScrollUs - preLeadUs, postTailCap)
            val transStartUs = next.startTimeUs - preLeadUs
            val transEndUs = max(transStartUs + 1L, next.startTimeUs + postTailUs)

            if (localUs >= transEndUs) {
                pos += 1f
            } else if (localUs > transStartUs) {
                val t = KineticMotion.clamp01((localUs - transStartUs).toFloat() / (transEndUs - transStartUs).toFloat())
                pos += MotionCurves.easeOutCubic(t)
            }
        }
        return pos
    }

    private fun ensureWrapped(
        lines: List<CaptionLine>,
        widthPx: Int,
        heightPx: Int,
        textSize: Float,
        upper: Boolean,
        face: Typeface,
        letterSpacingEm: Float,
    ): Array<WrappedLine> {
        val existing = cachedWrapped
        if (existing != null &&
            cachedCumY != null &&
            cachedDocLines === lines &&
            cachedWidthPx == widthPx &&
            cachedHeightPx == heightPx &&
            abs(cachedTextSize - textSize) < 0.25f &&
            cachedUpper == upper &&
            cachedFace === face &&
            abs(cachedLetterSpacingEm - letterSpacingEm) < 0.001f
        ) {
            return existing
        }

        basePaint.typeface = face
        basePaint.textSize = textSize
        basePaint.letterSpacing = letterSpacingEm
        basePaint.getFontMetrics(metrics)
        cachedAscent = metrics.ascent
        cachedLineStepPx = (metrics.descent - metrics.ascent) * 1.16f

        val maxRowWidth = widthPx * (1f - 2f * SAFE_LEFT_FRAC)
        val spaceW = basePaint.measureText(" ")
        val lineGap = textSize * LINE_GAP_MULT

        val result = Array(lines.size) { lineIdx ->
            val line = lines[lineIdx]
            val words = if (line.words.isNotEmpty()) {
                line.words
            } else {
                CaptionWordTiming.interpolate(
                    CaptionWordTiming.splitWords(line.text),
                    line.startTimeUs,
                    line.endTimeUs,
                    0,
                )
            }
            val n = words.size
            val texts = Array(n) { i ->
                val raw = words[i].text.trim()
                if (upper) raw.uppercase(Locale.ROOT) else raw
            }
            val widths = FloatArray(n) { i -> basePaint.measureText(texts[i]) }
            val rowOfWord = IntArray(n)
            val xOfWord = FloatArray(n)

            var maxWordW = 0f
            var row = 0
            var cursorX = 0f
            for (i in 0 until n) {
                val w = widths[i]
                if (w > maxWordW) maxWordW = w
                if (cursorX > 0f && cursorX + spaceW + w > maxRowWidth) {
                    row++
                    cursorX = 0f
                }
                if (cursorX > 0f) cursorX += spaceW
                rowOfWord[i] = row
                xOfWord[i] = cursorX
                cursorX += w
            }
            // Fit-scale down single extra-long tokens so they never clip off the right margin
            val fitScale = if (maxWordW > maxRowWidth && maxWordW > 0f) {
                (maxRowWidth / maxWordW).coerceIn(0.45f, 1f)
            } else {
                1f
            }
            val rowCount = if (n == 0) 0 else row + 1
            val height = if (rowCount == 0) 0f else rowCount * cachedLineStepPx * fitScale
            WrappedLine(words, texts, widths, rowOfWord, xOfWord, fitScale, height)
        }

        val cumY = FloatArray(result.size)
        var yCursor = 0f
        for (i in result.indices) {
            cumY[i] = yCursor
            yCursor += result[i].heightPx + lineGap
        }

        cachedDocLines = lines
        cachedWidthPx = widthPx
        cachedHeightPx = heightPx
        cachedTextSize = textSize
        cachedUpper = upper
        cachedFace = face
        cachedLetterSpacingEm = letterSpacingEm
        cachedWrapped = result
        cachedCumY = cumY
        return result
    }

    private companion object {
        const val ARGB_WHITE: Int = -1
        const val ARGB_BLACK: Int = 0xFF000000.toInt()
        const val SAFE_LEFT_FRAC: Float = 0.085f
        const val LINE_GAP_MULT: Float = 0.62f
        const val INACTIVE_SCALE: Float = 0.92f
        const val MAX_PAST_LINES: Int = 2
        const val MAX_UPCOMING_LINES: Int = 3
        const val MAX_SHADOW_PX: Float = 25f
        const val SCROLL_TRANSITION_MS: Float = 320f
        const val PRE_INTRO_WINDOW_US: Long = 1_800_000L
        const val POST_OUTRO_WINDOW_US: Long = 1_200_000L
    }
}
