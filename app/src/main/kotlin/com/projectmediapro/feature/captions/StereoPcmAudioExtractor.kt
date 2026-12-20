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

/**
 * Planar stereo float32 PCM buffer normalized to [-1f, 1f], sized for native Spleeter 2-stems
 * vocal separation (44.1 kHz) and downstream 16 kHz mono VAD / alignment / ASR.
 */
data class StereoAudioBuffer(
    val left: FloatArray,
    val right: FloatArray,
    val sampleRateHz: Int,
) {
    val frameCount: Int get() = min(left.size, right.size)
    val isEmpty: Boolean get() = frameCount <= 0 || sampleRateHz <= 0
    val durationSec: Double get() = if (sampleRateHz > 0) frameCount.toDouble() / sampleRateHz else 0.0
    val durationUs: Long get() = if (sampleRateHz > 0) (frameCount.toLong() * 1_000_000L) / sampleRateHz else 0L

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StereoAudioBuffer) return false
        return sampleRateHz == other.sampleRateHz &&
            left.contentEquals(other.left) &&
            right.contentEquals(other.right)
    }

    override fun hashCode(): Int {
        var result = left.contentHashCode()
        result = 31 * result + right.contentHashCode()
        result = 31 * result + sampleRateHz
        return result
    }

    companion object {
        val EMPTY = StereoAudioBuffer(FloatArray(0), FloatArray(0), 44_100)
    }
}

interface StereoPcmAudioExtractor {
    fun extractStereo44k(mediaFile: File, trimStartMs: Long = 0L, trimEndMs: Long = 0L): StereoAudioBuffer
}

object StereoPcmResampler {
    const val TARGET_MONO_RATE_HZ = 16_000

    /**
     * Downmixes planar stereo float32 audio to 16 kHz mono float32 with linear interpolation
     * and NaN/Inf clamping so downstream VAD/MFA/CTC engines never receive non-finite samples.
     */
    fun downmixToMono16k(
        left: FloatArray,
        right: FloatArray,
        sourceSampleRateHz: Int,
    ): FloatArray {
        val srcFrames = min(left.size, right.size)
        if (srcFrames <= 0 || sourceSampleRateHz <= 0) return FloatArray(0)

        if (sourceSampleRateHz == TARGET_MONO_RATE_HZ) {
            val out = FloatArray(srcFrames)
            for (i in 0 until srcFrames) {
                val mixed = (left[i] + right[i]) * 0.5f
                out[i] = if (mixed.isFinite()) mixed.coerceIn(-1f, 1f) else 0f
            }
            return out
        }

        val outFrames = max(
            1,
            ((srcFrames.toLong() * TARGET_MONO_RATE_HZ) / sourceSampleRateHz).toInt(),
        )
        val out = FloatArray(outFrames)
        val step = sourceSampleRateHz.toDouble() / TARGET_MONO_RATE_HZ.toDouble()
        for (i in 0 until outFrames) {
            val pos = i * step
            val idx0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = min(idx0 + 1, srcFrames - 1)
            val frac = (pos - idx0).toFloat()
            val s0 = (left[idx0] + right[idx0]) * 0.5f
            val s1 = (left[idx1] + right[idx1]) * 0.5f
            val interp = s0 + (s1 - s0) * frac
            out[i] = if (interp.isFinite()) interp.coerceIn(-1f, 1f) else 0f
        }
        return out
    }
}

/**
 * Chunked stereo accumulator with optional disk spooling to eliminate the 1.5x-2x flatten
 * heap spike on 4 GB RAM devices (realme C53). Releases each chunk/spool file as it flattens
 * into the final planar stereo arrays.
 */
internal class StereoFloatAccumulator(
    private val maxFrames: Int,
    private val spoolDirectory: File? = null,
    private val inMemoryThresholdFrames: Int = DEFAULT_SPOOL_THRESHOLD_FRAMES,
) : Closeable {
    private val chunkCapacity = min(maxFrames, CHUNK_SIZE).coerceAtLeast(1)
    private val leftChunks = ArrayList<FloatArray>()
    private val rightChunks = ArrayList<FloatArray>()
    private var activeLeft = FloatArray(chunkCapacity)
    private var activeRight = FloatArray(chunkCapacity)
    private var activeOffset = 0
    private var spooledFrames = 0
    private var leftSpoolFile: File? = null
    private var rightSpoolFile: File? = null
    private var leftSpoolOut: FileOutputStream? = null
    private var rightSpoolOut: FileOutputStream? = null
    private var spoolFailed = false
    private var closed = false

    var size: Int = 0
        private set

    val isFull: Boolean
        get() = closed || size >= maxFrames

    fun add(l: Float, r: Float) {
        if (closed || size >= maxFrames) return
        if (activeOffset == activeLeft.size) {
            leftChunks.add(activeLeft)
            rightChunks.add(activeRight)
            activeLeft = FloatArray(chunkCapacity)
            activeRight = FloatArray(chunkCapacity)
            activeOffset = 0
            maybeSpoolChunksToDisk()
        }
        activeLeft[activeOffset] = if (l.isFinite()) l.coerceIn(-1f, 1f) else 0f
        activeRight[activeOffset] = if (r.isFinite()) r.coerceIn(-1f, 1f) else 0f
        activeOffset++
        size++
    }

    fun toStereoBuffer(sampleRateHz: Int): StereoAudioBuffer {
        try {
            if (closed || size == 0) return StereoAudioBuffer.EMPTY
            closeSpoolWritersQuietly()
            val outLeft = FloatArray(size)
            var pos = 0
            val lFile = leftSpoolFile
            if (lFile != null && spooledFrames > 0) {
                pos = readSpooledFloats(lFile, outLeft, spooledFrames)
                lFile.delete()
                leftSpoolFile = null
            }
            for (i in leftChunks.indices) {
                val chunk = leftChunks[i]
                System.arraycopy(chunk, 0, outLeft, pos, chunk.size)
                pos += chunk.size
                leftChunks[i] = EMPTY_FLOAT
            }
            if (activeOffset > 0) {
                System.arraycopy(activeLeft, 0, outLeft, pos, activeOffset)
            }
            leftChunks.clear()
            activeLeft = EMPTY_FLOAT

            val outRight = FloatArray(size)
            pos = 0
            val rFile = rightSpoolFile
            if (rFile != null && spooledFrames > 0) {
                pos = readSpooledFloats(rFile, outRight, spooledFrames)
                rFile.delete()
                rightSpoolFile = null
            }
            for (i in rightChunks.indices) {
                val chunk = rightChunks[i]
                System.arraycopy(chunk, 0, outRight, pos, chunk.size)
                pos += chunk.size
                rightChunks[i] = EMPTY_FLOAT
            }
            if (activeOffset > 0) {
                System.arraycopy(activeRight, 0, outRight, pos, activeOffset)
            }
            return StereoAudioBuffer(outLeft, outRight, sampleRateHz)
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        closeSpoolWritersQuietly()
        leftSpoolFile?.let { if (it.exists()) it.delete() }
        leftSpoolFile = null
        rightSpoolFile?.let { if (it.exists()) it.delete() }
        rightSpoolFile = null
        leftChunks.clear()
        rightChunks.clear()
        activeLeft = EMPTY_FLOAT
        activeRight = EMPTY_FLOAT
        activeOffset = 0
        spooledFrames = 0
        size = 0
    }

    private fun closeSpoolWritersQuietly() {
        val lWriter = leftSpoolOut
        leftSpoolOut = null
        if (lWriter != null) {
            try {
                lWriter.close()
            } catch (_: IOException) {
                // Best-effort close.
            }
        }
        val rWriter = rightSpoolOut
        rightSpoolOut = null
        if (rWriter != null) {
            try {
                rWriter.close()
            } catch (_: IOException) {
                // Best-effort close.
            }
        }
    }

    private fun maybeSpoolChunksToDisk() {
        if (spoolDirectory == null || spoolFailed) return
        if (spooledFrames == 0 && size < inMemoryThresholdFrames) return
        if (leftChunks.isEmpty()) return
        try {
            ensureSpoolWriters(spoolDirectory)
            val lWriter = leftSpoolOut ?: return
            val rWriter = rightSpoolOut ?: return
            val byteBuf = ByteBuffer.allocate(chunkCapacity * 4).order(ByteOrder.LITTLE_ENDIAN)
            var flushedCount = 0
            try {
                for (i in leftChunks.indices) {
                    val lChunk = leftChunks[i]
                    val rChunk = rightChunks[i]
                    byteBuf.clear()
                    byteBuf.asFloatBuffer().put(lChunk)
                    lWriter.write(byteBuf.array(), 0, lChunk.size * 4)
                    byteBuf.clear()
                    byteBuf.asFloatBuffer().put(rChunk)
                    rWriter.write(byteBuf.array(), 0, rChunk.size * 4)
                    spooledFrames += lChunk.size
                    flushedCount++
                }
            } finally {
                if (flushedCount == leftChunks.size) {
                    leftChunks.clear()
                    rightChunks.clear()
                } else if (flushedCount > 0) {
                    leftChunks.subList(0, flushedCount).clear()
                    rightChunks.subList(0, flushedCount).clear()
                }
            }
        } catch (_: IOException) {
            // Disk full or unavailable: close writers and keep remaining chunks in memory.
            spoolFailed = true
            closeSpoolWritersQuietly()
        }
    }

    private fun ensureSpoolWriters(dir: File) {
        if (leftSpoolOut != null && rightSpoolOut != null) return
        if (!dir.exists()) dir.mkdirs()
        sweepStaleSpoolFiles(dir, "pmp_stereo_")
        var lFile: File? = null
        var rFile: File? = null
        var lOut: FileOutputStream? = null
        var rOut: FileOutputStream? = null
        try {
            lFile = File.createTempFile("pmp_stereo_l_", ".pcm", dir)
            rFile = File.createTempFile("pmp_stereo_r_", ".pcm", dir)
            lOut = FileOutputStream(lFile)
            rOut = FileOutputStream(rFile)
            leftSpoolFile = lFile
            rightSpoolFile = rFile
            leftSpoolOut = lOut
            rightSpoolOut = rOut
        } catch (t: Throwable) {
            try { lOut?.close() } catch (_: IOException) {}
            try { rOut?.close() } catch (_: IOException) {}
            lFile?.let { if (it.exists()) it.delete() }
            rFile?.let { if (it.exists()) it.delete() }
            throw t
        }
    }

    private fun readSpooledFloats(file: File, dest: FloatArray, frameCount: Int): Int {
        var pos = 0
        val ioFloats = min(CHUNK_SIZE, frameCount).coerceAtLeast(1)
        val rawBytes = ByteArray(ioFloats * 4)
        val byteBuf = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        val floatBuf = byteBuf.asFloatBuffer()
        DataInputStream(FileInputStream(file)).use { input ->
            while (pos < frameCount) {
                val batch = min(ioFloats, frameCount - pos)
                input.readFully(rawBytes, 0, batch * 4)
                floatBuf.clear()
                floatBuf.get(dest, pos, batch)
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
        const val DEFAULT_SPOOL_THRESHOLD_FRAMES = 524_288 // ~4 MB stereo float32
        private const val STALE_SPOOL_AGE_MS = 60L * 60_000L
        private val EMPTY_FLOAT = FloatArray(0)
    }
}

private class StereoLinearResampler(
    val sourceRate: Int,
    private val targetRate: Int = TARGET_STEREO_RATE_HZ,
) {
    private val step = sourceRate.toDouble() / targetRate.toDouble()
    private var nextPos = 0.0
    private var index = 0L
    private var prevL = 0f
    private var prevR = 0f
    private var hasPrev = false

    fun push(l: Float, r: Float, out: StereoFloatAccumulator) {
        if (!hasPrev) {
            prevL = l
            prevR = r
            hasPrev = true
            index = 0L
            while (nextPos <= 0.0 && !out.isFull) {
                out.add(prevL, prevR)
                nextPos += step
            }
            return
        }
        val currIndex = index + 1L
        while (nextPos <= currIndex.toDouble() && !out.isFull) {
            val frac = (nextPos - index.toDouble()).toFloat()
            out.add(prevL + (l - prevL) * frac, prevR + (r - prevR) * frac)
            nextPos += step
        }
        prevL = l
        prevR = r
        index = currIndex
    }

    companion object {
        const val TARGET_STEREO_RATE_HZ = 44_100
    }
}

/**
 * Decodes local audio/video files via Android MediaCodec to 44.1 kHz planar float32 stereo PCM
 * for native Spleeter 2-stems vocal separation. Capped at 5 minutes (~105 MB) to stay safely
 * within standard ART heap limits on 4 GB RAM devices (realme C53).
 */
class MediaCodecStereoPcmAudioExtractor(
    private val spoolDirectory: File? = null,
) : StereoPcmAudioExtractor {

    override fun extractStereo44k(
        mediaFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
    ): StereoAudioBuffer {
        if (!mediaFile.isFile) return StereoAudioBuffer.EMPTY
        // Contract aligned with the mono PcmAudioExtractor: trimEndMs <= trimStartMs (or <= 0)
        // means "until the end of the media" — never a hard EMPTY rejection (which aborted the
        // whole separation pipeline with "empty_audio" where the mono path would still process).
        val startUs = max(0L, trimStartMs) * 1000L
        val endUs = if (trimEndMs > trimStartMs) trimEndMs * 1000L else Long.MAX_VALUE

        return StereoFloatAccumulator(MAX_OUTPUT_FRAMES, spoolDirectory = spoolDirectory).use { accumulator ->
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(mediaFile.absolutePath)
                val trackIndex = findAudioTrack(extractor)
                if (trackIndex >= 0) {
                    val format = extractor.getTrackFormat(trackIndex)
                    val mime = format.getString(MediaFormat.KEY_MIME)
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
            } catch (_: IOException) {
                // Return partial PCM decoded so far.
            } catch (_: IllegalArgumentException) {
                // Unsupported container/codec parameters.
            } catch (_: IllegalStateException) {
                // Codec failure mid-stream.
            } finally {
                val activeCodec = codec
                if (activeCodec != null) {
                    runCatching { activeCodec.stop() }
                    runCatching { activeCodec.release() }
                }
                runCatching { extractor.release() }
            }
            try {
                accumulator.toStereoBuffer(StereoLinearResampler.TARGET_STEREO_RATE_HZ)
            } catch (_: IOException) {
                StereoAudioBuffer.EMPTY
            } catch (_: OutOfMemoryError) {
                StereoAudioBuffer.EMPTY
            }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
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
        accumulator: StereoFloatAccumulator,
    ) {
        var sampleRate = intOr(trackFormat, MediaFormat.KEY_SAMPLE_RATE, 44_100).coerceAtLeast(1)
        var channels = intOr(trackFormat, MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var resampler = StereoLinearResampler(sampleRate)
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
                        startUs, endUs, resampler, accumulator,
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
                    resampler = StereoLinearResampler(sampleRate)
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
        resampler: StereoLinearResampler,
        out: StereoFloatAccumulator,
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
                val l = samples.get(base)
                val r = if (channels >= 2) samples.get(base + 1) else l
                resampler.push(l, r, out)
                if (out.isFull) break
            }
        } else {
            val samples = ordered.asShortBuffer()
            for (frame in firstFrame until lastFrameExclusive) {
                val base = frame * channels
                val l = samples.get(base) / 32768f
                val r = if (channels >= 2) samples.get(base + 1) / 32768f else l
                resampler.push(l, r, out)
                if (out.isFull) break
            }
        }
        return reachedEnd
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_IDLE_SPINS = 300
        // 5 minutes of 44.1 kHz stereo float32 (~105 MB) stays safely below 4 GB ART heap limits.
        const val MAX_OUTPUT_FRAMES = 44_100 * 60 * 5
    }
}
