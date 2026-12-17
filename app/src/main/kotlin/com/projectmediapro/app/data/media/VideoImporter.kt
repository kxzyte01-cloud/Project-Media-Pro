package com.projectmediapro.app.data.media

import com.projectmediapro.app.data.AtomicFileStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

data class ImportedVideo(
    val relativePath: String,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val rotationDegrees: Int = 0,
    val frameRate: Float = 30f,
    val hasAudio: Boolean = true,
    val isStillImage: Boolean = false,
    val displayName: String = "",
)

class VideoImportException(
    val reason: Reason,
    cause: Throwable? = null,
) : Exception(reason.name, cause) {
    enum class Reason {
        UNREADABLE,
        NOT_A_VIDEO,
        NO_SPACE,
        FAILED,
    }
}

interface VideoImporter {
    suspend fun importVideo(
        projectId: String,
        sourceUri: String,
    ): ImportedVideo

    suspend fun importVideo(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedVideo = importVideo(projectId, sourceUri)
}

private const val BUFFER_SIZE_BYTES = 64 * 1024

fun copyStreamAtomically(
    input: InputStream,
    partFile: File,
    finalFile: File,
    onChunk: () -> Unit = {},
    onBytesCopied: (Long) -> Unit = {},
) {
    val finalParent = finalFile.parentFile
    if (finalParent != null) AtomicFileStore.ensureDirectory(finalParent, "media destination")
    val partParent = partFile.parentFile
    if (partParent != null) AtomicFileStore.ensureDirectory(partParent, "media staging")

    var moved = false
    try {
        FileOutputStream(partFile).use { output ->
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            var totalCopied = 0L
            while (true) {
                onChunk()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                onChunk()
                output.write(buffer, 0, read)
                totalCopied += read
                onBytesCopied(totalCopied)
            }
            output.flush()
            output.fd.sync()
        }
        onChunk()
        AtomicFileStore.atomicMove(partFile, finalFile)
        moved = true
    } finally {
        if (!moved && partFile.exists()) {
            partFile.delete()
        }
    }
}
