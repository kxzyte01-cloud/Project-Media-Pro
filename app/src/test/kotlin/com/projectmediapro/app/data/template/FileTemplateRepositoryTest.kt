package com.projectmediapro.app.data.template


import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.Slot
import com.projectmediapro.core.model.SlotRole
import com.projectmediapro.core.model.TrackType
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class FileTemplateRepositoryTest {


    @get:Rule
    val temp = TemporaryFolder()


    private var counter = 0
    private var now = 1_000L


    private fun repo(media: ProjectMediaStorage? = null) = FileTemplateRepository(
        directory = temp.root.resolve("templates").also { it.mkdirs() },
        idProvider = { "tpl${counter++}" },
        clock = { now },
        mediaStorage = media,
    )


    private fun stageMedia(media: ProjectMediaStorage, relativePath: String, payload: String): File {
        val file = requireNotNull(media.resolve(relativePath))
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(payload)
        return file
    }


    @Test
    fun createListSaveGet_roundTrips() = runTest {
        val repo = repo()
        val created = repo.createTemplate("  Studio Bold  ")
        assertEquals("Studio Bold", created.name)
        assertEquals(3, created.slots.size)
        now = 4_000L
        repo.saveTemplate(created.copy(description = "Clean studio look"))
        val loaded = requireNotNull(repo.getTemplate(created.id))
        assertEquals("Clean studio look", loaded.description)
        assertEquals(4_000L, loaded.updatedAt)
        assertEquals(1, repo.listTemplates().size)
    }


    @Test
    fun positionedAudioSlotsAndLanes_survivePersistence() = runTest {
        val repo = repo()
        val created = repo.createTemplate("Cinema Wide")
        val withSlots = created.copy(
            slots = created.slots + Slot(
                id = "sfx",
                label = "SFX",
                requiredType = TrackType.AUDIO,
                role = SlotRole.AUDIO,
                startTimeMs = 15_000L,
                audioLane = AudioLane.SFX,
                durationMs = 1_200L,
            ),
        )
        repo.saveTemplate(withSlots)
        val restored = requireNotNull(repo.getTemplate(created.id))
        val sfx = restored.slots.first { it.id == "sfx" }
        assertEquals(15_000L, sfx.startTimeMs)
        assertEquals(AudioLane.SFX, sfx.audioLane)
    }


    @Test
    fun delete_removesRecordAndBundledMedia() = runTest {
        val media = ProjectMediaStorage(temp.newFolder("template_media"))
        val repo = repo(media)
        val created = repo.createTemplate("Mine")
        stageMedia(media, "${created.id}/locked.mp4", "x")
        repo.deleteTemplate(created.id)
        assertNull(repo.getTemplate(created.id))
        assertTrue(media.listMediaFiles(created.id).isEmpty())
    }


    @Test
    fun corruptTemplateFile_isSkipped() = runTest {
        val repo = repo()
        val created = repo.createTemplate("Good")
        temp.root.resolve("templates/broken.pmt.json").writeText("{ nope")
        val list = repo.listTemplates()
        assertEquals(1, list.size)
        assertEquals(created.id, list[0].id)
    }


    @Test
    fun invalidIdsAndNames_areHandled() = runTest {
        val repo = repo()
        assertNull(repo.getTemplate("../evil"))
        assertEquals("", FileTemplateRepository.normalizeName("   "))
        assertEquals(80, FileTemplateRepository.normalizeName("x".repeat(200)).length)
        assertNotNull(repo.createTemplate("Name"))
    }
}
