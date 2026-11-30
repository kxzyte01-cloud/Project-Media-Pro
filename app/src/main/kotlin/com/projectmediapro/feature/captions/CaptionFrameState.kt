package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

data class WordRenderState(
    val wordId: String,
    val displayText: String,
    val visibleCharCount: Int,
    val fillProgress: Float,
    val scale: Float,
    val alpha: Float,
    val isActive: Boolean,
    val isSpoken: Boolean,
    val emphasis: Float = 0.5f,
    val beatPulse: Float = 0f,
)

data class CaptionFrameState(
    val presentationTimeUs: Long,
    val adjustedTimeUs: Long,
    val activeLineId: String?,
    val words: List<WordRenderState>,
    val lineAlpha: Float,
    val showCursor: Boolean,
    val style: CaptionStyle,
    val activeLineIndex: Int = 0,
    val totalLines: Int = 0,
    val previousLineText: String? = null,
    val nextLineText: String? = null,
    val songProgressFraction: Float = 0f,
    val lineStartUs: Long = 0L,
    val lineEndUs: Long = 0L,
    val hasStationaryBackdrop: Boolean = false,
    val isInterLineGap: Boolean = false,
) {
    val hasVisibleContent: Boolean
        get() = (activeLineId != null && words.isNotEmpty() && lineAlpha > 0.001f) ||
            hasStationaryBackdrop

    val lineElapsedUs: Long
        get() = (adjustedTimeUs - lineStartUs).coerceAtLeast(0L)

    val lineDurationUs: Long
        get() = max(1L, lineEndUs - lineStartUs)

    val lineProgressFraction: Float
        get() = (lineElapsedUs.toFloat() / lineDurationUs.toFloat()).coerceIn(0f, 1f)

    companion object {
        fun empty(presentationTimeUs: Long, adjustedTimeUs: Long, style: CaptionStyle): CaptionFrameState =
            CaptionFrameState(
                presentationTimeUs = presentationTimeUs,
                adjustedTimeUs = adjustedTimeUs,
                activeLineId = null,
                words = emptyList(),
                lineAlpha = 0f,
                showCursor = false,
                style = style,
            )
    }
}

object CaptionFrameEvaluator {
    private const val FADE_WINDOW_US = 65_000L
    private const val MONITOR_WORD_FADE_US = 90_000L
    private const val GAP_BRIDGE_US = 450_000L
    private const val BEAT_PULSE_DECAY_US = 170_000L
    private const val HERO_EMPHASIS = 0.72f
    private const val CONNECTOR_EMPHASIS = 0.35f

    fun evaluate(
        document: CaptionDocument?,
        presentationTimeUs: Long,
    ): CaptionFrameState {
        if (document == null || document.lines.isEmpty()) {
            return CaptionFrameState.empty(
                presentationTimeUs = presentationTimeUs,
                adjustedTimeUs = presentationTimeUs,
                style = document?.style ?: CaptionStyle.default(),
            )
        }
        val adjustedTimeUs = presentationTimeUs - document.globalOffsetUs
        val activeIndex = findActiveLineIndex(document.lines, adjustedTimeUs)
        if (activeIndex < 0) {
            return evaluateInterLineGap(document, presentationTimeUs, adjustedTimeUs)
        }
        val activeLine = document.lines[activeIndex]
        val template = CaptionTemplateRegistry.byId(document.style.templateId)
        val hardCutLine = isHardCutTemplate(document.style.templateId)
        val lineAlpha = if (hardCutLine) 1f else computeLineAlpha(activeLine, adjustedTimeUs)
        var anyActiveWord = false
        val forceUppercase = isUppercaseForced(document.style)
        val wordStates = activeLine.words.map { word ->
            val state = evaluateWord(
                word = word,
                adjustedTimeUs = adjustedTimeUs,
                template = template,
                uppercase = forceUppercase,
            )
            if (state.isActive) {
                anyActiveWord = true
            }
            state
        }
        val showCursor = document.style.templateId == CaptionTemplateId.DARK_AGE_IDE ||
            ((document.style.templateId == CaptionTemplateId.TYPEWRITER ||
                document.style.templateId == CaptionTemplateId.CODE_POEM) && anyActiveWord)
        val prevText = document.lines.getOrNull(activeIndex - 1)?.let { line ->
            formatLinePreview(line, forceUppercase)
        }
        val nextText = document.lines.getOrNull(activeIndex + 1)?.let { line ->
            formatLinePreview(line, forceUppercase)
        }
        return CaptionFrameState(
            presentationTimeUs = presentationTimeUs,
            adjustedTimeUs = adjustedTimeUs,
            activeLineId = activeLine.id,
            words = wordStates,
            lineAlpha = lineAlpha,
            showCursor = showCursor,
            style = document.style,
            activeLineIndex = activeIndex,
            totalLines = document.lines.size,
            previousLineText = prevText,
            nextLineText = nextText,
            songProgressFraction = songProgressFraction(document.lines, adjustedTimeUs),
            lineStartUs = activeLine.startUs,
            lineEndUs = activeLine.endUs,
            hasStationaryBackdrop = backdropEligible(document.style),
            isInterLineGap = false,
        )
    }

    private fun evaluateInterLineGap(
        document: CaptionDocument,
        presentationTimeUs: Long,
        adjustedTimeUs: Long,
    ): CaptionFrameState {
        val style = document.style
        val lines = document.lines
        val first = lines.first()
        val last = lines.last()
        val backdrop = backdropEligible(style)
        val withinSong = adjustedTimeUs >= first.startUs && adjustedTimeUs < last.endUs
        if (!withinSong) {
            return CaptionFrameState.empty(presentationTimeUs, adjustedTimeUs, style)
        }
        val prevIndex = findPreviousLineIndex(lines, adjustedTimeUs)
        val prevLine = lines.getOrNull(prevIndex)
        val nextLine = lines.getOrNull(prevIndex + 1)
        val forceUppercase = isUppercaseForced(style)
        val songProgress = songProgressFraction(lines, adjustedTimeUs)
        if (prevLine != null && nextLine != null && !isHardCutTemplate(style.templateId)) {
            val gapUs = nextLine.startUs - prevLine.endUs
            if (gapUs in 1L..GAP_BRIDGE_US) {
                val wordStates = prevLine.words.map { word ->
                    spokenWordState(word, forceUppercase)
                }
                return CaptionFrameState(
                    presentationTimeUs = presentationTimeUs,
                    adjustedTimeUs = adjustedTimeUs,
                    activeLineId = prevLine.id,
                    words = wordStates,
                    lineAlpha = 1f,
                    showCursor = false,
                    style = style,
                    activeLineIndex = prevIndex,
                    totalLines = lines.size,
                    previousLineText = lines.getOrNull(prevIndex - 1)?.let { formatLinePreview(it, forceUppercase) },
                    nextLineText = formatLinePreview(nextLine, forceUppercase),
                    songProgressFraction = songProgress,
                    lineStartUs = prevLine.startUs,
                    lineEndUs = prevLine.endUs,
                    hasStationaryBackdrop = backdrop,
                    isInterLineGap = true,
                )
            }
        }
        if (backdrop) {
            return CaptionFrameState(
                presentationTimeUs = presentationTimeUs,
                adjustedTimeUs = adjustedTimeUs,
                activeLineId = null,
                words = emptyList(),
                lineAlpha = 0f,
                showCursor = false,
                style = style,
                activeLineIndex = max(0, prevIndex),
                totalLines = lines.size,
                previousLineText = prevLine?.let { formatLinePreview(it, forceUppercase) },
                nextLineText = nextLine?.let { formatLinePreview(it, forceUppercase) },
                songProgressFraction = songProgress,
                lineStartUs = prevLine?.startUs ?: first.startUs,
                lineEndUs = prevLine?.endUs ?: first.startUs,
                hasStationaryBackdrop = true,
                isInterLineGap = true,
            )
        }
        return CaptionFrameState.empty(presentationTimeUs, adjustedTimeUs, style)
    }

    internal fun findActiveLine(lines: List<CaptionLine>, timeUs: Long): CaptionLine? {
        val index = findActiveLineIndex(lines, timeUs)
        return if (index >= 0) lines[index] else null
    }

    internal fun findActiveLineIndex(lines: List<CaptionLine>, timeUs: Long): Int {
        if (lines.isEmpty() || timeUs < lines.first().startUs || timeUs >= lines.last().endUs) {
            return -1
        }
        var low = 0
        var high = lines.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val candidate = lines[mid]
            when {
                timeUs < candidate.startUs -> high = mid - 1
                timeUs >= candidate.endUs -> low = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    internal fun findPreviousLineIndex(lines: List<CaptionLine>, timeUs: Long): Int {
        if (lines.isEmpty() || timeUs < lines.first().endUs) return -1
        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].endUs <= timeUs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private fun backdropEligible(style: CaptionStyle): Boolean =
        !style.transparentBackground && style.templateId.hasStationaryBackdrop

    private fun isHardCutTemplate(templateId: CaptionTemplateId): Boolean =
        templateId == CaptionTemplateId.MONITOR_CONTRAST ||
            templateId == CaptionTemplateId.POV_CRIMSON_MASK ||
            templateId == CaptionTemplateId.MAUVE_ZINE_SPLIT

    private fun isUppercaseForced(style: CaptionStyle): Boolean =
        style.uppercase ||
            style.templateId == CaptionTemplateId.KINETIC_GRUNGE ||
            style.templateId == CaptionTemplateId.KINETIC_COLLAGE ||
            style.templateId == CaptionTemplateId.KNOCKOUT_MASK ||
            style.templateId == CaptionTemplateId.COLD_INVERT ||
            style.templateId == CaptionTemplateId.BLACKOUT_KINETIC ||
            style.templateId == CaptionTemplateId.POV_CRIMSON_MASK ||
            style.templateId == CaptionTemplateId.ACID_WATER_REFLECT

    private fun songProgressFraction(lines: List<CaptionLine>, adjustedTimeUs: Long): Float {
        val songStartUs = lines.first().startUs
        val songEndUs = lines.last().endUs
        val songSpanUs = max(1L, songEndUs - songStartUs)
        return ((adjustedTimeUs - songStartUs).toFloat() / songSpanUs.toFloat()).coerceIn(0f, 1f)
    }

    private fun formatLinePreview(line: CaptionLine, uppercase: Boolean): String =
        line.words.joinToString(" ") { word ->
            if (uppercase) word.text.uppercase(Locale.US) else word.text
        }

    private fun spokenWordState(word: WordTiming, uppercase: Boolean): WordRenderState {
        val displayText = if (uppercase) word.text.uppercase(Locale.US) else word.text
        val emphasis = word.emphasis.coerceIn(0f, 1f)
        return WordRenderState(
            wordId = word.id,
            displayText = displayText,
            visibleCharCount = displayText.length,
            fillProgress = 1f,
            scale = emphasisScale(emphasis),
            alpha = emphasisAlpha(emphasis),
            isActive = false,
            isSpoken = true,
            emphasis = emphasis,
            beatPulse = 0f,
        )
    }

    private fun evaluateWord(
        word: WordTiming,
        adjustedTimeUs: Long,
        template: CaptionTemplate,
        uppercase: Boolean,
    ): WordRenderState {
        val displayText = if (uppercase) word.text.uppercase(Locale.US) else word.text
        val durationUs = max(1L, word.endUs - word.startUs)
        val rawProgress = ((adjustedTimeUs - word.startUs).toFloat() / durationUs.toFloat())
            .coerceIn(0f, 1f)
        val isSpoken = adjustedTimeUs >= word.endUs
        val isActive = adjustedTimeUs in word.startUs until word.endUs
        val emphasis = word.emphasis.coerceIn(0f, 1f)
        val eScale = emphasisScale(emphasis)
        val eAlpha = emphasisAlpha(emphasis)
        val pulse = beatPulseFor(word, adjustedTimeUs)
        val kick = pulse * (0.06f + 0.10f * emphasis)
        val activeBoost = activePulse(isActive, rawProgress, template.activeWordScaleBoost)
        return when (template.id) {
            CaptionTemplateId.KARAOKE_HIGHLIGHT,
            CaptionTemplateId.MUSIC_PLAYER,
            -> WordRenderState(
                wordId = word.id,
                displayText = displayText,
                visibleCharCount = displayText.length,
                fillProgress = if (isSpoken) 1f else if (isActive) rawProgress else 0f,
                scale = eScale + activeBoost + kick,
                alpha = eAlpha,
                isActive = isActive,
                isSpoken = isSpoken,
                emphasis = emphasis,
                beatPulse = pulse,
            )

            CaptionTemplateId.POP_IN,
            CaptionTemplateId.KINETIC_GRUNGE,
            CaptionTemplateId.KINETIC_COLLAGE,
            CaptionTemplateId.CRIMSON_ZINE,
            CaptionTemplateId.BLACKOUT_KINETIC,
            CaptionTemplateId.NEON_GLOW_STACK,
            -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = 0,
                        fillProgress = 0f,
                        scale = 0.65f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val popScale = 0.65f + 0.35f * easeOutBack(t, overshoot = template.popScaleFactor)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isActive || isSpoken) 1f else 0f,
                        scale = popScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 2.4f) * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.EDITORIAL_SCRATCH -> {
                val entranceUs = min(template.entranceDurationUs, durationUs)
                val hasStarted = adjustedTimeUs >= word.startUs
                val t = if (!hasStarted) {
                    0f
                } else {
                    ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                }
                val settleScale = if (!hasStarted) {
                    0.94f
                } else {
                    0.94f + 0.06f * easeOutBack(t, overshoot = template.popScaleFactor)
                }
                WordRenderState(
                    wordId = word.id,
                    displayText = displayText,
                    visibleCharCount = displayText.length,
                    fillProgress = if (isActive) 1f else 0f,
                    scale = settleScale * eScale + activeBoost + kick,
                    alpha = if (!hasStarted) 0.58f * eAlpha else eAlpha,
                    isActive = isActive,
                    isSpoken = isSpoken,
                    emphasis = emphasis,
                    beatPulse = pulse,
                )
            }

            CaptionTemplateId.TYPEWRITER,
            CaptionTemplateId.CODE_POEM,
            CaptionTemplateId.DARK_AGE_IDE,
            -> {
                val hasStarted = adjustedTimeUs >= word.startUs
                val visibleChars = when {
                    !hasStarted -> 0
                    isSpoken -> displayText.length
                    else -> max(1, ceil(displayText.length * rawProgress).toInt())
                        .coerceAtMost(displayText.length)
                }
                WordRenderState(
                    wordId = word.id,
                    displayText = displayText,
                    visibleCharCount = visibleChars,
                    fillProgress = if (isActive) 1f else 0f,
                    scale = 1f,
                    alpha = if (hasStarted) 1f else 0f,
                    isActive = isActive,
                    isSpoken = isSpoken,
                    emphasis = emphasis,
                    beatPulse = pulse,
                )
            }

            CaptionTemplateId.KNOCKOUT_MASK,
            CaptionTemplateId.COLD_INVERT,
            -> {
                if (!isActive) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = 0,
                        fillProgress = 0f,
                        scale = 0.72f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val revealScale = 0.74f + 0.26f * easeOutBack(t, overshoot = template.popScaleFactor)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = rawProgress,
                        scale = revealScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 3.0f),
                        isActive = true,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.MONITOR_CONTRAST -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = 0f,
                        scale = 0.86f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val scaleT = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val fadeT = ((adjustedTimeUs - word.startUs).toFloat() / MONITOR_WORD_FADE_US.toFloat())
                        .coerceIn(0f, 1f)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isActive || isSpoken) 1f else 0f,
                        scale = (0.86f + 0.14f * easeOutCubic(scaleT)) * eScale + activeBoost + kick,
                        alpha = fadeT * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.POV_CRIMSON_MASK -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = 0f,
                        scale = 0.82f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val popScale = 0.82f + 0.18f * easeOutBack(t, overshoot = template.popScaleFactor)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isSpoken) 1f else if (isActive) rawProgress else 0f,
                        scale = popScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 2.8f) * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.ACID_WATER_REFLECT -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = 0f,
                        scale = 0.88f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val popScale = 0.88f + 0.12f * easeOutCubic(t)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isSpoken) 1f else if (isActive) rawProgress else 0f,
                        scale = popScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 2.6f) * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.WINE_CREAM_SERIF -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = 0,
                        fillProgress = 0f,
                        scale = 0.94f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val settleScale = 0.94f + 0.06f * easeOutCubic(t)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isActive || isSpoken) 1f else 0f,
                        scale = settleScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 2.5f) * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.MAUVE_ZINE_SPLIT -> {
                if (adjustedTimeUs < word.startUs) {
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = 0f,
                        scale = 0.90f,
                        alpha = 0f,
                        isActive = false,
                        isSpoken = false,
                        emphasis = emphasis,
                        beatPulse = 0f,
                    )
                } else {
                    val entranceUs = min(template.entranceDurationUs, durationUs)
                    val t = ((adjustedTimeUs - word.startUs).toFloat() / max(1L, entranceUs).toFloat())
                        .coerceIn(0f, 1f)
                    val settleScale = 0.90f + 0.10f * easeOutCubic(t)
                    WordRenderState(
                        wordId = word.id,
                        displayText = displayText,
                        visibleCharCount = displayText.length,
                        fillProgress = if (isSpoken) 1f else if (isActive) rawProgress else 0f,
                        scale = settleScale * eScale + activeBoost + kick,
                        alpha = min(1f, t * 2.5f) * eAlpha,
                        isActive = isActive,
                        isSpoken = isSpoken,
                        emphasis = emphasis,
                        beatPulse = pulse,
                    )
                }
            }

            CaptionTemplateId.CLEAN_SUBTITLE -> WordRenderState(
                wordId = word.id,
                displayText = displayText,
                visibleCharCount = displayText.length,
                fillProgress = 0f,
                scale = 1f,
                alpha = 1f,
                isActive = isActive,
                isSpoken = isSpoken,
                emphasis = emphasis,
                beatPulse = pulse,
            )
        }
    }

    private fun emphasisScale(emphasis: Float): Float = when {
        emphasis >= HERO_EMPHASIS ->
            1f + 0.10f + 0.12f * ((emphasis - HERO_EMPHASIS) / (1f - HERO_EMPHASIS)).coerceIn(0f, 1f)
        emphasis <= CONNECTOR_EMPHASIS -> 0.94f
        else -> 1f
    }

    private fun emphasisAlpha(emphasis: Float): Float =
        if (emphasis <= CONNECTOR_EMPHASIS) 0.82f else 1f

    /** Smooth half-sine scale boost peaking mid-word and returning to 0f at word end (zero jump). */
    private fun activePulse(isActive: Boolean, rawProgress: Float, boost: Float): Float {
        if (!isActive || boost <= 0f) return 0f
        return sin(rawProgress.coerceIn(0f, 1f).toDouble() * PI).toFloat() * boost
    }

    private fun beatPulseFor(word: WordTiming, adjustedTimeUs: Long): Float {
        if (word.beatPeak <= 0.001f) return 0f
        val sinceOnsetUs = adjustedTimeUs - word.startUs
        if (sinceOnsetUs < 0L || sinceOnsetUs > BEAT_PULSE_DECAY_US) return 0f
        val t = sinceOnsetUs.toFloat() / BEAT_PULSE_DECAY_US.toFloat()
        val inv = 1f - t
        return (word.beatPeak * inv * inv).coerceIn(0f, 1f)
    }

    private fun computeLineAlpha(line: CaptionLine, adjustedTimeUs: Long): Float {
        val lineDurationUs = max(1L, line.endUs - line.startUs)
        val fadeUs = min(FADE_WINDOW_US, lineDurationUs / 4L)
        if (fadeUs <= 0L) return 1f
        val fadeIn = ((adjustedTimeUs - line.startUs).toFloat() / fadeUs.toFloat()).coerceIn(0f, 1f)
        val fadeOut = ((line.endUs - adjustedTimeUs).toFloat() / fadeUs.toFloat()).coerceIn(0f, 1f)
        return min(fadeIn, fadeOut)
    }

    private fun easeOutCubic(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        val inv = 1f - clamped
        return 1f - inv * inv * inv
    }

    private fun easeOutBack(t: Float, overshoot: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        val c1 = (overshoot - 1f) * 6.5f
        val c3 = c1 + 1f
        val shifted = clamped - 1f
        return 1f + c3 * shifted * shifted * shifted + c1 * shifted * shifted
    }
}
