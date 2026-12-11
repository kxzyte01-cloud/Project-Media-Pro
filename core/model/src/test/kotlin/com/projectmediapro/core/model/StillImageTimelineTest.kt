package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillImageTimelineTest {

    private fun baseProjectWithStillAndVideo(): Project {
        val photo = Clip(
            id = "photo-1",
            mediaUri = "media/photo.jpg",
            startTimeMs = 0L,
            durationMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
            trimStartMs = 0L,
            trimEndMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
            sourceDurationMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
            volume = 0f,
            isVideo = false,
            isStillImage = true,
        )
        val video = Clip(
            id = "vid-1",
            mediaUri = "media/clip.mp4",
            startTimeMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
            durationMs = 8_000L,
            trimStartMs = 0L,
            trimEndMs = 8_000L,
            sourceDurationMs = 8_000L,
            isVideo = true,
            isStillImage = false,
        )
        return Project(
            id = "proj-1",
            title = "Photo Test",
            durationMs = 13_000L,
            tracks = listOf(Track(id = "track-v", type = TrackType.VIDEO, clips = listOf(photo, video))),
        )
    }

    @Test
    fun setStillImageDuration_extendsBeyondOriginalAndShiftsFollowingClips() {
        val project = baseProjectWithStillAndVideo()
        val updated = VideoTrackEngine.setStillImageDuration(project, "photo-1", 45_000L)
        val clips = updated.videoClips()
        assertEquals(45_000L, clips[0].durationMs)
        assertEquals(0L, clips[0].trimStartMs)
        assertEquals(45_000L, clips[0].trimEndMs)
        assertEquals(45_000L, clips[0].sourceDurationMs)
        assertEquals(45_000L, clips[1].startTimeMs)
        assertEquals(53_000L, updated.durationMs)
    }

    @Test
    fun setStillImageDuration_clampsAboveMaxAndRejectsBelowMinOrNonStill() {
        val project = baseProjectWithStillAndVideo()

        // Below minimum -> no-op
        assertEquals(project, VideoTrackEngine.setStillImageDuration(project, "photo-1", 200L))

        // Above maximum -> clamps to MAX_STILL_IMAGE_DURATION_MS
        val clamped = VideoTrackEngine.setStillImageDuration(
            project,
            "photo-1",
            TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS + 99_000L,
        )
        assertEquals(TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS, clamped.videoClips()[0].durationMs)

        // Regular video clip -> no-op
        assertEquals(project, VideoTrackEngine.setStillImageDuration(project, "vid-1", 30_000L))
    }

    @Test
    fun trimClip_onStillImageUpdatesDurationCleanly() {
        val project = baseProjectWithStillAndVideo()
        val updated = VideoTrackEngine.trimClip(project, "photo-1", 0L, 12_500L)
        assertEquals(12_500L, updated.videoClips()[0].durationMs)
        assertEquals(12_500L, updated.videoClips()[1].startTimeMs)
    }

    @Test
    fun replaceClipMedia_switchesBetweenVideoAndStillImageCleanly() {
        val project = baseProjectWithStillAndVideo()

        // Replace video with still image
        val asPhoto = VideoTrackEngine.replaceClipMedia(
            project = project,
            clipId = "vid-1",
            newMediaUri = "media/new_photo.png",
            newDurationMs = 7_000L,
            isStillImage = true,
        )
        val replacedPhoto = asPhoto.videoClips()[1]
        assertTrue(replacedPhoto.isStillImage)
        assertFalse(replacedPhoto.isVideo)
        assertEquals(7_000L, replacedPhoto.durationMs)
        assertEquals(0f, replacedPhoto.volume, 0.0001f)

        // Replace still image back with video
        val asVideo = VideoTrackEngine.replaceClipMedia(
            project = asPhoto,
            clipId = "vid-1",
            newMediaUri = "media/new_clip.mp4",
            newDurationMs = 10_000L,
            isStillImage = false,
        )
        val replacedVideo = asVideo.videoClips()[1]
        assertFalse(replacedVideo.isStillImage)
        assertTrue(replacedVideo.isVideo)
        assertEquals(10_000L, replacedVideo.durationMs)
        assertEquals(1.0f, replacedVideo.volume, 0.0001f)
    }

    @Test
    fun templateApplier_supportsStillImageInMainVideoSlot() {
        val base = Project(id = "p-tpl", title = "Tpl")
        val slot = Slot(
            id = "slot-1",
            label = "Main Slide",
            role = SlotRole.MAIN_VIDEO,
            requiredType = TrackType.VIDEO,
            durationMs = 9_000L,
        )
        val template = Template(id = "t-1", name = "Photo Reel", slots = listOf(slot))
        var seq = 0
        val built = TemplateApplier.buildProjectFromTemplate(
            baseProject = base,
            template = template,
            resolvedMediaBySlotId = mapOf(
                "slot-1" to ResolvedTemplateMedia(
                    relativePath = "media/slide.jpg",
                    durationMs = TimelineSanitizer.DEFAULT_STILL_IMAGE_DURATION_MS,
                    isVideo = false,
                    isStillImage = true,
                ),
            ),
            idProvider = { "id-${++seq}" },
        )
        val clips = built.videoClips()
        assertEquals(1, clips.size)
        assertTrue(clips[0].isStillImage)
        assertEquals(9_000L, clips[0].durationMs)
        assertEquals(0f, clips[0].volume, 0.0001f)
    }

    @Test
    fun templateApplier_preservesStillAndVideoKindsAcrossPreFilledSequentialSlots() {
        val base = Project(id = "p-tpl-2", title = "Mixed Template")
        val photoSlot = Slot(
            id = "slot-photo",
            label = "Intro Photo",
            role = SlotRole.INTRO,
            requiredType = TrackType.VIDEO,
            durationMs = 4_000L,
            isVideo = false,
        )
        val videoSlot = Slot(
            id = "slot-video",
            label = "Main Clip",
            role = SlotRole.MAIN_VIDEO,
            requiredType = TrackType.VIDEO,
            durationMs = 6_000L,
            isVideo = true,
        )
        val template = Template(id = "t-2", name = "Mixed", slots = listOf(photoSlot, videoSlot))
        var seq = 0
        val built = TemplateApplier.buildProjectFromTemplate(
            baseProject = base,
            template = template,
            resolvedMediaBySlotId = mapOf(
                "slot-photo" to ResolvedTemplateMedia(
                    relativePath = "media/intro.png",
                    durationMs = 4_000L,
                    isVideo = false,
                    isStillImage = true,
                ),
                "slot-video" to ResolvedTemplateMedia(
                    relativePath = "media/main.mp4",
                    durationMs = 10_000L,
                    isVideo = true,
                    isStillImage = false,
                ),
            ),
            idProvider = { "id-${++seq}" },
        )
        val clips = built.videoClips()
        assertEquals(2, clips.size)
        assertTrue(clips[0].isStillImage)
        assertFalse(clips[0].isVideo)
        assertEquals(4_000L, clips[0].durationMs)
        assertFalse(clips[1].isStillImage)
        assertEquals(4_000L, clips[1].startTimeMs)
        assertEquals(6_000L, clips[1].durationMs)
    }
}
