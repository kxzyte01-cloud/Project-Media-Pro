package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSerializerTest {
    @Test fun legacyV1JsonDeserializesWithDefaults() {
        val legacyJson = "{\"id\":\"p1\",\"title\":\"Legacy\",\"schemaVersion\":1,\"tracks\":[{\"id\":\"t1\",\"type\":\"AUDIO\",\"clips\":[{\"id\":\"c1\",\"mediaUri\":\"a.mp3\",\"startTimeMs\":30000,\"durationMs\":5000}]}]}"
        val project = ProjectSerializer.deserialize(legacyJson)
        assertEquals(AudioLane.MUSIC, project.tracks.first().audioLane)
        assertEquals(ExportCodec.H264, project.exportCodec)
        assertEquals(CanvasBackground.BLACK, project.canvasBackground)
        assertEquals(0xFF000000L, project.canvasBackgroundColorArgb)
        assertTrue(project.lyricDanceSettings.autoDanceEnabled)
        assertEquals(30_000L, project.audioClips().single().startTimeMs)
    }
    @Test fun roundTripPreservesRainGlassAndTemplateAudioLane() {
        val project = Project(
            id = "p4", title = "FX",
            tracks = listOf(Track(id = "t-v", type = TrackType.VIDEO, clips = listOf(Clip(id = "v1", mediaUri = "v.mp4", startTimeMs = 0L, durationMs = 5_000L, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.CINEMA, motionBlur = MotionBlurConfig(intensity = 0.6f), rainGlass = RainGlassConfig.forPreset(RainGlassPreset.MIDNIGHT_RAIN)))))),
        )
        val restored = ProjectSerializer.deserialize(ProjectSerializer.serialize(project))
        val fx = requireNotNull(restored.videoClips().single().visualEffects)
        assertEquals(0.6f, requireNotNull(fx.motionBlur).intensity, 0.0001f)
        assertEquals(RainGlassPreset.MIDNIGHT_RAIN, requireNotNull(fx.rainGlass).preset)
        val template = Template(id = "tpl", name = "Clean Name", slots = listOf(Slot(id = "s1", label = "VO", requiredType = TrackType.AUDIO, audioLane = AudioLane.SFX, startTimeMs = 12_000L)))
        assertEquals(AudioLane.SFX, TemplateSerializer.deserialize(TemplateSerializer.serialize(template)).slots.single().audioLane)
    }

    @Test fun futureSchemaVersionThrowsTypedExceptionAndPeekDetectsVersion() {
        // Even without v1 required fields (id/title/tracks), schemaVersion=2 must fail with UnsupportedSchemaVersionException.
        val futureJson = """{"schemaVersion":2,"unknownFutureField":true}"""
        assertEquals(2, ProjectSerializer.peekSchemaVersion(futureJson))
        assertNull(ProjectSerializer.peekSchemaVersion("not-valid-json"))
        val ex = assertThrows(UnsupportedSchemaVersionException::class.java) {
            ProjectSerializer.deserialize(futureJson)
        }
        assertEquals(2, ex.version)
    }

    @Test fun unknownKeysInCurrentSchemaRoundTripSafely() {
        val forwardCompatJson = """{"id":"p-compat","title":"Compat","schemaVersion":1,"futureOptionalFlag":true,"tracks":[]}"""
        val restored = ProjectSerializer.deserialize(forwardCompatJson)
        assertEquals("p-compat", restored.id)
        assertEquals("Compat", restored.title)
        assertEquals(Project.CURRENT_SCHEMA_VERSION, restored.schemaVersion)
    }
}
