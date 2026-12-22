package com.projectmediapro.app.data.export

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.Project
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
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
    suspend fun saveToGalleryCancellable(sourceFile: File, projectTitle: String): SavedExport =
        saveToGallery(sourceFile, projectTitle)
    suspend fun saveToUriCancellable(sourceFile: File, destinationUri: String) =
        saveToUri(sourceFile, destinationUri)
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
    context: Context,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : ExportSaver {

    private val appContext = context.applicationContext

    override fun saveToGallery(sourceFile: File, projectTitle: String): SavedExport =
        saveToGalleryInternal(sourceFile, projectTitle) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("Export save cancelled")
            }
        }

    override suspend fun saveToGalleryCancellable(sourceFile: File, projectTitle: String): SavedExport {
        val ctx = coroutineContext
        return saveToGalleryInternal(sourceFile, projectTitle) { ctx.ensureActive() }
    }

    private fun saveToGalleryInternal(
        sourceFile: File,
        projectTitle: String,
        checkActive: () -> Unit,
    ): SavedExport {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IOException("Export source file is missing or empty")
        }
        val displayName = buildExportFileName(projectTitle, clockMs())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveViaScopedMediaStore(sourceFile, displayName, checkActive)
        }
        return saveViaLegacyMoviesDir(sourceFile, displayName, checkActive)
    }

    override fun saveToUri(sourceFile: File, destinationUri: String) =
        saveToUriInternal(sourceFile, destinationUri) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("Export save cancelled")
            }
        }

    override suspend fun saveToUriCancellable(sourceFile: File, destinationUri: String) {
        val ctx = coroutineContext
        saveToUriInternal(sourceFile, destinationUri) { ctx.ensureActive() }
    }

    private fun saveToUriInternal(
        sourceFile: File,
        destinationUri: String,
        checkActive: () -> Unit,
    ) {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IOException("Export source file is missing or empty")
        }
        val parsedUri = Uri.parse(destinationUri)
        if (parsedUri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw IOException("Only content:// destination URIs are supported")
        }
        val out = appContext.contentResolver.openOutputStream(parsedUri, "wt")
            ?: throw IOException("Could not open SAF destination URI")
        out.use { outputStream ->
            FileInputStream(sourceFile).use { inputStream ->
                copyCancellable(inputStream, outputStream, checkActive)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaScopedMediaStore(
        sourceFile: File,
        displayName: String,
        checkActive: () -> Unit,
    ): SavedExport {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ProjectMediaPro")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, values)
            ?: throw IOException("Failed to create MediaStore video entry")
        try {
            val out = resolver.openOutputStream(itemUri, "w")
                ?: throw IOException("Failed to open MediaStore output stream")
            out.use { outputStream ->
                FileInputStream(sourceFile).use { inputStream ->
                    copyCancellable(inputStream, outputStream, checkActive)
                }
            }
            val publish = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            if (resolver.update(itemUri, publish, null, null) <= 0) {
                throw IOException("Failed to publish exported video")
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

    private fun copyCancellable(
        inputStream: FileInputStream,
        outputStream: java.io.OutputStream,
        checkActive: () -> Unit,
    ) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive()
            val read = inputStream.read(buffer)
            if (read < 0) break
            outputStream.write(buffer, 0, read)
        }
        outputStream.flush()
    }

    private fun saveViaLegacyMoviesDir(
        sourceFile: File,
        displayName: String,
        checkActive: () -> Unit,
    ): SavedExport {
        val baseDir = appContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: appContext.filesDir
        val targetDir = File(baseDir, "ProjectMediaPro").apply { mkdirs() }
        val targetFile = File(targetDir, displayName)
        try {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    copyCancellable(input, output, checkActive)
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
