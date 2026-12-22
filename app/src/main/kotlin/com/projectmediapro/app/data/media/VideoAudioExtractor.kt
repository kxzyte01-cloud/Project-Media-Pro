package com.projectmediapro.app.data.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.data.export.requireEnoughSpace
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ExtractedAudioResult(
    val durationMs: Long,
)

interface VideoAudioExtractor {
    /** Returns the lossless container extension ("webm" for Opus/Vorbis, "m4a" otherwise). */
    fun preferredOutputExtension(videoFile: File): String = "m4a"

    @Throws(IOException::class)
    suspend fun extractAudio(
        videoFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        outputFile: File,
    ): ExtractedAudioResult
}

class AndroidVideoAudioExtractor : VideoAudioExtractor {

    override fun preferredOutputExtension(videoFile: File): String {
        if (!videoFile.isFile) return "m4a"
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(videoFile.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime == "audio/opus" || mime == "audio/vorbis") return "webm"
                if (mime.startsWith("audio/")) return "m4a"
            }
            "m4a"
        } catch (_: Exception) {
            "m4a"
        } finally {
            runCatching { extractor.release() }
        }
    }

    override suspend fun extractAudio(
        videoFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        outputFile: File,
    ): ExtractedAudioResult = withContext(Dispatchers.IO) {
        if (!videoFile.isFile) throw IOException("Source video file not found")
        outputFile.parentFile?.let { AtomicFileStore.ensureDirectory(it, "extracted audio") }
        requireEnoughSpace(
            directory = outputFile.parentFile ?: outputFile,
            estimatedWriteBytes = MIN_EXTRACTED_AUDIO_WRITE_BYTES,
            operationName = "audio extraction",
        )

        val extractor = MediaExtractor()
        val preExistingOutput = outputFile.exists()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var completed = false
        try {
            extractor.setDataSource(videoFile.absolutePath)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = index
                    audioFormat = format
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) {
                throw IOException("Video clip does not contain an audio track")
            }

            extractor.selectTrack(audioTrackIndex)
            val startUs = trimStartMs.coerceAtLeast(0L) * MICROS_PER_MS
            val endUs = if (trimEndMs > trimStartMs) trimEndMs * MICROS_PER_MS else -1L
            if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val maxInputSize = runCatching {
                audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            }.getOrDefault(DEFAULT_BUFFER_SIZE_BYTES).coerceIn(MIN_BUFFER_SIZE_BYTES, MAX_BUFFER_SIZE_BYTES)
            val buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()

            val audioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
            val targetIsM4a = outputFile.extension.equals("m4a", ignoreCase = true) ||
                outputFile.extension.equals("mp4", ignoreCase = true)
            val muxerFormat = when (audioMime) {
                "audio/opus", "audio/vorbis" -> {
                    if (targetIsM4a) {
                        throw IOException("Cannot losslessly mux $audioMime audio into an .m4a container")
                    }
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                }
                "audio/mp4a-latm", "audio/3gpp", "audio/amr-wb" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                else -> throw IOException("Unsupported audio codec for lossless extraction: $audioMime")
            }
            val partFile = File(outputFile.parentFile, "${outputFile.name}.part")
            val activeMuxer = MediaMuxer(partFile.absolutePath, muxerFormat)
            muxer = activeMuxer
            val muxerTrackIndex = activeMuxer.addTrack(audioFormat)
            activeMuxer.start()
            muxerStarted = true

            var firstSampleUs = -1L
            var lastSampleUs = -1L
            var prevSampleUs = -1L
            var lastDeltaUs = 0L
            var sampleCount = 0

            while (true) {
                coroutineContext.ensureActive()
                bufferInfo.offset = 0
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val sampleTimeUs = extractor.sampleTime
                if (endUs > 0L && sampleTimeUs >= endUs) break
                if (sampleTimeUs >= startUs) {
                    if (firstSampleUs < 0L) firstSampleUs = sampleTimeUs
                    if (prevSampleUs >= 0L) lastDeltaUs = (sampleTimeUs - prevSampleUs).coerceAtLeast(0L)
                    prevSampleUs = sampleTimeUs
                    lastSampleUs = sampleTimeUs
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = (sampleTimeUs - firstSampleUs).coerceAtLeast(0L)
                    val isSyncFrame = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    bufferInfo.flags = if (isSyncFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    activeMuxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                    sampleCount++
                }
                if (!extractor.advance()) break
            }

            if (sampleCount == 0) throw IOException("No audio samples were extracted from this video clip")

            // Include the LAST sample's own duration (approximated by the measured inter-sample
            // delta of the codec's constant frame cadence) so the reported duration is not one
            // frame (~21-40 ms) shorter than the audio actually muxed into the output file.
            val measuredDurationMs = if (lastSampleUs > firstSampleUs || lastDeltaUs > 0L) {
                val spanUs = (lastSampleUs - firstSampleUs) + lastDeltaUs
                val cappedSpanUs = if (endUs > 0L && endUs > firstSampleUs) {
                    spanUs.coerceAtMost(endUs - firstSampleUs)
                } else {
                    spanUs
                }
                cappedSpanUs / MICROS_PER_MS
            } else if (endUs > startUs) {
                (endUs - startUs) / MICROS_PER_MS
            } else {
                val trackDurationUs = runCatching { audioFormat.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                (trackDurationUs / MICROS_PER_MS).coerceAtLeast(0L)
            }

            if (muxerStarted) {
                activeMuxer.stop()
                muxerStarted = false
            }
            activeMuxer.release()
            muxer = null
            AtomicFileStore.atomicMove(partFile, outputFile)
            completed = true
            ExtractedAudioResult(durationMs = measuredDurationMs.coerceAtLeast(1L))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            throw error
        } catch (error: RuntimeException) {
            throw IOException("Failed to extract audio from video", error)
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (!completed) {
                runCatching { File(outputFile.parentFile, "${outputFile.name}.part").delete() }
                if (!preExistingOutput) {
                    runCatching { outputFile.delete() }
                }
            } else if (!outputFile.exists() || outputFile.length() == 0L) {
                runCatching { outputFile.delete() }
            }
        }
    }

    companion object {
        private const val MICROS_PER_MS = 1_000L
        private const val MIN_EXTRACTED_AUDIO_WRITE_BYTES = 8L * 1024L * 1024L
        private const val MIN_BUFFER_SIZE_BYTES = 64 * 1024
        private const val DEFAULT_BUFFER_SIZE_BYTES = 256 * 1024
        private const val MAX_BUFFER_SIZE_BYTES = 2 * 1024 * 1024
    }
}
