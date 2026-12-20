package com.projectmediapro.core.model

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class SilenceDetectionMode {
    SMART_SPEECH,
    MANUAL_DB,
}

data class SilenceSegment(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val selected: Boolean = true,
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)
}

data class SilenceDetectionConfig(
    val thresholdDb: Float = DEFAULT_THRESHOLD_DB,
    val minSilenceMs: Long = DEFAULT_MIN_SILENCE_MS,
    val paddingMs: Long = DEFAULT_PADDING_MS,
    val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    fun sanitized(): SilenceDetectionConfig = copy(
        thresholdDb = if (thresholdDb.isNaN() || thresholdDb.isInfinite()) {
            DEFAULT_THRESHOLD_DB
        } else {
            thresholdDb.coerceIn(MIN_THRESHOLD_DB, MAX_THRESHOLD_DB)
        },
        minSilenceMs = minSilenceMs.coerceIn(MIN_SILENCE_MS_FLOOR, MAX_SILENCE_MS_CEILING),
        paddingMs = paddingMs.coerceIn(0L, MAX_PADDING_MS),
        windowMs = windowMs.coerceIn(10L, 100L),
    )

    companion object {
        const val DEFAULT_THRESHOLD_DB: Float = -35f
        const val MIN_THRESHOLD_DB: Float = -50f
        const val MAX_THRESHOLD_DB: Float = -18f
        const val DEFAULT_MIN_SILENCE_MS: Long = 600L
        const val MIN_SILENCE_MS_FLOOR: Long = 250L
        const val MAX_SILENCE_MS_CEILING: Long = 3_000L
        const val DEFAULT_PADDING_MS: Long = 80L
        const val MAX_PADDING_MS: Long = 250L
        const val DEFAULT_WINDOW_MS: Long = 30L
    }
}

data class SpeechChunkMapping(
    val packedStartMs: Long,
    val packedEndMs: Long,
    val originalStartMs: Long,
)

object SilenceDetector {
    const val DEFAULT_SPEECH_GUARD_MS: Long = 80L
    private const val MIN_SHRUNK_SILENCE_MS: Long = 120L
    private const val MIN_GAP_TO_MERGE_SPEECH_MS: Long = 100L
    private const val FLOOR_DB: Float = -96f
    private const val PCM_FULL_SCALE: Double = 32768.0

    fun detectSilences(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        config: SilenceDetectionConfig = SilenceDetectionConfig(),
    ): List<SilenceSegment> {
        if (samples.isEmpty() || sampleRateHz <= 0) return emptyList()
        val cfg = config.sanitized()
        val windowSamples = ((sampleRateHz.toLong() * cfg.windowMs) / 1_000L).toInt().coerceAtLeast(1)
        val totalDurationMs = (samples.size.toLong() * 1_000L) / sampleRateHz.toLong()
        if (totalDurationMs < cfg.minSilenceMs) return emptyList()

        val results = mutableListOf<SilenceSegment>()
        var silentStartMs = -1L
        var offset = 0
        var segmentCounter = 0

        fun flushSilence(rawEndMs: Long) {
            if (silentStartMs < 0L) return
            val rawSpanMs = rawEndMs - silentStartMs
            if (rawSpanMs >= cfg.minSilenceMs) {
                val paddedStart = (silentStartMs + cfg.paddingMs).coerceAtMost(rawEndMs)
                val paddedEnd = (rawEndMs - cfg.paddingMs).coerceAtLeast(paddedStart)
                if (paddedEnd - paddedStart >= MIN_SHRUNK_SILENCE_MS) {
                    segmentCounter += 1
                    results.add(SilenceSegment("sil_$segmentCounter", paddedStart, paddedEnd, selected = true))
                }
            }
            silentStartMs = -1L
        }

        while (offset < samples.size) {
            val end = min(offset + windowSamples, samples.size)
            val count = end - offset
            var sumSq = 0.0
            for (i in offset until end) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / count.toDouble())
            val db = if (rms <= 1e-6) FLOOR_DB else (20.0 * log10(rms / PCM_FULL_SCALE)).toFloat().coerceAtLeast(FLOOR_DB)
            val frameStartMs = (offset.toLong() * 1_000L) / sampleRateHz.toLong()
            if (db < cfg.thresholdDb) {
                if (silentStartMs < 0L) silentStartMs = frameStartMs
            } else {
                flushSilence(frameStartMs)
            }
            offset = end
        }
        flushSilence(totalDurationMs)
        return results
    }

    /**
     * Estimates an adaptive silence-gate threshold (in dBFS) directly from the clip's own
     * room-noise floor (15th percentile RMS) and active speech level (85th percentile RMS).
     * Prevents ceiling fans, AC hum, or street noise from fooling a fixed -35 dB gate.
     */
    fun estimateAdaptiveThresholdDb(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        windowMs: Long = SilenceDetectionConfig.DEFAULT_WINDOW_MS,
    ): Float {
        if (samples.isEmpty() || sampleRateHz <= 0) return SilenceDetectionConfig.DEFAULT_THRESHOLD_DB
        val clampedWindowMs = windowMs.coerceIn(10L, 100L)
        val windowSamples = ((sampleRateHz.toLong() * clampedWindowMs) / 1_000L).toInt().coerceAtLeast(1)
        val windowCount = (samples.size + windowSamples - 1) / windowSamples
        if (windowCount < 4) return SilenceDetectionConfig.DEFAULT_THRESHOLD_DB

        val dbValues = FloatArray(windowCount)
        var offset = 0
        var idx = 0
        while (offset < samples.size && idx < windowCount) {
            val end = min(offset + windowSamples, samples.size)
            val count = end - offset
            var sumSq = 0.0
            for (i in offset until end) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / count.toDouble())
            dbValues[idx++] = if (rms <= 1e-6) {
                FLOOR_DB
            } else {
                (20.0 * log10(rms / PCM_FULL_SCALE)).toFloat().coerceAtLeast(FLOOR_DB)
            }
            offset = end
        }
        if (idx < 4) return SilenceDetectionConfig.DEFAULT_THRESHOLD_DB
        dbValues.sort(0, idx)

        val noiseFloorDb = dbValues[((idx - 1) * 0.15f).toInt().coerceIn(0, idx - 1)]
        val speechPeakDb = dbValues[((idx - 1) * 0.85f).toInt().coerceIn(0, idx - 1)]
        val dynamicRangeDb = speechPeakDb - noiseFloorDb
        // Pure silence or flat constant tone: fall back to the default gate.
        if (speechPeakDb <= FLOOR_DB + 6f || dynamicRangeDb < 4f) {
            return SilenceDetectionConfig.DEFAULT_THRESHOLD_DB
        }
        val marginDb = max(6f, dynamicRangeDb * 0.30f)
        val candidate = noiseFloorDb + marginDb
        return candidate.coerceIn(
            SilenceDetectionConfig.MIN_THRESHOLD_DB,
            SilenceDetectionConfig.MAX_THRESHOLD_DB,
        )
    }

    /**
     * Converts detected speech intervals (e.g. from offline Silero VAD) into selectable
     * [SilenceSegment] gaps with inward [paddingMs] so word onsets and tails are never clipped.
     */
    fun silencesFromVoicedIntervals(
        totalDurationMs: Long,
        voicedRangesMs: List<LongRange>,
        minSilenceMs: Long = SilenceDetectionConfig.DEFAULT_MIN_SILENCE_MS,
        paddingMs: Long = SilenceDetectionConfig.DEFAULT_PADDING_MS,
    ): List<SilenceSegment> {
        if (totalDurationMs <= 0L) return emptyList()
        val safeMinSilence = minSilenceMs.coerceIn(
            SilenceDetectionConfig.MIN_SILENCE_MS_FLOOR,
            SilenceDetectionConfig.MAX_SILENCE_MS_CEILING,
        )
        val safePadding = paddingMs.coerceIn(0L, SilenceDetectionConfig.MAX_PADDING_MS)
        if (totalDurationMs < safeMinSilence) return emptyList()

        val cleaned = voicedRangesMs
            .mapNotNull { r ->
                val s = r.first.coerceIn(0L, totalDurationMs)
                val e = r.last.coerceIn(0L, totalDurationMs)
                if (e > s) s..e else null
            }
            .sortedBy { it.first }

        if (cleaned.isEmpty()) return emptyList()

        val merged = ArrayList<LongRange>(cleaned.size)
        for (r in cleaned) {
            val prev = merged.lastOrNull()
            if (prev != null && (prev.last > Long.MAX_VALUE - MIN_GAP_TO_MERGE_SPEECH_MS || r.first <= prev.last + MIN_GAP_TO_MERGE_SPEECH_MS)) {
                merged[merged.lastIndex] = prev.first..max(prev.last, r.last)
            } else {
                merged.add(r)
            }
        }

        val results = mutableListOf<SilenceSegment>()
        var segmentCounter = 0

        fun maybeAddGap(rawStartMs: Long, rawEndMs: Long, padStart: Boolean, padEnd: Boolean) {
            val rawSpan = rawEndMs - rawStartMs
            if (rawSpan < safeMinSilence) return
            val s = if (padStart) (rawStartMs + safePadding).coerceAtMost(rawEndMs) else rawStartMs
            val e = if (padEnd) (rawEndMs - safePadding).coerceAtLeast(s) else rawEndMs
            if (e - s >= MIN_SHRUNK_SILENCE_MS) {
                segmentCounter += 1
                results.add(SilenceSegment("vad_sil_$segmentCounter", s, e, selected = true))
            }
        }

        // Leading silence before first speech (only pad before speech onset, not clip start 0)
        maybeAddGap(0L, merged.first().first, padStart = false, padEnd = true)

        // Internal pauses between speech segments (pad both sides away from speech)
        for (i in 0 until merged.lastIndex) {
            maybeAddGap(merged[i].last, merged[i + 1].first, padStart = true, padEnd = true)
        }

        // Trailing silence after final speech (only pad after speech tail, not clip end)
        maybeAddGap(merged.last().last, totalDurationMs, padStart = true, padEnd = false)

        return results
    }

    /**
     * Subtracts spoken [protectedRangesMs] (expanded by [speechGuardMs]) from selected
     * [silences] so soft speech syllables covered by captions are never clipped.
     * Unselected segments pass through unchanged; split fragments shorter than
     * [minRemainingSilenceMs] are discarded.
     */
    fun protectSpeechIntervals(
        silences: List<SilenceSegment>,
        protectedRangesMs: List<LongRange>,
        speechGuardMs: Long = DEFAULT_SPEECH_GUARD_MS,
        minRemainingSilenceMs: Long = MIN_SHRUNK_SILENCE_MS,
    ): List<SilenceSegment> {
        if (silences.isEmpty() || protectedRangesMs.isEmpty()) return silences
        val guard = max(0L, speechGuardMs)
        val minRemaining = max(1L, minRemainingSilenceMs)

        val expanded = protectedRangesMs
            .filter { it.last > it.first && it.last > 0L }
            .map { range ->
                val safeStart = max(0L, range.first)
                val pStart = if (safeStart <= guard) 0L else safeStart - guard
                val pEnd = if (Long.MAX_VALUE - range.last < guard) Long.MAX_VALUE else range.last + guard
                pStart..pEnd
            }
            .sortedBy { it.first }
        if (expanded.isEmpty()) return silences

        val mergedProtected = mutableListOf<LongRange>()
        for (range in expanded) {
            val prev = mergedProtected.lastOrNull()
            if (prev != null && range.first <= prev.last) {
                mergedProtected[mergedProtected.lastIndex] = prev.first..max(prev.last, range.last)
            } else {
                mergedProtected.add(range)
            }
        }

        val usedIds = silences.mapTo(HashSet(silences.size * 2)) { it.id }
        fun uniqueId(base: String): String {
            if (usedIds.add(base)) return base
            var suffix = 2
            while (!usedIds.add("${base}_$suffix")) {
                suffix++
            }
            return "${base}_$suffix"
        }

        val result = ArrayList<SilenceSegment>(silences.size)
        for (seg in silences) {
            if (!seg.selected || seg.endMs <= seg.startMs) {
                usedIds.add(seg.id)
                result.add(seg)
                continue
            }
            var fragments = listOf(seg.startMs..seg.endMs)
            for (prot in mergedProtected) {
                if (fragments.isEmpty()) break
                val nextFragments = ArrayList<LongRange>(fragments.size)
                for (frag in fragments) {
                    if (prot.last <= frag.first || prot.first >= frag.last) {
                        nextFragments.add(frag)
                    } else {
                        if (prot.first > frag.first) {
                            nextFragments.add(frag.first..prot.first)
                        }
                        if (prot.last < frag.last) {
                            nextFragments.add(prot.last..frag.last)
                        }
                    }
                }
                fragments = nextFragments
            }
            val surviving = fragments.filter { (it.last - it.first) >= minRemaining }
            if (surviving.size == 1 && surviving[0].first == seg.startMs && surviving[0].last == seg.endMs) {
                usedIds.add(seg.id)
                result.add(seg)
            } else {
                surviving.forEachIndexed { idx, frag ->
                    val fragId = if (surviving.size == 1) seg.id else uniqueId("${seg.id}_p${idx + 1}")
                    result.add(seg.copy(id = fragId, startMs = frag.first, endMs = frag.last))
                }
            }
        }
        return result
    }

    fun computeSpeechIntervals(
        totalDurationMs: Long,
        silences: List<SilenceSegment>,
    ): List<LongRange> {
        if (totalDurationMs <= 0L) return emptyList()
        val activeSilences = silences
            .filter { it.selected && it.endMs > it.startMs }
            .map { it.startMs.coerceIn(0L, totalDurationMs)..it.endMs.coerceIn(0L, totalDurationMs) }
            .filter { it.last > it.first }
            .sortedBy { it.first }
        if (activeSilences.isEmpty()) return listOf(0L..totalDurationMs)

        val mergedSilences = mutableListOf<LongRange>()
        for (range in activeSilences) {
            val prev = mergedSilences.lastOrNull()
            if (prev != null && range.first <= prev.last) {
                mergedSilences[mergedSilences.lastIndex] = prev.first..max(prev.last, range.last)
            } else {
                mergedSilences.add(range)
            }
        }
        val kept = mutableListOf<LongRange>()
        var cursor = 0L
        for (sil in mergedSilences) {
            if (sil.first > cursor) kept.add(cursor..sil.first)
            cursor = max(cursor, sil.last)
        }
        if (cursor < totalDurationMs) kept.add(cursor..totalDurationMs)
        if (kept.size <= 1) return kept
        val mergedKept = mutableListOf(kept.first())
        for (i in 1 until kept.size) {
            val prev = mergedKept.last()
            val next = kept[i]
            if (next.first - prev.last < MIN_GAP_TO_MERGE_SPEECH_MS) {
                mergedKept[mergedKept.lastIndex] = prev.first..next.last
            } else {
                mergedKept.add(next)
            }
        }
        return mergedKept
    }

    /**
     * Convenience overload for Whisper transcription: detects silences on 16-bit mono PCM and
     * returns the [SpeechChunkMapping] table describing voiced intervals in compacted space.
     */
    fun computeSpeechIntervals(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        config: SilenceDetectionConfig = SilenceDetectionConfig(),
    ): List<SpeechChunkMapping> {
        if (samples.isEmpty() || sampleRateHz <= 0) return emptyList()
        val totalDurationMs = (samples.size.toLong() * 1_000L) / sampleRateHz.toLong()
        val silences = detectSilences(samples, sampleRateHz, config)
        val ranges = computeSpeechIntervals(totalDurationMs, silences)
        val mappings = mutableListOf<SpeechChunkMapping>()
        var packedCursorSamples = 0L
        for (range in ranges) {
            val startIdx = ((range.first * sampleRateHz.toLong()) / 1_000L).toInt().coerceIn(0, samples.size)
            val endIdx = ((range.last * sampleRateHz.toLong()) / 1_000L).toInt().coerceIn(startIdx, samples.size)
            val len = endIdx - startIdx
            if (len > 0) {
                val packedStartMs = (packedCursorSamples * 1_000L) / sampleRateHz.toLong()
                packedCursorSamples += len.toLong()
                val packedEndMs = (packedCursorSamples * 1_000L) / sampleRateHz.toLong()
                mappings.add(SpeechChunkMapping(packedStartMs, packedEndMs, range.first))
            }
        }
        return mappings
    }

    /**
     * Packs voiced speech intervals described by [mappings] into a contiguous 16-bit mono [ShortArray].
     */
    fun compactSpeechPcm(
        samples: ShortArray,
        mappings: List<SpeechChunkMapping>,
        sampleRateHz: Int = 16_000,
    ): ShortArray {
        if (samples.isEmpty() || mappings.isEmpty() || sampleRateHz <= 0) return ShortArray(0)
        val slices = mutableListOf<Pair<Int, Int>>()
        var totalSamples = 0
        for (m in mappings) {
            val spanMs = (m.packedEndMs - m.packedStartMs).coerceAtLeast(0L)
            val startIdx = ((m.originalStartMs * sampleRateHz.toLong()) / 1_000L).toInt().coerceIn(0, samples.size)
            val endIdx = (((m.originalStartMs + spanMs) * sampleRateHz.toLong()) / 1_000L).toInt().coerceIn(startIdx, samples.size)
            val len = endIdx - startIdx
            if (len > 0) {
                slices.add(startIdx to endIdx)
                totalSamples += len
            }
        }
        val packed = ShortArray(totalSamples)
        var writeCursor = 0
        for ((startIdx, endIdx) in slices) {
            System.arraycopy(samples, startIdx, packed, writeCursor, endIdx - startIdx)
            writeCursor += (endIdx - startIdx)
        }
        return packed
    }

    fun remapPackedTimeMs(packedMs: Long, mappings: List<SpeechChunkMapping>): Long {
        if (mappings.isEmpty()) return packedMs.coerceAtLeast(0L)
        val clamped = packedMs.coerceAtLeast(0L)
        for (m in mappings) {
            if (clamped <= m.packedEndMs) {
                return (m.originalStartMs + (clamped - m.packedStartMs).coerceAtLeast(0L)).coerceAtLeast(0L)
            }
        }
        val last = mappings.last()
        val lastSpan = (last.packedEndMs - last.packedStartMs).coerceAtLeast(0L)
        return (last.originalStartMs + lastSpan + (clamped - last.packedEndMs).coerceAtLeast(0L)).coerceAtLeast(0L)
    }
}
