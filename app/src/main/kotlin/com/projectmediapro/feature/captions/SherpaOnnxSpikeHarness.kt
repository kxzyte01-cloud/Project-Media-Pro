package com.projectmediapro.feature.captions

import android.os.Build
import android.os.Debug
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.reflect.Modifier
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Pinned model metadata for the Two-Mode Offline Captions & Lyrics Engine (sherpa-onnx).
 * Actual on-demand downloading & SHA-256 verification UI ships in Chunk 3 (OnnxModelManager).
 */
data class SherpaModelSpec(
    val id: String,
    val displayName: String,
    val role: String,
    val approxSizeMb: Double,
    val downloadUrl: String,
)

object SherpaModelCatalog {
    val SPLEETER_2STEMS_FP16 = SherpaModelSpec(
        id = "spleeter-2stems-fp16",
        displayName = "Spleeter 2-Stems FP16 (Vocals + Accompaniment)",
        role = "Vocal Isolation",
        approxSizeMb = 38.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
    )

    val SILERO_VAD = SherpaModelSpec(
        id = "silero-vad",
        displayName = "Silero VAD",
        role = "Instrumental Solo Masking",
        approxSizeMb = 2.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
    )

    val ENGLISH_MFA_V3_1_0 = SherpaModelSpec(
        id = "english-mfa-v3.1.0",
        displayName = "English MFA v3.1.0 (Forced Alignment)",
        role = "Zero-Hallucination English Word Sync",
        approxSizeMb = 47.4,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/fa-models/english-mfa-v3.1.0.tar.bz2",
    )

    val OMNILINGUAL_300M_CTC_INT8 = SherpaModelSpec(
        id = "omnilingual-300m-ctc-int8",
        displayName = "Omnilingual ASR 300M CTC Int8 (1,600+ Languages)",
        role = "Universal Multilingual Lyrics & Sync",
        approxSizeMb = 235.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12.tar.bz2",
    )

    val SENSE_VOICE_INT8 = SherpaModelSpec(
        id = "sense-voice-int8",
        displayName = "SenseVoice Int8 (Multilingual)",
        role = "Lyrics Auto Alternative ASR",
        approxSizeMb = 230.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2",
    )

    val PARAKEET_TDT_0_6B_V2_EN_INT8 = SherpaModelSpec(
        id = "parakeet-tdt-0.6b-v2-en-int8",
        displayName = "NVIDIA Parakeet TDT 0.6B v2 Int8 (CC-BY-4.0)",
        role = "Highest-Accuracy English Lyrics & Speech",
        approxSizeMb = 460.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
    )

    val ZIPFORMER_EN_CTC_INT8 = SherpaModelSpec(
        id = "zipformer-en-ctc-int8",
        displayName = "Zipformer EN CTC Int8",
        role = "Lyrics Auto Lightweight Fallback",
        approxSizeMb = 65.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-zipformer-ctc-en-2023-10-02.tar.bz2",
    )

    val all: List<SherpaModelSpec> = listOf(
        SPLEETER_2STEMS_FP16,
        SILERO_VAD,
        ENGLISH_MFA_V3_1_0,
        PARAKEET_TDT_0_6B_V2_EN_INT8,
        OMNILINGUAL_300M_CTC_INT8,
        SENSE_VOICE_INT8,
        ZIPFORMER_EN_CTC_INT8,
    )
}

data class NormalizedLyrics(
    val cleanedText: String,
    val tokens: List<String>,
    val strippedHeadersCount: Int,
)

/**
 * Strips structural section markers ([Verse 1], [Chorus], [Bridge], (x2)), LRC timestamps,
 * and non-word noise before feeding user-pasted lyrics to native forced alignment.
 */
object LyricTextNormalizer {
    private val LRC_TIMESTAMP_REGEX = Regex("""\[[0-9]{1,2}:[0-9]{2}(?:[.:][0-9]{1,3})?\]""")
    private val ENHANCED_TAG_REGEX = Regex("""<[0-9]{1,2}:[0-9]{2}(?:[.:][0-9]{1,3})?>""")
    private val SECTION_BRACKET_REGEX = Regex("""\[[^\]]{1,40}\]""")
    private val REPEAT_MARKER_REGEX = Regex("""\(\s*[xX×]\s*\d+\s*\)|(?<!\p{L})[xX×]\s*\d+\b""")
    private val NON_WORD_PUNCT_REGEX = Regex("""[^\p{L}\p{M}\p{N}'\s-]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun normalizeForAlignment(rawLyrics: String): NormalizedLyrics {
        if (rawLyrics.isBlank()) {
            return NormalizedLyrics(cleanedText = "", tokens = emptyList(), strippedHeadersCount = 0)
        }
        var strippedHeaders = 0
        val withoutLrc = rawLyrics
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(LRC_TIMESTAMP_REGEX, " ")
            .replace(ENHANCED_TAG_REGEX, " ")

        val withoutHeaders = SECTION_BRACKET_REGEX.replace(withoutLrc) {
            strippedHeaders += 1
            " "
        }
        val withoutRepeats = REPEAT_MARKER_REGEX.replace(withoutHeaders, " ")
        val collapsed = NON_WORD_PUNCT_REGEX.replace(withoutRepeats, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        val tokens = if (collapsed.isEmpty()) {
            emptyList()
        } else {
            collapsed
                .split(' ')
                .map { it.trim('\'', '-') }
                .filter { it.isNotEmpty() }
        }
        return NormalizedLyrics(
            cleanedText = tokens.joinToString(" "),
            tokens = tokens,
            strippedHeadersCount = strippedHeaders,
        )
    }
}

data class ProcessMemorySnapshot(
    val vmRssKb: Long,
    val vmHwmKb: Long,
    val nativeHeapBytes: Long,
    val jvmHeapUsedBytes: Long,
) {
    val vmRssMb: Double get() = vmRssKb / 1024.0
    val vmHwmMb: Double get() = vmHwmKb / 1024.0
    val nativeHeapMb: Double get() = nativeHeapBytes / (1024.0 * 1024.0)
    val jvmHeapUsedMb: Double get() = jvmHeapUsedBytes / (1024.0 * 1024.0)
}

data class SherpaApiClassProbe(
    val simpleName: String,
    val fqcn: String,
    val found: Boolean,
    val publicMethodCount: Int,
)

data class SherpaRuntimeProbeResult(
    val nativeLibraryLoaded: Boolean,
    val nativeLoadError: String?,
    val abi: String,
    val classProbes: List<SherpaApiClassProbe>,
)

data class SherpaSpikeReport(
    val deviceLabel: String,
    val runtimeProbe: SherpaRuntimeProbeResult,
    val audioDurationSec: Double,
    val sampleRateHz: Int,
    val channelCount: Int,
    val prepElapsedMs: Long,
    val prepRtf: Double,
    val memoryBefore: ProcessMemorySnapshot,
    val memoryAfter: ProcessMemorySnapshot,
    val withinRssGuardrail: Boolean,
) {
    fun formatReport(): String = buildString {
        appendLine("=== Sherpa-ONNX Chunk 1 Proof Spike ===")
        appendLine("Device: $deviceLabel (${runtimeProbe.abi})")
        appendLine(
            "Native sherpa-onnx-jni: ${
                if (runtimeProbe.nativeLibraryLoaded) "LOADED" else "FAILED (${runtimeProbe.nativeLoadError ?: "unknown"})"
            }"
        )
        appendLine("JNI / Kotlin API Surface:")
        for (probe in runtimeProbe.classProbes) {
            val status = if (probe.found) "FOUND (${probe.publicMethodCount} public methods)" else "MISSING"
            appendLine("  - ${probe.simpleName}: $status")
        }
        appendLine(
            String.format(
                Locale.US,
                "60s Stereo Benchmark (%d Hz, %d ch, %.1fs): %d ms (RTF=%.3fx)",
                sampleRateHz,
                channelCount,
                audioDurationSec,
                prepElapsedMs,
                prepRtf,
            )
        )
        val rssStatus = when {
            memoryAfter.vmHwmKb <= 0L -> "UNAVAILABLE"
            withinRssGuardrail -> "PASS"
            else -> "EXCEEDED"
        }
        appendLine(
            String.format(
                Locale.US,
                "Memory RSS: before=%.1f MB -> after=%.1f MB | Peak VmHWM=%.1f MB (guardrail < 1200 MB: %s)",
                memoryBefore.vmRssMb,
                memoryAfter.vmRssMb,
                memoryAfter.vmHwmMb,
                rssStatus,
            )
        )
        appendLine(
            String.format(
                Locale.US,
                "Heaps: native=%.1f MB, jvm=%.1f MB",
                memoryAfter.nativeHeapMb,
                memoryAfter.jvmHeapUsedMb,
            )
        )
    }.trimEnd()
}

/**
 * Headless Chunk 1 Proof Spike harness for verifying sherpa-onnx native loading,
 * Kotlin/JNI class availability, and 60-second stereo 44.1 kHz audio buffer RTF + RSS on device.
 */
object SherpaOnnxSpikeHarness {
    const val RSS_GUARDRAIL_MB = 1200.0
    private const val SPIKE_SAMPLE_RATE = 44_100
    private const val SPIKE_DURATION_SEC = 60

    private val CANDIDATE_CLASSES = listOf(
        "OfflineSourceSeparation" to "com.k2fsa.sherpa.onnx.OfflineSourceSeparation",
        "Vad" to "com.k2fsa.sherpa.onnx.Vad",
        "OfflineRecognizer" to "com.k2fsa.sherpa.onnx.OfflineRecognizer",
        "OfflineForcedAligner" to "com.k2fsa.sherpa.onnx.OfflineForcedAligner",
        "ForcedAligner" to "com.k2fsa.sherpa.onnx.ForcedAligner",
        "ForcedAlignment" to "com.k2fsa.sherpa.onnx.ForcedAlignment",
    )

    fun parseProcStatusKb(rawStatus: String): Pair<Long, Long> {
        var vmRssKb = 0L
        var vmHwmKb = 0L
        for (line in rawStatus.lineSequence()) {
            when {
                line.startsWith("VmRSS:") -> vmRssKb = extractLeadingLong(line.substringAfter("VmRSS:"))
                line.startsWith("VmHWM:") -> vmHwmKb = extractLeadingLong(line.substringAfter("VmHWM:"))
            }
        }
        return vmRssKb to max(vmHwmKb, vmRssKb)
    }

    fun computeRtf(elapsedMs: Long, audioDurationSec: Double): Double {
        if (audioDurationSec <= 0.0 || elapsedMs <= 0L) return 0.0
        return (elapsedMs / 1000.0) / audioDurationSec
    }

    fun readProcessMemory(): ProcessMemorySnapshot {
        val statusText = try {
            File("/proc/self/status").takeIf { it.canRead() }?.readText().orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ""
        }
        val (rssKb, hwmKb) = parseProcStatusKb(statusText)
        val runtime = Runtime.getRuntime()
        val jvmUsed = max(0L, runtime.totalMemory() - runtime.freeMemory())
        val nativeUsed = try {
            Debug.getNativeHeapAllocatedSize()
        } catch (_: Throwable) {
            0L
        }
        return ProcessMemorySnapshot(
            vmRssKb = rssKb,
            vmHwmKb = hwmKb,
            nativeHeapBytes = nativeUsed,
            jvmHeapUsedBytes = jvmUsed,
        )
    }

    fun probeNativeAndApiSurface(): SherpaRuntimeProbeResult {
        var loaded = false
        var loadError: String? = null
        try {
            System.loadLibrary("sherpa-onnx-jni")
            loaded = true
        } catch (t: Throwable) {
            loadError = "${t.javaClass.simpleName}: ${t.message ?: "load failed"}"
        }

        val classLoader = SherpaOnnxSpikeHarness::class.java.classLoader
        val probes = CANDIDATE_CLASSES.map { (simple, fqcn) ->
            try {
                // Use initialize = false so probing DEX presence never triggers companion <clinit>
                // System.loadLibrary calls when native loading failed.
                val clazz = Class.forName(fqcn, false, classLoader)
                val publicMethods = clazz.declaredMethods.count { Modifier.isPublic(it.modifiers) }
                SherpaApiClassProbe(
                    simpleName = simple,
                    fqcn = fqcn,
                    found = true,
                    publicMethodCount = publicMethods,
                )
            } catch (_: ClassNotFoundException) {
                SherpaApiClassProbe(
                    simpleName = simple,
                    fqcn = fqcn,
                    found = false,
                    publicMethodCount = 0,
                )
            } catch (_: Throwable) {
                SherpaApiClassProbe(
                    simpleName = simple,
                    fqcn = fqcn,
                    found = false,
                    publicMethodCount = 0,
                )
            }
        }

        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }
        return SherpaRuntimeProbeResult(
            nativeLibraryLoaded = loaded,
            nativeLoadError = loadError,
            abi = abi,
            classProbes = probes,
        )
    }

    /**
     * Executes a cancelable 60-second stereo 44.1 kHz synthetic buffer + downmix-to-16kHz
     * baseline pass on Dispatchers.Default alongside native sherpa-onnx runtime probing.
     */
    suspend fun runHeadlessSpike(): SherpaSpikeReport = withContext(Dispatchers.Default) {
        val memoryBefore = readProcessMemory()
        val runtimeProbe = probeNativeAndApiSurface()
        coroutineContext.ensureActive()

        val totalFrames = SPIKE_SAMPLE_RATE * SPIKE_DURATION_SEC
        val startNs = System.nanoTime()
        val left = FloatArray(totalFrames)
        val right = FloatArray(totalFrames)
        val twoPi = 2.0 * PI
        val phaseStepL = twoPi * 220.0 / SPIKE_SAMPLE_RATE
        val phaseStepR = twoPi * 440.0 / SPIKE_SAMPLE_RATE
        var idx = 0
        while (idx < totalFrames) {
            if ((idx and 0xFFFF) == 0) {
                coroutineContext.ensureActive()
            }
            left[idx] = (sin(idx * phaseStepL) * 0.4).toFloat()
            right[idx] = (sin(idx * phaseStepR) * 0.4).toFloat()
            idx++
        }
        // Simulate Spleeter -> Silero-VAD 16 kHz mono downmix buffer preparation
        val mono16kLen = 16_000 * SPIKE_DURATION_SEC
        val mono16k = FloatArray(mono16kLen)
        val ratio = totalFrames.toDouble() / mono16kLen.toDouble()
        for (i in 0 until mono16kLen) {
            if ((i and 0x7FFF) == 0) {
                coroutineContext.ensureActive()
            }
            val src = (i * ratio).toInt().coerceIn(0, totalFrames - 1)
            mono16k[i] = (left[src] + right[src]) * 0.5f
        }

        val elapsedMs = max(1L, (System.nanoTime() - startNs) / 1_000_000L)
        val memoryAfter = readProcessMemory()
        val rtf = computeRtf(elapsedMs, SPIKE_DURATION_SEC.toDouble())
        val deviceLabel = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim()
            .ifBlank { "Android API ${Build.VERSION.SDK_INT}" }

        SherpaSpikeReport(
            deviceLabel = deviceLabel,
            runtimeProbe = runtimeProbe,
            audioDurationSec = SPIKE_DURATION_SEC.toDouble(),
            sampleRateHz = SPIKE_SAMPLE_RATE,
            channelCount = 2,
            prepElapsedMs = elapsedMs,
            prepRtf = rtf,
            memoryBefore = memoryBefore,
            memoryAfter = memoryAfter,
            withinRssGuardrail = memoryAfter.vmHwmKb > 0L && memoryAfter.vmHwmMb < RSS_GUARDRAIL_MB,
        )
    }

    private fun extractLeadingLong(segment: String): Long {
        val token = segment.trim().takeWhile { it.isDigit() }
        return token.toLongOrNull() ?: 0L
    }
}
