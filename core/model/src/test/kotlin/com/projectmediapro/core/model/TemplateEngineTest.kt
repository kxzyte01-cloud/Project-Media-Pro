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
    @Test fun starterTemplateNamesAreUnique() {
        val names = StarterTemplates.all().map { it.name }
        assertEquals(names.size, names.distinct().size)
    }
}
