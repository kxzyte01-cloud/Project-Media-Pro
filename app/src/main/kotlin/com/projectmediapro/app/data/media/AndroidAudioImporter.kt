package com.projectmediapro.app.data.media

import android.content.Context
import com.projectmediapro.app.data.media.VideoImportException.Reason
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Android [AudioImporter] with guaranteed non-zero duration recovery via [MediaProbe.probeAudio].
 */
class AndroidAudioImporter(
    context: Context,
    private val storage: ProjectMediaStorage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) : AudioImporter {

    private val appContext = context.applicationContext

    override suspend fun importAudio(projectId: String, sourceUri: String): ImportedAudio =
        importAudio(projectId, sourceUri) {}

    override suspend fun importAudio(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedAudio =
        withContext(ioDispatcher) {
            var sawKnownProgress = false
            val (relativePath, info) = copyValidatedMediaFromContentUri(
                appContext = appContext,
                storage = storage,
                projectId = projectId,
                sourceUri = sourceUri,
                allowedMimePrefixes = listOf("audio/"),
                fallbackExtension = "m4a",
                clipIdProvider = idProvider,
                extensionForMime = ::audioExtensionFor,
                sniffMime = ::audioMimeFromExtension,
                checkActive = { ensureActive() },
                onProgress = { pct ->
                    if (pct in 0..100) sawKnownProgress = true
                    onProgress(pct)
                },
                validateFile = { file ->
                    val probed = MediaProbe.probeAudio(file) ?: throw VideoImportException(Reason.NOT_A_VIDEO)
                    if (probed.durationMs <= 0L) throw VideoImportException(Reason.NOT_A_VIDEO)
                    probed
                },
            )
            if (sawKnownProgress) onProgress(100)
            ImportedAudio(
                relativePath = relativePath,
                durationMs = info.durationMs,
                sampleRateHz = info.sampleRateHz,
                channelCount = info.channelCount,
                displayName = resolveContentDisplayName(appContext, sourceUri),
            )
        }
}
