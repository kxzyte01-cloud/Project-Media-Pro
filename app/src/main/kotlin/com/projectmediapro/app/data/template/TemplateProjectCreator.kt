package com.projectmediapro.app.data.template

import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.app.data.media.VideoImportException.Reason
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.app.data.media.copyStreamAtomically
import com.projectmediapro.app.data.media.imageMimeFromExtension
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.model.ResolvedTemplateMedia
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TemplateApplier
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.CaptionStyle
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class TemplateSlotImportException(
    val trackType: TrackType,
    val reason: Reason,
    cause: Throwable? = null,
) : Exception("${trackType.name}:${reason.name}", cause)

class TemplateProjectCreator(
    private val projectRepository: ProjectRepository,
    private val projectMediaStorage: ProjectMediaStorage,
    private val templateMediaStorage: ProjectMediaStorage,
    private val videoImporter: VideoImporter,
    private val audioImporter: AudioImporter,
    private val overlayImporter: OverlayImporter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val captionRepository: CaptionRepository? = null,
) {
    private val captionStyleJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    suspend fun createProjectFromTemplate(
        template: Template,
        projectTitle: String,
        pickedUrisBySlotId: Map<String, String>,
        variableValues: Map<String, String> = emptyMap(),
    ): String {
        val created = projectRepository.createProject(projectTitle)
        try {
            val resolvedMedia = mutableMapOf<String, ResolvedTemplateMedia>()
            val copiedByFilledUri = mutableMapOf<String, String>()
            for (slot in template.slots) {
                val pickedUri = pickedUrisBySlotId[slot.id]
                val filledUri = slot.filledMediaUri
                if (pickedUri != null) {
                    resolvedMedia[slot.id] = importPickedSlot(created.id, slot.requiredType, pickedUri)
                } else if (filledUri != null) {
                    val copiedPath = copiedByFilledUri[filledUri]
                        ?: copyLockedTemplateFile(created.id, slot.requiredType, filledUri)
                            ?.also { copiedByFilledUri[filledUri] = it }
                        ?: throw IOException("Missing template media file for slot ${slot.id}")
                    val isImageFile = imageMimeFromExtension(copiedPath.substringAfterLast('.', "")) != null
                    val isFilledStill = slot.requiredType == TrackType.VIDEO && isImageFile
                    val isFilledVideo = when (slot.requiredType) {
                        TrackType.VIDEO -> !isFilledStill
                        TrackType.OVERLAY -> !isImageFile && slot.isVideo
                        else -> false
                    }
                    resolvedMedia[slot.id] = ResolvedTemplateMedia(
                        relativePath = copiedPath,
                        durationMs = slot.durationMs,
                        isVideo = isFilledVideo,
                        isStillImage = isFilledStill,
                    )
                }
            }
            val assembled = TemplateApplier.buildProjectFromTemplate(
                baseProject = created,
                template = template,
                resolvedMediaBySlotId = resolvedMedia,
                idProvider = idProvider,
                variableValues = variableValues,
            )
            projectRepository.saveProject(assembled)
            applyTemplateCaptionStyle(assembled.id, template.captionStyleJson)
            return assembled.id
        } catch (cancelled: CancellationException) {
            rollback(created.id)
            throw cancelled
        } catch (failure: Exception) {
            rollback(created.id)
            throw failure
        }
    }

    private suspend fun rollback(projectId: String) {
        withContext(NonCancellable) {
            runCatching { projectRepository.deleteProject(projectId) }
            runCatching { projectMediaStorage.deleteProjectMedia(projectId) }
        }
    }

    private suspend fun importPickedSlot(
        projectId: String,
        trackType: TrackType,
        sourceUri: String,
    ): ResolvedTemplateMedia = try {
        when (trackType) {
            TrackType.AUDIO -> {
                val imported = audioImporter.importAudio(projectId, sourceUri)
                ResolvedTemplateMedia(imported.relativePath, imported.durationMs, isVideo = false)
            }
            TrackType.OVERLAY -> {
                val imported = overlayImporter.importOverlay(projectId, sourceUri)
                ResolvedTemplateMedia(imported.relativePath, imported.durationMs, isVideo = imported.isVideo)
            }
            else -> {
                val imported = videoImporter.importVideo(projectId, sourceUri)
                ResolvedTemplateMedia(
                    relativePath = imported.relativePath,
                    durationMs = imported.durationMs,
                    isVideo = !imported.isStillImage,
                    isStillImage = imported.isStillImage,
                )
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: VideoImportException) {
        throw TemplateSlotImportException(trackType, failure.reason, failure)
    }

    private suspend fun copyLockedTemplateFile(
        projectId: String,
        trackType: TrackType,
        templateRelativePath: String,
    ): String? = withContext(ioDispatcher) {
        val sourceFile: File = templateMediaStorage.resolve(templateRelativePath)
            ?.takeIf { it.isFile }
            ?: return@withContext null
        val extension = sourceFile.extension.ifBlank { "mp4" }
        val targetRel = projectMediaStorage.clipRelativePath(projectId, idProvider(), extension)
        val targetFile = projectMediaStorage.resolve(targetRel)
            ?: throw TemplateSlotImportException(trackType, Reason.FAILED)
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        try {
            sourceFile.inputStream().use { input ->
                copyStreamAtomically(
                    input = input,
                    partFile = partFile,
                    finalFile = targetFile,
                    onChunk = { ensureActive() },
                )
            }
            targetRel
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ioError: IOException) {
            throw TemplateSlotImportException(trackType, Reason.FAILED, ioError)
        }
    }

    private suspend fun applyTemplateCaptionStyle(projectId: String, rawJson: String?) {
        val repo = captionRepository ?: return
        if (rawJson.isNullOrBlank()) return
        val decodedStyle = runCatching {
            captionStyleJson.decodeFromString(CaptionStyle.serializer(), rawJson)
        }.getOrNull() ?: return
        try {
            repo.saveCaptions(
                CaptionDocument(
                    projectId = projectId,
                    rawWords = emptyList(),
                    lines = emptyList(),
                    style = decodedStyle,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            // Best-effort caption style prefill.
        }
    }
}
