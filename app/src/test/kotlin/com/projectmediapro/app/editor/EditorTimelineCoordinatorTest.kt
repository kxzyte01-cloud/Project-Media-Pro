package com.projectmediapro.app.editor

import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.MotionBlurConfig
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorTimelineCoordinatorTest {

    private class InMemoryPersistence(initial: Project) : EditorProjectPersistence {
        var latest: Project = initial
        override suspend fun load(projectId: String): Project? =
            if (latest.id == projectId) latest else null
        override suspend fun save(project: Project) {
            latest = project
        }
    }

    private val noOpMediaIndex = object : EditorMediaIndexPort {
        override fun index(project: Project): EditorMediaIndex = EditorMediaIndex()
    }

    private val noOpCaptionStore = object : EditorCaptionStore {
        override suspend fun load(projectId: String): CaptionDocument? = null
        override suspend fun save(document: CaptionDocument) = Unit
        override suspend fun delete(projectId: String) = Unit
    }

    private fun sampleProject(): Project {
        val videoClip = Clip(
            id = "clip-1",
            mediaUri = "media/clip1.mp4",
            startTimeMs = 0L,
            durationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            sourceDurationMs = 10_000L,
        )
        val audioClip = Clip(
            id = "aud-1",
            mediaUri = "media/song.mp3",
            startTimeMs = 0L,
            durationMs = 12_000L,
            trimStartMs = 0L,
            trimEndMs = 12_000L,
            sourceDurationMs = 12_000L,
        )
        val fastAudioClip = Clip(
            id = "aud-2x",
            mediaUri = "media/fast.mp3",
            startTimeMs = 0L,
            durationMs = 6_000L,
            trimStartMs = 0L,
            trimEndMs = 12_000L,
            sourceDurationMs = 12_000L,
            playbackSpeed = 2.0f,
        )
        val overlayClip = Clip(
            id = "ov-1",
            mediaUri = "media/ov1.mp4",
            startTimeMs = 1_000L,
            durationMs = 4_000L,
            trimStartMs = 0L,
            trimEndMs = 4_000L,
            sourceDurationMs = 4_000L,
            isVideo = true,
        )
        val textClip = Clip(
            id = "txt-1",
            mediaUri = "",
            startTimeMs = 2_000L,
            durationMs = 4_000L,
            textContent = "Studio",
        )
        return Project(
            id = "proj-1",
            title = "Test Edit",
            durationMs = 12_000L,
            tracks = listOf(
                Track(id = "track-v", type = TrackType.VIDEO, clips = listOf(videoClip)),
                Track(
                    id = "track-a",
                    type = TrackType.AUDIO,
                    audioLane = AudioLane.MUSIC,
                    clips = listOf(audioClip, fastAudioClip),
                ),
                Track(id = "track-ov", type = TrackType.OVERLAY, clips = listOf(overlayClip)),
                Track(id = "track-txt", type = TrackType.TEXT, clips = listOf(textClip)),
            ),
        )
    }

    @Test
    fun applyClipEffects_andUndoRedo_persistsRainGlassAndMotionBlur() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val persistence = InMemoryPersistence(sampleProject())
        val store = EditorProjectStore(persistence, noOpMediaIndex, noOpCaptionStore, dispatcher)
        var nextId = 0
        val coordinator = EditorTimelineCoordinator(store) { "id-${++nextId}" }

        store.load("proj-1")
        store.updateLoaded { it.copy(selectedClipId = "clip-1") }

        val updatedEffects = ClipVisualEffects(
            rainGlass = RainGlassConfig(enabled = true, density = 0.65f),
            motionBlur = MotionBlurConfig(intensity = 0.45f),
        )
        val outcome = coordinator.applyClipEffects(updatedEffects)
        assertEquals(EditorEditOutcome.APPLIED, outcome)

        val afterApply = requireNotNull(store.loadedOrNull)
        val editedEffects = requireNotNull(afterApply.project.videoClips().first().visualEffects)
        val rain = requireNotNull(editedEffects.rainGlass)
        val blur = requireNotNull(editedEffects.motionBlur)
        assertTrue(rain.enabled)
        assertEquals(0.65f, rain.density, 0.001f)
        assertEquals(0.45f, blur.intensity, 0.001f)
        assertTrue(afterApply.canUndo)

        store.stepHistory(forward = false)
        val afterUndo = requireNotNull(store.loadedOrNull)
        assertFalse(afterUndo.project.videoClips().first().visualEffects?.rainGlass?.enabled == true)
        assertTrue(afterUndo.canRedo)

        store.stepHistory(forward = true)
        val afterRedo = requireNotNull(store.loadedOrNull)
        assertTrue(afterRedo.project.videoClips().first().visualEffects?.rainGlass?.enabled == true)
    }

    @Test
    fun applyChromaKey_andApplyVolumeWithBoostAndSweep_updateSelectedClips() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val persistence = InMemoryPersistence(sampleProject())
        val store = EditorProjectStore(persistence, noOpMediaIndex, noOpCaptionStore, dispatcher)
        val coordinator = EditorTimelineCoordinator(store)

        store.load("proj-1")
        store.updateLoaded { it.copy(selectedClipId = "ov-1") }

        val chroma = ChromaKeyConfig(enabled = true, similarity = 0.28f, smoothness = 0.12f)
        assertEquals(EditorEditOutcome.APPLIED, coordinator.applyChromaKey(chroma))

        val updatedOverlay = requireNotNull(store.loadedOrNull).project.overlayClips().first()
        val savedChroma = requireNotNull(updatedOverlay.chromaKey)
        assertTrue(savedChroma.enabled)
        assertEquals(0.28f, savedChroma.similarity, 0.001f)

        store.updateLoaded { it.copy(selectedClipId = "clip-1") }
        val enhance = AudioEnhanceConfig(
            muffledSweep = MuffledSweepConfig(mode = MuffledSweepMode.INTRO, cutoffHz = 750f),
        )
        assertEquals(
            EditorEditOutcome.APPLIED,
            coordinator.applyVolume(
                volume = 1.0f,
                audioBoost = 4.0f,
                fadeInMs = 300L,
                fadeOutMs = 500L,
                audioEnhance = enhance,
            ),
        )

        val clip = requireNotNull(store.loadedOrNull).project.videoClips().first()
        assertEquals(1.0f, clip.volume, 0.001f)
        assertEquals(4.0f, clip.audioBoost, 0.001f)
        assertEquals(300L, clip.audioFadeInMs)
        assertEquals(500L, clip.audioFadeOutMs)
        assertEquals(MuffledSweepMode.INTRO, clip.audioEnhance?.muffledSweep?.mode)
    }

    @Test
    fun toggleSelectedMute_andSplitAtPlayhead_andSnapCutsToBeats() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val persistence = InMemoryPersistence(sampleProject())
        val store = EditorProjectStore(persistence, noOpMediaIndex, noOpCaptionStore, dispatcher)
        var counter = 0
        val coordinator = EditorTimelineCoordinator(store) { "split-${++counter}" }

        store.load("proj-1")
        store.updateLoaded { it.copy(selectedClipId = "clip-1") }

        assertEquals(EditorEditOutcome.APPLIED, coordinator.toggleSelectedMute())
        assertTrue(requireNotNull(store.loadedOrNull).project.videoClips().first().muted)

        assertEquals(EditorEditOutcome.APPLIED, coordinator.splitAtPlayhead(4_000L))
        val splitClips = requireNotNull(store.loadedOrNull).project.videoClips()
        assertEquals(2, splitClips.size)
        assertEquals(4_000L, splitClips[0].durationMs)
        assertEquals(6_000L, splitClips[1].durationMs)

        assertEquals(
            EditorEditOutcome.APPLIED,
            coordinator.tapBeatMarker(4_120L, BeatEffectKind.FLASH),
        )
        assertEquals(EditorEditOutcome.APPLIED, coordinator.snapCutsToBeats())
        val snappedClips = requireNotNull(store.loadedOrNull).project.videoClips()
        assertEquals(2, snappedClips.size)
        assertEquals(4_120L, snappedClips[0].durationMs)
    }

    @Test
    fun trimLeftAndRightToPlayhead_worksAcrossAudioSpeedVideoPipAndText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val persistence = InMemoryPersistence(sampleProject())
        val store = EditorProjectStore(persistence, noOpMediaIndex, noOpCaptionStore, dispatcher)
        val coordinator = EditorTimelineCoordinator(store)

        store.load("proj-1")

        // 1.0x Audio: "From Here" at 4s (keeps clip anchored at 4s) then "Till Here" at 9s
        store.updateLoaded { it.copy(selectedClipId = "aud-1") }
        assertEquals(EditorEditOutcome.APPLIED, coordinator.trimLeftToPlayhead(4_000L))
        val afterAudioFrom = requireNotNull(store.loadedOrNull).project.audioClips().first { it.id == "aud-1" }
        assertEquals(4_000L, afterAudioFrom.startTimeMs)
        assertEquals(4_000L, afterAudioFrom.trimStartMs)
        assertEquals(8_000L, afterAudioFrom.durationMs)

        assertEquals(EditorEditOutcome.APPLIED, coordinator.trimRightToPlayhead(9_000L))
        val afterAudioTill = requireNotNull(store.loadedOrNull).project.audioClips().first { it.id == "aud-1" }
        assertEquals(4_000L, afterAudioTill.startTimeMs)
        assertEquals(9_000L, afterAudioTill.trimEndMs)
        assertEquals(5_000L, afterAudioTill.durationMs)

        // 2.0x Audio: "From Here" at 2s advances source trimStartMs by 4,000ms (2s * 2.0x)
        store.updateLoaded { it.copy(selectedClipId = "aud-2x") }
        assertEquals(EditorEditOutcome.APPLIED, coordinator.trimLeftToPlayhead(2_000L))
        val afterFastAudio = requireNotNull(store.loadedOrNull).project.audioClips().first { it.id == "aud-2x" }
        assertEquals(4_000L, afterFastAudio.trimStartMs)
        assertEquals(4_000L, afterFastAudio.durationMs)

        // Video PiP Overlay: "From Here" at 2,500ms advances both startTimeMs AND trimStartMs
        store.updateLoaded { it.copy(selectedClipId = "ov-1") }
        assertEquals(EditorEditOutcome.APPLIED, coordinator.trimLeftToPlayhead(2_500L))
        val afterPip = requireNotNull(store.loadedOrNull).project.overlayClips().first()
        assertEquals(2_500L, afterPip.startTimeMs)
        assertEquals(1_500L, afterPip.trimStartMs)
        assertEquals(2_500L, afterPip.durationMs)

        // Text Overlay: "Till Here" at 4,000ms shortens duration to 2,000ms
        store.updateLoaded { it.copy(selectedClipId = "txt-1") }
        assertEquals(EditorEditOutcome.APPLIED, coordinator.trimRightToPlayhead(4_000L))
        val afterText = requireNotNull(store.loadedOrNull).project.textClips().first()
        assertEquals(2_000L, afterText.startTimeMs)
        assertEquals(2_000L, afterText.durationMs)
    }

    @Test
    fun updateBeatMarkerEffect_andApplyBeatEffectToAll_keepBeatsDialogOpenAndSupportUndo() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val persistence = InMemoryPersistence(sampleProject())
        val store = EditorProjectStore(persistence, noOpMediaIndex, noOpCaptionStore, dispatcher)
        var counter = 0
        val coordinator = EditorTimelineCoordinator(store) { "beat-${++counter}" }

        store.load("proj-1")
        store.updateLoaded { it.copy(activeDialog = EditorDialog.Beats) }
        assertEquals(EditorEditOutcome.APPLIED, coordinator.tapBeatMarker(1_000L, BeatEffectKind.NONE))
        assertEquals(EditorEditOutcome.APPLIED, coordinator.tapBeatMarker(2_000L, BeatEffectKind.NONE))

        val firstId = requireNotNull(store.loadedOrNull).project.beatMarkers.first().id
        assertEquals(
            EditorEditOutcome.APPLIED,
            coordinator.updateBeatMarkerEffect(firstId, BeatEffectKind.ZOOM_PULSE),
        )
        val afterSingle = requireNotNull(store.loadedOrNull)
        assertEquals(EditorDialog.Beats, afterSingle.activeDialog)
        assertEquals(BeatEffectKind.ZOOM_PULSE, afterSingle.project.beatMarkers.first().effect)

        assertEquals(
            EditorEditOutcome.APPLIED,
            coordinator.applyBeatEffectToAll(BeatEffectKind.FLASH),
        )
        val afterBulk = requireNotNull(store.loadedOrNull)
        assertEquals(EditorDialog.Beats, afterBulk.activeDialog)
        assertTrue(afterBulk.project.beatMarkers.all { it.effect == BeatEffectKind.FLASH })
        assertTrue(afterBulk.canUndo)

        store.stepHistory(forward = false)
        val afterUndo = requireNotNull(store.loadedOrNull)
        assertEquals(BeatEffectKind.ZOOM_PULSE, afterUndo.project.beatMarkers[0].effect)
        assertEquals(BeatEffectKind.NONE, afterUndo.project.beatMarkers[1].effect)
    }
}
