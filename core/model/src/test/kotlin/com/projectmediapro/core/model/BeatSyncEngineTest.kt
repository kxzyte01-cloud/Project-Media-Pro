package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class BeatSyncEngineTest {
    private fun projectWithClipsAndBeats(): Project {
        var project = Project(id = "p", title = "T")
        project = VideoTrackEngine.appendClip(project, Clip(id = "v1", mediaUri = "a.mp4", startTimeMs = 0L, durationMs = 10_000L, trimStartMs = 0L, trimEndMs = 10_000L, sourceDurationMs = 12_000L, isVideo = true), "t-v")
        project = VideoTrackEngine.appendClip(project, Clip(id = "v2", mediaUri = "b.mp4", startTimeMs = 0L, durationMs = 10_000L, trimStartMs = 0L, trimEndMs = 10_000L, sourceDurationMs = 10_000L, isVideo = true), "t-v")
        return BeatSyncEngine.replaceMarkers(project, listOf(BeatMarker(id = "b1", timeMs = 10_100L), BeatMarker(id = "b2", timeMs = 5_000L)))
    }
    @Test fun markersAreSortedAndDeduplicated() {
        var project = Project(id = "p", title = "T")
        project = BeatSyncEngine.addMarker(project, BeatMarker(id = "m1", timeMs = 1_000L))
        project = BeatSyncEngine.addMarker(project, BeatMarker(id = "m2", timeMs = 3_000L))
        project = BeatSyncEngine.addMarker(project, BeatMarker(id = "m3", timeMs = 1_050L, effect = BeatEffectKind.FLASH))
        assertEquals(2, project.beatMarkers.size)
        assertEquals(BeatEffectKind.FLASH, project.beatMarkers.first().effect)
    }
    @Test fun autoSplitOnBeatsSplitsAtEachBeat() {
        var counter = 0
        val project = BeatSyncEngine.replaceMarkers(
            projectWithClipsAndBeats(),
            listOf(BeatMarker(id = "b1", timeMs = 5_000L), BeatMarker(id = "b2", timeMs = 15_000L)),
        )
        assertEquals(4, BeatSyncEngine.autoSplitOnBeats(project) { "auto-${counter++}" }.videoClips().size)
    }
    @Test fun snapCutsToBeatsAlignsBoundaryWithinWindow() {
        val snapped = BeatSyncEngine.snapCutsToBeats(projectWithClipsAndBeats(), windowMs = 180L)
        assertEquals(10_100L, TimelineSanitizer.effectiveDurationMs(snapped.videoClips()[0]))
    }
    @Test fun alignmentDeviationReportsWithinWindowOnly() {
        val project = projectWithClipsAndBeats()
        assertEquals(100L, BeatSyncEngine.boundaryAlignmentDeviationMs(project, 10_000L))
        assertEquals(null, BeatSyncEngine.boundaryAlignmentDeviationMs(project, 8_000L))
    }
}
