package com.projectmediapro.feature.captions

import kotlin.math.max
import kotlin.math.min

/**
 * Offline parser for standard and enhanced (.lrc) synced lyrics files.
 *
 * Supports:
 * - Standard line timestamps: `[mm:ss.xx]` and `[mm:ss.xxx]`
 * - Multi-timestamp lines (repeated choruses): `[00:31.01][01:30.00]Sing us a song`
 * - Empty instrumental-break timestamps (`[00:46.89]`) used as exact end markers for the prior line
 * - Metadata tags (`[ar:]`, `[ti:]`, `[al:]`, `[id:]`, `[length:]`) and global `[offset:±ms]`
 * - Enhanced word-level LRC tags: `[00:31.01]<00:31.01>It's <00:31.45>nine <00:31.90>o'clock`
 */
object LrcCaptionCodec {

    private val lineTagRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val wordTagRegex = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val offsetTagRegex = Regex("""\[offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val whitespaceRegex = Regex("\\s+")

    private const val MIN_LINE_US = 450_000L
    private const val DEFAULT_TAIL_US = 3_500_000L
    private const val MAX_SINGLE_LINE_CAP_US = 8_000_000L
    private const val MAX_INPUT_CHARS = 1_048_576
    private const val MAX_LINES = 10_000
    private const val MAX_EVENTS = 20_000
    private const val MAX_OFFSET_MS = 3_600_000L

    fun looksLikeLrc(text: String): Boolean {
        val sample = text.removePrefix("\uFEFF")
        return lineTagRegex.containsMatchIn(sample) && !sample.contains("-->")
    }

    fun decode(
        projectId: String,
        lrcText: String,
        style: CaptionStyle = CaptionStyle(),
    ): CaptionDocument {
        val bounded = if (lrcText.length > MAX_INPUT_CHARS) lrcText.substring(0, MAX_INPUT_CHARS) else lrcText
        val normalized = bounded.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val rows = normalized.split('\n').take(MAX_LINES)

        var fileOffsetUs = 0L
        for (rawRow in rows) {
            val offsetMatch = offsetTagRegex.find(rawRow)
            if (offsetMatch != null) {
                val ms = (offsetMatch.groupValues[1].toLongOrNull() ?: 0L).coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
                // LRC spec: positive [offset:+500] shifts lyrics earlier by 500ms
                fileOffsetUs = -ms * 1_000L
                break
            }
        }
        val events = ArrayList<RawLrcEvent>()

        for (rawRow in rows) {
            if (events.size >= MAX_EVENTS) break
            val trimmed = offsetTagRegex.replace(rawRow, "").trim()
            if (trimmed.isEmpty()) continue

            val tagMatches = lineTagRegex.findAll(trimmed).toList()
            if (tagMatches.isEmpty()) continue

            val body = lineTagRegex.replace(trimmed, "").trim()
            for (m in tagMatches) {
                if (events.size >= MAX_EVENTS) break
                val rawSec = m.groupValues[2].toIntOrNull() ?: continue
                if (rawSec !in 0..59) continue
                val tsUs = parseTimestampUs(m.groupValues[1], m.groupValues[2], m.groupValues[3]) + fileOffsetUs
                events.add(RawLrcEvent(timeUs = max(0L, tsUs), body = body))
            }
        }

        if (events.isEmpty()) {
            return CaptionDocument(projectId = projectId, style = style)
        }

        events.sortBy { it.timeUs }

        val lines = ArrayList<CaptionLine>()
        val rawWords = ArrayList<CaptionWord>()

        for (idx in events.indices) {
            val current = events[idx]
            // Empty timestamp row acts strictly as an instrumental-break end boundary for the previous line.
            if (current.body.isEmpty()) continue

            val startUs = current.timeUs
            val nextEventUs = if (idx + 1 < events.size) events[idx + 1].timeUs else -1L

            val enhancedWords = parseEnhancedWords(current.body, startUs, nextEventUs, fileOffsetUs, rawWords.size)
            if (enhancedWords != null && enhancedWords.isNotEmpty()) {
                val lineEndUs = max(enhancedWords.last().endUs, startUs + MIN_LINE_US)
                rawWords.addAll(enhancedWords)
                lines.add(
                    CaptionLine(
                        text = enhancedWords.joinToString(" ") { it.text },
                        startTimeUs = startUs,
                        endTimeUs = lineEndUs,
                        words = enhancedWords,
                    ),
                )
                continue
            }

            val cleanLine = whitespaceRegex.replace(wordTagRegex.replace(current.body, " "), " ").trim()
            if (cleanLine.isEmpty()) continue
            val tokens = CaptionWordTiming.splitWords(cleanLine)
            if (tokens.isEmpty()) continue

            val estimatedNaturalUs = max(2_200_000L, min(MAX_SINGLE_LINE_CAP_US, tokens.size.toLong() * 750_000L))
            val endUs = when {
                nextEventUs > startUs -> {
                    val nextIsExplicitBreak = idx + 1 < events.size && events[idx + 1].body.isEmpty()
                    if (nextIsExplicitBreak) {
                        nextEventUs
                    } else {
                        min(nextEventUs, startUs + MAX_SINGLE_LINE_CAP_US)
                    }
                }
                else -> startUs + max(DEFAULT_TAIL_US, estimatedNaturalUs)
            }.coerceAtLeast(startUs + MIN_LINE_US)

            val words = CaptionWordTiming.interpolate(tokens, startUs, endUs, rawWords.size)
            rawWords.addAll(words)
            lines.add(
                CaptionLine(
                    text = tokens.joinToString(" "),
                    startTimeUs = startUs,
                    endTimeUs = endUs,
                    words = words,
                ),
            )
        }

        return CaptionDocument(
            projectId = projectId,
            rawWords = rawWords.toList(),
            lines = lines.sortedBy { it.startTimeUs },
            style = style,
            globalOffsetUs = 0L,
        )
    }

    private fun parseEnhancedWords(
        body: String,
        lineStartUs: Long,
        nextEventUs: Long,
        fileOffsetUs: Long,
        firstIndex: Int,
    ): List<CaptionWord>? {
        val matches = wordTagRegex.findAll(body).toList()
        if (matches.isEmpty()) return null

        val rawSlices = ArrayList<Pair<Long, String>>(matches.size + 1)
        val leading = whitespaceRegex.replace(body.substring(0, matches[0].range.first), " ").trim()
        if (leading.isNotEmpty()) {
            rawSlices.add(lineStartUs to leading)
        }
        var taggedSlices = 0
        var trailingEndUs = -1L
        for (i in matches.indices) {
            val m = matches[i]
            // Same 0..59 seconds guard the line-level parser applies: a malformed word tag like
            // <00:75.00> must not compute a linear 75 s timestamp (corrupting the sorted word
            // schedule); treat the whole line as non-enhanced and fall back to plain parsing.
            val rawSec = m.groupValues[2].toIntOrNull() ?: return null
            if (rawSec !in 0..59) return null
            val tsUs = max(
                lineStartUs,
                parseTimestampUs(m.groupValues[1], m.groupValues[2], m.groupValues[3]) + fileOffsetUs,
            )
            val textStart = m.range.last + 1
            val textEnd = if (i + 1 < matches.size) matches[i + 1].range.first else body.length
            val chunk = whitespaceRegex.replace(body.substring(textStart, textEnd), " ").trim()
            if (chunk.isNotEmpty()) {
                rawSlices.add(tsUs to chunk)
                taggedSlices++
            } else if (i == matches.lastIndex) {
                trailingEndUs = tsUs
            }
        }
        if (rawSlices.isEmpty()) return null
        if (taggedSlices == 0 && trailingEndUs <= rawSlices[0].first) return null

        val out = ArrayList<CaptionWord>()
        var wordIdx = firstIndex
        for (i in rawSlices.indices) {
            val sliceStart = rawSlices[i].first
            val sliceEnd = when {
                i + 1 < rawSlices.size -> max(rawSlices[i + 1].first, sliceStart + 80_000L)
                trailingEndUs > sliceStart -> trailingEndUs
                nextEventUs > sliceStart -> min(nextEventUs, sliceStart + 1_500_000L)
                else -> sliceStart + 650_000L
            }
            val tokens = CaptionWordTiming.splitWords(rawSlices[i].second)
            if (tokens.size == 1) {
                out.add(CaptionWord(id = "w$wordIdx", text = tokens[0], startUs = sliceStart, endUs = sliceEnd))
                wordIdx++
            } else if (tokens.size > 1) {
                val interpolated = CaptionWordTiming.interpolate(tokens, sliceStart, sliceEnd, wordIdx)
                out.addAll(interpolated)
                wordIdx += interpolated.size
            }
        }
        return out
    }

    private fun parseTimestampUs(minStr: String, secStr: String, fracStr: String): Long {
        val minutes = minStr.toLongOrNull() ?: 0L
        val seconds = secStr.toLongOrNull() ?: 0L
        val millis = if (fracStr.isEmpty()) {
            0L
        } else {
            fracStr.take(3).padEnd(3, '0').toLongOrNull() ?: 0L
        }
        return ((minutes * 60L + seconds) * 1_000L + millis) * 1_000L
    }

    private data class RawLrcEvent(val timeUs: Long, val body: String)
}
