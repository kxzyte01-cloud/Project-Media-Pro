package com.projectmediapro.app.data.media

import java.io.File
import java.io.IOException

class ProjectMediaStorage(
    private val rootDirectory: File,
) {
    private val cachedCanonicalRoot: File by lazy { rootDirectory.canonicalFile }
    private val cachedRootPrefix: String by lazy {
        val rootPath = cachedCanonicalRoot.path
        if (rootPath.endsWith(File.separator)) rootPath else "$rootPath${File.separator}"
    }

    fun rootDirectory(): File = cachedCanonicalRoot

    fun clipRelativePath(projectId: String, clipId: String, extension: String): String {
        require(ID_REGEX.matches(projectId)) { "Invalid projectId: $projectId" }
        require(ID_REGEX.matches(clipId)) { "Invalid clipId: $clipId" }
        val resolvedExtension = if (EXT_REGEX.matches(extension.lowercase())) extension.lowercase() else DEFAULT_EXTENSION
        return "$projectId/$clipId.$resolvedExtension"
    }

    fun resolve(relativePath: String): File? {
        if (relativePath.isEmpty() || relativePath.startsWith("/") || relativePath.contains('\\') || relativePath.contains("..")) return null
        if (File(relativePath).isAbsolute) return null
        val segments = relativePath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return try {
            val canonicalTarget = File(cachedCanonicalRoot, relativePath).canonicalFile
            if (canonicalTarget.path.startsWith(cachedRootPrefix)) canonicalTarget else null
        } catch (ignored: IOException) {
            null
        } catch (ignored: SecurityException) {
            null
        }
    }

    fun proxyFileFor(relativePath: String): File? {
        val original = resolve(relativePath) ?: return null
        val parent = original.parentFile ?: return null
        val stem = original.nameWithoutExtension
        if (stem.isEmpty()) return null
        val proxyDir = File(parent, PROXIES_SUBDIR)
        val candidate = try {
            File(proxyDir, "${stem}_proxy.mp4").canonicalFile
        } catch (ignored: IOException) {
            return null
        } catch (ignored: SecurityException) {
            return null
        }
        return if (candidate.path.startsWith(cachedRootPrefix)) candidate else null
    }

    fun resolvePreviewFile(relativePath: String): File? {
        val master = resolve(relativePath) ?: return null
        if (!ProjectMediaHealthChecker.isHealthyMediaFile(master)) return null
        val proxy = proxyFileFor(relativePath)
        if (proxy != null && ProjectMediaHealthChecker.isHealthyMediaFile(proxy)) {
            return proxy
        }
        return master
    }

    fun deleteClipFile(relativePath: String) {
        val file = resolve(relativePath) ?: return
        try {
            if (file.isFile) file.delete()
        } catch (ignored: SecurityException) {
        }
        val proxy = proxyFileFor(relativePath)
        try {
            if (proxy != null && proxy.isFile) proxy.delete()
        } catch (ignored: SecurityException) {
        }
    }

    fun listMediaFiles(projectId: String): List<File> {
        if (!ID_REGEX.matches(projectId)) return emptyList()
        val dir = resolve(projectId) ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    }

    fun mediaBytesUsed(projectId: String): Long = listMediaFiles(projectId).sumOf { it.length() }

    fun copyProjectMedia(sourceProjectId: String, targetProjectId: String) {
        require(ID_REGEX.matches(sourceProjectId)) { "Invalid sourceProjectId: $sourceProjectId" }
        require(ID_REGEX.matches(targetProjectId)) { "Invalid targetProjectId: $targetProjectId" }
        if (sourceProjectId == targetProjectId) return
        val sourceDir = resolve(sourceProjectId) ?: return
        if (!sourceDir.isDirectory) return
        val targetDir = resolve(targetProjectId) ?: throw IOException("Could not resolve target media directory for $targetProjectId")
        try {
            if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory) {
                throw IOException("Could not create target media directory: ${targetDir.name}")
            }
            for (child in sourceDir.listFiles().orEmpty()) {
                if (!child.isFile) continue
                child.copyTo(File(targetDir, child.name), overwrite = true)
            }
        } catch (io: IOException) {
            deleteProjectMedia(targetProjectId)
            throw io
        } catch (denied: SecurityException) {
            deleteProjectMedia(targetProjectId)
            throw IOException("Media copy was denied", denied)
        }
    }

    fun deleteProjectMedia(projectId: String) {
        if (!ID_REGEX.matches(projectId)) return
        val dir = resolve(projectId) ?: return
        try {
            if (dir.exists()) dir.deleteRecursively()
        } catch (ignored: SecurityException) {
        }
    }

    fun orphanedProjectIds(knownProjectIds: Set<String>): List<String> {
        if (!cachedCanonicalRoot.isDirectory) return emptyList()
        return cachedCanonicalRoot.listFiles()
            ?.filter { it.isDirectory && ID_REGEX.matches(it.name) && it.name !in knownProjectIds }
            ?.map { it.name }
            .orEmpty()
    }

    fun availableBytes(): Long {
        var current: File? = rootDirectory.absoluteFile
        while (current != null && !current.exists()) current = current.parentFile
        return try {
            current?.usableSpace ?: 0L
        } catch (ignored: SecurityException) {
            0L
        }
    }

    companion object {
        const val DEFAULT_EXTENSION = "mp4"
        private const val PROXIES_SUBDIR = "proxies"
        private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val EXT_REGEX = Regex("^[a-z0-9]{1,5}$")
    }
}
