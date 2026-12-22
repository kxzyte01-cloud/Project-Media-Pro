package com.projectmediapro.app.data.media

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/** Zero-asset voice style presets driven strictly by offline pitch/rate DSP parameters. */
enum class VoiceDubPreset(
    val label: String,
    val speechRate: Float,
    val pitch: Float,
) {
    NATURAL("Natural", 1.0f, 1.0f),
    DEEP_NARRATOR("Deep Narrator", 0.92f, 0.80f),
    BRIGHT_VLOG("Bright Vlog", 1.12f, 1.12f),
    FAST_PROMO("Fast Promo", 1.28f, 1.06f),
    CALM_STORY("Calm Story", 0.86f, 0.94f),
}

/** Single caption or narration segment scheduled onto the dubbed voiceover timeline. */
data class DubSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/** Result of an offline voice dub synthesis pass stored in project-private media storage. */
data class DubResult(
    val relativePath: String,
    val durationMs: Long,
    val segmentCount: Int,
)

/** Decoded mono 16-bit PCM buffer extracted from a local WAV file. */
data class MonoPcm16(
    val sampleRate: Int,
    val samples: ShortArray,
)

/**
 * Pure-Kotlin WAV/PCM utilities for time-aligned offline voice dubbing.
 * Kept Android-free so every boundary condition is JVM unit-testable.
 */
object OfflineVoiceDubMath {
    const val TARGET_SAMPLE_RATE: Int = 24_000
    const val MAX_DUB_DURATION_MS: Long = 10L * 60L * 1_000L // 10 min cap (~28.8 MB mono 16-bit @ 24 kHz)
    const val MAX_SEGMENT_COUNT: Int = 200
    const val MAX_INPUT_WAV_BYTES: Long = 32L * 1024L * 1024L

    fun readMonoPcm16(file: File): MonoPcm16? {
        if (!file.isFile || file.length() < 44L || file.length() > MAX_INPUT_WAV_BYTES) return null
        val bytes = BufferedInputStream(FileInputStream(file)).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n.toLong()
                if (total > MAX_INPUT_WAV_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        if (bytes.size < 44) return null
        if (bytes[0].toInt().toChar() != 'R' ||
            bytes[1].toInt().toChar() != 'I' ||
            bytes[2].toInt().toChar() != 'F' ||
            bytes[3].toInt().toChar() != 'F' ||
            bytes[8].toInt().toChar() != 'W' ||
            bytes[9].toInt().toChar() != 'A' ||
            bytes[10].toInt().toChar() != 'V' ||
            bytes[11].toInt().toChar() != 'E'
        ) {
            return null
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var dataStart = -1
        var dataSize = 0
        while (offset >= 0 && offset.toLong() + 8L <= bytes.size.toLong()) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSizeLong = bb.getInt(offset + 4).toLong() and 0xFFFF_FFFFL
            val bodyStartLong = offset.toLong() + 8L
            if (bodyStartLong + chunkSizeLong > bytes.size.toLong()) {
                if (id == "data") {
                    dataStart = bodyStartLong.toInt()
                    dataSize = (bytes.size.toLong() - bodyStartLong).coerceAtLeast(0L).toInt()
                }
                break
            }
            val bodyStart = bodyStartLong.toInt()
            val chunkSize = chunkSizeLong.toInt()
            when (id) {
                "fmt " -> if (chunkSizeLong >= 16L) {
                    val audioFormat = bb.getShort(bodyStart).toInt() and 0xFFFF
                    if (audioFormat != 1) return null // PCM only
                    channels = bb.getShort(bodyStart + 2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(bodyStart + 4)
                    bitsPerSample = bb.getShort(bodyStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataStart = bodyStart
                    dataSize = chunkSize
                    if (sampleRate > 0 && channels > 0 && bitsPerSample == 16) break
                }
            }
            val paddedLong = if (chunkSizeLong % 2L == 1L) chunkSizeLong + 1L else chunkSizeLong
            val nextOffset = bodyStartLong + paddedLong
            if (nextOffset <= offset.toLong() || nextOffset > bytes.size.toLong()) break
            offset = nextOffset.toInt()
        }
        if (sampleRate <= 0 || channels <= 0 || bitsPerSample != 16 || dataStart < 0 || dataSize < 2) {
            return null
        }
        val frameBytes = channels * 2
        val frameCount = dataSize / frameBytes
        if (frameCount <= 0) return null
        val mono = ShortArray(frameCount)
        var pos = dataStart
        for (i in 0 until frameCount) {
            var acc = 0
            for (ch in 0 until channels) {
                acc += bb.getShort(pos).toInt()
                pos += 2
            }
            mono[i] = (acc / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return MonoPcm16(sampleRate = sampleRate, samples = mono)
    }

    fun resampleMono(pcm: MonoPcm16, targetRate: Int = TARGET_SAMPLE_RATE): ShortArray {
        val src = pcm.samples
        if (src.isEmpty() || pcm.sampleRate < 4_000 || targetRate < 4_000) return ShortArray(0)
        val maxSamples = ((MAX_DUB_DURATION_MS * targetRate.toLong()) / 1_000L)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (pcm.sampleRate == targetRate) {
            return if (src.size > maxSamples) src.copyOf(maxSamples) else src
        }
        val ratio = pcm.sampleRate.toDouble() / targetRate.toDouble()
        val outLen = ((src.size.toDouble() / ratio).roundToInt()).coerceIn(1, maxSamples)
        val out = ShortArray(outLen)
        val maxIdx = src.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, maxIdx)
            val idx1 = (idx0 + 1).coerceAtMost(maxIdx)
            val frac = (srcPos - idx0).toFloat()
            val sample = src[idx0] * (1f - frac) + src[idx1] * frac
            out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Mixes time-aligned mono segments into a single 16-bit PCM timeline buffer capped at
     * [MAX_DUB_DURATION_MS], with smooth soft-knee limiting so overlapping lines never hard-clip.
     */
    fun mixAlignedSegments(
        placedSegments: List<Pair<Long, ShortArray>>,
        sampleRate: Int = TARGET_SAMPLE_RATE,
    ): ShortArray {
        if (placedSegments.isEmpty() || sampleRate <= 0) return ShortArray(0)
        val maxSamples = ((MAX_DUB_DURATION_MS * sampleRate.toLong()) / 1_000L)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        var totalSamples = 0
        for ((startMs, samples) in placedSegments) {
            if (samples.isEmpty()) continue
            val startIdx = ((startMs.coerceAtLeast(0L) * sampleRate.toLong()) / 1_000L)
                .coerceAtMost(maxSamples.toLong()).toInt()
            val endIdx = (startIdx.toLong() + samples.size.toLong())
                .coerceAtMost(maxSamples.toLong()).toInt()
            if (endIdx > totalSamples) totalSamples = endIdx
        }
        if (totalSamples <= 0) return ShortArray(0)
        val mix = FloatArray(totalSamples)
        for ((startMs, samples) in placedSegments) {
            if (samples.isEmpty()) continue
            val startIdx = ((startMs.coerceAtLeast(0L) * sampleRate.toLong()) / 1_000L)
                .coerceAtMost(maxSamples.toLong()).toInt()
            val count = minOf(samples.size, totalSamples - startIdx)
            for (i in 0 until count) {
                mix[startIdx + i] += samples[i].toFloat() / 32768f
            }
        }
        val out = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val x = mix[i]
            val a = abs(x)
            val limited = if (a <= 0.85f) {
                x
            } else {
                val span = 0.15f
                val c = 0.85f + span * tanh((a - 0.85f) / span)
                if (x >= 0f) c else -c
            }
            out[i] = (limited * 32767f).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    fun writeMonoWav16(file: File, samples: ShortArray, sampleRate: Int = TARGET_SAMPLE_RATE) {
        val dataBytes = samples.size * 2
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
            putInt(36 + dataBytes)
            put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
            put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // block align
            putShort(16) // bits per sample
            put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
            putInt(dataBytes)
        }.array()
        val parent = file.parentFile
        if (parent != null) {
            com.projectmediapro.app.data.AtomicFileStore.ensureDirectory(parent, "offline dub")
        }
        val partFile = File(parent, "${file.name}.part")
        try {
            FileOutputStream(partFile).use { fos ->
                DataOutputStream(BufferedOutputStream(fos)).use { out ->
                    out.write(header)
                    val chunk = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
                    var idx = 0
                    while (idx < samples.size) {
                        chunk.clear()
                        val batch = minOf(2048, samples.size - idx)
                        for (i in 0 until batch) {
                            chunk.putShort(samples[idx + i])
                        }
                        out.write(chunk.array(), 0, batch * 2)
                        idx += batch
                    }
                    out.flush()
                    fos.fd.sync()
                }
            }
            com.projectmediapro.app.data.AtomicFileStore.atomicMove(partFile, file)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }
}

/**
 * Clean-room GPL-3.0 offline voice dubbing engine using Android's built-in on-device
 * [TextToSpeech] synthesizer (strictly preferring offline voices where
 * `voice.isNetworkConnectionRequired == false`, zero network calls, zero extra permissions).
 */
class OfflineVoiceDubEngine(
    private val context: Context,
    private val mediaStorage: ProjectMediaStorage,
) {
    suspend fun synthesizeDub(
        projectId: String,
        segments: List<DubSegment>,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<DubResult> = withContext(Dispatchers.IO) {
        val cleaned = segments
            .mapNotNull { seg ->
                val txt = seg.text.trim()
                if (txt.isEmpty()) null else seg.copy(text = txt)
            }
            .take(OfflineVoiceDubMath.MAX_SEGMENT_COUNT)
        if (cleaned.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No text segments available to dub."))
        }

        val tempDir = File(context.cacheDir, "offline_dub_${UUID.randomUUID()}")
        var tts: TextToSpeech? = null
        var committedPath: String? = null
        try {
            tempDir.mkdirs()
            val initSignal = CompletableDeferred<Int>()
            val engine = TextToSpeech(context.applicationContext) { status ->
                if (!initSignal.isCompleted) initSignal.complete(status)
            }
            tts = engine

            val initStatus = withTimeoutOrNull(INIT_TIMEOUT_MS) { initSignal.await() }
            if (initStatus != TextToSpeech.SUCCESS) {
                return@withContext Result.failure(
                    IllegalStateException("On-device offline TTS engine is not available on this phone."),
                )
            }

            if (!selectOfflineVoice(engine)) {
                return@withContext Result.failure(
                    IllegalStateException("No offline TTS voice is installed. Download an offline voice in Android Settings → Accessibility → Text-to-speech."),
                )
            }
            engine.setSpeechRate(if (speechRate.isFinite()) speechRate.coerceIn(0.6f, 1.6f) else 1.0f)
            engine.setPitch(if (pitch.isFinite()) pitch.coerceIn(0.7f, 1.4f) else 1.0f)

            val maxSpeechLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
                .getOrDefault(4_000)
                .coerceAtLeast(1)
            val maxSamplesBudget = (
                (OfflineVoiceDubMath.MAX_DUB_DURATION_MS * OfflineVoiceDubMath.TARGET_SAMPLE_RATE.toLong()) / 1_000L
                ).coerceAtMost(Int.MAX_VALUE.toLong())
            var accumulatedSamples = 0L
            val placed = ArrayList<Pair<Long, ShortArray>>(cleaned.size)
            for ((idx, seg) in cleaned.withIndex()) {
                coroutineContext.ensureActive()
                onProgress(idx, cleaned.size)
                val startMs = seg.startMs.coerceAtLeast(0L)
                if (startMs >= OfflineVoiceDubMath.MAX_DUB_DURATION_MS) continue
                if (accumulatedSamples >= maxSamplesBudget) break
                val segText = if (seg.text.length > maxSpeechLen) seg.text.take(maxSpeechLen) else seg.text
                val segFile = File(tempDir, "seg_$idx.wav")
                val pcm = try {
                    val ok = synthesizeSingleUtterance(engine, segText, segFile)
                    if (!ok) null else OfflineVoiceDubMath.readMonoPcm16(segFile)
                } finally {
                    runCatching { segFile.delete() }
                } ?: continue
                val resampled = OfflineVoiceDubMath.resampleMono(pcm, OfflineVoiceDubMath.TARGET_SAMPLE_RATE)
                if (resampled.isNotEmpty()) {
                    val remaining = (maxSamplesBudget - accumulatedSamples).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val clipped = if (resampled.size > remaining) resampled.copyOf(remaining) else resampled
                    if (clipped.isNotEmpty()) {
                        placed.add(startMs to clipped)
                        accumulatedSamples += clipped.size.toLong()
                    }
                }
            }
            onProgress(cleaned.size, cleaned.size)

            if (placed.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Offline TTS could not synthesize any audio. Install an offline voice in Android Settings → Accessibility → Text-to-speech."),
                )
            }

            val mixed = OfflineVoiceDubMath.mixAlignedSegments(placed, OfflineVoiceDubMath.TARGET_SAMPLE_RATE)
            if (mixed.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Synthesized audio track was empty."))
            }

            val clipId = UUID.randomUUID().toString()
            val relPath = mediaStorage.clipRelativePath(projectId, clipId, "wav")
            val destFile = mediaStorage.resolve(relPath)
                ?: return@withContext Result.failure(IllegalStateException("Could not allocate storage for dubbed audio."))
            OfflineVoiceDubMath.writeMonoWav16(destFile, mixed, OfflineVoiceDubMath.TARGET_SAMPLE_RATE)
            committedPath = relPath

            val durationMs = ((mixed.size.toLong() * 1_000L) / OfflineVoiceDubMath.TARGET_SAMPLE_RATE.toLong())
                .coerceAtLeast(100L)
            Result.success(
                DubResult(
                    relativePath = relPath,
                    durationMs = durationMs,
                    segmentCount = placed.size,
                ),
            )
        } catch (cancelled: CancellationException) {
            committedPath?.let { path ->
                withContext(NonCancellable) { runCatching { mediaStorage.deleteClipFile(path) } }
            }
            throw cancelled
        } catch (e: Exception) {
            committedPath?.let { path ->
                withContext(NonCancellable) { runCatching { mediaStorage.deleteClipFile(path) } }
            }
            Result.failure(e)
        } finally {
            withContext(NonCancellable) {
                runCatching { tts?.setOnUtteranceProgressListener(null) }
                runCatching { tts?.stop() }
                runCatching { tts?.shutdown() }
                runCatching { tempDir.deleteRecursively() }
            }
        }
    }

    private fun selectOfflineVoice(engine: TextToSpeech): Boolean {
        val defaultLocale = Locale.getDefault()
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val installedOffline = voices.filter { voice ->
            !voice.isNetworkConnectionRequired &&
                (voice.features == null || TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features)
        }
        val offlineExact = installedOffline.firstOrNull { it.locale == defaultLocale }
        val offlineLang = installedOffline.firstOrNull { it.locale.language == defaultLocale.language }
        val anyOffline = installedOffline.firstOrNull()
        val chosen = offlineExact ?: offlineLang ?: anyOffline ?: return false
        return runCatching {
            engine.setVoice(chosen) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    private suspend fun synthesizeSingleUtterance(
        engine: TextToSpeech,
        text: String,
        destFile: File,
    ): Boolean {
        val utteranceId = "dub_${UUID.randomUUID()}"
        val done = CompletableDeferred<Boolean>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) {
                if (id == utteranceId && !done.isCompleted) done.complete(true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId && !done.isCompleted) done.complete(false)
            }
            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId && !done.isCompleted) done.complete(false)
            }
        })
        val queued = engine.synthesizeToFile(text, Bundle.EMPTY, destFile, utteranceId)
        if (queued != TextToSpeech.SUCCESS) return false
        val completed = withTimeoutOrNull(SEGMENT_TIMEOUT_MS) { done.await() }
        if (completed == null) {
            runCatching { engine.stop() }
            return false
        }
        return completed && destFile.length() > 44L
    }

    companion object {
        private const val INIT_TIMEOUT_MS: Long = 6_000L
        private const val SEGMENT_TIMEOUT_MS: Long = 15_000L
    }
}
