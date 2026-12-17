package com.projectmediapro.app.data.media


import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.projectmediapro.app.data.media.VideoImportException.Reason
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext


/** Imports still images AND video PiP overlays (including external green-screen packs). */
class AndroidOverlayImporter(
    context: Context,
    private val storage: ProjectMediaStorage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) : OverlayImporter {


    private val appContext = context.applicationContext


    override suspend fun importOverlay(projectId: String, sourceUri: String): ImportedOverlay =
        importOverlay(projectId, sourceUri) {}

    override suspend fun importOverlay(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedOverlay =
        withContext(ioDispatcher) {
            val uri = runCatching { Uri.parse(sourceUri) }.getOrNull()
                ?: throw VideoImportException(Reason.UNREADABLE)
            val reported = runCatching { appContext.contentResolver.getType(uri) }
                .getOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()


            val isVideo = when {
                reported.startsWith("video/") -> true
                reported.startsWith("image/") -> false
                reported.isEmpty() || reported == OCTET_STREAM -> {
                    // SAF providers that report null/octet-stream: sniff the real DISPLAY_NAME
                    // extension, never the content:// URI tail (which is usually a numeric ID).
                    val hint = queryDisplayName(appContext.contentResolver, uri)
                        .substringAfterLast('.', "")
                        .lowercase(Locale.US)
                    videoMimeFromExtension(hint) != null
                }
                else -> throw VideoImportException(Reason.NOT_A_VIDEO)
            }


            var sawKnownProgress = false
            val (relativePath, bounds) = copyValidatedMediaFromContentUri(
                appContext = appContext,
                storage = storage,
                projectId = projectId,
                sourceUri = sourceUri,
                allowedMimePrefixes = if (isVideo) listOf("video/") else listOf("image/"),
                fallbackExtension = if (isVideo) "mp4" else "png",
                clipIdProvider = idProvider,
                extensionForMime = if (isVideo) ::videoExtensionFor else ::imageExtensionFor,
                sniffMime = if (isVideo) ::videoMimeFromExtension else ::imageMimeFromExtension,
                checkActive = { ensureActive() },
                onProgress = { pct ->
                    if (pct in 0..100) sawKnownProgress = true
                    onProgress(pct)
                },
                validateFile = { file -> if (isVideo) validateVideoOverlay(file) else validateImage(file) },
            )
            if (sawKnownProgress) onProgress(100)
            ImportedOverlay(
                relativePath = relativePath,
                width = bounds.first,
                height = bounds.second,
                isVideo = isVideo,
                durationMs = if (isVideo) bounds.third else 0L,
                displayName = resolveContentDisplayName(appContext, sourceUri),
            )
        }


    /** Pre-flight SAF display-name query used only to choose the image vs. video MIME family. */
    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use ""
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index < 0 || cursor.isNull(index)) "" else cursor.getString(index).orEmpty()
        }.orEmpty()
    } catch (ignored: RuntimeException) {
        ""
    }


    private fun validateImage(file: File): Triple<Int, Int, Long> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            throw VideoImportException(Reason.NOT_A_VIDEO)
        }
        return Triple(options.outWidth, options.outHeight, 0L)
    }


    private fun validateVideoOverlay(file: File): Triple<Int, Int, Long> {
        val info = MediaProbe.probeVideo(file) ?: throw VideoImportException(Reason.NOT_A_VIDEO)
        if (info.durationMs <= 0L) throw VideoImportException(Reason.NOT_A_VIDEO)
        val rotated = info.rotationDegrees == 90 || info.rotationDegrees == 270
        val width = if (rotated) info.height else info.width
        val height = if (rotated) info.width else info.height
        return Triple(width, height, info.durationMs)
    }


    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
    }
}
