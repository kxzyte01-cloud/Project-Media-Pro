package com.projectmediapro.feature.captions

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin non-destructive display polish for kinetic captions:
 * - Strips trailing sentence/clause punctuation for cleaner visual typography while
 *   preserving every [CaptionWord]'s original [CaptionWord.startUs]/[CaptionWord.endUs] timing.
 * - Bridges tiny micro-blink gaps between adjacent lines and enforces a readable floor
 *   duration without ever overlapping the following line.
 */
object CaptionDisplaySanitizer {

    const val DEFAULT_MAX_BRIDGE_GAP_US: Long = 220_000L
    const val DEFAULT_MIN_LINE_DURATION_US: Long = 260_000L

    private val END_PUNCTUATION: Set<Char> = setOf(
        ',', '.', '!', '?', ';', ':',
        '，', '。', '！', '？', '；', '：',
        '、', '．', '…', '‥', '｡', '､',
        '﹐', '﹑', '﹒', '﹔', '﹕', '﹖', '﹗',
        '،', '؛', '؟', '۔', '।', '॥',
        '‼', '⁇', '⁈', '⁉',
    )

    private fun isClosingQuoteOrBracket(ch: Char): Boolean {
        if (ch == '"' || ch == '\'') return true
        val cat = Character.getType(ch)
        return cat == Character.END_PUNCTUATION.toInt() ||
            cat == Character.FINAL_QUOTE_PUNCTUATION.toInt()
    }

    private fun isPunctuationCategory(ch: Char): Boolean {
        val cat = Character.getType(ch)
        return cat == Character.CONNECTOR_PUNCTUATION.toInt() ||
            cat == Character.DASH_PUNCTUATION.toInt() ||
            cat == Character.START_PUNCTUATION.toInt() ||
            cat == Character.END_PUNCTUATION.toInt() ||
            cat == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            cat == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            cat == Character.OTHER_PUNCTUATION.toInt()
    }

    /**
     * Returns the `[start, end)` character span of terminal punctuation to strip from [text],
     * or `null` if there is none or stripping would leave no non-punctuation content.
     */
    internal fun endingPunctuationSpan(text: String): IntRange? {
        var end = text.trimEnd().length
        while (end > 0 && isClosingQuoteOrBracket(text[end - 1])) {
            end--
        }
        var start = end
        while (start > 0 && text[start - 1] in END_PUNCTUATION) {
            start--
        }
        if (start == end) return null
        val hasContent = (0 until text.length).any { idx ->
            if (idx in start until end) {
                false
            } else {
                val c = text[idx]
                !c.isWhitespace() && !isPunctuationCategory(c)
            }
        }
        return if (hasContent) start until end else null
    }

    /** Removes terminal punctuation for cleaner kinetic display; preserves punctuation-only cues. */
    fun stripEndingPunctuation(text: String): String {
        val span = endingPunctuationSpan(text) ?: return text
        return text.substring(0, span.first) + text.substring(span.last + 1)
    }

    /**
     * Non-destructively strips terminal punctuation from timed [words] directly across token
     * boundaries (including standalone punctuation or closing-quote tokens) without modifying
     * any surviving word's [CaptionWord.startUs] or [CaptionWord.endUs] time slot.
     */
    fun stripTimedEndingPunctuation(words: List<CaptionWord>): List<CaptionWord> {
        if (words.isEmpty()) return words

        // Flatten non-whitespace character positions across tokens so standalone punctuation
        // or closing-quote tokens (e.g. ["Wait", ".", "."] or [""Hi.", """]) strip cleanly.
        val flatWordIdx = ArrayList<Int>()
        val flatCharIdx = ArrayList<Int>()
        val flatChars = ArrayList<Char>()
        for (wIdx in words.indices) {
            val t = words[wIdx].text
            for (cIdx in t.indices) {
                val ch = t[cIdx]
                if (!ch.isWhitespace()) {
                    flatWordIdx.add(wIdx)
                    flatCharIdx.add(cIdx)
                    flatChars.add(ch)
                }
            }
        }
        if (flatChars.isEmpty()) return words

        var end = flatChars.size
        while (end > 0 && isClosingQuoteOrBracket(flatChars[end - 1])) {
            end--
        }
        var start = end
        while (start > 0 && flatChars[start - 1] in END_PUNCTUATION) {
            start--
        }
        if (start == end) return words

        var hasContent = false
        for (i in flatChars.indices) {
            if (i in start until end) continue
            val c = flatChars[i]
            if (!c.isWhitespace() && !isPunctuationCategory(c)) {
                hasContent = true
                break
            }
        }
        if (!hasContent) return words

        val removedByWord = HashMap<Int, HashSet<Int>>()
        for (i in start until end) {
            removedByWord.getOrPut(flatWordIdx[i]) { HashSet() }.add(flatCharIdx[i])
        }

        val out = ArrayList<CaptionWord>(words.size)
        for (wIdx in words.indices) {
            val w = words[wIdx]
            val removed = removedByWord[wIdx]
            if (removed == null) {
                out.add(w)
            } else {
                val sb = StringBuilder(w.text.length)
                for (cIdx in w.text.indices) {
                    if (cIdx !in removed) sb.append(w.text[cIdx])
                }
                val updatedText = sb.toString().trim()
                if (updatedText.isNotEmpty()) {
                    out.add(w.copy(text = updatedText))
                }
            }
        }
        return if (out.isEmpty()) words else out
    }

    /**
     * Stabilizes line timings to eliminate micro-blink flicker gaps and flash-short cues
     * while preserving strict monotonic non-overlapping order (`prev.endTimeUs <= next.startTimeUs`).
     */
    fun stabilizeLineTimings(
        lines: List<CaptionLine>,
        maxBridgeGapUs: Long = DEFAULT_MAX_BRIDGE_GAP_US,
        minLineDurationUs: Long = DEFAULT_MIN_LINE_DURATION_US,
    ): List<CaptionLine> {
        if (lines.isEmpty()) return emptyList()
        val safeBridgeUs = max(0L, maxBridgeGapUs)
        val safeMinDurUs = max(0L, minLineDurationUs)

        val sorted = lines
            .map { line ->
                val start = max(0L, line.startTimeUs)
                val end = max(start, line.endTimeUs)
                if (start == line.startTimeUs && end == line.endTimeUs) {
                    line
                } else {
                    line.copy(startTimeUs = start, endTimeUs = end)
                }
            }
            .sortedBy { it.startTimeUs }

        val out = ArrayList<CaptionLine>(sorted.size)
        for (i in sorted.indices) {
            val current = sorted[i]
            val nextStart = if (i + 1 < sorted.size) sorted[i + 1].startTimeUs else Long.MAX_VALUE
            var targetEnd = current.endTimeUs

            // Enforce minimum readable display duration with saturating addition, clamped before nextStart.
            if (safeMinDurUs > 0L && targetEnd - current.startTimeUs < safeMinDurUs) {
                val floored = if (Long.MAX_VALUE - current.startTimeUs < safeMinDurUs) {
                    Long.MAX_VALUE
                } else {
                    current.startTimeUs + safeMinDurUs
                }
                targetEnd = min(floored, nextStart)
            }

            // Bridge micro-blink gaps between adjacent lines so captions do not flicker off.
            if (nextStart != Long.MAX_VALUE && safeBridgeUs > 0L) {
                val gap = nextStart - targetEnd
                if (gap in 1L..safeBridgeUs) {
                    targetEnd = nextStart
                }
            }

            // Guarantee non-overlap with the following line and monotonic start <= end.
            if (nextStart != Long.MAX_VALUE && targetEnd > nextStart) {
                targetEnd = max(current.startTimeUs, nextStart)
            }

            out.add(
                if (targetEnd == current.endTimeUs) {
                    current
                } else {
                    current.copy(endTimeUs = targetEnd)
                }
            )
        }
        return out
    }

    /**
     * Full non-destructive display polish pipeline for [CaptionCanvasRenderer]:
     * stabilizes timing for all templates, and strips trailing punctuation on non-code templates.
     */
    fun polishLinesForDisplay(
        lines: List<CaptionLine>,
        templateId: CaptionTemplateId,
        maxBridgeGapUs: Long = DEFAULT_MAX_BRIDGE_GAP_US,
        minLineDurationUs: Long = DEFAULT_MIN_LINE_DURATION_US,
    ): List<CaptionLine> {
        if (lines.isEmpty()) return emptyList()
        val stabilized = stabilizeLineTimings(
            lines = lines,
            maxBridgeGapUs = maxBridgeGapUs,
            minLineDurationUs = minLineDurationUs,
        )
        if (isCodeTemplate(templateId)) return stabilized
        return stabilized.map { line ->
            val cleanedWords = if (line.words.isNotEmpty()) {
                stripTimedEndingPunctuation(line.words)
            } else {
                line.words
            }
            val cleanedText = stripEndingPunctuation(line.text)
            if (cleanedText == line.text && cleanedWords === line.words) {
                line
            } else {
                line.copy(text = cleanedText, words = cleanedWords)
            }
        }
    }

    private fun isCodeTemplate(templateId: CaptionTemplateId): Boolean = when (templateId) {
        CaptionTemplateId.CODE_IDE_SPOTLIGHT,
        CaptionTemplateId.CODE_IDE_MULTIPLAYER,
        CaptionTemplateId.CODE_IDE_MACRO,
        CaptionTemplateId.CODE_IDE_BRIDGE -> true
        else -> false
    }
}
