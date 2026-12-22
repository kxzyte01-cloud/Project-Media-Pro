package com.projectmediapro.app.data.project

import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.ProjectSerializer
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.timelineDurationMs
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

class FileProjectRepository(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val mediaStorage: ProjectMediaStorage? = null,
    private val onProjectDeleted: (suspend (String) -> Unit)? = null,
    private val onProjectDuplicated: (suspend (sourceProjectId: String, targetProjectId: String) -> Unit)? = null,
) : ProjectRepository {

    private val mutex = Mutex()
    private val deletedProjectIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override suspend fun listProjects(): List<Project> = runOnIo {
        mutex.withLock {
            AtomicFileStore.ensureDirectory(directory, "projects")
            val files = directory.listFiles() ?: throw IOException("Could not list project directory: ${directory.absolutePath}")
            val projects = mutableListOf<Project>()
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(FILE_SUFFIX)) continue
                val fileId = file.name.removeSuffix(FILE_SUFFIX)
                if (!isValidId(fileId)) continue
                val project = readProjectSafely(file) ?: continue
                if (project.id != fileId || !isSupportedSchema(project.schemaVersion)) continue
                projects.add(project)
            }
            projects.sortedWith(compareByDescending<Project> { it.updatedAt }.thenBy { it.id })
        }
    }

    override suspend fun listUnsupportedSchemaVersions(): List<Int> = runOnIo {
        mutex.withLock {
            if (!directory.isDirectory) return@withLock emptyList()
            val files = directory.listFiles() ?: return@withLock emptyList()
            val unsupported = mutableListOf<Int>()
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(FILE_SUFFIX)) continue
                val fileId = file.name.removeSuffix(FILE_SUFFIX)
                if (!isValidId(fileId)) continue
                val raw = AtomicFileStore.readUtf8OrNull(file) ?: continue
                val version = ProjectSerializer.peekSchemaVersion(raw) ?: continue
                if (!isSupportedSchema(version)) {
                    unsupported.add(version)
                }
            }
            unsupported.sorted()
        }
    }

    override suspend fun getProject(id: String): Project? {
        if (!isValidId(id)) return null
        return runOnIo {
            mutex.withLock {
                if (!directory.exists()) return@withLock null
                AtomicFileStore.ensureDirectory(directory, "projects")
                val file = projectFile(id)
                if (!file.isFile) return@withLock null
                val project = readProjectSafely(file) ?: return@withLock null
                project.takeIf { it.id == id && isSupportedSchema(it.schemaVersion) }
            }
        }
    }

    override suspend fun createProject(title: String): Project = runOnIo {
        mutex.withLock {
            AtomicFileStore.ensureDirectory(directory, "projects")
            val projectId = idProvider()
            val trackId = idProvider()
            if (!isValidId(projectId) || !isValidId(trackId) || projectId == trackId) {
                throw IOException("Generated project or track ID is invalid.")
            }
            if (projectFile(projectId).exists()) throw IOException("Generated project ID already exists: $projectId")
            val now = clock()
            val project = Project(
                id = projectId,
                title = normalizeTitle(title),
                durationMs = 0L,
                tracks = listOf(Track(id = trackId, type = TrackType.VIDEO, clips = emptyList())),
                createdAt = now,
                updatedAt = now,
                schemaVersion = Project.CURRENT_SCHEMA_VERSION,
            )
            deletedProjectIds.remove(projectId)
            writeProjectAtomically(project)
            project
        }
    }

    override suspend fun saveProject(project: Project) {
        if (!isValidId(project.id)) throw IOException("Invalid project id: ${project.id}")
        if (!isSupportedSchema(project.schemaVersion)) throw IOException("Unsupported project schema version: ${project.schemaVersion}")
        runOnIo {
            mutex.withLock {
                if (project.id in deletedProjectIds) return@withLock
                AtomicFileStore.ensureDirectory(directory, "projects")
                val updated = project.copy(
                    title = normalizeTitle(project.title),
                    durationMs = project.timelineDurationMs(),
                    updatedAt = clock(),
                )
                writeProjectAtomically(updated)
            }
        }
    }

    override suspend fun renameProject(id: String, newTitle: String): Project? {
        if (!isValidId(id)) return null
        val normalized = normalizeTitle(newTitle)
        if (normalized.isEmpty()) return null
        return runOnIo {
            mutex.withLock {
                if (!directory.isDirectory) return@withLock null
                val file = projectFile(id)
                if (!file.isFile) return@withLock null
                val existing = readProjectSafely(file) ?: return@withLock null
                if (existing.id != id || !isSupportedSchema(existing.schemaVersion)) return@withLock null
                val renamed = existing.copy(title = normalized, updatedAt = clock())
                writeProjectAtomically(renamed)
                renamed
            }
        }
    }

    override suspend fun duplicateProject(id: String, copySuffix: String): Project? {
        if (!isValidId(id)) return null
        return runOnIo {
            val source = mutex.withLock {
                if (!directory.isDirectory) return@withLock null
                val file = projectFile(id)
                if (!file.isFile) return@withLock null
                val parsed = readProjectSafely(file) ?: return@withLock null
                parsed.takeIf { it.id == id && isSupportedSchema(it.schemaVersion) }
            } ?: return@runOnIo null

            val newId = idProvider()
            if (!isValidId(newId) || newId == id) throw IOException("Generated duplicate project ID is invalid.")
            mutex.withLock {
                AtomicFileStore.ensureDirectory(directory, "projects")
                if (projectFile(newId).exists()) throw IOException("Generated duplicate project ID already exists: $newId")
            }
            val oldPrefix = "$id/"
            val newPrefix = "$newId/"
            val rewrittenTracks = source.tracks.map { track ->
                track.copy(
                    clips = track.clips.map { clip ->
                        if (clip.mediaUri.startsWith(oldPrefix)) {
                            clip.copy(mediaUri = newPrefix + clip.mediaUri.removePrefix(oldPrefix))
                        } else {
                            clip
                        }
                    },
                )
            }
            val suffix = copySuffix.trim().ifEmpty { "Copy" }
            val maxBaseLen = (ProjectRepository.MAX_TITLE_LENGTH - suffix.length - 3).coerceAtLeast(1)
            val now = clock()
            val rewrittenNews = source.newsOverlays.map { item ->
                val img = item.content.imageUri
                val logo = item.content.logoUri
                val nextImg = if (img.startsWith(oldPrefix)) newPrefix + img.removePrefix(oldPrefix) else img
                val nextLogo = if (logo.startsWith(oldPrefix)) newPrefix + logo.removePrefix(oldPrefix) else logo
                if (nextImg == img && nextLogo == logo) item
                else item.copy(content = item.content.copy(imageUri = nextImg, logoUri = nextLogo))
            }
            val cloned = source.copy(
                id = newId,
                title = normalizeTitle("${source.title.trim().take(maxBaseLen)} ($suffix)"),
                tracks = rewrittenTracks,
                newsOverlays = rewrittenNews,
                createdAt = now,
                updatedAt = now,
            )
            try {
                mediaStorage?.copyProjectMedia(sourceProjectId = id, targetProjectId = newId)
                mutex.withLock {
                    AtomicFileStore.ensureDirectory(directory, "projects")
                    if (projectFile(newId).exists()) throw IOException("Generated duplicate project ID already exists: $newId")
                    deletedProjectIds.remove(newId)
                    writeProjectAtomically(cloned)
                }
                onProjectDuplicated?.invoke(id, newId)
            } catch (cancelled: CancellationException) {
                rollbackDuplicate(newId)
                throw cancelled
            } catch (failure: Exception) {
                rollbackDuplicate(newId)
                throw failure
            }
            cloned
        }
    }

    override suspend fun deleteProject(id: String) {
        if (!isValidId(id)) throw IOException("Invalid project id: $id")
        runOnIo {
            withContext(NonCancellable) {
                mutex.withLock {
                    AtomicFileStore.ensureDirectory(directory, "projects")
                    val target = projectFile(id)
                    if (target.exists() && !target.delete()) throw IOException("Could not delete project file: ${target.name}")
                    deletedProjectIds.add(id)
                }
                var mediaFailure: Exception? = null
                try {
                    mediaStorage?.deleteProjectMediaOrThrow(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    mediaFailure = failure
                }
                var callbackFailure: Exception? = null
                try {
                    onProjectDeleted?.invoke(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    callbackFailure = failure
                }
                if (mediaFailure != null) {
                    val combined = IOException("Project removed, but media cleanup failed for $id", mediaFailure)
                    if (callbackFailure != null) combined.addSuppressed(callbackFailure)
                    throw combined
                }
                if (callbackFailure != null) {
                    throw IOException("Project removed, but caption cleanup failed for $id", callbackFailure)
                }
            }
        }
    }

    private suspend fun rollbackDuplicate(newId: String) {
        withContext(NonCancellable) {
            try {
                mutex.withLock {
                    AtomicFileStore.deleteQuietly(projectFile(newId))
                }
                mediaStorage?.deleteProjectMedia(newId)
                onProjectDeleted?.invoke(newId)
            } catch (ignored: Exception) {
            }
        }
    }

    private suspend fun <T> runOnIo(block: suspend () -> T): T = AtomicFileStore.runOnIo(
        ioDispatcher = ioDispatcher,
        accessDeniedMessage = "Access to project storage was denied.",
        block = block,
    )

    private fun projectFile(id: String): File = File(directory, "$id$FILE_SUFFIX")

    private fun readProjectSafely(file: File): Project? {
        return try {
            val raw = AtomicFileStore.readUtf8OrNull(file) ?: return null
            ProjectSerializer.deserialize(raw)
        } catch (ignored: SerializationException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
        }
    }

    private fun writeProjectAtomically(project: Project) {
        AtomicFileStore.writeUtf8Atomically(
            directory = directory,
            targetFile = projectFile(project.id),
            tempPrefix = "$FILE_SUFFIX.${project.id}",
            content = ProjectSerializer.serialize(project),
            failureMessage = "Failed to write project atomically",
        )
    }

    companion object {
        const val FILE_SUFFIX = ".pmp.json"
        private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        fun isValidId(id: String): Boolean = ID_REGEX.matches(id)
        fun isSupportedSchema(version: Int): Boolean = version == Project.CURRENT_SCHEMA_VERSION
        fun normalizeTitle(rawTitle: String): String = rawTitle.trim().take(ProjectRepository.MAX_TITLE_LENGTH)
    }
}
