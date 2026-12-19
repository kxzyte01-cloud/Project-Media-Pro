package com.projectmediapro.app.data.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.projectmediapro.app.playback.effects.BuiltInCubeLutPack
import com.projectmediapro.app.playback.effects.CubeLutData
import com.projectmediapro.app.playback.effects.CubeLutParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

data class StoredCubeLut(
    val id: String,
    val title: String,
    val size: Int,
    val isBuiltIn: Boolean = false,
)

/**
 * Offline app-private storage for imported `.cube` 3D LUTs under `filesDir/luts/` (`.pmplut`)
 * plus the built-in CC0 17^3 studio pack ([BuiltInCubeLutPack]).
 *
 * Supports importing single `.cube` files as well as `.zip` LUT packs (e.g. `gtg-color-grading`)
 * with strict ZIP-slip containment, entry/byte caps, atomic writes, and a bounded 4-entry
 * in-memory LRU cache (`<= 576 KB` total RAM on 4 GB devices).
 */
object CubeLutStorage {

    private const val DIR_NAME = "luts"
    private const val EXT = ".pmplut"
    private const val MAX_CACHED_LUTS = 4
    private const val MAX_STORED_LUTS = 48
    private const val MAX_ZIP_ENTRIES = 64
    private const val MAX_IMPORT_PER_ZIP = 12
    private const val MAX_ZIP_TOTAL_DECOMPRESSED_BYTES = 48L * 1024L * 1024L
    private val SAFE_ID_REGEX = Regex("^[a-z0-9_-]{1,64}$")

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CubeLutData>(MAX_CACHED_LUTS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CubeLutData>?): Boolean =
            size > MAX_CACHED_LUTS
    }

    fun listLuts(context: Context): List<StoredCubeLut> {
        val dir = lutsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) } ?: emptyArray()
        val imported = files.sortedByDescending { it.lastModified() }.mapNotNull { file ->
            val id = file.name.removeSuffix(EXT)
            if (!SAFE_ID_REGEX.matches(id) || BuiltInCubeLutPack.isBuiltInId(id)) return@mapNotNull null
            val header = CubeLutParser.decodeBinaryHeader(file) ?: return@mapNotNull null
            StoredCubeLut(id = id, title = header.first, size = header.second, isBuiltIn = false)
        }
        return imported + BuiltInCubeLutPack.listBuiltIns()
    }

    fun importFromUri(context: Context, uri: Uri): StoredCubeLut =
        importAllFromUri(context, uri).first()

    /**
     * Imports either a single `.cube` file or all `.cube` files inside a `.zip` LUT pack archive.
     */
    fun importAllFromUri(context: Context, uri: Uri): List<StoredCubeLut> {
        val dir = lutsDir(context)
        val existingCount = dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) }?.size ?: 0
        if (existingCount >= MAX_STORED_LUTS) {
            throw IllegalStateException("LUT library limit ($MAX_STORED_LUTS) reached; delete an unused LUT first.")
        }
        val displayName = resolveDisplayName(context, uri)?.trim().orEmpty()
        val rawName = displayName
            .substringBeforeLast('.')
            .trim()
            .ifEmpty { "Custom LUT" }
        val mime = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Unable to open selected LUT file.")

        return stream.use { raw ->
            val buffered = BufferedInputStream(raw, 8192)
            val isZip = isZipArchive(buffered, displayName, mime)
            if (isZip) {
                importZipPack(dir, existingCount, buffered)
            } else {
                val parsed = CubeLutParser.parse(buffered, fallbackTitle = rawName)
                listOf(persistParsedLut(dir, rawName, parsed))
            }
        }
    }

    fun loadLut(context: Context, lutId: String): CubeLutData? {
        if (!SAFE_ID_REGEX.matches(lutId)) return null
        synchronized(cacheLock) {
            cache[lutId]?.let { return it }
        }
        BuiltInCubeLutPack.loadBuiltIn(lutId)?.let { builtIn ->
            synchronized(cacheLock) {
                cache[lutId] = builtIn
            }
            return builtIn
        }
        val dir = lutsDir(context)
        val file = resolveSafeFile(dir, lutId) ?: return null
        if (!file.isFile || file.length() > 512L * 1024L) return null
        val decoded = try {
            CubeLutParser.decodeBinary(file.readBytes())
        } catch (_: Exception) {
            null
        } ?: return null
        synchronized(cacheLock) {
            cache[lutId] = decoded
        }
        return decoded
    }

    fun deleteLut(context: Context, lutId: String): Boolean {
        if (!SAFE_ID_REGEX.matches(lutId) || BuiltInCubeLutPack.isBuiltInId(lutId)) return false
        synchronized(cacheLock) {
            cache.remove(lutId)
        }
        val file = resolveSafeFile(lutsDir(context), lutId) ?: return false
        return file.delete()
    }

    private fun isZipArchive(stream: BufferedInputStream, displayName: String, mime: String?): Boolean {
        stream.mark(4)
        val header = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = stream.read(header, read, 4 - read)
            if (n <= 0) break
            read += n
        }
        stream.reset()
        val hasZipMagic = read == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() || header[2] == 0x05.toByte()) &&
            (header[3] == 0x04.toByte() || header[3] == 0x06.toByte())
        if (hasZipMagic) return true
        return displayName.lowercase(Locale.US).endsWith(".zip") ||
            mime.equals("application/zip", ignoreCase = true) ||
            mime.equals("application/x-zip-compressed", ignoreCase = true)
    }

    private fun importZipPack(
        dir: File,
        existingCount: Int,
        stream: InputStream,
    ): List<StoredCubeLut> {
        val remainingSlots = (MAX_STORED_LUTS - existingCount).coerceAtMost(MAX_IMPORT_PER_ZIP)
        if (remainingSlots <= 0) {
            throw IllegalStateException("LUT library limit ($MAX_STORED_LUTS) reached; delete an unused LUT first.")
        }
        val canonicalDir = dir.canonicalFile
        val staged = mutableListOf<Pair<String, CubeLutData>>()
        var entriesScanned = 0
        var totalDecompressedBytes = 0L
        val skipBuf = ByteArray(8192)

        ZipInputStream(stream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entriesScanned++
                if (entriesScanned > MAX_ZIP_ENTRIES) {
                    throw IllegalArgumentException("LUT archive exceeds maximum entry limit ($MAX_ZIP_ENTRIES).")
                }
                val entryName = entry.name
                val hasParentSegment = entryName.split('/', '\\').any { it == ".." }
                if (entryName.isBlank() ||
                    hasParentSegment ||
                    entryName.startsWith("/") ||
                    entryName.startsWith("\\")
                ) {
                    throw IllegalArgumentException("Unsafe path inside LUT archive.")
                }
                val probeCanonical = File(canonicalDir, entryName).canonicalFile
                if (!probeCanonical.path.startsWith(canonicalDir.path + File.separator)) {
                    throw IllegalArgumentException("Unsafe path inside LUT archive.")
                }
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val leafName = entryName.substringAfterLast('/').substringAfterLast('\\')
                val isCube = !entryName.startsWith("__MACOSX/") &&
                    !leafName.startsWith(".") &&
                    leafName.lowercase(Locale.US).endsWith(".cube")
                if (!isCube) {
                    // Drain skipped entry with strict byte accounting to block disguised zip bombs
                    val remainingBudget = MAX_ZIP_TOTAL_DECOMPRESSED_BYTES - totalDecompressedBytes
                    val skipCap = minOf(2L * 1024L * 1024L, remainingBudget)
                    var skipped = 0L
                    while (true) {
                        val n = zis.read(skipBuf)
                        if (n <= 0) break
                        skipped += n.toLong()
                        if (skipped > skipCap) {
                            throw IllegalArgumentException("LUT archive exceeds maximum decompressed size limit.")
                        }
                    }
                    totalDecompressedBytes += skipped
                    zis.closeEntry()
                    continue
                }
                if (staged.size >= remainingSlots) {
                    break
                }
                val remainingBudget = MAX_ZIP_TOTAL_DECOMPRESSED_BYTES - totalDecompressedBytes
                if (remainingBudget < 1024L) {
                    throw IllegalArgumentException("LUT archive exceeds maximum decompressed size limit.")
                }
                val entryMaxBytes = minOf(CubeLutParser.MAX_CUBE_FILE_BYTES, remainingBudget)
                val countingStream = CountingNonClosingInputStream(zis)
                val fallbackTitle = leafName.substringBeforeLast('.').trim().ifEmpty { "Custom LUT" }
                val parsed = CubeLutParser.parse(
                    input = countingStream,
                    fallbackTitle = fallbackTitle,
                    maxBytes = entryMaxBytes,
                )
                totalDecompressedBytes += countingStream.bytesRead
                if (totalDecompressedBytes > MAX_ZIP_TOTAL_DECOMPRESSED_BYTES) {
                    throw IllegalArgumentException("LUT archive exceeds maximum decompressed size limit.")
                }
                staged.add(fallbackTitle to parsed)
                zis.closeEntry()
            }
        }
        if (staged.isEmpty()) {
            throw IllegalArgumentException("No valid .cube files found inside the selected .zip archive.")
        }
        return staged.map { (title, data) -> persistParsedLut(dir, title, data) }
    }

    private fun persistParsedLut(
        dir: File,
        rawName: String,
        parsed: CubeLutData,
    ): StoredCubeLut {
        val slugBase = rawName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "lut" }
        val id = "${slugBase}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val target = resolveSafeFile(dir, id)
            ?: throw IllegalArgumentException("Invalid LUT identifier.")
        val encoded = CubeLutParser.encodeBinary(parsed)
        val tmp = File(dir, "$id.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(encoded)
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        synchronized(cacheLock) {
            cache[id] = parsed
        }
        return StoredCubeLut(id = id, title = parsed.title, size = parsed.size, isBuiltIn = false)
    }

    private class CountingNonClosingInputStream(input: InputStream) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b != -1) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) bytesRead += n.toLong()
            return n
        }

        override fun close() {
            // Do not close the underlying ZipInputStream; caller closes the entry.
        }
    }

    private fun lutsDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun resolveSafeFile(dir: File, id: String): File? {
        if (!SAFE_ID_REGEX.matches(id)) return null
        val candidate = File(dir, "$id$EXT")
        val canonicalDir = dir.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        return if (canonicalCandidate.parentFile == canonicalDir) canonicalCandidate else null
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
