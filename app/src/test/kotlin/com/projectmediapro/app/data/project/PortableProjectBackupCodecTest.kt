package com.projectmediapro.app.data.project


import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class PortableProjectBackupCodecTest {


    @get:Rule
    val temp = TemporaryFolder()


    private var counter = 0
    private val captions = mutableMapOf<String, String>()


    private val bridge = object : ProjectCaptionBridge {
        override suspend fun loadCaptionJson(projectId: String): String? = captions[projectId]
        override suspend fun saveCaptionJson(projectId: String, json: String) { captions[projectId] = json }
        override suspend fun deleteCaptions(projectId: String) { captions.remove(projectId) }
        override suspend fun copyCaptions(sourceProjectId: String, targetProjectId: String) {
            captions[sourceProjectId]?.let { captions[targetProjectId] = it }
        }
    }


    private class Fixture(val repo: FileProjectRepository, val media: ProjectMediaStorage, val fonts: File)


    private fun fixture(): Fixture {
        val media = ProjectMediaStorage(temp.newFolder("media"))
        val fonts = temp.newFolder("fonts")
        val repo = FileProjectRepository(
            directory = temp.newFolder("projects"),
            idProvider = { "id${counter++}" },
            clock = { 1_000L },
            mediaStorage = media,
        )
        return Fixture(repo, media, fonts)
    }


    private fun codec(f: Fixture) = PortableProjectBackupCodec(
        projectRepository = f.repo,
        mediaStorage = f.media,
        fontsDirectory = f.fonts,
        captionBridge = bridge,
        idProvider = { "new${counter++}" },
        clock = { 2_000L },
    )


    private fun stageMedia(f: Fixture, projectId: String, name: String, payload: String): File {
        val file = requireNotNull(f.media.resolve("$projectId/$name"))
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(payload)
        return file
    }


    @Test
    fun exportImport_roundTripsProjectMediaCaptionsAndFonts() = runTest {
        val f = fixture()
        val project = f.repo.createProject("Backup Me")
        stageMedia(f, project.id, "clip.mp4", "video-payload")
        val fontFile = File(f.fonts, "brand.ttf").apply { writeText("font-payload") }
        f.repo.saveProject(
            project.copy(
                tracks = listOf(
                    Track(
                        id = "tv", type = TrackType.VIDEO,
                        clips = listOf(Clip(id = "c1", mediaUri = "${project.id}/clip.mp4", startTimeMs = 0L, durationMs = 4_000L, trimEndMs = 4_000L, sourceDurationMs = 4_000L)),
                    ),
                    Track(
                        id = "ta", type = TrackType.AUDIO, audioLane = AudioLane.VOICEOVER,
                        clips = listOf(Clip(id = "vo", mediaUri = "${project.id}/clip.mp4", startTimeMs = 25_000L, durationMs = 3_000L, trimEndMs = 3_000L, sourceDurationMs = 3_000L)),
                    ),
                ),
            ),
        )
        captions[project.id] =
            """{"projectId":"${project.id}","style":{"customFontPath":"${fontFile.absolutePath.replace("\\", "\\\\")}"}}"""


        val out = ByteArrayOutputStream()
        val exported = codec(f).exportBackup(project.id, out)
        assertTrue(exported.entryCount >= 4)
        assertTrue(exported.totalBytes > 0L)
        assertTrue(out.size() > 0)


        val restored = codec(f).importBackup(ByteArrayInputStream(out.toByteArray()))
        assertNotEquals(project.id, restored.projectId)
        assertEquals(1, restored.mediaFileCount)


        val restoredProject = requireNotNull(f.repo.getProject(restored.projectId))
        assertEquals("Backup Me", restoredProject.title)
        assertEquals("${restored.projectId}/clip.mp4", restoredProject.tracks[0].clips[0].mediaUri)
        assertEquals(25_000L, restoredProject.tracks[1].clips[0].startTimeMs)
        val restoredMedia = requireNotNull(f.media.resolve("${restored.projectId}/clip.mp4"))
        assertTrue(restoredMedia.isFile)
        assertEquals("video-payload", restoredMedia.readText())


        val restoredCaption = requireNotNull(captions[restored.projectId])
        assertTrue(restoredCaption.contains(restored.projectId))
        assertTrue(restoredCaption.contains("restored_"))
        val fonts = requireNotNull(f.fonts.listFiles())
        assertTrue(fonts.any { it.name.startsWith("restored_") && it.name.endsWith(".ttf") })
    }


    /**
     * Rebuilds a structurally valid archive whose media payload is tampered but whose manifest.json
     * is copied byte-for-byte, so restore must fail specifically on SHA-256 verification.
     * Independent of DEFLATE framing — never mutates raw compressed bytes.
     */
    @Test
    fun import_rejectsCorruptMediaChecksumAndRollsBack() = runTest {
        val f = fixture()
        val project = f.repo.createProject("P")
        val original = stageMedia(f, project.id, "c.mp4", "original")
        f.repo.saveProject(
            project.copy(
                tracks = listOf(
                    Track(id = "tv", type = TrackType.VIDEO, clips = listOf(Clip(id = "c1", mediaUri = "${project.id}/c.mp4", startTimeMs = 0L, durationMs = 1_000L))),
                ),
            ),
        )
        val good = ByteArrayOutputStream().also { codec(f).exportBackup(project.id, it) }.toByteArray()
        val tampered = rebuildWithTamperedMedia(good)


        val before = f.repo.listProjects().size
        val result = runCatching { codec(f).importBackup(ByteArrayInputStream(tampered)) }


        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull()
        assertTrue("expected IOException, got $failure", failure is IOException)
        assertTrue(
            "must fail on checksum verification, got: ${failure?.message}",
            failure?.message?.contains("Checksum mismatch") == true,
        )
        assertEquals(before, f.repo.listProjects().size)
        assertTrue(f.media.orphanedProjectIds(setOf(project.id)).isEmpty())
        assertEquals("original", original.readText())
    }


    @Test
    fun import_rejectsZipSlipEntry() = runTest {
        val f = fixture()
        val evil = ByteArrayOutputStream()
        ZipOutputStream(evil).use { zip ->
            zip.putNextEntry(ZipEntry("../escape.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        val result = runCatching { codec(f).importBackup(ByteArrayInputStream(evil.toByteArray())) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
    }


    @Test
    fun import_rejectsArchiveWithoutManifest() = runTest {
        val f = fixture()
        val noManifest = ByteArrayOutputStream()
        ZipOutputStream(noManifest).use { zip ->
            zip.putNextEntry(ZipEntry("project.json"))
            zip.write("""{"id":"x","title":"X"}""".toByteArray())
            zip.closeEntry()
        }
        val result = runCatching { codec(f).importBackup(ByteArrayInputStream(noManifest.toByteArray())) }
        assertTrue(result.isFailure)
    }


    @Test
    fun export_failsLoudlyOnMissingMedia() = runTest {
        val f = fixture()
        val project = f.repo.createProject("P")
        f.repo.saveProject(
            project.copy(
                tracks = listOf(
                    Track(id = "tv", type = TrackType.VIDEO, clips = listOf(Clip(id = "c1", mediaUri = "${project.id}/gone.mp4", startTimeMs = 0L, durationMs = 1_000L))),
                ),
            ),
        )
        val result = runCatching { codec(f).exportBackup(project.id, ByteArrayOutputStream()) }
        assertTrue(result.isFailure)
    }


    @Test
    fun exportResult_countsManifestBytesExactly() = runTest {
        val f = fixture()
        val project = f.repo.createProject("Counted")
        stageMedia(f, project.id, "c.mp4", "payload")
        f.repo.saveProject(
            project.copy(
                tracks = listOf(
                    Track(id = "tv", type = TrackType.VIDEO, clips = listOf(Clip(id = "c1", mediaUri = "${project.id}/c.mp4", startTimeMs = 0L, durationMs = 1_000L))),
                ),
            ),
        )
        val out = ByteArrayOutputStream()
        val result = codec(f).exportBackup(project.id, out)
        var sumOfEntryBytes = 0L
        var entries = 0
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                sumOfEntryBytes += readEntry(zip).size
                entries++
                zip.closeEntry()
            }
        }
        assertEquals(entries, result.entryCount)
        assertEquals(sumOfEntryBytes, result.totalBytes)
    }


    @Test
    fun captionFontRemapper_rewritesPathsAndProjectId() {
        val json = """{"projectId":"old","style":{"customFontPath":"/data/fonts/a.ttf","fontSizeScale":1.2}}"""
        assertEquals("/data/fonts/a.ttf", CaptionFontRemapper.extractFontPath(json))
        val moved = CaptionFontRemapper.withFontPath(json, "/data/fonts/b.ttf")
        assertTrue(moved.contains("/data/fonts/b.ttf"))
        assertTrue(moved.contains("1.2"))
        assertTrue(CaptionFontRemapper.withProjectId(moved, "new").contains("\"projectId\":\"new\""))
        assertEquals("not json", CaptionFontRemapper.withFontPath("not json", "/x"))
    }


    /** Copies every entry verbatim except media entries, whose first byte is flipped (same length). */
    private fun rebuildWithTamperedMedia(source: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var tamperedAny = false
        ZipInputStream(ByteArrayInputStream(source)).use { zipIn ->
            ZipOutputStream(out).use { zipOut ->
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    val bytes = readEntry(zipIn)
                    zipOut.putNextEntry(ZipEntry(entry.name))
                    if (entry.name.startsWith("media/") && bytes.isNotEmpty()) {
                        val mutated = bytes.copyOf()
                        mutated[0] = (mutated[0].toInt() xor 0x5A).toByte()
                        zipOut.write(mutated)
                        tamperedAny = true
                    } else {
                        zipOut.write(bytes)
                    }
                    zipOut.closeEntry()
                    zipIn.closeEntry()
                }
            }
        }
        assertTrue("archive must contain at least one media entry", tamperedAny)
        return out.toByteArray()
    }


    private fun readEntry(zip: ZipInputStream): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1024)
        while (true) {
            val read = zip.read(chunk)
            if (read < 0) break
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }
}
