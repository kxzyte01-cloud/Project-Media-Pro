package com.projectmediapro.app.data.media

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.data.project.BackupArchiveIo
import com.projectmediapro.feature.captions.MotionLyricSpecCodec
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class InstalledMotionLyricPack(
    val packJsonPath: String,
    val displayName: String,
)

/**
 * Offline storage and safe importer for user-imported 2D Motion Lyric Packs
 * (either a `.zip` containing `motion.json` + optional `fonts/` TTF/OTF and `textures/` PNG/WebP assets,
 * or a standalone `.json` file). Enforces ZIP-slip validation, strict entry/byte caps,
 * schema validation, and full rollback on corrupt archives.
 */
class MotionLyricPackStorage(
    private val packsDirectory: File,
) {
    fun listInstalledPacks(): List<InstalledMotionLyricPack> {
        if (!packsDirectory.isDirectory) return emptyList()
        val dirs = packsDirectory.listFiles { f -> f.isDirectory }?.sortedBy { it.name }.orEmpty()
        val out = ArrayList<InstalledMotionLyricPack>(dirs.size)
        for (dir in dirs) {
            val jsonFile = File(dir, MOTION_JSON_ENTRY)
            if (!jsonFile.isFile || jsonFile.length() > MAX_JSON_BYTES) continue
            val spec = runCatching { MotionLyricSpecCodec.parse(jsonFile.readText(Charsets.UTF_8)) }.getOrNull()
                ?: continue
            out.add(
                InstalledMotionLyricPack(
                    packJsonPath = jsonFile.absolutePath,
                    displayName = spec.name.trim().ifBlank { dir.name }.take(32),
                ),
            )
        }
        return out
    }

    fun deletePack(packJsonFile: File): Boolean = runCatching {
        val rootPrefix = packsDirectory.canonicalPath.let {
            if (it.endsWith(File.separator)) it else "$it${File.separator}"
        }
        val packDir = packJsonFile.parentFile ?: return@runCatching false
        if (packDir.canonicalPath.startsWith(rootPrefix) && packDir.isDirectory) {
            packDir.deleteRecursively()
        } else {
            false
        }
    }.getOrDefault(false)

    @Throws(IOException::class)
    suspend fun importPackFromUri(
        context: Context,
        sourceUriString: String,
    ): InstalledMotionLyricPack = withContext(Dispatchers.IO) {
        AtomicFileStore.ensureDirectory(packsDirectory, "motion lyric packs")
        val uri = Uri.parse(sourceUriString)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw IOException("Only content:// URIs are supported")
        }

        val packDir = File(packsDirectory, "pack_${UUID.randomUUID()}")
        AtomicFileStore.ensureDirectory(packDir, "motion lyric pack")
        try {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                coroutineContext.ensureActive()
                BackupArchiveIo.readBounded(stream, MAX_PACK_BYTES)
            } ?: throw IOException("Could not open selected motion pack")

            if (rawBytes.size >= 2 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
                extractZipPack(rawBytes, packDir)
            } else {
                if (rawBytes.size.toLong() > MAX_JSON_BYTES) {
                    throw IOException("Motion JSON exceeds maximum size ($MAX_JSON_BYTES bytes)")
                }
                val text = rawBytes.toString(Charsets.UTF_8)
                MotionLyricSpecCodec.parse(text)
                // fsync + atomic replace so a crash mid-write can never leave a truncated
                // motion.json inside pack_<uuid>/ (same invariant as every sibling store).
                AtomicFileStore.writeBytesAtomically(
                    directory = packDir,
                    targetFile = File(packDir, MOTION_JSON_ENTRY),
                    tempPrefix = "motion",
                    bytes = rawBytes,
                    failureMessage = "Failed to persist motion lyric pack",
                )
            }

            val jsonFile = File(packDir, MOTION_JSON_ENTRY)
            if (!jsonFile.isFile) {
                throw IOException("Motion pack is missing $MOTION_JSON_ENTRY")
            }
            val parsed = MotionLyricSpecCodec.parse(jsonFile.readText(Charsets.UTF_8))
            InstalledMotionLyricPack(
                packJsonPath = jsonFile.absolutePath,
                displayName = parsed.name.trim().ifBlank { "Custom Motion" }.take(32),
            )
        } catch (cancelled: CancellationException) {
            packDir.deleteRecursively()
            throw cancelled
        } catch (io: IOException) {
            packDir.deleteRecursively()
            throw io
        } catch (error: Exception) {
            packDir.deleteRecursively()
            throw IOException("Invalid or corrupted motion lyric pack", error)
        }
    }

    private fun extractZipPack(zipBytes: ByteArray, packDir: File) {
        val canonicalRoot = packDir.canonicalPath.let {
            if (it.endsWith(File.separator)) it else "$it${File.separator}"
        }
        var totalBytes = 0L
        var entries = 0
        var hasMotionJson = false
        ZipInputStream(zipBytes.inputStream()).use { zipIn ->
            while (true) {
                val entry = zipIn.nextEntry ?: break
                entries++
                if (entries > MAX_ENTRIES) {
                    throw IOException("Motion pack exceeds maximum entry limit ($MAX_ENTRIES)")
                }
                val entryName = entry.name
                if (!BackupArchiveIo.isSafeEntryName(entryName, allowTrailingSlash = entry.isDirectory)) {
                    throw IOException("Unsafe path in motion pack: $entryName")
                }
                if (entry.isDirectory) {
                    zipIn.closeEntry()
                    continue
                }
                val allowed = entryName == MOTION_JSON_ENTRY ||
                    (entryName.startsWith("fonts/") && hasExtension(entryName, ".ttf", ".otf")) ||
                    (entryName.startsWith("textures/") && hasExtension(entryName, ".png", ".webp"))
                if (!allowed) {
                    throw IOException("Unexpected entry in motion pack: $entryName")
                }
                val dest = File(packDir, entryName)
                if (!dest.canonicalPath.startsWith(canonicalRoot)) {
                    throw IOException("Blocked zip-slip entry: $entryName")
                }
                dest.parentFile?.mkdirs()
                val limit = if (entryName == MOTION_JSON_ENTRY) {
                    minOf(MAX_JSON_BYTES, MAX_PACK_BYTES - totalBytes)
                } else {
                    MAX_PACK_BYTES - totalBytes
                }
                val written = BackupArchiveIo.writeFileBounded(zipIn, dest, limit)
                totalBytes += written
                if (entryName == MOTION_JSON_ENTRY) {
                    hasMotionJson = true
                }
                zipIn.closeEntry()
            }
        }
        if (!hasMotionJson) {
            throw IOException("Motion pack ZIP is missing $MOTION_JSON_ENTRY")
        }
    }

    companion object {
        const val MOTION_JSON_ENTRY = "motion.json"
        private const val MAX_JSON_BYTES = 512L * 1024L
        private const val MAX_PACK_BYTES = 25L * 1024L * 1024L
        private const val MAX_ENTRIES = 16

        /** Strict media extension allowlist matching the documented pack contract (fonts/, textures/). */
        private fun hasExtension(entryName: String, vararg extensions: String): Boolean {
            val lowercase = entryName.substringAfterLast('/', "").lowercase()
            return extensions.any { lowercase.endsWith(it) }
        }
    }
}
