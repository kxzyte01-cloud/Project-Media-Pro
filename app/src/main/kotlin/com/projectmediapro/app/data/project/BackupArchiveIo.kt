package com.projectmediapro.app.data.project

import java.io.ByteArrayOutputStream
import com.projectmediapro.app.data.AtomicFileStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.io.OutputStream

internal object BackupArchiveIo {
    private const val BUFFER_BYTES = 64 * 1024

    fun isSafeEntryName(name: String, allowTrailingSlash: Boolean = false): Boolean {
        if (name.isEmpty() || name.length > 255) return false
        if (name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return false
        val normalized = if (allowTrailingSlash && name.endsWith("/")) name.dropLast(1) else name
        if (normalized.isEmpty()) return false
        val segments = normalized.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }




    fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > maxBytes - total) throw IOException("Archive entry exceeds maximum allowed size")
            total += read
            output.write(buffer, 0, read)
        }
        return total
    }

    fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        copyBounded(input, out, maxBytes)
        return out.toByteArray()
    }

    fun writeFileBounded(input: InputStream, target: File, maxBytes: Long): Long {
        val parent = target.parentFile
            ?: throw IOException("Target file has no parent directory: ${target.name}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Could not create directory: ${parent.absolutePath}")
        }
        var written = 0L
        val temp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { out ->
                written = copyBounded(input, out, maxBytes)
                out.flush()
                out.fd.sync()
            }
            AtomicFileStore.atomicMove(temp, target)
            return written
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
