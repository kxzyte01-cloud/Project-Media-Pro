package com.projectmediapro.app.data.export

import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionWord
import kotlin.math.max
import kotlin.math.min

/**
 * Slices and time-shifts a [CaptionDocument] to `[rangeStartMs, rangeEndMs)` so multi-range
 * batch exports render captions with accurate microsecond timing relative to each clip's start.
 */
object CaptionRangeSlicer {

    fun slice(
        document: CaptionDocument?,
        rangeStartMs: Long,
        rangeEndMs: Long,
    ): CaptionDocument? {
        if (document == null) return null
        val safeStartUs = rangeStartMs.coerceAtLeast(0L) * 1_000L
        val safeEndUs = rangeEndMs.coerceAtLeast(rangeStartMs.coerceAtLeast(0L)) * 1_000L
        val rangeDurUs = safeEndUs - safeStartUs
        if (rangeDurUs <= 0L) {
            return document.copy(
                rawWords = emptyList(),
                lines = emptyList(),
                globalOffsetUs = 0L,
            )
        }

        val offsetUs = document.globalOffsetUs
        val slicedRawWords = sliceWords(document.rawWords, offsetUs, safeStartUs, safeEndUs, 0L, rangeDurUs)
        val slicedLines = document.lines.mapNotNull { line ->
            val absStart = line.startTimeUs + offsetUs
            val absEnd = line.endTimeUs + offsetUs
            val overlapStart = max(absStart, safeStartUs)
            val overlapEnd = min(absEnd, safeEndUs)
            if (overlapEnd <= overlapStart) {
                null
            } else {
                val shiftedLineStart = (overlapStart - safeStartUs).coerceIn(0L, rangeDurUs)
                val shiftedLineEnd = (overlapEnd - safeStartUs).coerceIn(shiftedLineStart + 1L, rangeDurUs)
                val slicedWords = sliceWords(
                    words = line.words,
                    offsetUs = offsetUs,
                    safeStartUs = safeStartUs,
                    safeEndUs = safeEndUs,
                    clampMinUs = shiftedLineStart,
                    clampMaxUs = shiftedLineEnd,
                )
                if (line.words.isNotEmpty() && slicedWords.isEmpty()) {
                    null
                } else {
                    line.copy(
                        text = if (slicedWords.isNotEmpty()) slicedWords.joinToString(" ") { it.text } else line.text,
                        startTimeUs = shiftedLineStart,
                        endTimeUs = shiftedLineEnd,
                        words = slicedWords,
                    )
                }
            }
        }
        return document.copy(
            rawWords = slicedRawWords,
            lines = slicedLines,
            globalOffsetUs = 0L,
        )
    }

    private fun sliceWords(
        words: List<CaptionWord>,
        offsetUs: Long,
        safeStartUs: Long,
        safeEndUs: Long,
        clampMinUs: Long,
        clampMaxUs: Long,
    ): List<CaptionWord> = words.mapNotNull { word ->
        val wAbsStart = word.startUs + offsetUs
        val wAbsEnd = word.endUs + offsetUs
        val wOverlapStart = max(wAbsStart, safeStartUs)
        val wOverlapEnd = min(wAbsEnd, safeEndUs)
        if (wOverlapEnd <= wOverlapStart) {
            null
        } else {
            val wStart = (wOverlapStart - safeStartUs).coerceIn(clampMinUs, clampMaxUs)
            val wEnd = (wOverlapEnd - safeStartUs).coerceIn(wStart, clampMaxUs)
            word.copy(startUs = wStart, endUs = wEnd)
        }
    }
}
