package com.projectmediapro.app.qa

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

enum class QaProbeStatus {
    PASS,
    WARN,
    FAIL,
}

data class QaProbeResult(
    val id: String,
    val title: String,
    val status: QaProbeStatus,
    val durationMs: Long,
    val detail: String,
)

enum class QaVisualVerdict {
    UNCHECKED,
    PASS,
    BUG,
    ;

    fun next(): QaVisualVerdict = when (this) {
        UNCHECKED -> PASS
        PASS -> BUG
        BUG -> UNCHECKED
    }
}

data class QaVisualCheckItem(
    val id: String,
    val label: String,
    val verdict: QaVisualVerdict = QaVisualVerdict.UNCHECKED,
)

enum class QaStressPreset(
    val title: String,
    val subtitle: String,
) {
    LONG_TIMELINE_10M_AUDIO(
        title = "10-Min + Audio Stress",
        subtitle = "10-minute timeline with positioned WAV audio, beats, and captions",
    ),
    FX_RAIN_CAPTIONS_12S(
        title = "FX + Rain + Captions",
        subtitle = "12s multi-track showcase with Rain Glass, News overlay, and lyrics",
    ),
}

object QaVisualCheckDefaults {
    fun initialItems(): List<QaVisualCheckItem> = listOf(
        QaVisualCheckItem(id = "playhead", label = "Playback & Playhead"),
        QaVisualCheckItem(id = "audio_sync", label = "Audio & Sync"),
        QaVisualCheckItem(id = "timeline_scrub", label = "Timeline Scrub"),
        QaVisualCheckItem(id = "fx_shaders", label = "FX & Shaders"),
        QaVisualCheckItem(id = "captions_lyrics", label = "Captions & Lyrics"),
        QaVisualCheckItem(id = "export_output", label = "Export Output"),
    )
}

/**
 * Pure-JVM synthetic 16-bit PCM mono WAV generator for offline QA probes and stress projects.
 * Produces a valid RIFF/WAVE file that ExoPlayer, MediaExtractor, and MediaCodec decode cleanly.
 */
object QaSyntheticMediaGenerator {

    fun writeToneWav(
        outFile: File,
        durationMs: Long,
        sampleRateHz: Int = 16_000,
        freqHz: Double = 440.0,
        amplitude: Double = 0.25,
    ): File {
        val safeRate = sampleRateHz.coerceIn(8_000, 48_000)
        val safeDurationMs = durationMs.coerceIn(100L, 60_000L)
        val sampleCount = ((safeRate.toLong() * safeDurationMs) / 1_000L).toInt().coerceAtLeast(1)
        val dataBytes = sampleCount * 2
        val riffChunkSize = 36 + dataBytes

        outFile.parentFile?.mkdirs()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1) // AudioFormat = 1 (PCM)
            putShort(1) // Mono
            putInt(safeRate)
            putInt(safeRate * 2) // ByteRate
            putShort(2) // BlockAlign
            putShort(16) // BitsPerSample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }

        val pcmBuffer = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val safeAmp = amplitude.coerceIn(0.01, 0.9)
        val fadeSamples = ((safeRate * 15L) / 1_000L).toInt().coerceIn(1, (sampleCount / 2).coerceAtLeast(1))
        for (i in 0 until sampleCount) {
            // 15ms fade-in/out prevents clicks and produces clear onset edges for beat/VAD probes.
            val env = when {
                i < fadeSamples -> i / fadeSamples.toDouble()
                i > sampleCount - fadeSamples -> (sampleCount - i).coerceAtLeast(0) / fadeSamples.toDouble()
                else -> 1.0
            }
            val sample = (sin(2.0 * PI * freqHz * i / safeRate.toDouble()) * safeAmp * env * 32767.0)
                .roundToInt()
                .coerceIn(-32768, 32767)
                .toShort()
            pcmBuffer.putShort(sample)
        }

        FileOutputStream(outFile).use { fos ->
            fos.write(header.array())
            fos.write(pcmBuffer.array())
            fos.flush()
        }
        return outFile
    }
}

/**
 * Formats automated probe results, Crash Black Box traces, and human visual tallies into
 * a single compact Markdown packet that the user can copy-paste directly into AI chat.
 */
object QaLabReportFormatter {

    fun formatMarkdown(
        appVersionName: String,
        deviceSummary: String,
        probes: List<QaProbeResult>,
        visualChecks: List<QaVisualCheckItem>,
        userNotes: String,
        lastCrash: String?,
    ): String = buildString {
        val passCount = probes.count { it.status == QaProbeStatus.PASS }
        val warnCount = probes.count { it.status == QaProbeStatus.WARN }
        val failCount = probes.count { it.status == QaProbeStatus.FAIL }

        appendLine("# Project Media Pro QA Report ($appVersionName)")
        appendLine("Device: $deviceSummary")
        if (probes.isNotEmpty()) {
            appendLine("Automated Probes: $passCount PASS | $warnCount WARN | $failCount FAIL")
            appendLine()
            for (p in probes) {
                appendLine("- [${p.status.name}] ${p.title} (${p.durationMs} ms): ${p.detail}")
            }
        } else {
            appendLine("Automated Probes: Not run yet")
        }

        val checkedVisual = visualChecks.filter { it.verdict != QaVisualVerdict.UNCHECKED }
        if (checkedVisual.isNotEmpty()) {
            appendLine()
            appendLine("## On-Device Visual & Audio Sign-Off")
            for (item in checkedVisual) {
                appendLine("- [${item.verdict.name}] ${item.label}")
            }
        }

        val trimmedNotes = userNotes.trim()
        if (trimmedNotes.isNotEmpty()) {
            appendLine()
            appendLine("## Tester Notes")
            appendLine(trimmedNotes)
        }

        if (!lastCrash.isNullOrBlank()) {
            appendLine()
            appendLine("## Last Crash Black Box")
            appendLine("```")
            appendLine(lastCrash.trim())
            appendLine("```")
        }
    }.trimEnd()
}
