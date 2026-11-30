package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class LyricTrackEnergyProfile internal constructor(
    internal val envelope: FloatArray,
    internal val hopUs: Long,
    internal val frameUs: Long,
    internal val loudFloor: Float,
    internal val loudSpan: Float,
    internal val beatTimesUs: LongArray,
    internal val beatStrengths: FloatArray,
) {
    val hasBeats: Boolean
        get() = beatTimesUs.isNotEmpty()

    internal fun normalize(raw: Float): Float =
        ((raw - loudFloor) / loudSpan).coerceIn(0f, 1f)

    fun wordLoudness(startUs: Long, endUs: Long): Float {
        if (envelope.isEmpty()) return 0.5f
        val startFrame = (startUs / hopUs).toInt().coerceIn(0, envelope.lastIndex)
        val endFrame = (max(startUs, endUs) / hopUs).toInt().coerceIn(startFrame, envelope.lastIndex)
        var sum = 0f
        var peak = 0f
        var count = 0
        for (i in startFrame..endFrame) {
            val v = normalize(envelope[i])
            sum += v
            if (v > peak) peak = v
            count++
        }
        if (count == 0) return 0.5f
        return (0.65f * (sum / count.toFloat()) + 0.35f * peak).coerceIn(0f, 1f)
    }

    fun beatPeakAt(onsetUs: Long): Float {
        if (beatTimesUs.isEmpty()) return 0f
        var low = 0
        var high = beatTimesUs.lastIndex
        while (low < high) {
            val mid = (low + high) ushr 1
            if (beatTimesUs[mid] < onsetUs) low = mid + 1 else high = mid
        }
        var best = 0f
        for (idx in max(0, low - 1)..min(beatTimesUs.lastIndex, low + 1)) {
            val dt = abs(beatTimesUs[idx] - onsetUs)
            if (dt <= BEAT_WINDOW_US) {
                val frac = dt.toFloat() / BEAT_WINDOW_US.toFloat()
                val proximity = 1f - frac * frac
                val strength = 0.35f + 0.65f * beatStrengths[idx]
                val candidate = proximity * strength
                if (candidate > best) best = candidate
            }
        }
        return best.coerceIn(0f, 1f)
    }

    companion object {
        const val BEAT_WINDOW_US = 70_000L
    }
}

object LyricAudioEnergyAnalyzer {
    const val HERO_EMPHASIS = 0.72f
    const val CONNECTOR_EMPHASIS = 0.35f

    private const val FRAME_MS = 30
    private const val HOP_MS = 25
    private const val LOCAL_AVG_WINDOW_MS = 300
    private const val MIN_BEAT_SPACING_MS = 100
    private const val SILENCE_FLOOR = 0.0035f
    private const val PHRASE_GAP_US = 600_000L

    private val STOPWORDS: Set<String> = setOf(
        "a", "an", "the", "of", "to", "in", "on", "at", "is", "and", "or", "but", "for", "with",
    )
    private val SENTENCE_END_CHARS: Set<Char> = setOf('.', '!', '?')

    fun isStopword(text: String): Boolean = normalizeToken(text) in STOPWORDS

    private fun normalizeToken(text: String): String =
        text.lowercase(Locale.US).filter { it.isLetterOrDigit() }

    fun analyzeShortPcm(samples: ShortArray, sampleRateHz: Int): LyricTrackEnergyProfile? {
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        val frameSamples = max(1, (sampleRateHz.toLong() * FRAME_MS / 1_000L).toInt())
        val hopSamples = max(1, (sampleRateHz.toLong() * HOP_MS / 1_000L).toInt())
        if (samples.size < frameSamples) return null
        val totalFrames = (samples.size - frameSamples) / hopSamples + 1
        val envelope = FloatArray(totalFrames)
        var maxRaw = 0f
        for (f in 0 until totalFrames) {
            val start = f * hopSamples
            val end = start + frameSamples
            var sumSq = 0.0
            for (s in start until end) {
                val v = samples[s].toDouble() / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / frameSamples.toDouble()).toFloat()
            envelope[f] = rms
            if (rms > maxRaw) maxRaw = rms
        }
        return buildProfile(envelope, hopSamples, frameSamples, sampleRateHz, maxRaw)
    }

    fun analyzeFloatPcm(samples: FloatArray, sampleRateHz: Int): LyricTrackEnergyProfile? {
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        val frameSamples = max(1, (sampleRateHz.toLong() * FRAME_MS / 1_000L).toInt())
        val hopSamples = max(1, (sampleRateHz.toLong() * HOP_MS / 1_000L).toInt())
        if (samples.size < frameSamples) return null
        val totalFrames = (samples.size - frameSamples) / hopSamples + 1
        val envelope = FloatArray(totalFrames)
        var maxRaw = 0f
        for (f in 0 until totalFrames) {
            val start = f * hopSamples
            val end = start + frameSamples
            var sumSq = 0.0
            for (s in start until end) {
                val v = samples[s].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / frameSamples.toDouble()).toFloat()
            envelope[f] = rms
            if (rms > maxRaw) maxRaw = rms
        }
        return buildProfile(envelope, hopSamples, frameSamples, sampleRateHz, maxRaw)
    }

    private fun buildProfile(
        envelope: FloatArray,
        hopSamples: Int,
        frameSamples: Int,
        sampleRateHz: Int,
        maxRaw: Float,
    ): LyricTrackEnergyProfile? {
        if (envelope.isEmpty() || maxRaw < SILENCE_FLOOR) return null
        val hopUs = hopSamples.toLong() * CaptionTime.MICROS_PER_SEC / sampleRateHz.toLong()
        val frameUs = frameSamples.toLong() * CaptionTime.MICROS_PER_SEC / sampleRateHz.toLong()

        val audible = envelope.filter { it >= SILENCE_FLOOR }
        val sorted = (if (audible.size >= 8) audible else envelope.toList())
            .toFloatArray()
            .apply { sort() }
        val p10 = sorted[(sorted.size * 0.10f).toInt().coerceIn(0, sorted.lastIndex)]
        val p95 = sorted[(sorted.size * 0.95f).toInt().coerceIn(0, sorted.lastIndex)]
        val span = max(1e-4f, p95 - p10)

        val prefix = DoubleArray(envelope.size + 1)
        for (i in envelope.indices) {
            prefix[i + 1] = prefix[i] + envelope[i].toDouble()
        }
        val halfWindow = max(1, (LOCAL_AVG_WINDOW_MS / 2) / HOP_MS)
        val flux = FloatArray(envelope.size)
        var maxFlux = 0f
        for (i in envelope.indices) {
            val lo = max(0, i - halfWindow)
            val hi = min(envelope.size, i + halfWindow + 1)
            val avg = ((prefix[hi] - prefix[lo]) / (hi - lo).toDouble()).toFloat()
            val f = max(0f, envelope[i] - avg)
            flux[i] = f
            if (f > maxFlux) maxFlux = f
        }
        if (maxFlux < 1e-4f) {
            return LyricTrackEnergyProfile(
                envelope = envelope,
                hopUs = hopUs,
                frameUs = frameUs,
                loudFloor = p10,
                loudSpan = span,
                beatTimesUs = LongArray(0),
                beatStrengths = FloatArray(0),
            )
        }

        val posFlux = flux.filter { it > 0f }.toFloatArray().apply { sort() }
        val fluxP90 = if (posFlux.isNotEmpty()) {
            posFlux[(posFlux.size * 0.90f).toInt().coerceIn(0, posFlux.lastIndex)]
        } else {
            maxFlux
        }
        val fluxRef = max(1e-4f, if (posFlux.size >= 4) fluxP90 else maxFlux)
        val threshold = max(1e-4f, fluxP90 * 0.45f)
        val minSpacingFrames = max(1, MIN_BEAT_SPACING_MS / HOP_MS)

        val beatTimes = ArrayList<Long>()
        val beatStrengths = ArrayList<Float>()
        var lastBeatFrame = -minSpacingFrames
        var i = 1
        while (i < flux.lastIndex) {
            val f = flux[i]
            if (f >= threshold && f >= flux[i - 1] && f > flux[i + 1] &&
                i - lastBeatFrame >= minSpacingFrames
            ) {
                beatTimes.add(i * hopUs + frameUs / 2L)
                beatStrengths.add((f / fluxRef).coerceIn(0f, 1f))
                lastBeatFrame = i
            }
            i++
        }
        return LyricTrackEnergyProfile(
            envelope = envelope,
            hopUs = hopUs,
            frameUs = frameUs,
            loudFloor = p10,
            loudSpan = span,
            beatTimesUs = beatTimes.toLongArray(),
            beatStrengths = beatStrengths.toFloatArray(),
        )
    }

    fun annotate(words: List<WordTiming>, profile: LyricTrackEnergyProfile?): List<WordTiming> {
        if (words.isEmpty()) return words
        val medians = computePhraseMedianDurations(words)
        return words.mapIndexed { index, word ->
            val medianUs = medians[index]
            if (profile == null) {
                word.copy(
                    rmsEnergy = 0.5f,
                    beatPeak = 0f,
                    emphasis = fallbackEmphasis(word, medianUs),
                )
            } else {
                val rms = profile.wordLoudness(word.startUs, word.endUs)
                val beat = profile.beatPeakAt(word.startUs)
                word.copy(
                    rmsEnergy = rms,
                    beatPeak = beat,
                    emphasis = measuredEmphasis(word, medianUs, rms, beat),
                )
            }
        }
    }

    fun fallbackAnnotate(words: List<WordTiming>): List<WordTiming> = annotate(words, null)

    fun rescoreEmphasis(words: List<WordTiming>): List<WordTiming> {
        if (words.isEmpty()) return words
        val medians = computePhraseMedianDurations(words)
        return words.mapIndexed { index, word ->
            val measured = word.beatPeak > 0f || word.rmsEnergy != 0.5f
            val emphasis = if (measured) {
                measuredEmphasis(word, medians[index], word.rmsEnergy, word.beatPeak)
            } else {
                fallbackEmphasis(word, medians[index])
            }
            word.copy(emphasis = emphasis)
        }
    }

    private fun measuredEmphasis(
        word: WordTiming,
        medianUs: Long,
        rms: Float,
        beat: Float,
    ): Float {
        if (word.isPlaceholder) return 0.5f
        val ratio = word.durationUs.toFloat() / max(1L, medianUs).toFloat()
        val hold = if (ratio > 1.35f) ((ratio - 1.35f) / 1.2f).coerceIn(0f, 1f) else 0f
        val cue = if (hasShoutCue(word.text)) 1f else 0f
        var score = 0.34f + 0.40f * rms + 0.26f * beat + 0.12f * hold + 0.06f * cue
        if (isStopword(word.text) && rms < 0.85f && beat < 0.80f) {
            score *= 0.55f
        }
        return score.coerceIn(0.05f, 1f)
    }

    private fun fallbackEmphasis(word: WordTiming, medianUs: Long): Float {
        if (word.isPlaceholder) return 0.5f
        val ratio = word.durationUs.toFloat() / max(1L, medianUs).toFloat()
        val durationNorm = ((ratio - 0.70f) / 1.30f).coerceIn(0f, 1f)
        val hold = if (ratio > 1.35f) ((ratio - 1.35f) / 1.2f).coerceIn(0f, 1f) else 0f
        val cue = if (hasShoutCue(word.text)) 1f else 0f
        var score = 0.44f + 0.25f * durationNorm + 0.12f * hold + 0.12f * cue
        if (isStopword(word.text)) {
            score *= 0.60f
        }
        return score.coerceIn(0.05f, 1f)
    }

    private fun hasShoutCue(text: String): Boolean {
        if (text.contains('!')) return true
        var letterCount = 0
        var allUpper = true
        for (ch in text) {
            if (ch.isLetter()) {
                letterCount++
                if (!ch.isUpperCase()) allUpper = false
            }
        }
        return letterCount >= 2 && allUpper
    }

    private fun computePhraseMedianDurations(words: List<WordTiming>): LongArray {
        val result = LongArray(words.size)
        var segStart = 0
        for (i in words.indices) {
            val isLast = i == words.lastIndex
            val boundary = if (isLast) {
                true
            } else {
                val gapUs = words[i + 1].startUs - words[i].endUs
                gapUs > PHRASE_GAP_US || words[i].text.lastOrNull() in SENTENCE_END_CHARS
            }
            if (boundary) {
                val durations = LongArray(i - segStart + 1) { j -> words[segStart + j].durationUs }
                durations.sort()
                val median = max(1L, durations[durations.size / 2])
                for (j in segStart..i) {
                    result[j] = median
                }
                segStart = i + 1
            }
        }
        return result
    }
}
