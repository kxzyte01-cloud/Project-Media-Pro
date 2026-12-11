package com.projectmediapro.app.data.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.Project
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Domain exception thrown by [VideoExporter] implementations with user-mappable reasons. */
class VideoExportException(
    val reason: Reason,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason {
        UNSUPPORTED,
        NO_SPACE,
        FAILED,
    }
}

/** Contract for rendering an editable [Project] to a standalone MP4 file. */
interface VideoExporter {
    suspend fun export(
        project: Project,
        mediaStorage: ProjectMediaStorage,
        outputFile: File,
        captionDocument: CaptionDocument? = null,
        onProgress: (Int) -> Unit = {},
    )
}

/** Metadata returned after persisting an exported MP4 to the device gallery. */
data class SavedExport(
    val contentUri: String?,
    val displayName: String,
)

/** Contract for publishing a rendered MP4 to the device gallery or a user-picked SAF URI. */
interface ExportSaver {
    fun saveToGallery(sourceFile: File, projectTitle: String): SavedExport
    fun saveToUri(sourceFile: File, destinationUri: String)
}

/** Builds a clean, filesystem-safe MP4 export filename with a deterministic timestamp. */
fun buildExportFileName(projectTitle: String, epochMs: Long): String {
    val safeTitle = projectTitle
        .trim()
        .replace(Regex("""[^A-Za-z0-9._-]+"""), "_")
        .trim('_')
        .take(40)
        .ifBlank { "ProjectMediaPro" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(epochMs))
    return "${safeTitle}_${stamp}.mp4"
}

/**
 * Android [ExportSaver] using scoped MediaStore (`IS_PENDING` + `RELATIVE_PATH`) on API 29+
 * and clean app-private Movies fallback on API 26–28 (without exposing `file://` URIs that
 * would throw `FileUriExposedException`), plus direct SAF URI copy.
 */
class AndroidExportSaver(
    private val context: Context,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : ExportSaver {

    override fun saveToGallery(sourceFile: File, projectTitle: String): SavedExport {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IOException("Export source file is missing or empty")
        }
        val displayName = buildExportFileName(projectTitle, clockMs())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveViaScopedMediaStore(sourceFile, displayName)
        }
        return saveViaLegacyMoviesDir(sourceFile, displayName)
    }

    override fun saveToUri(sourceFile: File, destinationUri: String) {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IOException("Export source file is missing or empty")
        }
        val parsedUri = Uri.parse(destinationUri)
        val out = context.contentResolver.openOutputStream(parsedUri, "wt")
            ?: throw IOException("Could not open SAF destination URI")
        out.use { outputStream ->
            FileInputStream(sourceFile).use { inputStream ->
                inputStream.copyTo(outputStream, bufferSize = 64 * 1024)
            }
        }
    }

    private fun saveViaScopedMediaStore(sourceFile: File, displayName: String): SavedExport {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ProjectMediaPro")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val itemUri = resolver.insert(collection, values)
            ?: throw IOException("Failed to create MediaStore video entry")
        try {
            val out = resolver.openOutputStream(itemUri, "w")
                ?: throw IOException("Failed to open MediaStore output stream")
            out.use { outputStream ->
                FileInputStream(sourceFile).use { inputStream ->
                    inputStream.copyTo(outputStream, bufferSize = 64 * 1024)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publish = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                if (resolver.update(itemUri, publish, null, null) <= 0) {
                    throw IOException("Failed to publish exported video")
                }
            }
            return SavedExport(contentUri = itemUri.toString(), displayName = displayName)
        } catch (cancelled: CancellationException) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw cancelled
        } catch (err: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw err
        }
    }

    private fun saveViaLegacyMoviesDir(sourceFile: File, displayName: String): SavedExport {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val targetDir = File(baseDir, "ProjectMediaPro").apply { mkdirs() }
        val targetFile = File(targetDir, displayName)
        try {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            // Never return a raw file:// URI on API 26–28 (prevents FileUriExposedException on share).
            return SavedExport(contentUri = null, displayName = displayName)
        } catch (cancelled: CancellationException) {
            runCatching { if (targetFile.exists()) targetFile.delete() }
            throw cancelled
        } catch (err: Exception) {
            runCatching { if (targetFile.exists()) targetFile.delete() }
            throw err
        }
    }
}
