package com.projectmediapro.app.data.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.projectmediapro.app.data.media.VideoImportException.Reason
import com.projectmediapro.core.model.TimelineSanitizer
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AndroidVideoImporter(
    context: Context,
    private val storage: ProjectMediaStorage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) : VideoImporter {

    private val appContext = context.applicationContext

    override suspend fun importVideo(projectId: String, sourceUri: String): ImportedVideo =
        importVideo(projectId, sourceUri) {}

    override suspend fun importVideo(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedVideo =
        withContext(ioDispatcher) {
            val uri = runCatching { Uri.parse(sourceUri) }.getOrNull()
                ?: throw VideoImportException(Reason.UNREADABLE)
            val reported = runCatching { appContext.contentResolver.getType(uri) }
                .getOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

            val isImage = when {
                reported.startsWith("image/") -> true
                reported.startsWith("video/") -> false
                reported.isEmpty() || reported == OCTET_STREAM -> {
                    val hint = queryDisplayName(appContext.contentResolver, uri)
                        .substringAfterLast('.', "")
                        .lowercase(Locale.US)
                    imageMimeFromExtension(hint) != null
                }
                else -> throw VideoImportException(Reason.NOT_A_VIDEO)
            }

            // Atomic: copy-phase callbacks run on the IO dispatcher while the proxy-progress
            // lambda is invoked from VideoProxyGenerator's main-thread Handler, so a plain
            // Boolean capture would have no happens-before edge and could miss the final 100%.
            val sawKnownProgress = AtomicBoolean(false)
            val trackedProgress: (Int) -> Unit = { pct ->
                if (pct in 0..100) sawKnownProgress.set(true)
                onProgress(pct)
            }

            if (isImage) {
                val (relativePath, bounds) = copyValidatedMediaFromContentUri(
                    appContext = appContext,
                    storage = storage,
                    projectId = projectId,
                    sourceUri = sourceUri,
                    allowedMimePrefixes = listOf("image/"),
                    fallbackExtension = "png",
                    clipIdProvider = idProvider,
                    extensionForMime = ::imageExtensionFor,
                    sniffMime = ::imageMimeFromExtension,
                    checkActive = { ensureActive() },
                    onProgress = trackedProgress,
                    validateFile = ::validateStillImage,
                )
                if (sawKnownProgress.get()) onProgress(100)
                return@withContext ImportedVideo(
                    relativePath = relativePath,
                    durationMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
                    width = bounds.first,
                    height = bounds.second,
                    rotationDegrees = 0,
                    frameRate = 30f,
                    hasAudio = false,
                    isStillImage = true,
                    displayName = resolveContentDisplayName(appContext, sourceUri),
                )
            }

            val (relativePath, info) = copyValidatedMediaFromContentUri(
                appContext = appContext,
                storage = storage,
                projectId = projectId,
                sourceUri = sourceUri,
                allowedMimePrefixes = listOf("video/"),
                fallbackExtension = "mp4",
                clipIdProvider = idProvider,
                extensionForMime = ::videoExtensionFor,
                sniffMime = ::videoMimeFromExtension,
                checkActive = { ensureActive() },
                onProgress = trackedProgress,
                validateFile = { file ->
                    val probed = MediaProbe.probeVideo(file) ?: throw VideoImportException(Reason.NOT_A_VIDEO)
                    if (probed.durationMs <= 0L) throw VideoImportException(Reason.NOT_A_VIDEO)
                    probed
                },
            )
            try {
                VideoProxyGenerator.generateIfNeeded(
                    context = appContext,
                    storage = storage,
                    relativePath = relativePath,
                    width = info.width,
                    height = info.height,
                    durationMs = info.durationMs,
                    rotationDegrees = info.rotationDegrees,
                    onProgress = { proxyPct ->
                        val mapped = (96 + (proxyPct.coerceIn(0, 100) * 3) / 100).coerceIn(96, 99)
                        sawKnownProgress.set(true)
                        onProgress(mapped)
                    },
                )
            } catch (cancelled: CancellationException) {
                storage.deleteClipFile(relativePath)
                throw cancelled
            }
            if (sawKnownProgress.get()) onProgress(100)
            ImportedVideo(
                relativePath = relativePath,
                durationMs = info.durationMs,
                width = info.width,
                height = info.height,
                rotationDegrees = info.rotationDegrees,
                frameRate = info.frameRate,
                hasAudio = info.hasAudio,
                isStillImage = false,
                displayName = resolveContentDisplayName(appContext, sourceUri),
            )
        }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use ""
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index < 0 || cursor.isNull(index)) "" else cursor.getString(index).orEmpty()
        }.orEmpty()
    } catch (ignored: RuntimeException) {
        ""
    }

    private fun validateStillImage(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            throw VideoImportException(Reason.NOT_A_VIDEO)
        }
        return options.outWidth to options.outHeight
    }

    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
    }
}
