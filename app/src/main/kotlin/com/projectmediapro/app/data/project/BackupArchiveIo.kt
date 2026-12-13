package com.projectmediapro.app.data.project

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal object BackupArchiveIo {
    const val MAX_BACKUP_BYTES: Long = 4L * 1024L * 1024L * 1024L
    const val MAX_JSON_BYTES: Long = 8L * 1024L * 1024L
    const val MAX_ENTRIES: Int = 4096
    private const val BUFFER_BYTES = 64 * 1024

    fun isSafeEntryName(name: String, allowTrailingSlash: Boolean = false): Boolean {
        if (name.isEmpty() || name.length > 255) return false
        if (name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return false
        val normalized = if (allowTrailingSlash && name.endsWith("/")) name.dropLast(1) else name
        if (normalized.isEmpty()) return false
        val segments = normalized.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return toLowerHex(digest.digest())
    }

    fun sha256Hex(bytes: ByteArray): String = toLowerHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun toLowerHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("Archive entry exceeds maximum allowed size")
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
        target.parentFile?.let { parent ->
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Could not create directory: ${parent.absolutePath}")
            }
        }
        var written = 0L
        try {
            FileOutputStream(target).use { out ->
                written = copyBounded(input, out, maxBytes)
                out.flush()
                out.fd.sync()
            }
            return written
        } catch (failure: Exception) {
            if (target.exists()) target.delete()
            throw failure
        }
    }
}
