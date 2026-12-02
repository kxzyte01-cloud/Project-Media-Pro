package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateEngineTest {
    private var counter = 0
    private fun nextId(): String = "gen-${counter++}"
    private fun starter(): Template = requireNotNull(StarterTemplates.findById(StarterTemplates.QUICK_BEAT_MONTAGE_ID))

    @Test fun applierPositionsAudioAndNeverStretchesShortMedia() {
        val template = starter().copy(slots = starter().audioSlots().map { it.copy(startTimeMs = 30_000L) } + starter().mainVideoSlots())
        val media = template.slots.associate { it.id to ResolvedTemplateMedia("media/${it.id}.bin", 4_000L) }
        val project = TemplateApplier.buildProjectFromTemplate(Project(id = "p", title = "T"), template, media, ::nextId)
        assertEquals(30_000L, project.audioClips().single().startTimeMs)
        for (clip in project.videoClips()) assertTrue(clip.trimEndMs <= 4_000L)
    }
    @Test fun remixPresetsNeverTouchAudioPositionsAndStarterNamesAreClean() {
        var project = VideoTrackEngine.appendClip(Project(id = "p", title = "T"), Clip(id = "v1", mediaUri = "a.mp4", startTimeMs = 0L, durationMs = 4_000L, trimStartMs = 0L, trimEndMs = 4_000L, sourceDurationMs = 4_000L, isVideo = true), "t-v")
        project = AudioTrackEngine.addPositionedClip(project, Clip(id = "m1", mediaUri = "m.mp3", startTimeMs = 22_000L, durationMs = 8_000L, trimStartMs = 0L, trimEndMs = 8_000L, sourceDurationMs = 8_000L), "t-a")
        for (preset in RemixPreset.entries) assertEquals(22_000L, ProjectRemixEngine.buildRemix(project, preset).audioClips().single().startTimeMs)
        val names = StarterTemplates.all().map { it.name }
        assertEquals(names.size, names.distinct().size)
    }
}
