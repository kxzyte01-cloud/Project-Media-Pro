package com.projectmediapro.app.editor


import com.projectmediapro.app.data.media.ProjectMediaHealthChecker
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionRepository


/** Adapts the concrete project repository to the editor's narrow persistence port. */
internal fun repositoryPersistence(repository: ProjectRepository): EditorProjectPersistence =
    object : EditorProjectPersistence {
        override suspend fun load(projectId: String): Project? = repository.getProject(projectId)
        override suspend fun save(project: Project) = repository.saveProject(project)
    }


/**
 * Health-checked media index backed by the private media vault. Every path emitted here
 * has passed [ProjectMediaHealthChecker.isHealthyMediaFile]; unhealthy slots keep their
 * timeline extent but render as missing-media placeholders.
 */
internal fun storageMediaIndex(storage: ProjectMediaStorage): EditorMediaIndexPort =
    object : EditorMediaIndexPort {
        override fun index(project: Project): EditorMediaIndex {
            val overlayPaths = buildMap {
                for (clip in project.overlayClips()) {
                    if (clip.isMorphShape || clip.isBrushStroke) continue
                    val file = if (clip.isVideo) {
                        storage.resolvePreviewFile(clip.mediaUri)
                    } else {
                        storage.resolve(clip.mediaUri)
                    }
                    if (file != null && ProjectMediaHealthChecker.isHealthyMediaFile(file)) {
                        put(clip.id, file.absolutePath)
                    }
                }
            }
            val clipPaths = buildMap {
                for (clip in project.videoClips()) {
                    val file = storage.resolvePreviewFile(clip.mediaUri)
                    if (file != null && ProjectMediaHealthChecker.isHealthyMediaFile(file)) {
                        put(clip.id, file.absolutePath)
                    }
                }
                for (clip in project.audioClips()) {
                    val file = storage.resolve(clip.mediaUri)
                    if (file != null && ProjectMediaHealthChecker.isHealthyMediaFile(file)) {
                        put(clip.id, file.absolutePath)
                    }
                }
            }
            val missing = ProjectMediaHealthChecker.findMissingMedia(project, storage).map { it.clipId }
            return EditorMediaIndex(
                overlayFilePaths = overlayPaths,
                clipFilePaths = clipPaths,
                missingClipIds = missing,
            )
        }
    }


/** Null-safe caption store: a null repository disables caption persistence, not editing. */
internal fun captionStoreAdapter(repository: CaptionRepository?): EditorCaptionStore =
    object : EditorCaptionStore {
        override suspend fun load(projectId: String): CaptionDocument? =
            repository?.loadCaptions(projectId)


        override suspend fun save(document: CaptionDocument) {
            repository?.saveCaptions(document)
        }


        override suspend fun delete(projectId: String) {
            repository?.deleteCaptions(projectId)
        }
    }
