package com.projectmediapro.app.data.project


import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.ProjectBackupEntry
import com.projectmediapro.core.model.ProjectBackupManifest
import com.projectmediapro.core.model.ProjectSerializer
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json


data class BackupExportResult(val entryCount: Int, val totalBytes: Long)


data class BackupImportResult(val projectId: String, val title: String, val mediaFileCount: Int)


/**
 * Portable, 100% offline `.pmp.zip` project backup: project JSON + caption JSON + every referenced
 * media/font file + SHA-256 manifest. Restore is atomic with full rollback on any corruption.
 * Media files are streamed exactly once: the SHA-256 is computed while writing the ZIP entry.
 */
class PortableProjectBackupCodec(
    private val projectRepository: ProjectRepository,
    private val mediaStorage: ProjectMediaStorage,
    private val fontsDirectory: File,
    private val captionBridge: ProjectCaptionBridge = ProjectCaptionBridge.NONE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val manifestJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }


    private val fontsRootPrefix: String by lazy {
        val path = fontsDirectory.canonicalPath
        if (path.endsWith(File.separator)) path else "$path${File.separator}"
    }


    private data class WrittenEntry(val sizeBytes: Long, val sha256: String)


    suspend fun exportBackup(projectId: String, output: OutputStream): BackupExportResult =
        withContext(ioDispatcher) {
            val project = projectRepository.getProject(projectId)
                ?: throw IOException("Project not found: $projectId")
            val captionJson = captionBridge.loadCaptionJson(projectId)
            val mediaPaths = project.tracks.asSequence()
                .flatMap { it.clips.asSequence() }
                .map { it.mediaUri }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()


            var entryCount = 0
            var totalBytes = 0L
            val entries = mutableListOf<ProjectBackupEntry>()


            ZipOutputStream(output).use { zip ->
                val projectBytes = ProjectSerializer.serialize(project).toByteArray(Charsets.UTF_8)
                writeJsonEntry(zip, ProjectBackupManifest.PROJECT_JSON_ENTRY, projectBytes)
                entries.add(
                    ProjectBackupEntry(
                        path = ProjectBackupManifest.PROJECT_JSON_ENTRY,
                        sha256 = BackupArchiveIo.sha256Hex(projectBytes),
                        sizeBytes = projectBytes.size.toLong(),
                    ),
                )
                entryCount++
                totalBytes += projectBytes.size


                if (captionJson != null) {
                    val captionBytes = captionJson.toByteArray(Charsets.UTF_8)
                    writeJsonEntry(zip, ProjectBackupManifest.CAPTION_JSON_ENTRY, captionBytes)
                    entries.add(
                        ProjectBackupEntry(
                            path = ProjectBackupManifest.CAPTION_JSON_ENTRY,
                            sha256 = BackupArchiveIo.sha256Hex(captionBytes),
                            sizeBytes = captionBytes.size.toLong(),
                        ),
                    )
                    entryCount++
                    totalBytes += captionBytes.size
                }


                for (relativePath in mediaPaths) {
                    ensureActive()
                    val file = mediaStorage.resolve(relativePath)
                        ?: throw IOException("Unsafe media path in project: $relativePath")
                    if (!file.isFile) throw IOException("Missing media file: $relativePath")
                    val entryName = ProjectBackupManifest.MEDIA_PREFIX + relativePath
                    if (!BackupArchiveIo.isSafeEntryName(entryName)) {
                        throw IOException("Unsafe archive entry name: $entryName")
                    }
                    val written = writeFileEntry(zip, entryName, file, BackupArchiveIo.MAX_BACKUP_BYTES - totalBytes)
                    entries.add(ProjectBackupEntry(entryName, written.sha256, written.sizeBytes))
                    entryCount++
                    totalBytes += written.sizeBytes
                    if (entryCount + 1 > BackupArchiveIo.MAX_ENTRIES) {
                        throw IOException("Project backup exceeds maximum entry count")
                    }
                }


                val fontPath = CaptionFontRemapper.extractFontPath(captionJson)
                if (fontPath != null) {
                    val fontFile = File(fontPath)
                    if (fontFile.isFile && fontFile.canonicalPath.startsWith(fontsRootPrefix)) {
                        val entryName = ProjectBackupManifest.FONT_PREFIX + fontFile.name
                        val written = writeFileEntry(zip, entryName, fontFile, BackupArchiveIo.MAX_BACKUP_BYTES - totalBytes)
                        entries.add(ProjectBackupEntry(entryName, written.sha256, written.sizeBytes))
                        entryCount++
                        if (entryCount + 1 > BackupArchiveIo.MAX_ENTRIES) {
                            throw IOException("Project backup exceeds maximum entry count")
                        }
                        totalBytes += written.sizeBytes
                    }
                }


                val manifest = ProjectBackupManifest(
                    projectId = project.id,
                    projectTitle = project.title,
                    captionJsonPath = if (captionJson != null) ProjectBackupManifest.CAPTION_JSON_ENTRY else null,
                    entries = entries,
                    createdAt = clock(),
                    totalBytes = totalBytes,
                )
                val manifestBytes = manifestJson
                    .encodeToString(ProjectBackupManifest.serializer(), manifest)
                    .toByteArray(Charsets.UTF_8)
                writeJsonEntry(zip, ProjectBackupManifest.MANIFEST_ENTRY, manifestBytes)
                zip.finish()
                BackupExportResult(
                    entryCount = entryCount + 1,
                    totalBytes = totalBytes + manifestBytes.size,
                )
            }
        }


    suspend fun importBackup(input: InputStream): BackupImportResult = withContext(ioDispatcher) {
        val staging = File(mediaStorage.rootDirectory(), ".restore_${idProvider()}")
        AtomicFileStore.ensureDirectory(staging, "restore staging")
        var newProjectId: String? = null
        var restoredFontTarget: File? = null
        try {
            var manifest: ProjectBackupManifest? = null
            var projectJson: String? = null
            var captionJson: String? = null
            var totalBytes = 0L
            var entryCount = 0
            val seenArchiveEntries = mutableSetOf<String>()
            val stagedFiles = mutableMapOf<String, File>()


            ZipInputStream(input).use { zip ->
                while (true) {
                    ensureActive()
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    if (entryCount > BackupArchiveIo.MAX_ENTRIES) {
                        throw IOException("Backup archive contains too many entries")
                    }
                    val name = entry.name
                    if (!BackupArchiveIo.isSafeEntryName(name, allowTrailingSlash = entry.isDirectory)) {
                        throw IOException("Unsafe backup entry path: $name")
                    }
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    if (!seenArchiveEntries.add(name)) {
                        throw IOException("Backup archive contains duplicate entry: $name")
                    }
                    val remaining = BackupArchiveIo.MAX_BACKUP_BYTES - totalBytes
                    when {
                        name == ProjectBackupManifest.MANIFEST_ENTRY -> {
                            val bytes = BackupArchiveIo.readBounded(zip, minOf(BackupArchiveIo.MAX_JSON_BYTES, remaining))
                            totalBytes += bytes.size
                            manifest = manifestJson.decodeFromString(
                                ProjectBackupManifest.serializer(),
                                bytes.toString(Charsets.UTF_8),
                            )
                        }
                        name == ProjectBackupManifest.PROJECT_JSON_ENTRY -> {
                            val bytes = BackupArchiveIo.readBounded(zip, minOf(BackupArchiveIo.MAX_JSON_BYTES, remaining))
                            totalBytes += bytes.size
                            projectJson = bytes.toString(Charsets.UTF_8)
                        }
                        name == ProjectBackupManifest.CAPTION_JSON_ENTRY -> {
                            val bytes = BackupArchiveIo.readBounded(zip, minOf(BackupArchiveIo.MAX_JSON_BYTES, remaining))
                            totalBytes += bytes.size
                            captionJson = bytes.toString(Charsets.UTF_8)
                        }
                        name.startsWith(ProjectBackupManifest.MEDIA_PREFIX) ||
                            name.startsWith(ProjectBackupManifest.FONT_PREFIX) -> {
                            val target = File(staging, "entry_${UUID.randomUUID()}.bin")
                            val written = BackupArchiveIo.writeFileBounded(zip, target, remaining)
                            totalBytes += written
                            stagedFiles[name] = target
                        }
                        else -> throw IOException("Unexpected backup entry: $name")
                    }
                    zip.closeEntry()
                }
            }


            val resolvedManifest = manifest ?: throw IOException("Backup is missing manifest.json")
            if (resolvedManifest.manifestVersion != ProjectBackupManifest.CURRENT_MANIFEST_VERSION) {
                throw IOException("Unsupported backup manifest version: ${resolvedManifest.manifestVersion}")
            }
            val rawProject = projectJson ?: throw IOException("Backup is missing project.json")
            val rawProjectBytes = rawProject.toByteArray(Charsets.UTF_8)
            val source = ProjectSerializer.deserialize(rawProject)


            val manifestPaths = mutableSetOf<String>()
            for (expected in resolvedManifest.entries) {
                if (!manifestPaths.add(expected.path)) {
                    throw IOException("Backup manifest contains duplicate entry path: ${expected.path}")
                }
            }
            for (stagedPath in stagedFiles.keys) {
                if (stagedPath !in manifestPaths) {
                    throw IOException("Backup contains undeclared entry not listed in manifest: $stagedPath")
                }
            }
            if (ProjectBackupManifest.PROJECT_JSON_ENTRY !in manifestPaths) {
                throw IOException("Backup manifest is missing project.json entry")
            }
            if (captionJson != null && ProjectBackupManifest.CAPTION_JSON_ENTRY !in manifestPaths) {
                throw IOException("Backup contains undeclared captions.json not listed in manifest")
            }
            var verifiedTotalBytes = 0L
            for (expected in resolvedManifest.entries) {
                ensureActive()
                if (expected.path == ProjectBackupManifest.PROJECT_JSON_ENTRY) {
                    if (rawProjectBytes.size.toLong() != expected.sizeBytes) {
                        throw IOException("Size mismatch for project.json")
                    }
                    if (BackupArchiveIo.sha256Hex(rawProjectBytes) != expected.sha256) {
                        throw IOException("Checksum mismatch for project.json")
                    }
                    verifiedTotalBytes += rawProjectBytes.size.toLong()
                    continue
                }
                if (expected.path == ProjectBackupManifest.CAPTION_JSON_ENTRY) {
                    val actual = captionJson ?: throw IOException("Backup is missing captions.json")
                    val actualBytes = actual.toByteArray(Charsets.UTF_8)
                    if (actualBytes.size.toLong() != expected.sizeBytes) {
                        throw IOException("Size mismatch for captions.json")
                    }
                    if (BackupArchiveIo.sha256Hex(actualBytes) != expected.sha256) {
                        throw IOException("Checksum mismatch for captions.json")
                    }
                    verifiedTotalBytes += actualBytes.size.toLong()
                    continue
                }
                val staged = stagedFiles[expected.path] ?: throw IOException("Backup is missing ${expected.path}")
                val actualLength = staged.length()
                if (actualLength != expected.sizeBytes) {
                    throw IOException("Size mismatch for ${expected.path}")
                }
                if (BackupArchiveIo.sha256Hex(staged) != expected.sha256) {
                    throw IOException("Checksum mismatch for ${expected.path}")
                }
                verifiedTotalBytes += actualLength
            }
            if (resolvedManifest.totalBytes != verifiedTotalBytes) {
                throw IOException(
                    "Backup manifest totalBytes mismatch: expected ${resolvedManifest.totalBytes}, verified $verifiedTotalBytes",
                )
            }


            val bundledMediaRelatives = stagedFiles.keys
                .filter { it.startsWith(ProjectBackupManifest.MEDIA_PREFIX) }
                .mapTo(mutableSetOf()) { it.removePrefix(ProjectBackupManifest.MEDIA_PREFIX) }
            val referencedMediaUris = source.tracks.asSequence()
                .flatMap { it.clips.asSequence() }
                .map { it.mediaUri }
                .filter { it.isNotBlank() }
                .toSet()
            for (uri in referencedMediaUris) {
                if (mediaStorage.resolve(uri) == null) {
                    throw IOException("Backup project references unsafe media path: $uri")
                }
                if (uri !in bundledMediaRelatives) {
                    throw IOException("Backup is missing referenced media file: $uri")
                }
            }


            val created = projectRepository.createProject(source.title)
            newProjectId = created.id
            val remappedMedia = mutableMapOf<String, String>()
            val usedTargetRelatives = mutableSetOf<String>()
            for ((entryName, staged) in stagedFiles) {
                if (!entryName.startsWith(ProjectBackupManifest.MEDIA_PREFIX)) continue
                ensureActive()
                val relative = entryName.removePrefix(ProjectBackupManifest.MEDIA_PREFIX)
                val fileName = relative.substringAfterLast('/')
                val extension = fileName.substringAfterLast('.', ProjectMediaStorage.DEFAULT_EXTENSION)
                val rawStem = fileName.substringBeforeLast('.')
                val safeStem = if (CLIP_ID_REGEX.matches(rawStem)) rawStem else idProvider()
                var candidate = mediaStorage.clipRelativePath(created.id, safeStem, extension)
                while (!usedTargetRelatives.add(candidate)) {
                    candidate = mediaStorage.clipRelativePath(created.id, idProvider(), extension)
                }
                val target = mediaStorage.resolve(candidate)
                    ?: throw IOException("Could not resolve restore destination for $fileName")
                AtomicFileStore.atomicMove(staged, target)
                remappedMedia[relative] = candidate
            }


            val remappedTracks = source.tracks.map { track ->
                track.copy(
                    clips = track.clips.map { clip ->
                        if (clip.mediaUri.isBlank()) {
                            clip
                        } else {
                            val mapped = remappedMedia[clip.mediaUri]
                                ?: throw IOException("Backup is missing referenced media file: ${clip.mediaUri}")
                            clip.copy(mediaUri = mapped)
                        }
                    },
                )
            }


            var restoredCaptions = captionJson?.let { CaptionFontRemapper.withProjectId(it, created.id) }
            val fontEntry = stagedFiles.keys.firstOrNull { it.startsWith(ProjectBackupManifest.FONT_PREFIX) }
            val captionsForFont = restoredCaptions
            if (fontEntry != null && captionsForFont != null) {
                val staged = stagedFiles.getValue(fontEntry)
                AtomicFileStore.ensureDirectory(fontsDirectory, "fonts")
                val fontFileName = fontEntry.substringAfterLast('/')
                val rawExt = fontFileName.substringAfterLast('.', DEFAULT_FONT_EXTENSION).lowercase()
                val safeExt = if (FONT_EXT_REGEX.matches(rawExt)) rawExt else DEFAULT_FONT_EXTENSION
                val fontTarget = File(fontsDirectory, "restored_${idProvider()}.$safeExt")
                AtomicFileStore.atomicMove(staged, fontTarget)
                restoredFontTarget = fontTarget
                restoredCaptions = CaptionFontRemapper.withFontPath(captionsForFont, fontTarget.absolutePath)
            } else if (captionsForFont != null) {
                restoredCaptions = CaptionFontRemapper.withFontPath(captionsForFont, null)
            }


            val now = clock()
            projectRepository.saveProject(
                source.copy(
                    id = created.id,
                    tracks = remappedTracks,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            restoredCaptions?.let { captionBridge.saveCaptionJson(created.id, it) }
            BackupImportResult(created.id, created.title, remappedMedia.size)
        } catch (cancelled: CancellationException) {
            rollbackRestore(newProjectId, restoredFontTarget)
            throw cancelled
        } catch (failure: IOException) {
            rollbackRestore(newProjectId, restoredFontTarget)
            throw failure
        } catch (failure: Exception) {
            rollbackRestore(newProjectId, restoredFontTarget)
            throw IOException("Invalid or corrupted project backup", failure)
        } finally {
            withContext(NonCancellable) { staging.deleteRecursively() }
        }
    }


    private suspend fun rollbackRestore(newProjectId: String?, restoredFontTarget: File?) {
        withContext(NonCancellable) {
            AtomicFileStore.deleteQuietly(restoredFontTarget)
            if (newProjectId == null) return@withContext
            try {
                projectRepository.deleteProject(newProjectId)
            } catch (ignored: Exception) {
                // Best-effort rollback; Storage Inspector sweeps residue.
            }
            try {
                mediaStorage.deleteProjectMedia(newProjectId)
                captionBridge.deleteCaptions(newProjectId)
            } catch (ignored: Exception) {
                // Best-effort rollback.
            }
        }
    }


    private fun writeJsonEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        if (bytes.size > BackupArchiveIo.MAX_JSON_BYTES) {
            throw IOException("Backup metadata entry is too large: $name")
        }
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }


    /** Streams [file] into the ZIP exactly once, capturing byte count and SHA-256 from the same pass. */
    private fun writeFileEntry(zip: ZipOutputStream, name: String, file: File, budget: Long): WrittenEntry {
        zip.putNextEntry(ZipEntry(name))
        val digest = MessageDigest.getInstance("SHA-256")
        val counted = DigestOutputStream(zip, digest)
        val written = FileInputStream(file).use { input ->
            BackupArchiveIo.copyBounded(input, counted, budget)
        }
        zip.closeEntry()
        return WrittenEntry(sizeBytes = written, sha256 = BackupArchiveIo.toLowerHex(digest.digest()))
    }


    private companion object {
        const val DEFAULT_FONT_EXTENSION = "ttf"
        val FONT_EXT_REGEX = Regex("^[a-z0-9]{1,5}$")
        val CLIP_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
