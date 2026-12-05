package com.projectmediapro.app.data.media

import android.content.Context
import com.projectmediapro.app.data.media.VideoImportException.Reason
import java.util.UUID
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
        withContext(ioDispatcher) {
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
                )
            } catch (cancelled: CancellationException) {
                storage.deleteClipFile(relativePath)
                throw cancelled
            }
            ImportedVideo(
                relativePath = relativePath,
                durationMs = info.durationMs,
                width = info.width,
                height = info.height,
                rotationDegrees = info.rotationDegrees,
                frameRate = info.frameRate,
                hasAudio = info.hasAudio,
            )
        }
}
