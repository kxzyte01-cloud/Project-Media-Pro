package com.projectmediapro.app.data.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.data.export.requireEnoughSpace
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface FreezeFrameExtractor {
    @Throws(IOException::class)
    suspend fun extractFrame(
        videoFile: File,
        timeUs: Long,
        outputFile: File,
    )
}

class AndroidFreezeFrameExtractor : FreezeFrameExtractor {

    override suspend fun extractFrame(
        videoFile: File,
        timeUs: Long,
        outputFile: File,
    ) = withContext(Dispatchers.IO) {
        if (!videoFile.isFile) throw IOException("Source video file not found")
        outputFile.parentFile?.let { AtomicFileStore.ensureDirectory(it, "freeze-frame") }
        requireEnoughSpace(
            directory = outputFile.parentFile ?: outputFile,
            estimatedWriteBytes = MIN_FREEZE_FRAME_WRITE_BYTES,
            operationName = "freeze-frame extraction",
        )
        val retriever = MediaMetadataRetriever()
        val partFile = File(outputFile.parentFile, "${outputFile.name}.part")
        var frame: Bitmap? = null
        try {
            retriever.setDataSource(videoFile.absolutePath)
            val clampedTimeUs = timeUs.coerceAtLeast(0L)
            frame = retriever.getFrameAtTime(clampedTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(clampedTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
                ?: throw IOException("Could not decode video frame")
            FileOutputStream(partFile).use { stream ->
                if (!frame.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException("Could not encode freeze-frame PNG")
                }
                stream.flush()
                stream.fd.sync()
            }
            AtomicFileStore.atomicMove(partFile, outputFile)
        } catch (cancelled: CancellationException) {
            partFile.delete()
            outputFile.delete()
            throw cancelled
        } catch (error: IOException) {
            partFile.delete()
            outputFile.delete()
            throw error
        } catch (error: RuntimeException) {
            partFile.delete()
            outputFile.delete()
            throw IOException("Failed to extract freeze frame", error)
        } finally {
            frame?.let { if (!it.isRecycled) it.recycle() }
            runCatching { retriever.release() }
        }
    }

    private companion object {
        // 4K lossless PNG can reach ~10-16 MB; reserve 16 MB plus default 64 MB headroom.
        const val MIN_FREEZE_FRAME_WRITE_BYTES = 16L * 1024L * 1024L
    }
}
