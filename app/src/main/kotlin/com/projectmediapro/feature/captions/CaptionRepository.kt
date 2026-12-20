package com.projectmediapro.feature.captions

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

interface CaptionRepository {
    suspend fun loadCaptions(projectId: String): CaptionDocument?
    suspend fun saveCaptions(document: CaptionDocument)
    suspend fun deleteCaptions(projectId: String)
}

class FileCaptionRepository(private val directory: File) : CaptionRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val mutex = Mutex()

    override suspend fun loadCaptions(projectId: String): CaptionDocument? =
        withContext(Dispatchers.IO) {
            mutex.withLock { readDocument(fileFor(projectId)) }
        }

    override suspend fun saveCaptions(document: CaptionDocument) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val encoded = json.encodeToString(CaptionDocument.serializer(), document)
                writeAtomically(fileFor(document.projectId), encoded)
            }
        }
    }

    override suspend fun deleteCaptions(projectId: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val target = fileFor(projectId)
                deleteQuietly(target)
                deleteQuietly(tempFor(target))
            }
        }
    }

    private fun readDocument(file: File): CaptionDocument? {
        if (!file.isFile) return null
        return try {
            // Bound the read (1 MiB, mirroring LrcCaptionCodec) and strip a UTF-8 BOM so a
            // hand-edited file with a BOM decodes instead of silently vanishing the captions.
            // Manual bounded loop: InputStream.readNBytes(Int) requires API 33 while minSdk = 26.
            val text = file.inputStream().use { input ->
                val limit = MAX_DOCUMENT_BYTES.toInt()
                val buffer = ByteArray(limit + 1)
                var offset = 0
                while (offset < buffer.size) {
                    val read = input.read(buffer, offset, buffer.size - offset)
                    if (read < 0) break
                    offset += read
                }
                if (offset > limit) {
                    throw IOException("Caption document exceeds ${limit} bytes: ${file.name}")
                }
                String(buffer, 0, offset, Charsets.UTF_8).removePrefix("\uFEFF")
            }
            json.decodeFromString(CaptionDocument.serializer(), text)
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    private fun writeAtomically(target: File, content: String) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create caption directory: ${directory.absolutePath}")
        }
        val temp = tempFor(target)
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            moveReplacing(temp, target)
        } finally {
            if (temp.exists()) {
                temp.delete()
            }
        }
    }

    private fun moveReplacing(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun deleteQuietly(file: File) {
        if (file.exists()) {
            file.delete()
        }
    }

    private fun tempFor(target: File): File = File(directory, target.name + ".tmp")

    private fun fileFor(projectId: String): File {
        val safe = UNSAFE_CHARS.replace(projectId.trim(), "_").take(MAX_STEM_LENGTH)
        val stem = if (safe == projectId) {
            safe
        } else {
            val base = safe.ifEmpty { "project" }
            base + "-" + Integer.toHexString(projectId.hashCode())
        }
        return File(directory, "$stem.captions.json")
    }

    private companion object {
        val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")
        const val MAX_STEM_LENGTH = 80
        const val MAX_DOCUMENT_BYTES = 1L shl 20
    }
}
