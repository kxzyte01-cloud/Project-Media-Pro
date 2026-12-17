package com.projectmediapro.feature.captions

import com.projectmediapro.core.model.SilenceDetector
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.min
import kotlin.math.sqrt
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private const val ENGINE_SAMPLE_RATE_HZ = 16_000

interface TranscriptionEngine {
    suspend fun transcribe(
        projectId: String,
        pcm16k: ShortArray,
        existingStyle: CaptionStyle = CaptionStyle(),
        providedScript: String? = null,
        onProgress: ((Int) -> Unit)? = null
    ): CaptionDocument
}

/**
 * Pure-Kotlin vocal pre-conditioning for Whisper 16 kHz mono PCM:
 * removes DC offset, filters to the human vocal band (100 Hz HPF + 7.5 kHz LPF),
 * and normalizes peak loudness to -3 dB (capped at +18 dB so quiet noise is never boosted).
 */
internal object VocalPreFilter {
    private const val SAMPLE_RATE = 16_000.0
    private const val TARGET_PEAK = 0.708f
    private const val MAX_GAIN = 8.0f

    fun prepareForWhisper(pcm16k: ShortArray): FloatArray {
        val n = pcm16k.size
        if (n == 0) return FloatArray(0)
        val out = FloatArray(n)
        var sum = 0.0
        for (i in 0 until n) sum += pcm16k[i] / 32768.0
        val dc = (sum / n).toFloat()

        // 2nd-order Butterworth 100 Hz high-pass at 16 kHz
        val hpW0 = 2.0 * PI * 100.0 / SAMPLE_RATE
        val hpCos = cos(hpW0)
        val hpAlpha = sin(hpW0) / 1.41421356237
        val hpA0 = 1.0 + hpAlpha
        val hpB0 = ((1.0 + hpCos) * 0.5 / hpA0).toFloat()
        val hpB1 = (-(1.0 + hpCos) / hpA0).toFloat()
        val hpB2 = hpB0
        val hpA1 = (-2.0 * hpCos / hpA0).toFloat()
        val hpA2 = ((1.0 - hpAlpha) / hpA0).toFloat()

        // 2nd-order Butterworth 7.5 kHz low-pass at 16 kHz
        val lpW0 = 2.0 * PI * 7500.0 / SAMPLE_RATE
        val lpCos = cos(lpW0)
        val lpAlpha = sin(lpW0) / 1.41421356237
        val lpA0 = 1.0 + lpAlpha
        val lpB0 = ((1.0 - lpCos) * 0.5 / lpA0).toFloat()
        val lpB1 = ((1.0 - lpCos) / lpA0).toFloat()
        val lpB2 = lpB0
        val lpA1 = (-2.0 * lpCos / lpA0).toFloat()
        val lpA2 = ((1.0 - lpAlpha) / lpA0).toFloat()

        var hx1 = 0f; var hx2 = 0f; var hy1 = 0f; var hy2 = 0f
        var lx1 = 0f; var lx2 = 0f; var ly1 = 0f; var ly2 = 0f
        var peak = 0f

        for (i in 0 until n) {
            val x = (pcm16k[i] / 32768f) - dc
            val hy = hpB0 * x + hpB1 * hx1 + hpB2 * hx2 - hpA1 * hy1 - hpA2 * hy2
            hx2 = hx1; hx1 = x; hy2 = hy1; hy1 = hy

            val ly = lpB0 * hy + lpB1 * lx1 + lpB2 * lx2 - lpA1 * ly1 - lpA2 * ly2
            lx2 = lx1; lx1 = hy; ly2 = ly1; ly1 = ly

            val safe = if (ly.isFinite()) ly else 0f
            out[i] = safe
            val a = abs(safe)
            if (a > peak) peak = a
        }

        if (peak > 0.005f) {
            val gain = (TARGET_PEAK / peak).coerceIn(0.25f, MAX_GAIN)
            for (i in 0 until n) {
                out[i] = (out[i] * gain).coerceIn(-1f, 1f)
            }
        }
        return out
    }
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
        providedScript: String?,
        onProgress: ((Int) -> Unit)?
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
    private val fallbackEngine: TranscriptionEngine,
    private val nativeTranscriber: ((modelPath: String, samplesFloat: FloatArray, onProgress: ((Int) -> Unit)?) -> List<WhisperSegment>?)? = null,
    private val requestAbort: (() -> Unit)? = null,
    private val nativeTimeoutMsProvider: (audioDurationMs: Long) -> Long = ::defaultNativeTimeoutMs,
) : TranscriptionEngine {

    override suspend fun transcribe(
        projectId: String,
        pcm16k: ShortArray,
        existingStyle: CaptionStyle,
        providedScript: String?,
        onProgress: ((Int) -> Unit)?
    ): CaptionDocument {
        val result = withContext(Dispatchers.Default) {
            transcribeOrNull(projectId, pcm16k, existingStyle, providedScript, onProgress)
        }
        currentCoroutineContext().ensureActive()
        return result ?: fallbackEngine.transcribe(projectId, pcm16k, existingStyle, providedScript, onProgress)
    }

    private suspend fun transcribeOrNull(
        projectId: String,
        pcm16k: ShortArray,
        style: CaptionStyle,
        providedScript: String?,
        onProgress: ((Int) -> Unit)?
    ): CaptionDocument? {
        if (pcm16k.isEmpty()) return null

        // 1. Only compact silence when >= 15% of the track is genuine silence (preserves exact 1:1 song timing!).
        val totalDurationMs = (pcm16k.size.toLong() * 1_000L) / ENGINE_SAMPLE_RATE_HZ
        val candidateIntervals = if (totalDurationMs >= 10_000L) {
            SilenceDetector.computeSpeechIntervals(pcm16k, sampleRateHz = ENGINE_SAMPLE_RATE_HZ)
        } else {
            emptyList()
        }
        val speechMs = candidateIntervals.sumOf { (it.packedEndMs - it.packedStartMs).coerceAtLeast(0L) }
        val useCompaction = candidateIntervals.isNotEmpty() &&
            totalDurationMs > 0L &&
            (totalDurationMs - speechMs) * 100L >= totalDurationMs * 30L
        val intervals = if (useCompaction) candidateIntervals else emptyList()
        val compacted = if (useCompaction) SilenceDetector.compactSpeechPcm(pcm16k, intervals) else ShortArray(0)
        val actuallyCompacted = useCompaction && compacted.isNotEmpty()
        val inputPcm = if (actuallyCompacted) compacted else pcm16k

        // 2. Native transcription on vocal-filtered PCM, guarded by WhisperNativeBridge's native lock.
        val modelFile = modelManager.installedModelFileOrNull() ?: return null
        val segments = try {
            runNative(modelFile.absolutePath, inputPcm, onProgress)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return null
        } catch (e: UnsatisfiedLinkError) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        }

        val timed = ArrayList<TimedSegment>()
        var lastNormalized = ""
        var lastEndMs = Long.MIN_VALUE
        var repeatRun = 0
        for (segment in segments) {
            val text = cleanSegmentText(segment.text)
            if (text.isEmpty() || isLikelyHallucination(text)) continue
            val norm = text.lowercase()
            val wordCount = CaptionWordTiming.splitWords(text).size.coerceAtLeast(1)
            val rawEnd = if (segment.endMs > segment.startMs) segment.endMs else segment.startMs + 400L
            val segDurMs = (rawEnd - segment.startMs).coerceAtLeast(0L)
            if (norm == lastNormalized) {
                repeatRun++
                val gapFromPrevMs = if (lastEndMs == Long.MIN_VALUE) Long.MAX_VALUE else segment.startMs - lastEndMs
                // Preserve real musical chorus repeats (e.g. 3x hooks); only suppress rapid overlapping
                // hallucination loops (<900 ms spam back-to-back) or runaway 5+ identical repetitions.
                val isHallucinationLoop = (gapFromPrevMs <= 400L && segDurMs < 900L && repeatRun >= 2) || repeatRun >= 5
                if (isHallucinationLoop) continue
            } else {
                lastNormalized = norm
                repeatRun = 0
            }
            val maxReasonableSpanMs = max(3_500L, wordCount.toLong() * 1_600L)
            val clampedEnd = min(rawEnd, segment.startMs + maxReasonableSpanMs)
            lastEndMs = clampedEnd
            timed.add(TimedSegment(text, segment.startMs, clampedEnd))
        }
        if (timed.isEmpty()) return null

        // 3. Remap packed time back to the original timeline (or pass native ms 1:1 when uncompacted).
        val remapToUs: (Long) -> Long = { packedMs ->
            if (actuallyCompacted) {
                SilenceDetector.remapPackedTimeMs(packedMs, intervals).toLong() * 1000L
            } else {
                packedMs.coerceAtLeast(0L) * 1000L
            }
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

    // Uses per-call AbortToken and 30 s streaming ShortArray chunks in production to avoid full-track
    // FloatArray allocation (~230 MB/hr) and cross-job abort races on 4 GB RAM devices.
    private suspend fun runNative(
        modelPath: String,
        compactPcm: ShortArray,
        onProgress: ((Int) -> Unit)?,
    ): List<TimedSegment> {
        val customTranscriber = nativeTranscriber
        val customAbort = requestAbort
        val abortToken = if (customTranscriber == null) WhisperNativeBridge.AbortToken() else null
        val audioDurationMs = (compactPcm.size.toLong() * 1_000L) / ENGINE_SAMPLE_RATE_HZ
        val timeoutMs = nativeTimeoutMsProvider(audioDurationMs).coerceAtLeast(1L)
        val timedOut = AtomicBoolean(false)
        val raw = coroutineScope {
            val finished = AtomicBoolean(false)
            val abortTriggered = AtomicBoolean(false)
            val triggerAbortOnce = {
                if (abortTriggered.compareAndSet(false, true)) {
                    if (abortToken != null) {
                        abortToken.abort()
                    } else {
                        (customAbort ?: { WhisperNativeBridge.requestAbort() }).invoke()
                    }
                }
            }
            val abortWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.get()) {
                        triggerAbortOnce()
                    }
                }
            }
            val timeoutWatcher = launch {
                delay(timeoutMs)
                if (finished.compareAndSet(false, true)) {
                    timedOut.set(true)
                    triggerAbortOnce()
                }
            }
            try {
                val segments = runInterruptible(Dispatchers.IO) {
                    if (customTranscriber != null) {
                        val samples = VocalPreFilter.prepareForWhisper(compactPcm)
                        customTranscriber(modelPath, samples, onProgress)
                    } else {
                        WhisperNativeBridge.transcribeShortPcm16k(
                            modelPath = modelPath,
                            samplesShort = compactPcm,
                            abortToken = abortToken,
                            onProgress = onProgress,
                        )
                    }
                }
                finished.compareAndSet(false, true)
                segments
            } catch (cancelled: CancellationException) {
                if (finished.compareAndSet(false, true)) {
                    triggerAbortOnce()
                }
                throw cancelled
            } finally {
                finished.compareAndSet(false, true)
                timeoutWatcher.cancel()
                abortWatcher.cancel()
            }
        }
        currentCoroutineContext().ensureActive()
        if (timedOut.get()) return emptyList()
        return raw?.map { TimedSegment(it.text, it.startMs, it.endMs) }.orEmpty()
    }

    private fun cleanSegmentText(raw: String): String {
        val withoutTags = BRACKET_TAGS.replace(raw, " ").replace("\u266A", " ")
        return WHITESPACE.replace(withoutTags, " ").trim()
    }

    private fun isLikelyHallucination(text: String): Boolean {
        val lower = text.lowercase().trim()
        if (lower.length <= 1 || lower.all { !it.isLetterOrDigit() }) return true
        for (phrase in HALLUCINATION_PHRASES) {
            if (lower == phrase || lower.contains(phrase)) return true
        }
        return false
    }

    internal companion object {
        const val MIN_NATIVE_TIMEOUT_MS = 90_000L
        const val MAX_NATIVE_TIMEOUT_MS = 10L * 60_000L
        const val REALTIME_TIMEOUT_MULTIPLIER = 6L

        fun defaultNativeTimeoutMs(audioDurationMs: Long): Long {
            val maxUnscaled = MAX_NATIVE_TIMEOUT_MS / REALTIME_TIMEOUT_MULTIPLIER
            val safeDuration = audioDurationMs.coerceIn(0L, maxUnscaled)
            return max(MIN_NATIVE_TIMEOUT_MS, safeDuration * REALTIME_TIMEOUT_MULTIPLIER)
        }

        private val BRACKET_TAGS = Regex("""\[[^\]]*\]|<\|[^|]*\|>""")
        private val WHITESPACE = Regex("\\s+")
        private val HALLUCINATION_PHRASES = listOf(
            "thanks for watching",
            "thank you for watching",
            "please subscribe",
            "like and subscribe",
            "subtitles by",
            "captions by",
            "amara.org",
            "www.",
            "http://",
            "https://",
        )
    }
}
