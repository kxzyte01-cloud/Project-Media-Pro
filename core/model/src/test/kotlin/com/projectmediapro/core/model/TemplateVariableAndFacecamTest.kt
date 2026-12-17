package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateVariableAndFacecamTest {

    private var counter = 0
    private fun nextId(): String = "gen-${counter++}"

    @Test
    fun `resolver handles overrides defaults empty clearing unknown tokens whitespace and regex metachars`() {
        val vars = listOf(
            TemplateVariable(key = "hook", label = "Hook", defaultValue = "DEFAULT HOOK", maxLength = 24),
            TemplateVariable(key = "handle", label = "Handle", defaultValue = "@creator", maxLength = 16),
        )
        // Omitted key falls back to defaultValue; whitespace inside token resolves; unknown token preserved
        assertEquals(
            "WIN! by @creator {{missing}}",
            TemplateVariableResolver.resolveText(
                rawText = "{{ hook }} by {{handle}} {{missing}}",
                variables = vars,
                overrides = mapOf("hook" to "  WIN!  "),
            ),
        )
        // Explicit blank override intentionally clears optional variable
        assertEquals(
            "",
            TemplateVariableResolver.resolveText(
                rawText = "{{handle}}",
                variables = vars,
                overrides = mapOf("handle" to "   "),
            ),
        )
        // Non-recursive and safe against $0/$1/\ regex replacement metacharacters
        assertEquals(
            "{{handle}} $0 $1 \\x | @me",
            TemplateVariableResolver.resolveText(
                rawText = "{{hook}} | {{handle}}",
                variables = vars,
                overrides = mapOf("hook" to "{{handle}} $0 $1 \\x", "handle" to "@me"),
            ),
        )
    }

    @Test
    fun `sanitizeAll deduplicates colliding keys drops non-ASCII keys and truncates emoji safely`() {
        val vars = TemplateVariable.sanitizeAll(
            listOf(
                TemplateVariable(key = " hook ", label = "First", defaultValue = "A", maxLength = 10),
                TemplateVariable(key = "hook", label = "Duplicate", defaultValue = "B", maxLength = 20),
                TemplateVariable(key = "日本語", label = "NonAscii", defaultValue = "X"),
            ),
        )
        assertEquals(1, vars.size)
        assertEquals("hook", vars[0].key)
        assertEquals("First", vars[0].label)

        // Emoji fire (U+1F525) is 2 UTF-16 chars; cutting at 3 must not leave an unpaired high surrogate
        val truncated = TemplateVariable.truncateSafe("AB\uD83D\uDD25Z", 3)
        assertEquals("AB", truncated)
        assertFalse(truncated.last().isHighSurrogate())
    }

    @Test
    fun `facecam gameplay starter builds 9_16 project with masked animated PiP and auto-span handle`() {
        val template = requireNotNull(StarterTemplates.findById(StarterTemplates.VERTICAL_FACECAM_GAMEPLAY_ID))
        assertEquals(CanvasAspect.RATIO_9_16, template.canvasAspect)
        assertEquals(CanvasBackground.BLURRED_FILL, template.canvasBackground)
        assertEquals(2, template.variables.size)

        val resolvedMedia = mapOf(
            "fg-v1" to ResolvedTemplateMedia("media/gameplay.mp4", durationMs = 24_000L, isVideo = true),
            "fg-ov1" to ResolvedTemplateMedia("media/facecam.mp4", durationMs = 15_000L, isVideo = true),
            "fg-a1" to ResolvedTemplateMedia("media/music.mp3", durationMs = 60_000L, isVideo = false),
        )
        val project = TemplateApplier.buildProjectFromTemplate(
            baseProject = Project(id = "p-fg", title = "Clutch Clip"),
            template = template,
            resolvedMediaBySlotId = resolvedMedia,
            idProvider = ::nextId,
            variableValues = mapOf(
                "hook_title" to "1V4 ACE CLUTCH!",
                "creator_handle" to "@ProGamer",
            ),
        )

        assertEquals(CanvasAspect.RATIO_9_16, project.canvasAspect)
        assertEquals(CanvasBackground.BLURRED_FILL, project.canvasBackground)
        assertEquals(24_000L, project.videoClips().single().durationMs)

        // Facecam PiP (15s) shorter than gameplay (24s): never stretches past sourceDurationMs
        val pip = project.overlayClips().single()
        assertTrue(pip.isVideo)
        assertEquals(15_000L, pip.durationMs)
        assertEquals(15_000L, pip.trimEndMs)
        assertTrue(pip.hasActiveMask)
        assertTrue(pip.hasActiveAnimation)
        assertEquals(ClipMaskShape.ROUNDED_RECT, pip.mask?.layers?.firstOrNull()?.shape)

        // Variable text clips: hook is 3.5s, handle auto-spans full 24s gameplay
        val texts = project.textClips()
        assertEquals(2, texts.size)
        assertEquals("1V4 ACE CLUTCH!", texts[0].textContent)
        assertEquals(3_500L, texts[0].durationMs)
        assertEquals("@ProGamer", texts[1].textContent)
        assertEquals(24_000L, texts[1].durationMs)

        // Round-trip via ProjectToTemplateConverter preserves mask and animation
        val savedTemplate = ProjectToTemplateConverter.fromProject(
            baseTemplate = Template(id = "t-save", name = "Saved Facecam"),
            project = project,
            description = "Saved",
            replaceableClipIds = setOf(pip.id),
            lockedMediaPathsByClipId = emptyMap(),
            idProvider = ::nextId,
        )
        assertNotNull(savedTemplate.overlaySlots().single().mask)
        assertNotNull(savedTemplate.overlaySlots().single().animation)
        assertNotNull(savedTemplate.textClips.first().animation)
    }

    @Test
    fun `picking static image for video overlay slot keeps image type and spans gameplay`() {
        val template = requireNotNull(StarterTemplates.findById(StarterTemplates.VERTICAL_FACECAM_GAMEPLAY_ID))
        val project = TemplateApplier.buildProjectFromTemplate(
            baseProject = Project(id = "p-img", title = "Static Avatar"),
            template = template,
            resolvedMediaBySlotId = mapOf(
                "fg-v1" to ResolvedTemplateMedia("media/gameplay.mp4", durationMs = 12_000L, isVideo = true),
                "fg-ov1" to ResolvedTemplateMedia("media/avatar.png", durationMs = 0L, isVideo = false),
            ),
            idProvider = ::nextId,
            variableValues = mapOf("creator_handle" to ""), // intentionally cleared
        )

        val overlay = project.overlayClips().single()
        assertFalse(overlay.isVideo)
        assertEquals(12_000L, overlay.durationMs)
        // Cleared creator_handle is omitted; hook_title keeps default
        assertEquals(1, project.textClips().size)
        assertEquals("INSANE CLUTCH!", project.textClips().single().textContent)
    }

    @Test
    fun `template serializer round-trips facecam starter and loads legacy schema-v1 json`() {
        val starter = requireNotNull(StarterTemplates.findById(StarterTemplates.VERTICAL_FACECAM_GAMEPLAY_ID))
        val encoded = TemplateSerializer.serialize(starter)
        val decoded = TemplateSerializer.deserialize(encoded)
        assertEquals(starter.id, decoded.id)
        assertEquals(2, decoded.variables.size)
        assertNotNull(decoded.overlaySlots().single().mask)
        assertNotNull(decoded.overlaySlots().single().animation)

        val legacyJson = """{"id":"old-1","name":"Legacy","slots":[],"schemaVersion":1}"""
        val legacy = TemplateSerializer.deserialize(legacyJson)
        assertEquals("old-1", legacy.id)
        assertTrue(legacy.variables.isEmpty())
    }
}
