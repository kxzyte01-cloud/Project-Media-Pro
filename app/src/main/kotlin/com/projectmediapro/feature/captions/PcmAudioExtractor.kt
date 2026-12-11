package com.projectmediapro.feature.captions

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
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

internal class ShortAccumulator(private val maxSamples: Int) {
    private var data = ShortArray(min(maxSamples, 65_536).coerceAtLeast(1))

    var size: Int = 0
        private set

    val isFull: Boolean
        get() = size >= maxSamples

    fun add(value: Short) {
        if (size >= maxSamples) return
        if (size == data.size) {
            val target = min(maxSamples.toLong(), data.size * 2L).toInt()
            data = data.copyOf(max(target, data.size + 1))
        }
        data[size] = value
        size++
    }

    fun toShortArray(): ShortArray = data.copyOf(size)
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

class MediaCodecPcmAudioExtractor : PcmAudioExtractor {

    override fun extractMono16k(mediaFile: File, trimStartMs: Long, trimEndMs: Long): ShortArray {
        if (!mediaFile.isFile) return ShortArray(0)
        val startUs = max(0L, trimStartMs) * 1000L
        val endUs = if (trimEndMs > 0L && trimEndMs > trimStartMs) trimEndMs * 1000L else Long.MAX_VALUE

        val accumulator = ShortAccumulator(MAX_OUTPUT_SAMPLES)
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
            // Unsupported container or codec parameters: return whatever was decoded so far.
        } catch (e: IllegalStateException) {
            // Codec failure mid-stream (includes MediaCodec.CodecException): keep partial PCM.
        } finally {
            val activeCodec = codec
            if (activeCodec != null) {
                try {
                    activeCodec.stop()
                } catch (e: IllegalStateException) {
                    // Codec was never started or already stopped.
                }
                try {
                    activeCodec.release()
                } catch (e: IllegalStateException) {
                    // Already released.
                }
            }
            extractor.release()
        }
        return accumulator.toShortArray()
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
