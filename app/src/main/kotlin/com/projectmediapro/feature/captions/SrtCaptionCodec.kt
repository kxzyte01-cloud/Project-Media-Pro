package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

object SrtCaptionCodec {

    private val timingRegex = Regex(
        """(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val indexRegex = Regex("""^\d+${'$'}""")
    private val htmlTagRegex = Regex("<[^>]*>")
    private val assTagRegex = Regex("""\{\\[^}]*\}""")
    private val whitespaceRegex = Regex("\\s+")

    private const val MAX_SRT_LINE_CHARS = 42
    private const val FALLBACK_CUE_US = 1_000_000L
    private const val MAX_INPUT_CHARS = 1_048_576
    private const val MAX_LINES = 10_000
    private const val MAX_CUES = 5_000

    fun decode(
        projectId: String,
        srtText: String,
        style: CaptionStyle = CaptionStyle()
    ): CaptionDocument {
        val bounded = if (srtText.length > MAX_INPUT_CHARS) srtText.substring(0, MAX_INPUT_CHARS) else srtText
        val normalized = bounded.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val rows = normalized.split('\n', limit = MAX_LINES + 1).take(MAX_LINES)
        val lines = ArrayList<CaptionLine>()
        val rawWords = ArrayList<CaptionWord>()
        var i = 0
        while (i < rows.size && lines.size < MAX_CUES) {
            val match = timingRegex.find(rows[i])
            if (match == null) {
                i++
                continue
            }
            val groups = match.groupValues
            val startUs = toMicros(groups, 1)
            val parsedEndUs = toMicros(groups, 5)
            val endUs = if (parsedEndUs > startUs) parsedEndUs else startUs + FALLBACK_CUE_US
            i++
            val textParts = ArrayList<String>()
            while (i < rows.size) {
                val row = rows[i]
                if (row.isBlank()) break
                if (timingRegex.containsMatchIn(row)) break
                val nextIsTiming = i + 1 < rows.size && timingRegex.containsMatchIn(rows[i + 1])
                if (nextIsTiming && indexRegex.matches(row.trim())) break
                textParts.add(row)
                i++
            }
            val text = cleanText(textParts.joinToString(" "))
            if (text.isEmpty()) continue
            val tokens = CaptionWordTiming.splitWords(text)
            val words = CaptionWordTiming.interpolate(tokens, startUs, endUs, rawWords.size)
            rawWords.addAll(words)
            lines.add(
                CaptionLine(
                    text = tokens.joinToString(" "),
                    startTimeUs = startUs,
                    endTimeUs = endUs,
                    words = words
                )
            )
        }
        val sortedLines = lines.sortedBy { it.startTimeUs }
        return CaptionDocument(
            projectId = projectId,
            rawWords = sortedLines.flatMap { it.words },
            lines = sortedLines,
            style = style,
            globalOffsetUs = 0L
        )
    }

    // Timings are exported with document.globalOffsetUs applied so the .srt matches what viewers see.
    fun encode(document: CaptionDocument): String {
        val source = if (document.lines.isNotEmpty()) {
            document.lines
        } else {
            LyricsPacingEngine.buildLines(document.rawWords, document.style)
        }
        val offsetUs = document.globalOffsetUs
        val builder = StringBuilder()
        var cueNumber = 1
        for (line in source.sortedBy { it.startTimeUs }) {
            val shiftedEnd = line.endTimeUs + offsetUs
            if (shiftedEnd <= 0L) continue
            val text = whitespaceRegex.replace(line.text, " ").trim()
            if (text.isEmpty()) continue
            val start = max(0L, line.startTimeUs + offsetUs)
            val end = if (shiftedEnd > start) shiftedEnd else start + 1_000L
            builder.append(cueNumber).append('\n')
            builder.append(formatTimestamp(start)).append(" --> ").append(formatTimestamp(end)).append('\n')
            builder.append(wrapForSrt(text)).append("\n\n")
            cueNumber++
        }
        return builder.toString()
    }

    private fun toMicros(groups: List<String>, offset: Int): Long {
        val hours = groups[offset].toLong()
        val minutes = groups[offset + 1].toLong()
        val seconds = groups[offset + 2].toLong()
        val millis = groups[offset + 3].padEnd(3, '0').toLong()
        return ((hours * 3600L + minutes * 60L + seconds) * 1000L + millis) * 1000L
    }

    private fun cleanText(raw: String): String {
        var text = assTagRegex.replace(raw, " ")
        text = htmlTagRegex.replace(text, " ")
        text = text.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
        return whitespaceRegex.replace(text, " ").trim()
    }

    private fun formatTimestamp(us: Long): String {
        val totalMs = (max(0L, us) + 500L) / 1000L
        val ms = totalMs % 1000L
        val totalSeconds = totalMs / 1000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3600L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, ms)
    }

    private fun wrapForSrt(text: String): String {
        if (text.length <= MAX_SRT_LINE_CHARS) return text
        val middle = text.length / 2
        var bestIndex = -1
        var bestDistance = Int.MAX_VALUE
        for (index in text.indices) {
            if (text[index] == ' ') {
                val distance = abs(index - middle)
                if (distance < bestDistance) {
                    bestDistance = distance
                    bestIndex = index
                }
            }
        }
        if (bestIndex < 0) return text
        return text.substring(0, bestIndex) + "\n" + text.substring(bestIndex + 1)
    }
}
