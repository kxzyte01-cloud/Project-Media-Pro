package com.projectmediapro.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveCTemplateAndNewsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun newsPackagePresetsBuildDistinctZOrderedStacksAndAddAllInOneStep() {
        var nextId = 1
        val project = Project(
            id = "p1",
            title = "Broadcast Test",
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )

        for (preset in NewsPackagePreset.entries) {
            val overlays = preset.buildOverlays(
                startTimeMs = 2_000L,
                durationMs = 6_000L,
                idProvider = { "ov_${nextId++}" },
            )
            assertTrue("Preset ${preset.name} should emit at least 2 stacked overlays", overlays.size >= 2)
            assertEquals(overlays.size, overlays.map { it.id }.distinct().size)
            assertTrue(overlays.all { it.startTimeMs >= 2_000L && it.durationMs > 0L })

            val updated = NewsOverlayEngine.addAll(project, overlays)
            assertEquals(overlays.size, updated.newsOverlays.size)
        }
    }

    @Test
    fun clearCustomFontPathClearsOnlyMatchingFontAndPreservesOthers() {
        val targetPath = "/data/user/0/com.projectmediapro/files/fonts/display.ttf"
        val otherPath = "/data/user/0/com.projectmediapro/files/fonts/serif.otf"
        val clipA = Clip(
            id = "t1",
            mediaUri = "",
            startTimeMs = 0L,
            durationMs = 3_000L,
            sourceDurationMs = 3_000L,
            textContent = "Title",
            textStyle = TextOverlayStyle(customFontPath = targetPath),
        )
        val clipB = Clip(
            id = "t2",
            mediaUri = "",
            startTimeMs = 0L,
            durationMs = 3_000L,
            sourceDurationMs = 3_000L,
            textContent = "Subtitle",
            textStyle = TextOverlayStyle(customFontPath = otherPath),
        )
        val project = Project(
            id = "p2",
            title = "Font Test",
            tracks = listOf(Track(id = "text_1", type = TrackType.TEXT, clips = listOf(clipA, clipB))),
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )

        val cleared = TextTrackEngine.clearCustomFontPath(project, targetPath)
        val textClips = cleared.tracks.first().clips
        assertNull(textClips[0].textStyle?.customFontPath)
        assertEquals(otherPath, textClips[1].textStyle?.customFontPath)
    }

    @Test
    fun textOverlayStyleSchemaV1RoundTripWithAndWithoutCustomFontPath() {
        val legacyJson = """{"textSizeFraction":0.06,"isBold":true}"""
        val decodedLegacy = json.decodeFromString<TextOverlayStyle>(legacyJson)
        assertNull(decodedLegacy.customFontPath)
        assertEquals(0.06f, decodedLegacy.textSizeFraction, 0.0001f)

        val custom = TextOverlayStyle(textSizeFraction = 0.07f, customFontPath = "/fonts/brand.ttf")
        val roundTripped = json.decodeFromString<TextOverlayStyle>(json.encodeToString(custom))
        assertEquals("/fonts/brand.ttf", roundTripped.customFontPath)
    }

    @Test
    fun templateConverterAndApplierPreserveNewsOverlaysAndResolveVariables() {
        val textClip = Clip(
            id = "txt1",
            mediaUri = "",
            startTimeMs = 0L,
            durationMs = 4_000L,
            sourceDurationMs = 4_000L,
            textContent = "Welcome to {{show_name}}",
            textStyle = TextOverlayStyle(textSizeFraction = 0.06f),
        )
        val videoClip = Clip(
            id = "vid1",
            mediaUri = "content://media/1",
            startTimeMs = 0L,
            durationMs = 5_000L,
            sourceDurationMs = 5_000L,
        )
        val newsItem = NewsOverlayItem(
            id = "news1",
            templateId = NewsTemplateId.SPEAKER_LOWER_THIRD,
            headline = "{{anchor_name}}",
            subline = "{{show_name}} Live",
            badgeLabel = "{{city}}",
            startTimeMs = 500L,
            durationMs = 4_000L,
            content = NewsContentConfig(
                locationLabel = "{{studio_city}}",
                tickerItems = listOf(TickerItem(text = "{{ticker_item}}", delta = "{{delta_val}}")),
            ),
        )
        val sourceProject = Project(
            id = "src1",
            title = "News Show",
            tracks = listOf(
                Track(id = "v1", type = TrackType.VIDEO, clips = listOf(videoClip)),
                Track(id = "t1", type = TrackType.TEXT, clips = listOf(textClip)),
            ),
            newsOverlays = listOf(newsItem),
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val baseTemplate = Template(
            id = "tpl_1",
            name = "News Package",
            description = "",
            updatedAt = 1_000L,
        )

        var idCounter = 1
        val template = ProjectToTemplateConverter.fromProject(
            baseTemplate = baseTemplate,
            project = sourceProject,
            description = "Reusable desk",
            replaceableClipIds = setOf("vid1"),
            lockedMediaPathsByClipId = emptyMap(),
            idProvider = { "gen_${idCounter++}" },
        )

        assertEquals(1, template.newsOverlays.size)
        val extractedKeys = template.variables.map { it.key }
        assertTrue(extractedKeys.contains("show_name"))
        assertTrue(extractedKeys.contains("anchor_name"))
        assertTrue(extractedKeys.contains("city"))
        assertTrue(extractedKeys.contains("studio_city"))
        assertTrue(extractedKeys.contains("ticker_item"))
        assertTrue(extractedKeys.contains("delta_val"))

        val baseProject = Project(
            id = "dst1",
            title = "New Episode",
            createdAt = 2_000L,
            updatedAt = 2_000L,
        )
        val slotId = template.slots.first().id
        val applied = TemplateApplier.buildProjectFromTemplate(
            baseProject = baseProject,
            template = template,
            resolvedMediaBySlotId = mapOf(
                slotId to ResolvedTemplateMedia(
                    relativePath = "media/new.mp4",
                    durationMs = 5_000L,
                    isVideo = true,
                ),
            ),
            idProvider = { "applied_${idCounter++}" },
            variableValues = mapOf(
                "show_name" to "Evening Desk",
                "anchor_name" to "A. Sen",
                "city" to "Kolkata",
                "studio_city" to "KOLKATA DESK",
                "ticker_item" to "NIFTY 50",
                "delta_val" to "+1.2%",
            ),
        )

        val appliedText = applied.tracks.first { it.type == TrackType.TEXT }.clips.first()
        assertEquals("Welcome to Evening Desk", appliedText.textContent)
        assertEquals(1, applied.newsOverlays.size)
        assertEquals("A. Sen", applied.newsOverlays.first().headline)
        assertEquals("Evening Desk Live", applied.newsOverlays.first().subline)
        assertEquals("Kolkata", applied.newsOverlays.first().badgeLabel)
        assertEquals("KOLKATA DESK", applied.newsOverlays.first().content.locationLabel)
        assertEquals("NIFTY 50", applied.newsOverlays.first().content.tickerItems.first().text)
        assertEquals("+1.2%", applied.newsOverlays.first().content.tickerItems.first().delta)
    }

    @Test
    fun extractKeysReturnsDistinctOrderedTokens() {
        val keys = TemplateVariableResolver.extractKeys("{{title}} by {{author}} — {{title}}")
        assertEquals(listOf("title", "author"), keys)
        assertTrue(TemplateVariableResolver.extractKeys("plain text without tokens").isEmpty())
    }
}
