package com.projectmediapro.app.data

import com.projectmediapro.app.data.export.hasEnoughSpace
import com.projectmediapro.app.data.export.isNoSpaceError
import com.projectmediapro.app.data.export.requireEnoughSpace
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OrphanedTempFileCleanerTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun clean_deletesStaleOrphanedTempFilesAndPreservesCommittedAssets() {
        val cacheDir = temp.newFolder("cache")
        val filesDir = temp.newFolder("files")
        val now = 1_700_000_100_000L
        val staleTime = now - 60_000L
        val freshTime = now - 2_000L

        fun createFile(parent: File, relative: String, content: String, mtime: Long): File {
            val f = File(parent, relative)
            f.parentFile?.mkdirs()
            f.writeText(content)
            f.setLastModified(mtime)
            return f
        }

        val staleExport = createFile(cacheDir, "exports/export_abc.mp4", "123456", staleTime)
        val staleSilence = createFile(cacheDir, "exports/silence_gap_123.wav", "1234", staleTime)
        val staleSnapshot = createFile(cacheDir, "exports/snapshot_xyz.png", "12345", staleTime)
        val freshExport = createFile(cacheDir, "exports/export_fresh.mp4", "999", freshTime)
        val zeroMtimeExport = createFile(cacheDir, "exports/export_zero_mtime.mp4", "000", 0L)
        val stalePcm = createFile(cacheDir, "pcm_spool/clip.pcm", "abcd", staleTime)
        val staleQaProbe = createFile(cacheDir, "qa_probe_audio_1.wav", "efgh", staleTime)

        val stalePart = createFile(filesDir, "media/proj1/clip1.mp4.part", "partial", staleTime)
        val realMedia = createFile(filesDir, "media/proj1/clip1.mp4", "real-video", staleTime)
        val staleProxyTmp = createFile(filesDir, "media/proj1/proxies/clip1_proxy.mp4.tmp", "tmp", staleTime)
        val realProxy = createFile(filesDir, "media/proj1/proxies/clip1_proxy.mp4", "proxy", staleTime)

        val staleProjectTmp = createFile(filesDir, "projects/proj1.json.tmp", "tmp", staleTime)
        val realProject = createFile(filesDir, "projects/proj1.json", "{}", staleTime)
        val staleModelTmp = createFile(filesDir, "whisper_models/tiny/model.bin.tmp", "tmp", staleTime)
        val realModel = createFile(filesDir, "whisper_models/tiny/model.bin", "weights", staleTime)

        val report = OrphanedTempFileCleaner.clean(
            cacheDir = cacheDir,
            filesDir = filesDir,
            isExportActive = { false },
            nowMs = { now },
            minAgeMs = 15_000L,
        )

        assertEquals(9, report.deletedFiles)
        assertTrue(report.reclaimedBytes > 0L)
        assertFalse(staleExport.exists())
        assertFalse(staleSilence.exists())
        assertFalse(staleSnapshot.exists())
        assertFalse(stalePcm.exists())
        assertFalse(staleQaProbe.exists())
        assertFalse(stalePart.exists())
        assertFalse(staleProxyTmp.exists())
        assertFalse(staleProjectTmp.exists())
        assertFalse(staleModelTmp.exists())

        assertTrue(freshExport.exists())
        assertTrue(zeroMtimeExport.exists())
        assertTrue(realMedia.exists())
        assertTrue(realProxy.exists())
        assertTrue(realProject.exists())
        assertTrue(realModel.exists())
    }

    @Test
    fun clean_skipsExportDirectoryWhenExportIsActive() {
        val cacheDir = temp.newFolder("cache-active")
        val filesDir = temp.newFolder("files-active")
        val now = 1_700_000_100_000L
        val staleTime = now - 60_000L

        val activeExport = File(cacheDir, "exports/export_running.mp4").apply {
            parentFile?.mkdirs()
            writeText("in-progress")
            setLastModified(staleTime)
        }
        val stalePart = File(filesDir, "media/p1/c1.mp4.part").apply {
            parentFile?.mkdirs()
            writeText("leftover")
            setLastModified(staleTime)
        }

        val report = OrphanedTempFileCleaner.clean(
            cacheDir = cacheDir,
            filesDir = filesDir,
            isExportActive = { true },
            nowMs = { now },
            minAgeMs = 15_000L,
        )

        assertTrue(activeExport.exists())
        assertFalse(stalePart.exists())
        assertEquals(1, report.deletedFiles)
    }

    @Test
    fun storageSpaceHelpers_enforceHeadroomAndHandleOverflow() {
        val dir = temp.newFolder("space")
        assertTrue(
            hasEnoughSpace(
                directory = dir,
                estimatedWriteBytes = 10_000L,
                headroomBytes = 5_000L,
                availableBytesProvider = { 15_000L },
            ),
        )
        assertFalse(
            hasEnoughSpace(
                directory = dir,
                estimatedWriteBytes = 10_000L,
                headroomBytes = 5_000L,
                availableBytesProvider = { 14_999L },
            ),
        )
        assertFalse(
            hasEnoughSpace(
                directory = dir,
                estimatedWriteBytes = Long.MAX_VALUE,
                headroomBytes = 64L * 1024L * 1024L,
                availableBytesProvider = { 1_000_000_000L },
            ),
        )

        var thrown: IOException? = null
        try {
            requireEnoughSpace(
                directory = dir,
                estimatedWriteBytes = 10_000L,
                headroomBytes = 5_000L,
                operationName = "test copy",
                availableBytesProvider = { 1_000L },
            )
        } catch (error: IOException) {
            thrown = error
        }
        assertTrue(thrown != null)
        assertTrue(isNoSpaceError(requireNotNull(thrown)))
    }
}
