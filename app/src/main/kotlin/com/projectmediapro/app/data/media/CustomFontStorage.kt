package com.projectmediapro.app.data.media

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.projectmediapro.app.data.AtomicFileStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object FontHeaderValidator {
    fun isValidFontHeader(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        if (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true
        if (b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code) return true
        if (b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code) return true
        if (b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code) return true
        return false
    }

    fun isOpenType(header: ByteArray): Boolean {
        if (header.size < 4) return false
        return (header[0].toInt() and 0xFF) == 'O'.code &&
            (header[1].toInt() and 0xFF) == 'T'.code &&
            (header[2].toInt() and 0xFF) == 'T'.code &&
            (header[3].toInt() and 0xFF) == 'O'.code
    }
}

class CustomFontStorage(
    private val fontsDirectory: File,
) {
    fun listInstalledFonts(): List<File> {
        if (!fontsDirectory.isDirectory) return emptyList()
        return fontsDirectory.listFiles { file ->
            file.isFile && (file.extension.equals("ttf", ignoreCase = true) || file.extension.equals("otf", ignoreCase = true))
        }?.sortedBy { it.name }.orEmpty()
    }

    fun deleteFont(file: File): Boolean = runCatching {
        val rootPrefix = fontsDirectory.canonicalPath.let { if (it.endsWith(File.separator)) it else "$it${File.separator}" }
        if (file.canonicalPath.startsWith(rootPrefix) && file.isFile) file.delete() else false
    }.getOrDefault(false)

    @Throws(IOException::class)
    suspend fun importFontFromUri(
        context: Context,
        sourceUriString: String,
    ): File = withContext(Dispatchers.IO) {
        AtomicFileStore.ensureDirectory(fontsDirectory, "custom fonts")
        val uri = Uri.parse(sourceUriString)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw IOException("Only content:// font URIs are supported")
        }
        val tempFile = File(fontsDirectory, "font_${UUID.randomUUID()}.tmp")
        try {
            val header = ByteArray(4)
            var headerFilled = 0
            var totalBytes = 0L
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open selected font file")
            input.use { stream ->
                FileOutputStream(tempFile).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = stream.read(buf)
                        if (read < 0) break
                        if (headerFilled < 4) {
                            val toCopy = minOf(4 - headerFilled, read)
                            System.arraycopy(buf, 0, header, headerFilled, toCopy)
                            headerFilled += toCopy
                        }
                        totalBytes += read
                        if (totalBytes > MAX_FONT_BYTES) {
                            throw IOException("Font file is larger than 20 MB")
                        }
                        out.write(buf, 0, read)
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            if (headerFilled < 4 || !FontHeaderValidator.isValidFontHeader(header)) {
                throw IOException("Selected file is not a valid .ttf or .otf font")
            }
            val ext = if (FontHeaderValidator.isOpenType(header)) "otf" else "ttf"
            val finalFile = File(fontsDirectory, "custom_${UUID.randomUUID()}.$ext")
            AtomicFileStore.atomicMove(tempFile, finalFile)
            finalFile
        } catch (cancelled: CancellationException) {
            tempFile.delete()
            throw cancelled
        } catch (error: IOException) {
            tempFile.delete()
            throw error
        } catch (error: RuntimeException) {
            tempFile.delete()
            throw IOException("Failed to import font file", error)
        }
    }

    companion object {
        private const val MAX_FONT_BYTES = 20L * 1024L * 1024L
    }
}
