package com.projectmediapro.feature.captions

import com.projectmediapro.core.model.SilenceDetector
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val ENGINE_SAMPLE_RATE_HZ = 16_000

interface TranscriptionEngine {
    suspend fun transcribe(
        projectId: String,
        pcm16k: ShortArray,
        existingStyle: CaptionStyle = CaptionStyle(),
        providedScript: String? = null
    ): CaptionDocument
}

internal object EnergyVoicedSegmentDetector {

    private const val FRAME_SAMPLES = 320
    private const val FRAME_US = 20_000L
    private const val MIN_PEAK_RMS = 150f
    private const val MIN_THRESHOLD_RMS = 90f
    private const val MAX_BRIDGE_FRAMES = 8
    private const val MIN_VOICED_FRAMES = 3
    private const val PAD_FRAMES = 2

    fun detect(pcm: ShortArray): List<VoicedSegmentUs> {
        if (pcm.isEmpty()) return emptyList()
        val rms = frameRms(pcm)
        if (rms.isEmpty()) return emptyList()

        val sorted = rms.sortedArray()
        val floor = sorted[percentileIndex(sorted.size, 0.10)]
        val peak = sorted[percentileIndex(sorted.size, 0.95)]
        if (peak < MIN_PEAK_RMS) return emptyList()
        val threshold = maxOf(floor * 2.2f, peak * 0.12f, MIN_THRESHOLD_RMS).coerceAtMost(peak * 0.6f)

        val runs = ArrayList<IntArray>()
        var runStart = -1
        for (frame in rms.indices) {
            val voiced = rms[frame] >= threshold
            if (voiced && runStart < 0) {
                runStart = frame
            } else if (!voiced && runStart >= 0) {
                runs.add(intArrayOf(runStart, frame))
                runStart = -1
            }
        }
        if (runStart >= 0) {
            runs.add(intArrayOf(runStart, rms.size))
        }

        val merged = ArrayList<IntArray>()
        for (run in runs) {
            val last = merged.lastOrNull()
            if (last != null && run[0] - last[1] <= MAX_BRIDGE_FRAMES) {
                last[1] = run[1]
            } else {
                merged.add(intArrayOf(run[0], run[1]))
            }
        }

        val durationUs = pcm.size.toLong() * 1_000_000L / ENGINE_SAMPLE_RATE_HZ
        val result = ArrayList<VoicedSegmentUs>()
        var previousEndUs = 0L
        for (run in merged) {
            if (run[1] - run[0] < MIN_VOICED_FRAMES) continue
            val startFrame = max(0, run[0] - PAD_FRAMES)
            val endFrame = min(rms.size, run[1] + PAD_FRAMES)
            val startUs = max(startFrame.toLong() * FRAME_US, previousEndUs)
            val endUs = min(endFrame.toLong() * FRAME_US, durationUs)
            if (endUs > startUs) {
                result.add(VoicedSegmentUs(startUs, endUs))
                previousEndUs = endUs
            }
        }
        return result
    }

    private fun frameRms(pcm: ShortArray): FloatArray {
        val frames = (pcm.size + FRAME_SAMPLES - 1) / FRAME_SAMPLES
        val out = FloatArray(frames)
        for (frame in 0 until frames) {
            val start = frame * FRAME_SAMPLES
            val end = min(pcm.size, start + FRAME_SAMPLES)
            var sum = 0.0
            for (i in start until end) {
                val value = pcm[i].toDouble()
                sum += value * value
            }
            out[frame] = sqrt(sum / (end - start)).toFloat()
        }
        return out
    }

    private fun percentileIndex(size: Int, fraction: Double): Int =
        (size * fraction).toInt().coerceIn(0, size - 1)
}

class OfflineHeuristicTranscriptionEngine : TranscriptionEngine {

    // Without a script there is no text to time, so the result is an empty document;
    // callers should prompt the user for lyrics/script or a Whisper model in that case.
    override suspend fun transcribe(
        projectId: String,
        pcm16k: ShortArray,
        existingStyle: CaptionStyle,
        providedScript: String?
    ): CaptionDocument = withContext(Dispatchers.Default) {
        val empty = CaptionDocument(projectId = projectId, style = existingStyle)
        val script = providedScript?.trim().orEmpty()
        if (pcm16k.isEmpty() || script.isEmpty()) {
            return@withContext empty
        }
        ensureActive()
        val durationUs = pcm16k.size.toLong() * 1_000_000L / ENGINE_SAMPLE_RATE_HZ
        val detected = EnergyVoicedSegmentDetector.detect(pcm16k)
        val segments = if (detected.isEmpty()) listOf(VoicedSegmentUs(0L, durationUs)) else detected
        ensureActive()
        val aligned = ScriptAligner.alignToLines(script, segments, existingStyle)
        CaptionDocument(
            projectId = projectId,
            rawWords = aligned.words,
            lines = aligned.lines,
            style = existingStyle,
            globalOffsetUs = 0L
        )
    }
}

private data class TimedSegment(val text: String, val startMs: Long, val endMs: Long)

class WhisperTranscriptionEngine(
    private val modelManager: WhisperModelManager,
    private val fallbackEngine: TranscriptionEngine
) : TranscriptionEngine {

    override suspend fun transcribe(
        projectId: String,
        pcm16k: ShortArray,
        existingStyle: CaptionStyle,
        providedScript: String?
    ): CaptionDocument {
        val result = withContext(Dispatchers.Default) {
            transcribeOrNull(projectId, pcm16k, existingStyle, providedScript)
        }
        return result ?: fallbackEngine.transcribe(projectId, pcm16k, existingStyle, providedScript)
    }

    private suspend fun transcribeOrNull(
        projectId: String,
        pcm16k: ShortArray,
        style: CaptionStyle,
        providedScript: String?
    ): CaptionDocument? {
        if (pcm16k.isEmpty()) return null

        // 1. Silence-compacted flow: Whisper only ever sees voiced speech.
        val intervals = SilenceDetector.computeSpeechIntervals(pcm16k, sampleRateHz = ENGINE_SAMPLE_RATE_HZ)
        val compactPcm = SilenceDetector.compactSpeechPcm(pcm16k, intervals)
        if (compactPcm.isEmpty()) return null

        // 2. Native transcription on the compacted PCM, guarded by WhisperNativeBridge's native lock.
        val modelFile = modelManager.installedModelFileOrNull() ?: return null
        val segments = try {
            runNative(modelFile.absolutePath, compactPcm)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return null
        } catch (e: UnsatisfiedLinkError) {
            return null
        }

        val timed = ArrayList<TimedSegment>()
        for (segment in segments) {
            val text = cleanSegmentText(segment.text)
            if (text.isEmpty()) continue
            val end = if (segment.endMs > segment.startMs) segment.endMs else segment.startMs + 1L
            timed.add(TimedSegment(text, segment.startMs, end))
        }
        if (timed.isEmpty()) return null

        // 3. Remap packed (compacted) time back to the original timeline.
        val remapToUs: (Long) -> Long = { packedMs ->
            SilenceDetector.remapPackedTimeMs(packedMs, intervals).toLong() * 1000L
        }

        val script = providedScript?.trim().orEmpty()
        if (script.isNotEmpty()) {
            val voiced = ArrayList<VoicedSegmentUs>()
            for (segment in timed) {
                val startUs = remapToUs(segment.startMs)
                val endUs = remapToUs(segment.endMs)
                if (endUs > startUs) {
                    voiced.add(VoicedSegmentUs(startUs, endUs))
                }
            }
            val aligned = ScriptAligner.alignToLines(script, voiced, style)
            if (aligned.words.isEmpty()) return null
            return CaptionDocument(projectId, aligned.words, aligned.lines, style, 0L)
        }

        val words = ArrayList<CaptionWord>()
        var previousEndUs = 0L
        for (segment in timed) {
            val tokens = CaptionWordTiming.splitWords(segment.text)
            val packedWords = CaptionWordTiming.interpolate(
                tokens, segment.startMs * 1000L, segment.endMs * 1000L, words.size
            )
            for (packed in packedWords) {
                val startUs = max(remapToUs(packed.startUs / 1000L), previousEndUs)
                val endUs = max(remapToUs(packed.endUs / 1000L), startUs)
                words.add(packed.copy(startUs = startUs, endUs = endUs))
                previousEndUs = endUs
            }
        }
        if (words.isEmpty()) return null
        val lines = LyricsPacingEngine.buildLines(words, style)
        return CaptionDocument(projectId, words.toList(), lines, style, 0L)
    }

    // Adapted directly to Chunk 2C WhisperNativeBridge.transcribePcm16k (acquires nativeLock internally).
    private suspend fun runNative(modelPath: String, compactPcm: ShortArray): List<TimedSegment> {
        val samples = FloatArray(compactPcm.size) { compactPcm[it] / 32768f }
        val raw = withContext(Dispatchers.IO) {
            WhisperNativeBridge.transcribePcm16k(modelPath = modelPath, samplesFloat = samples)
        } ?: return emptyList()
        return raw.map { TimedSegment(it.text, it.startMs, it.endMs) }
    }

    private fun cleanSegmentText(raw: String): String {
        val withoutTags = BRACKET_TAGS.replace(raw, " ").replace("\u266A", " ")
        return WHITESPACE.replace(withoutTags, " ").trim()
    }

    private companion object {
        val BRACKET_TAGS = Regex("""\[[^\]]*\]|<\|[^|]*\|>""")
        val WHITESPACE = Regex("\\s+")
    }
}
