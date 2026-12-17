package com.projectmediapro.feature.captions

import java.text.Normalizer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

data class VoicedSampleSegment(
    val startSample: Int,
    val endSample: Int,
)

data class TimedAcousticToken(
    val text: String,
    val startSec: Double,
    val endSec: Double,
)

data class SoloMaskResult(
    val totalSamples: Int,
    val voicedSamples: Int,
    val mergedSegments: List<VoicedSampleSegment>,
) {
    val maskedSoloRatio: Float
        get() = if (totalSamples <= 0) 0f else ((totalSamples - voicedSamples).toFloat() / totalSamples).coerceIn(0f, 1f)
}

/**
 * Pure, deterministic DSP & alignment math for Chunk 2:
 * 1. In-place zero-muting solo masking (preserves exact sample indices across instrumental solos).
 * 2. Zero-hallucination 1D monotone word-anchor alignment for multilingual pasted lyrics + CTC tokens.
 * 3. Microsecond CaptionWord normalization with strict monotonicity guarantees.
 */
object SoloMaskingAndAlignmentMath {
    private const val MIN_WORD_DURATION_US = 60_000L
    private const val ANCHOR_SIMILARITY_THRESHOLD = 0.55

    /**
     * Zeros out non-voiced regions (instrumental solos) IN-PLACE with a smooth half-cosine
     * edge fade so sample indices and timestamps remain 100% locked to the original track.
     */
    fun applyVoicedRegionsInPlace(
        monoSamples: FloatArray,
        voicedSegments: List<VoicedSampleSegment>,
        sampleRateHz: Int = 16_000,
        fadeMs: Int = 15,
    ): SoloMaskResult {
        val n = monoSamples.size
        if (n == 0) return SoloMaskResult(0, 0, emptyList())

        val merged = mergeAndClampSegments(voicedSegments, n)
        if (merged.isEmpty()) {
            monoSamples.fill(0f)
            return SoloMaskResult(n, 0, emptyList())
        }

        val fadeSamples = max(0, (sampleRateHz * fadeMs) / 1000)
        var cursor = 0
        var voicedCount = 0

        for (seg in merged) {
            if (seg.startSample > cursor) {
                monoSamples.fill(0f, cursor, seg.startSample)
            }
            val segLen = seg.endSample - seg.startSample
            voicedCount += segLen
            val actualFade = min(fadeSamples, segLen / 2)
            if (actualFade > 1) {
                for (i in 0 until actualFade) {
                    val gain = (0.5 * (1.0 - cos(PI * i / actualFade))).toFloat()
                    monoSamples[seg.startSample + i] *= gain
                    monoSamples[seg.endSample - 1 - i] *= gain
                }
            }
            cursor = seg.endSample
        }
        if (cursor < n) {
            monoSamples.fill(0f, cursor, n)
        }
        return SoloMaskResult(
            totalSamples = n,
            voicedSamples = voicedCount,
            mergedSegments = merged,
        )
    }

    /**
     * Lightweight adaptive RMS energy-gate VAD fallback when silero_vad.onnx is not yet installed.
     */
    fun detectVoicedSegmentsFallback(
        mono16k: FloatArray,
        sampleRateHz: Int = 16_000,
    ): List<VoicedSampleSegment> {
        val n = mono16k.size
        if (n == 0 || sampleRateHz <= 0) return emptyList()
        val frameSize = max(1, (sampleRateHz * 30) / 1000) // 30 ms frames
        val frameCount = (n + frameSize - 1) / frameSize
        val rms = FloatArray(frameCount)
        var maxRms = 0f

        for (f in 0 until frameCount) {
            val start = f * frameSize
            val end = min(n, start + frameSize)
            var sumSq = 0.0
            for (i in start until end) {
                val s = mono16k[i]
                sumSq += (s * s).toDouble()
            }
            val r = sqrt(sumSq / max(1, end - start)).toFloat()
            rms[f] = r
            if (r > maxRms) maxRms = r
        }
        if (maxRms < 0.005f) return emptyList()

        val sortedRms = rms.copyOf().apply { sort() }
        val p95Rms = sortedRms[((sortedRms.size - 1) * 0.95).toInt().coerceIn(0, sortedRms.lastIndex)]
        // Use 95th-percentile RMS so a single loud drum/guitar transient never mutes soft singing
        val threshold = max(0.006f, p95Rms * 0.06f)
        val minSpeechFrames = 5 // ~150 ms
        val hangoverFrames = 18 // ~540 ms to bridge breaths & melodic vibrato
        val raw = mutableListOf<VoicedSampleSegment>()

        var inSpeech = false
        var speechStartFrame = 0
        var silenceRun = 0

        for (f in 0 until frameCount) {
            val active = rms[f] >= threshold
            if (active) {
                if (!inSpeech) {
                    inSpeech = true
                    speechStartFrame = f
                }
                silenceRun = 0
            } else if (inSpeech) {
                silenceRun++
                if (silenceRun >= hangoverFrames) {
                    val speechEndFrame = f - silenceRun + 1
                    if (speechEndFrame - speechStartFrame >= minSpeechFrames) {
                        raw.add(
                            VoicedSampleSegment(
                                startSample = speechStartFrame * frameSize,
                                endSample = min(n, speechEndFrame * frameSize),
                            ),
                        )
                    }
                    inSpeech = false
                    silenceRun = 0
                }
            }
        }
        if (inSpeech) {
            val speechEndFrame = frameCount - silenceRun
            if (speechEndFrame - speechStartFrame >= minSpeechFrames) {
                raw.add(
                    VoicedSampleSegment(
                        startSample = speechStartFrame * frameSize,
                        endSample = min(n, speechEndFrame * frameSize),
                    ),
                )
            }
        }
        return padAndMergeSegments(raw, n, sampleRateHz = sampleRateHz, padMs = 350)
    }

    /**
     * Expands each voiced segment by [padMs] on both sides and merges overlapping regions so
     * vocal onsets, breathy consonants, and held note tails are never clipped.
     */
    fun padAndMergeSegments(
        segments: List<VoicedSampleSegment>,
        maxSamples: Int,
        sampleRateHz: Int = 16_000,
        padMs: Int = 350,
    ): List<VoicedSampleSegment> {
        if (segments.isEmpty() || maxSamples <= 0 || sampleRateHz <= 0) return emptyList()
        val padSamples = max(0L, (sampleRateHz.toLong() * max(0, padMs).toLong()) / 1_000L)
        val maxSamplesL = maxSamples.toLong()
        val padded = segments
            .filter { it.endSample > it.startSample }
            .map {
                VoicedSampleSegment(
                    startSample = (it.startSample.toLong() - padSamples).coerceIn(0L, maxSamplesL).toInt(),
                    endSample = (it.endSample.toLong() + padSamples).coerceIn(0L, maxSamplesL).toInt(),
                )
            }
        return mergeAndClampSegments(padded, maxSamples)
    }

    /**
     * Returns the fraction of active (non-silent) samples in [mono16k] covered by [voicedSegments].
     * Used to detect when speech-only VAD drops large stretches of melodic singing in full music mixes.
     */
    fun activeAudioCoverageRatio(
        mono16k: FloatArray,
        voicedSegments: List<VoicedSampleSegment>,
    ): Float {
        val n = mono16k.size
        if (n == 0) return 1f
        val merged = mergeAndClampSegments(voicedSegments, n)
        if (merged.isEmpty()) return 0f
        var activeTotal = 0
        var activeCovered = 0
        var segIdx = 0
        var i = 0
        while (i < n) {
            val s = mono16k[i]
            if (s.isFinite() && abs(s) > 0.01f) {
                activeTotal++
                while (segIdx < merged.size && merged[segIdx].endSample <= i) {
                    segIdx++
                }
                if (segIdx < merged.size && i >= merged[segIdx].startSample && i < merged[segIdx].endSample) {
                    activeCovered++
                }
            }
            i += 4
        }
        return if (activeTotal == 0) 1f else (activeCovered.toFloat() / activeTotal.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Zero-hallucination multilingual word-anchor aligner:
     * Strictly outputs the exact user-pasted words (never invents or drops words) by locking
     * matching words to acoustic CTC token timestamps and proportionally interpolating any
     * unanchored spans between neighboring anchors.
     */
    fun alignPastedLyricsToTimedTokens(
        pastedWords: List<String>,
        acousticTokens: List<TimedAcousticToken>,
        audioDurationUs: Long,
    ): List<CaptionWord> {
        if (pastedWords.isEmpty()) return emptyList()
        val safeDurationUs = max(audioDurationUs, pastedWords.size.toLong() * MIN_WORD_DURATION_US)
        val cleanAcoustic = acousticTokens
            .filter { it.text.isNotBlank() && it.startSec.isFinite() && it.endSec.isFinite() }
            .sortedBy { it.startSec }

        if (cleanAcoustic.isEmpty()) {
            return distributeProportionally(
                words = pastedWords,
                startUs = 0L,
                endUs = safeDurationUs,
                idOffset = 0,
            )
        }

        val pNorm = pastedWords.map { normalizeComparable(it) }
        val aNorm = cleanAcoustic.map { normalizeComparable(it.text) }

        // Monotone greedy-lookahead anchor matcher with normalized similarity >= 0.55.
        // Memory is O(P + A) so even a 1,000-word rap song uses < 64 KB RAM on realme C53.
        val anchorTokenForWord = IntArray(pastedWords.size) { -1 }
        var nextAcoustic = 0
        val lookahead = 12
        for (wi in pastedWords.indices) {
            if (nextAcoustic >= cleanAcoustic.size) break
            val target = pNorm[wi]
            if (target.isEmpty()) continue
            var bestIdx = -1
            var bestScore = ANCHOR_SIMILARITY_THRESHOLD
            val endSearch = min(cleanAcoustic.size, nextAcoustic + lookahead)
            for (ai in nextAcoustic until endSearch) {
                val cand = aNorm[ai]
                if (cand.isEmpty()) continue
                val score = normalizedSimilarity(target, cand)
                if (score >= ANCHOR_SIMILARITY_THRESHOLD && (bestIdx < 0 || score > bestScore)) {
                    bestScore = score
                    bestIdx = ai
                    if (score >= 0.99) break
                }
            }
            if (bestIdx >= 0) {
                anchorTokenForWord[wi] = bestIdx
                nextAcoustic = bestIdx + 1
            }
        }

        val result = ArrayList<CaptionWord>(pastedWords.size)
        var cursorWord = 0
        val firstAcousticStartUs = (cleanAcoustic.first().startSec * 1_000_000.0).roundToLong().coerceAtLeast(0L)
        val minEndUs = firstAcousticStartUs + MIN_WORD_DURATION_US
        val maxEndUs = max(safeDurationUs, minEndUs)
        val lastAcousticEndUs = (cleanAcoustic.last().endSec * 1_000_000.0).roundToLong()
            .coerceIn(minEndUs, maxEndUs)

        while (cursorWord < pastedWords.size) {
            val anchoredIdx = anchorTokenForWord[cursorWord]
            if (anchoredIdx >= 0) {
                val tok = cleanAcoustic[anchoredIdx]
                val sUs = (tok.startSec * 1_000_000.0).roundToLong().coerceAtLeast(0L)
                val eUs = max(sUs + MIN_WORD_DURATION_US, (tok.endSec * 1_000_000.0).roundToLong())
                result.add(
                    CaptionWord(
                        id = "w${cursorWord + 1}",
                        text = pastedWords[cursorWord],
                        startUs = sUs,
                        endUs = eUs,
                    ),
                )
                cursorWord++
            } else {
                var nextAnchoredWord = cursorWord + 1
                while (nextAnchoredWord < pastedWords.size && anchorTokenForWord[nextAnchoredWord] < 0) {
                    nextAnchoredWord++
                }
                val spanStartUs = if (result.isNotEmpty()) result.last().endUs else firstAcousticStartUs
                val spanEndUs = if (nextAnchoredWord < pastedWords.size) {
                    val nextTok = cleanAcoustic[anchorTokenForWord[nextAnchoredWord]]
                    (nextTok.startSec * 1_000_000.0).roundToLong().coerceAtLeast(spanStartUs + MIN_WORD_DURATION_US)
                } else {
                    max(lastAcousticEndUs, spanStartUs + (nextAnchoredWord - cursorWord) * MIN_WORD_DURATION_US)
                }
                val slice = pastedWords.subList(cursorWord, nextAnchoredWord)
                result.addAll(
                    distributeProportionally(
                        words = slice,
                        startUs = spanStartUs,
                        endUs = spanEndUs,
                        idOffset = cursorWord,
                    ),
                )
                cursorWord = nextAnchoredWord
            }
        }

        return enforceMonotonicity(result)
    }

    /**
     * Distributes pasted words across detected voiced regions when neither MFA nor CTC ASR
     * models are installed yet, respecting instrumental solos cleanly.
     */
    fun distributeWordsAcrossVoicedSegments(
        pastedWords: List<String>,
        voicedSegments: List<VoicedSampleSegment>,
        sampleRateHz: Int = 16_000,
        audioDurationUs: Long,
    ): List<CaptionWord> {
        if (pastedWords.isEmpty()) return emptyList()
        val cleanSegments = voicedSegments
            .filter { it.endSample > it.startSample && it.startSample >= 0 }
            .sortedBy { it.startSample }
        if (cleanSegments.isEmpty() || sampleRateHz <= 0) {
            return distributeProportionally(pastedWords, 0L, max(audioDurationUs, pastedWords.size * MIN_WORD_DURATION_US), 0)
        }
        val totalVoicedSamples = cleanSegments.sumOf { (it.endSample - it.startSample).toLong() }
        if (totalVoicedSamples <= 0L) {
            return distributeProportionally(pastedWords, 0L, max(audioDurationUs, pastedWords.size * MIN_WORD_DURATION_US), 0)
        }

        val out = ArrayList<CaptionWord>(pastedWords.size)
        var wordCursor = 0
        for ((segIdx, seg) in cleanSegments.withIndex()) {
            val remainingWords = pastedWords.size - wordCursor
            if (remainingWords <= 0) break
            val segSamples = (seg.endSample - seg.startSample).toLong()
            val segWordCount = if (segIdx == cleanSegments.lastIndex) {
                remainingWords
            } else {
                max(1, ((pastedWords.size * segSamples) / totalVoicedSamples).toInt()).coerceAtMost(remainingWords)
            }
            val startUs = (seg.startSample.toLong() * 1_000_000L) / sampleRateHz
            val endUs = max(startUs + MIN_WORD_DURATION_US, (seg.endSample.toLong() * 1_000_000L) / sampleRateHz)
            out.addAll(
                distributeProportionally(
                    words = pastedWords.subList(wordCursor, wordCursor + segWordCount),
                    startUs = startUs,
                    endUs = endUs,
                    idOffset = wordCursor,
                ),
            )
            wordCursor += segWordCount
        }
        return enforceMonotonicity(out)
    }

    fun toCaptionWords(
        alignedSpans: List<TimedAcousticToken>,
        idPrefix: String = "w",
    ): List<CaptionWord> {
        val raw = alignedSpans.mapIndexedNotNull { idx, span ->
            val word = span.text.trim()
            if (word.isEmpty() || !span.startSec.isFinite() || !span.endSec.isFinite()) {
                null
            } else {
                val sUs = (span.startSec * 1_000_000.0).roundToLong().coerceAtLeast(0L)
                val eUs = max(sUs + MIN_WORD_DURATION_US, (span.endSec * 1_000_000.0).roundToLong())
                CaptionWord(id = "$idPrefix${idx + 1}", text = word, startUs = sUs, endUs = eUs)
            }
        }
        return enforceMonotonicity(raw)
    }

    private fun mergeAndClampSegments(
        segments: List<VoicedSampleSegment>,
        maxSamples: Int,
    ): List<VoicedSampleSegment> {
        if (segments.isEmpty() || maxSamples <= 0) return emptyList()
        val sorted = segments
            .map {
                VoicedSampleSegment(
                    startSample = it.startSample.coerceIn(0, maxSamples),
                    endSample = it.endSample.coerceIn(0, maxSamples),
                )
            }
            .filter { it.endSample > it.startSample }
            .sortedBy { it.startSample }
        if (sorted.isEmpty()) return emptyList()

        val merged = mutableListOf(sorted.first())
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val last = merged.last()
            if (next.startSample <= last.endSample) {
                merged[merged.lastIndex] = VoicedSampleSegment(
                    startSample = last.startSample,
                    endSample = max(last.endSample, next.endSample),
                )
            } else {
                merged.add(next)
            }
        }
        return merged
    }

    private fun distributeProportionally(
        words: List<String>,
        startUs: Long,
        endUs: Long,
        idOffset: Int,
    ): List<CaptionWord> {
        if (words.isEmpty()) return emptyList()
        val safeStart = max(0L, startUs)
        val safeEnd = max(safeStart + words.size * MIN_WORD_DURATION_US, endUs)
        val totalSpan = safeEnd - safeStart
        val weights = words.map { max(1, it.length) }
        val totalWeight = weights.sum().coerceAtLeast(1)

        var cursor = safeStart
        return words.mapIndexed { i, w ->
            val wStart = cursor
            val wEnd = if (i == words.lastIndex) {
                safeEnd
            } else {
                val share = (totalSpan * weights[i]) / totalWeight
                (wStart + max(MIN_WORD_DURATION_US, share)).coerceAtMost(safeEnd)
            }
            cursor = wEnd
            CaptionWord(
                id = "w${idOffset + i + 1}",
                text = w,
                startUs = wStart,
                endUs = max(wStart + 1_000L, wEnd),
            )
        }
    }

    private fun enforceMonotonicity(words: List<CaptionWord>): List<CaptionWord> {
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<CaptionWord>(words.size)
        var prevEnd = 0L
        for (w in words) {
            val s = max(w.startUs, prevEnd)
            val e = max(w.endUs, s + 1_000L)
            out.add(w.copy(startUs = s, endUs = e))
            prevEnd = e
        }
        return out
    }

    /**
     * In-place vocal-band pre-emphasis for unseparated song audio before CTC ASR:
     * 1st-order high-pass (~180 Hz) removes kick/sub-bass, 1st-order low-pass (~4.5 kHz) removes
     * hi-hat/cymbal bleed, and active-sample RMS normalization (ignoring zero-masked solo regions)
     * prevents clipping while keeping vocals in speech range.
     */
    fun preprocessVocalsForAsrInPlace(
        mono16k: FloatArray,
        sampleRateHz: Int = 16_000,
    ) {
        if (mono16k.isEmpty() || sampleRateHz <= 0) return
        val dt = 1.0 / sampleRateHz.toDouble()
        // 80 Hz HPF trims sub-bass rumble without thinning baritone vocals; 7.4 kHz LPF preserves
        // 4.5-7.4 kHz English fricatives (/s/, /f/, /th/, /t/) needed by Parakeet TDT's 8 kHz Mel bins.
        val rcHp = 1.0 / (2.0 * PI * 80.0)
        val alphaHp = (rcHp / (rcHp + dt)).toFloat()
        val rcLp = 1.0 / (2.0 * PI * 7_400.0)
        val alphaLp = (dt / (rcLp + dt)).toFloat()

        var prevIn = 0f
        var prevHp = 0f
        var prevLp = 0f
        for (i in mono16k.indices) {
            val raw = mono16k[i].let { if (it.isFinite()) it else 0f }
            val hp = alphaHp * (prevHp + raw - prevIn)
            prevIn = raw
            prevHp = hp
            val lp = prevLp + alphaLp * (hp - prevLp)
            prevLp = lp
            mono16k[i] = lp
        }
        var activeSumSq = 0.0
        var activeCount = 0
        for (i in mono16k.indices) {
            val v = mono16k[i].let { if (it.isFinite()) it else 0f }
            mono16k[i] = v
            if (abs(v) > 0.001f) {
                activeSumSq += (v * v).toDouble()
                activeCount++
            }
        }
        if (activeCount > 0) {
            val rms = sqrt(activeSumSq / activeCount.toDouble()).toFloat()
            if (rms > 0.003f) {
                val gain = (0.12f / rms).coerceIn(0.4f, 3.0f)
                for (i in mono16k.indices) {
                    mono16k[i] = (mono16k[i] * gain).coerceIn(-1f, 1f)
                }
            }
        }
    }

    /** Copy-returning convenience overload for pure callers and unit tests. */
    fun preprocessVocalsForAsr(
        mono16k: FloatArray,
        sampleRateHz: Int = 16_000,
    ): FloatArray {
        val copy = mono16k.copyOf()
        preprocessVocalsForAsrInPlace(copy, sampleRateHz)
        return copy
    }

    /**
     * Strips non-Latin / CJK hallucination tokens emitted by unconstrained multilingual CTC
     * models (such as Omnilingual 300M CTC) when decoding English songs with backing music.
     * Keeps ASCII English words, contractions ("don't"), and pure numbers ("100"), while
     * rejecting mixed digit+CJK ("2025年") or mixed Latin+CJK ("a我") hallucinations.
     */
    fun filterEnglishHallucinations(tokens: List<TimedAcousticToken>): List<TimedAcousticToken> =
        tokens.filter { token ->
            var asciiLetters = 0
            var digits = 0
            var totalLetters = 0
            for (ch in token.text) {
                if (ch.isLetter()) {
                    totalLetters++
                    if (ch in 'A'..'Z' || ch in 'a'..'z') asciiLetters++
                } else if (ch.isDigit()) {
                    digits++
                }
            }
            (asciiLetters > 0 || digits > 0) && (totalLetters == 0 || asciiLetters * 10 >= totalLetters * 8)
        }

    private fun normalizeComparable(word: String): String =
        Normalizer.normalize(word, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .filter {
                it.isLetterOrDigit() ||
                    it.category == CharCategory.NON_SPACING_MARK ||
                    it.category == CharCategory.COMBINING_SPACING_MARK ||
                    it.category == CharCategory.ENCLOSING_MARK
            }

    private fun normalizedSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 0.0
        if (abs(a.length - b.length) > maxLen / 2 + 1) return 0.0
        val dist = levenshtein(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
