package com.projectmediapro.app.data.template


import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.ImportedAudio
import com.projectmediapro.app.data.media.ImportedOverlay
import com.projectmediapro.app.data.media.ImportedVideo
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.app.data.project.FileProjectRepository
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Slot
import com.projectmediapro.core.model.SlotRole
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class TemplateProjectCreatorTest {


    @get:Rule
    val temp = TemporaryFolder()


    private var counter = 0
    private fun nextId() = "id${counter++}"


    private class FakeCaptionRepo : CaptionRepository {
        val saved = mutableMapOf<String, CaptionDocument>()
        override suspend fun loadCaptions(projectId: String): CaptionDocument? = saved[projectId]
        override suspend fun saveCaptions(document: CaptionDocument) { saved[document.projectId] = document }
        override suspend fun deleteCaptions(projectId: String) { saved.remove(projectId) }
    }


    private class Fixture {
        lateinit var projectRepo: FileProjectRepository
        lateinit var projectMedia: ProjectMediaStorage
        lateinit var templateMedia: ProjectMediaStorage
        val captions = FakeCaptionRepo()
    }


    private fun fixture(): Fixture = Fixture().apply {
        projectMedia = ProjectMediaStorage(temp.newFolder("media"))
        templateMedia = ProjectMediaStorage(temp.newFolder("template_media"))
        projectRepo = FileProjectRepository(
            directory = temp.newFolder("projects"),
            idProvider = { nextId() },
            clock = { 1_000L },
            mediaStorage = projectMedia,
        )
    }


    private fun stage(media: ProjectMediaStorage, projectId: String, extension: String): String {
        val rel = media.clipRelativePath(projectId, nextId(), extension)
        val file = requireNotNull(media.resolve(rel))
        requireNotNull(file.parentFile).mkdirs()
        file.writeText("payload")
        return rel
    }


    private fun videoImporter(f: Fixture, durationMs: Long = 8_000L) = object : VideoImporter {
        override suspend fun importVideo(projectId: String, sourceUri: String): ImportedVideo =
            ImportedVideo(stage(f.projectMedia, projectId, "mp4"), durationMs, 1920, 1080, 0, 30f, true)
    }


    private fun audioImporter(f: Fixture, durationMs: Long = 30_000L) = object : AudioImporter {
        override suspend fun importAudio(projectId: String, sourceUri: String): ImportedAudio =
            ImportedAudio(stage(f.projectMedia, projectId, "m4a"), durationMs, 44_100, 2)
    }


    private fun overlayImporter(f: Fixture, isVideo: Boolean, durationMs: Long) = object : OverlayImporter {
        override suspend fun importOverlay(projectId: String, sourceUri: String): ImportedOverlay =
            ImportedOverlay(
                stage(f.projectMedia, projectId, if (isVideo) "mp4" else "png"),
                1080, 1920, isVideo, durationMs,
            )
    }


    private fun creator(
        f: Fixture,
        video: VideoImporter = videoImporter(f),
        audio: AudioImporter = audioImporter(f),
        overlay: OverlayImporter = overlayImporter(f, false, 0L),
    ) = TemplateProjectCreator(
        projectRepository = f.projectRepo,
        projectMediaStorage = f.projectMedia,
        templateMediaStorage = f.templateMedia,
        videoImporter = video,
        audioImporter = audio,
        overlayImporter = overlay,
        idProvider = { nextId() },
        captionRepository = f.captions,
    )


    @Test
    fun createsProject_withPositionedAudioLanesAndCaptionStyle() = runTest {
        val f = fixture()
        val template = Template(
            id = "tpl",
            name = "Glass Lyric",
            canvasAspect = CanvasAspect.RATIO_9_16,
            captionStyleJson = "{\"templateId\":\"KINETIC_COLLAGE\"}",
            slots = listOf(
                Slot(id = "v1", label = "Video 1", requiredType = TrackType.VIDEO, durationMs = 6_000L),
                Slot(id = "a1", label = "Song", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, audioLane = AudioLane.MUSIC),
                Slot(
                    id = "a2", label = "SFX", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO,
                    startTimeMs = 5_000L, audioLane = AudioLane.SFX, durationMs = 1_000L,
                ),
            ),
        )
        val projectId = creator(f).createProjectFromTemplate(
            template,
            "My Lyric Edit",
            mapOf("v1" to "content://video/1", "a1" to "content://audio/1", "a2" to "content://audio/2"),
        )
        val project = requireNotNull(f.projectRepo.getProject(projectId))
        assertEquals(CanvasAspect.RATIO_9_16, project.canvasAspect)
        assertEquals(6_000L, project.videoClips()[0].durationMs)
        val audio = project.audioClips()
        assertEquals(2, audio.size)
        assertEquals(0L, audio[0].startTimeMs)
        assertEquals(5_000L, audio[1].startTimeMs)
        assertEquals(2, project.tracks.count { it.type == TrackType.AUDIO })
        assertNotNull(f.captions.saved[projectId])
    }


    @Test
    fun videoPipOverlay_keepsSourceDurationAndChromaKey() = runTest {
        val f = fixture()
        val template = Template(
            id = "tpl",
            name = "Neon Pulse",
            slots = listOf(
                Slot(id = "v1", label = "Video 1", requiredType = TrackType.VIDEO, durationMs = 10_000L),
                Slot(
                    id = "pip", label = "Green Screen", requiredType = TrackType.OVERLAY,
                    role = SlotRole.OVERLAY, isReplaceable = true, durationMs = 4_000L,
                    isVideo = true, muted = true, chromaKey = ChromaKeyConfig(enabled = true),
                ),
            ),
        )
        val projectId = creator(
            f,
            overlay = overlayImporter(f, isVideo = true, durationMs = 12_000L),
        ).createProjectFromTemplate(
            template,
            "PiP Edit",
            mapOf("v1" to "content://video/1", "pip" to "content://video/green"),
        )
        val project = requireNotNull(f.projectRepo.getProject(projectId))
        val pip = project.overlayClips().single()
        assertTrue(pip.isVideo)
        assertTrue(pip.hasActiveChromaKey)
        assertEquals(12_000L, pip.sourceDurationMs)
        assertEquals(4_000L, pip.durationMs)
    }


    @Test
    fun failedSlotImport_rollsBackProjectAndMedia() = runTest {
        val f = fixture()
        val failingVideo = object : VideoImporter {
            override suspend fun importVideo(projectId: String, sourceUri: String): ImportedVideo {
                stage(f.projectMedia, projectId, "mp4")
                throw VideoImportException(VideoImportException.Reason.NOT_A_VIDEO)
            }
        }
        val template = Template(
            id = "tpl",
            name = "Rhythm Cut",
            slots = listOf(Slot(id = "v1", label = "Video 1", requiredType = TrackType.VIDEO)),
        )
        val result = runCatching {
            creator(f, video = failingVideo)
                .createProjectFromTemplate(template, "Doomed", mapOf("v1" to "content://video/bad"))
        }
        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull()
        assertTrue(failure is TemplateSlotImportException)
        assertEquals(TrackType.VIDEO, (failure as TemplateSlotImportException).trackType)
        assertTrue(f.projectRepo.listProjects().isEmpty())
        assertTrue(f.projectMedia.orphanedProjectIds(emptySet()).isEmpty())
    }
}
