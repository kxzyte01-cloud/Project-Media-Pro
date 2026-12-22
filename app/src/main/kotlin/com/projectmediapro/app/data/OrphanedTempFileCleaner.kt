package com.projectmediapro.app.data

import java.io.File
import java.nio.file.Files

data class TempCleanupReport(
    val deletedFiles: Int,
    val reclaimedBytes: Long,
)

/**
 * Startup sweep for orphaned temp/partial files left behind by a hard kill (SIGKILL) or crash.
 *
 * Safety invariants:
 * - Only removes explicitly allowlisted temp patterns (`export_*.mp4`, `silence_gap_*.wav`,
 *   `snapshot_*.png`, `*.part`, `*_proxy.mp4.tmp`, `*.tmp`, `qa_probe_*.wav`, `pcm_spool files`).
 * - Never touches committed `.json` projects, real imported media, finished `*_proxy.mp4` files,
 *   or downloaded Whisper/ONNX models.
 * - Skips `cacheDir/exports/` completely while an export is active.
 * - Skips files newer than [minAgeMs] so a job started immediately after app launch is never raced.
 * - Skips symbolic links so deletion can never escape app-private directories.
 */
object OrphanedTempFileCleaner {

    const val DEFAULT_MIN_AGE_MS: Long = 15_000L

    private val ATOMIC_TMP_DIRS = listOf(
        "projects",
        "captions",
        "fonts",
        "luts",
        "motion_lyric_packs",
        "templates",
        "whisper_models",
        "onnx_models",
    )

    private val MEDIA_ROOT_DIRS = listOf(
        "media",
        "template_media",
    )

    fun clean(
        cacheDir: File,
        filesDir: File,
        isExportActive: () -> Boolean = { false },
        nowMs: () -> Long = System::currentTimeMillis,
        minAgeMs: Long = DEFAULT_MIN_AGE_MS,
    ): TempCleanupReport {
        val cutoffMs = nowMs() - minAgeMs.coerceAtLeast(0L)
        var deletedCount = 0
        var reclaimedBytes = 0L

        fun tryDelete(file: File) {
            if (!file.isFile) return
            if (isSymlink(file)) return
            val modified = runCatching { file.lastModified() }.getOrDefault(Long.MAX_VALUE)
            if (modified <= 0L || modified > cutoffMs) return
            val size = runCatching { file.length() }.getOrDefault(0L).coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                deletedCount += 1
                reclaimedBytes += size
            }
        }

        // 1. Export scratch files (skipped completely if an export is active)
        if (!isExportActive()) {
            val exportsDir = File(cacheDir, "exports")
            if (exportsDir.isDirectory && !isSymlink(exportsDir)) {
                exportsDir.listFiles()?.forEach { child ->
                    if (isExportScratchFile(child.name)) {
                        tryDelete(child)
                    }
                }
            }
        }

        // 2. Transient PCM spool files
        val pcmSpoolDir = File(cacheDir, "pcm_spool")
        if (pcmSpoolDir.isDirectory && !isSymlink(pcmSpoolDir)) {
            pcmSpoolDir.listFiles()?.forEach { child ->
                if (isPcmSpoolFile(child.name)) {
                    tryDelete(child)
                }
            }
        }

        // 3. QA probe temp WAVs and orphaned offline_dub_* temp directories in cacheDir root
        if (cacheDir.isDirectory && !isSymlink(cacheDir)) {
            cacheDir.listFiles()?.forEach { child ->
                if (isQaProbeFile(child.name)) {
                    tryDelete(child)
                } else if (child.isDirectory && !isSymlink(child) && child.name.startsWith("offline_dub_")) {
                    val modified = runCatching { child.lastModified() }.getOrDefault(Long.MAX_VALUE)
                    if (modified in 1L..cutoffMs) {
                        child.listFiles()?.forEach { nested -> tryDelete(nested) }
                        if (child.listFiles().isNullOrEmpty()) {
                            runCatching { child.delete() }
                        }
                    }
                }
            }
        }

        // 4. Incomplete imports (*.part) and incomplete proxies (proxies/*_proxy.mp4.tmp)
        for (mediaRootName in MEDIA_ROOT_DIRS) {
            val mediaRoot = File(filesDir, mediaRootName)
            if (!mediaRoot.isDirectory || isSymlink(mediaRoot)) continue
            mediaRoot.listFiles()?.forEach { projectDir ->
                if (!projectDir.isDirectory || isSymlink(projectDir)) return@forEach
                projectDir.listFiles()?.forEach { child ->
                    if (child.isFile && child.name.endsWith(".part")) {
                        tryDelete(child)
                    }
                }
                val proxiesDir = File(projectDir, "proxies")
                if (proxiesDir.isDirectory && !isSymlink(proxiesDir)) {
                    proxiesDir.listFiles()?.forEach { proxyChild ->
                        if (proxyChild.isFile && proxyChild.name.endsWith("_proxy.mp4.tmp")) {
                            tryDelete(proxyChild)
                        }
                    }
                }
            }
        }

        // 5. Leftover AtomicFileStore / model download *.tmp files
        for (dirName in ATOMIC_TMP_DIRS) {
            val dir = File(filesDir, dirName)
            if (!dir.isDirectory || isSymlink(dir)) continue
            sweepTmpFiles(dir, maxDepth = 2, onCandidate = ::tryDelete)
        }

        return TempCleanupReport(
            deletedFiles = deletedCount,
            reclaimedBytes = reclaimedBytes,
        )
    }

    private fun sweepTmpFiles(dir: File, maxDepth: Int, onCandidate: (File) -> Unit) {
        dir.listFiles()?.forEach { child ->
            if (isSymlink(child)) return@forEach
            if (child.isFile && child.name.endsWith(".tmp")) {
                onCandidate(child)
            } else if (child.isDirectory && maxDepth > 0) {
                sweepTmpFiles(child, maxDepth - 1, onCandidate)
            }
        }
    }

    private fun isExportScratchFile(name: String): Boolean =
        (name.startsWith("export_") && name.endsWith(".mp4")) ||
            (name.startsWith("silence_gap_") && name.endsWith(".wav")) ||
            (name.startsWith("snapshot_") && name.endsWith(".png"))

    private fun isPcmSpoolFile(name: String): Boolean =
        name.endsWith(".pcm") || name.endsWith(".wav") || name.endsWith(".tmp")

    private fun isQaProbeFile(name: String): Boolean =
        (name.startsWith("qa_probe_audio_") || name.startsWith("qa_probe_pcm_")) &&
            name.endsWith(".wav")

    private fun isSymlink(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)
}
