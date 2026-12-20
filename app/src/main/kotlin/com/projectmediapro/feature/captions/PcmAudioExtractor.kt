package com.projectmediapro.feature.captions

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

interface PcmAudioExtractor {
    // trimEndMs <= trimStartMs (or <= 0) means "until the end of the media".
    fun extractMono16k(mediaFile: File, trimStartMs: Long, trimEndMs: Long): ShortArray
}

/**
 * Chunked mono PCM accumulator with optional disk spooling to eliminate 2x array-doubling
 * and flatten heap spikes on 4 GB RAM devices (realme C53).
 */
internal class ShortAccumulator(
    private val maxSamples: Int,
    private val spoolDirectory: File? = null,
    private val inMemoryThresholdSamples: Int = DEFAULT_SPOOL_THRESHOLD_SAMPLES,
) : Closeable {
    private val chunkCapacity = min(maxSamples, CHUNK_SIZE).coerceAtLeast(1)
    private val chunks = ArrayList<ShortArray>()
    private var activeChunk = ShortArray(chunkCapacity)
    private var activeOffset = 0
    private var spooledSamples = 0
    private var spoolFile: File? = null
    private var spoolOut: FileOutputStream? = null
    private var spoolFailed = false
    private var closed = false

    var size: Int = 0
        private set

    val isFull: Boolean
        get() = closed || size >= maxSamples

    fun add(value: Short) {
        if (closed || size >= maxSamples) return
        if (activeOffset == activeChunk.size) {
            chunks.add(activeChunk)
            activeChunk = ShortArray(chunkCapacity)
            activeOffset = 0
            maybeSpoolChunksToDisk()
        }
        activeChunk[activeOffset] = value
        activeOffset++
        size++
    }

    fun toShortArray(): ShortArray {
        try {
            if (closed || size == 0) return ShortArray(0)
            closeSpoolWriterQuietly()
            val out = ShortArray(size)
            var pos = 0
            val diskFile = spoolFile
            if (diskFile != null && spooledSamples > 0) {
                pos = readSpooledShorts(diskFile, out, spooledSamples)
            }
            for (i in chunks.indices) {
                val chunk = chunks[i]
                System.arraycopy(chunk, 0, out, pos, chunk.size)
                pos += chunk.size
                chunks[i] = EMPTY_SHORT
            }
            if (activeOffset > 0) {
                System.arraycopy(activeChunk, 0, out, pos, activeOffset)
            }
            return out
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        closeSpoolWriterQuietly()
        val diskFile = spoolFile
        spoolFile = null
        if (diskFile != null && diskFile.exists()) {
            diskFile.delete()
        }
        chunks.clear()
        activeChunk = EMPTY_SHORT
        activeOffset = 0
        spooledSamples = 0
        size = 0
    }

    private fun closeSpoolWriterQuietly() {
        val writer = spoolOut ?: return
        spoolOut = null
        try {
            writer.close()
        } catch (_: IOException) {
            // Best-effort stream close.
        }
    }

    private fun maybeSpoolChunksToDisk() {
        if (spoolDirectory == null || spoolFailed) return
        if (spooledSamples == 0 && size < inMemoryThresholdSamples) return
        if (chunks.isEmpty()) return
        try {
            val writer = ensureSpoolWriter(spoolDirectory)
            val byteBuf = ByteBuffer.allocate(chunkCapacity * 2).order(ByteOrder.LITTLE_ENDIAN)
            var flushedCount = 0
            try {
                for (i in chunks.indices) {
                    val chunk = chunks[i]
                    byteBuf.clear()
                    byteBuf.asShortBuffer().put(chunk)
                    writer.write(byteBuf.array(), 0, chunk.size * 2)
                    spooledSamples += chunk.size
                    flushedCount++
                }
            } finally {
                if (flushedCount == chunks.size) {
                    chunks.clear()
                } else if (flushedCount > 0) {
                    chunks.subList(0, flushedCount).clear()
                }
            }
        } catch (_: IOException) {
            // Disk full or unavailable: close writer and keep remaining chunks in memory.
            spoolFailed = true
            closeSpoolWriterQuietly()
        }
    }

    private fun ensureSpoolWriter(dir: File): FileOutputStream {
        spoolOut?.let { return it }
        if (!dir.exists()) dir.mkdirs()
        sweepStaleSpoolFiles(dir, "pmp_mono_")
        var createdFile: File? = null
        try {
            val file = File.createTempFile("pmp_mono_", ".pcm", dir)
            createdFile = file
            val out = FileOutputStream(file)
            spoolFile = file
            spoolOut = out
            return out
        } catch (t: Throwable) {
            createdFile?.let { if (it.exists()) it.delete() }
            throw t
        }
    }

    private fun readSpooledShorts(file: File, dest: ShortArray, sampleCount: Int): Int {
        var pos = 0
        val ioShorts = min(CHUNK_SIZE, sampleCount).coerceAtLeast(1)
        val rawBytes = ByteArray(ioShorts * 2)
        val byteBuf = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        val shortBuf = byteBuf.asShortBuffer()
        DataInputStream(FileInputStream(file)).use { input ->
            while (pos < sampleCount) {
                val batch = min(ioShorts, sampleCount - pos)
                input.readFully(rawBytes, 0, batch * 2)
                shortBuf.clear()
                shortBuf.get(dest, pos, batch)
                pos += batch
            }
        }
        return pos
    }

    private fun sweepStaleSpoolFiles(dir: File, prefix: String) {
        val cutoffMs = System.currentTimeMillis() - STALE_SPOOL_AGE_MS
        dir.listFiles()?.forEach { candidate ->
            if (candidate.isFile &&
                candidate.name.startsWith(prefix) &&
                candidate.name.endsWith(".pcm") &&
                candidate.lastModified() in 1L until cutoffMs
            ) {
                candidate.delete()
            }
        }
    }

    internal companion object {
        const val CHUNK_SIZE = 65_536
        const val DEFAULT_SPOOL_THRESHOLD_SAMPLES = 2_097_152 // ~4 MB mono int16
        private const val STALE_SPOOL_AGE_MS = 60L * 60_000L
        private val EMPTY_SHORT = ShortArray(0)
    }
}

internal class LinearResampler(val sourceRate: Int) {
    private val step = sourceRate.toDouble() / TARGET_RATE.toDouble()
    private var nextPosition = 0.0
    private var index = 0L
    private var previous = 0f
    private var hasPrevious = false

    fun push(sample: Float, out: ShortAccumulator) {
        val clean = if (sample.isFinite()) sample else 0f
        if (!hasPrevious) {
            previous = clean
            hasPrevious = true
            index = 0L
            while (nextPosition <= 0.0) {
                emit(previous, out)
                nextPosition += step
            }
            return
        }
        val currentIndex = index + 1L
        while (nextPosition <= currentIndex.toDouble()) {
            val fraction = (nextPosition - index.toDouble()).toFloat()
            emit(previous + (clean - previous) * fraction, out)
            nextPosition += step
        }
        previous = clean
        index = currentIndex
    }

    private fun emit(value: Float, out: ShortAccumulator) {
        val safe = if (value.isFinite()) value else 0f
        out.add(safe.roundToInt().coerceIn(-32768, 32767).toShort())
    }

    companion object {
        const val TARGET_RATE = 16_000
    }
}

class MediaCodecPcmAudioExtractor(
    private val spoolDirectory: File? = null,
) : PcmAudioExtractor {

    override fun extractMono16k(mediaFile: File, trimStartMs: Long, trimEndMs: Long): ShortArray {
        if (!mediaFile.isFile) return ShortArray(0)
        val startUs = max(0L, trimStartMs) * 1000L
        val endUs = if (trimEndMs > 0L && trimEndMs > trimStartMs) trimEndMs * 1000L else Long.MAX_VALUE

        return ShortAccumulator(MAX_OUTPUT_SAMPLES, spoolDirectory = spoolDirectory).use { accumulator ->
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(mediaFile.absolutePath)
                val trackIndex = findAudioTrack(extractor)
                if (trackIndex >= 0) {
                    val format = extractor.getTrackFormat(trackIndex)
                    val mime: String? = format.getString(MediaFormat.KEY_MIME)
                    if (mime != null) {
                        extractor.selectTrack(trackIndex)
                        if (startUs > 0L) {
                            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        }
                        val created = MediaCodec.createDecoderByType(mime)
                        codec = created
                        created.configure(format, null, null, 0)
                        created.start()
                        runDecodeLoop(extractor, created, format, startUs, endUs, accumulator)
                    }
                }
            } catch (e: IOException) {
                // Unreadable or truncated media: return whatever PCM was decoded so far.
            } catch (e: IllegalArgumentException) {
                // Unsupported container or codec parameters: return whatever PCM was decoded so far.
            } catch (e: IllegalStateException) {
                // Codec failure mid-stream (includes MediaCodec.CodecException): keep partial PCM.
            } finally {
                val activeCodec = codec
                if (activeCodec != null) {
                    runCatching { activeCodec.stop() }
                    runCatching { activeCodec.release() }
                }
                runCatching { extractor.release() }
            }
            try {
                accumulator.toShortArray()
            } catch (_: IOException) {
                ShortArray(0)
            } catch (_: OutOfMemoryError) {
                ShortArray(0)
            }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return index
        }
        return -1
    }

    private fun intOr(format: MediaFormat, key: String, fallback: Int): Int =
        if (format.containsKey(key)) format.getInteger(key) else fallback

    private fun runDecodeLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        trackFormat: MediaFormat,
        startUs: Long,
        endUs: Long,
        accumulator: ShortAccumulator
    ) {
        var sampleRate = intOr(trackFormat, MediaFormat.KEY_SAMPLE_RATE, 44_100).coerceAtLeast(1)
        var channels = intOr(trackFormat, MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var resampler = LinearResampler(sampleRate)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var idleSpins = 0

        while (!outputDone && !accumulator.isFull && !Thread.currentThread().isInterrupted) {
            var progressed = false

            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inputIndex >= 0) {
                    progressed = true
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    val size = if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0) else -1
                    val sampleTime = extractor.sampleTime
                    if (size < 0 || sampleTime < 0L || sampleTime > endUs) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        // No input codec-config flag mapping: android.media.MediaExtractor exposes
                        // no SAMPLE_FLAG_CODEC_CONFIG constant at all (verified against AOSP: only
                        // SAMPLE_FLAG_SYNC=1, SAMPLE_FLAG_ENCRYPTED=2, SAMPLE_FLAG_PARTIAL_FRAME=4),
                        // and container CSD reaches the decoder via the track format's csd-* buffers.
                        codec.queueInputBuffer(inputIndex, 0, size, sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (outputIndex >= 0) {
                progressed = true
                val outputBuffer = codec.getOutputBuffer(outputIndex)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (outputBuffer != null && info.size > 0 && !isConfig) {
                    outputBuffer.position(info.offset)
                    outputBuffer.limit(info.offset + info.size)
                    val reachedEnd = consumeBuffer(
                        outputBuffer, info.presentationTimeUs, sampleRate, channels, encoding,
                        startUs, endUs, resampler, accumulator
                    )
                    if (reachedEnd) outputDone = true
                }
                codec.releaseOutputBuffer(outputIndex, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                progressed = true
                val outFormat = codec.outputFormat
                sampleRate = intOr(outFormat, MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
                channels = intOr(outFormat, MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
                val reported = intOr(outFormat, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                encoding = if (reported == AudioFormat.ENCODING_PCM_FLOAT) {
                    AudioFormat.ENCODING_PCM_FLOAT
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                if (sampleRate != resampler.sourceRate) {
                    resampler = LinearResampler(sampleRate)
                }
            }

            if (progressed) {
                idleSpins = 0
            } else {
                idleSpins++
                if (idleSpins > MAX_IDLE_SPINS) break
            }
        }
    }

    private fun consumeBuffer(
        buffer: ByteBuffer,
        presentationUs: Long,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        startUs: Long,
        endUs: Long,
        resampler: LinearResampler,
        out: ShortAccumulator
    ): Boolean {
        val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
        val frameBytes = (if (isFloat) 4 else 2) * channels
        val frameCount = buffer.remaining() / frameBytes
        if (frameCount <= 0) return false

        val firstFrame = if (presentationUs < startUs) {
            (((startUs - presentationUs) * sampleRate) / 1_000_000L).coerceAtMost(frameCount.toLong()).toInt()
        } else {
            0
        }
        var lastFrameExclusive = frameCount
        var reachedEnd = false
        if (endUs != Long.MAX_VALUE) {
            val framesUntilEnd = ((endUs - presentationUs) * sampleRate) / 1_000_000L
            if (framesUntilEnd <= 0L) return true
            if (framesUntilEnd < frameCount.toLong()) {
                lastFrameExclusive = framesUntilEnd.toInt()
                reachedEnd = true
            }
        }

        val ordered = buffer.slice().order(ByteOrder.nativeOrder())
        if (isFloat) {
            val samples = ordered.asFloatBuffer()
            for (frame in firstFrame until lastFrameExclusive) {
                val base = frame * channels
                var sum = 0f
                for (channel in 0 until channels) {
                    val sample = samples.get(base + channel)
                    if (sample.isFinite()) sum += sample
                }
                resampler.push(sum / channels * 32768f, out)
                if (out.isFull) break
            }
        } else {
            val samples = ordered.asShortBuffer()
            for (frame in firstFrame until lastFrameExclusive) {
                val base = frame * channels
                var sum = 0f
                for (channel in 0 until channels) {
                    sum += samples.get(base + channel).toFloat()
                }
                resampler.push(sum / channels, out)
                if (out.isFull) break
            }
        }
        return reachedEnd
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_IDLE_SPINS = 300
        // 30 minutes of 16 kHz mono PCM (~55 MB) caps memory on very long clips.
        const val MAX_OUTPUT_SAMPLES = 16_000 * 60 * 30
    }
}
