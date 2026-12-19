package com.projectmediapro.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal object AtomicFileStore {

    suspend fun <T> runOnIo(
        ioDispatcher: CoroutineDispatcher,
        accessDeniedMessage: String,
        block: suspend () -> T,
    ): T = withContext(ioDispatcher) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (denied: SecurityException) {
            throw IOException(accessDeniedMessage, denied)
        }
    }

    fun ensureDirectory(directory: File, label: String) {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create $label directory: ${directory.absolutePath}")
        }
        if (!directory.isDirectory) {
            throw IOException("$label path is not a directory: ${directory.absolutePath}")
        }
    }

    fun writeUtf8Atomically(
        directory: File,
        targetFile: File,
        tempPrefix: String,
        content: String,
        failureMessage: String,
    ) {
        writeBytesAtomically(directory, targetFile, tempPrefix, content.toByteArray(Charsets.UTF_8), failureMessage)
    }

    fun writeBytesAtomically(
        directory: File,
        targetFile: File,
        tempPrefix: String,
        bytes: ByteArray,
        failureMessage: String,
    ) {
        ensureDirectory(directory, "atomic write")
        val tempFile = File(directory, "$tempPrefix.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tempFile).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            atomicMove(tempFile, targetFile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException(failureMessage, failure)
        } finally {
            deleteQuietly(tempFile)
        }
    }

    fun atomicMove(source: File, target: File) {
        target.parentFile?.let { parent ->
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Could not create destination directory: ${parent.absolutePath}")
            }
        }
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (ignored: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    const val MAX_JSON_READ_BYTES: Long = 16L * 1024L * 1024L

    fun readUtf8OrNull(file: File): String? = try {
        if (file.isFile && file.length() in 0L..MAX_JSON_READ_BYTES) file.readText(Charsets.UTF_8) else null
    } catch (ignored: IOException) {
        null
    } catch (ignored: SecurityException) {
        null
    }

    fun deleteQuietly(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) file.delete()
        } catch (ignored: SecurityException) {
            // Best-effort cleanup.
        }
    }
}
