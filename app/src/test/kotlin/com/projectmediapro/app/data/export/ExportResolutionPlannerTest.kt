package com.projectmediapro.app.data.export

import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportCodec
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportResolutionPlannerTest {

    @Test
    fun plan_producesExactHardwareEvenDimensionsAcrossAspectRatios() {
        val hd16x9 = ExportResolutionPlanner.plan(
            Project(id = "p1", title = "1080p", exportQuality = ExportQuality.FULL_HD_1080P, canvasAspect = CanvasAspect.RATIO_16_9),
        )
        assertEquals(1920, hd16x9.width)
        assertEquals(1080, hd16x9.height)

        val hd9x16 = ExportResolutionPlanner.plan(
            Project(id = "p2", title = "Vertical", exportQuality = ExportQuality.FULL_HD_1080P, canvasAspect = CanvasAspect.RATIO_9_16),
        )
        assertEquals(1080, hd9x16.width)
        assertEquals(1920, hd9x16.height)

        val uhd9x16 = ExportResolutionPlanner.plan(
            Project(id = "p3", title = "4K Vertical", exportQuality = ExportQuality.UHD_4K, canvasAspect = CanvasAspect.RATIO_9_16),
        )
        assertEquals(2160, uhd9x16.width)
        assertEquals(3840, uhd9x16.height)

        val hd4x5 = ExportResolutionPlanner.plan(
            Project(id = "p4", title = "4x5", exportQuality = ExportQuality.FULL_HD_1080P, canvasAspect = CanvasAspect.RATIO_4_5),
        )
        assertEquals(1080, hd4x5.width)
        assertEquals(1350, hd4x5.height)

        val portraitOriginal = ExportResolutionPlanner.plan(
            project = Project(id = "p5", title = "Portrait", exportQuality = ExportQuality.FULL_HD_1080P, canvasAspect = CanvasAspect.ORIGINAL),
            sourceWidth = 1080,
            sourceHeight = 1920,
        )
        assertEquals(1080, portraitOriginal.width)
        assertEquals(1920, portraitOriginal.height)
    }

    @Test
    fun plan_mapsHevcWithH264FallbackAndFrameRateEnforcement() {
        val auto30 = ExportResolutionPlanner.plan(
            Project(
                id = "p-h264",
                title = "Standard",
                exportQuality = ExportQuality.FULL_HD_1080P,
                exportFrameRate = ExportFrameRate.AUTO,
                exportBitrate = ExportBitrate.STANDARD,
                exportCodec = ExportCodec.H264,
            ),
        )
        val hevc60High = ExportResolutionPlanner.plan(
            Project(
                id = "p-hevc",
                title = "Hevc60",
                exportQuality = ExportQuality.FULL_HD_1080P,
                exportFrameRate = ExportFrameRate.FPS_60,
                exportBitrate = ExportBitrate.HIGH,
                exportCodec = ExportCodec.HEVC,
            ),
        )

        assertEquals(ExportSpec.MIME_H264, auto30.primaryVideoMimeType)
        assertFalse(auto30.enforceFrameRate)
        assertEquals(ExportSpec.MIME_HEVC, hevc60High.primaryVideoMimeType)
        assertEquals(ExportSpec.MIME_H264, hevc60High.fallbackVideoMimeType)
        assertTrue(hevc60High.enforceFrameRate)
        assertEquals(60, hevc60High.frameRate)
        assertTrue(hevc60High.videoBitrateBps > auto30.videoBitrateBps)
    }

    @Test
    fun estimateAndRequiredExportBytes_scaleWithDurationBitrateAndSamePartitionSave() {
        val hdProject = Project(
            id = "p-hd",
            title = "HD",
            exportQuality = ExportQuality.FULL_HD_1080P,
            exportFrameRate = ExportFrameRate.FPS_30,
            exportBitrate = ExportBitrate.STANDARD,
            exportCodec = ExportCodec.H264,
        )
        val uhd60High = hdProject.copy(
            id = "p-4k",
            exportQuality = ExportQuality.UHD_4K,
            exportFrameRate = ExportFrameRate.FPS_60,
            exportBitrate = ExportBitrate.HIGH,
        )

        val hdSpec = ExportResolutionPlanner.plan(hdProject)
        assertEquals(0L, ExportResolutionPlanner.estimateOutputBytes(hdSpec, 0L))
        assertEquals(0L, ExportResolutionPlanner.estimateOutputBytes(hdSpec, -5_000L))
        assertEquals(
            ExportResolutionPlanner.MIN_EXPORT_HEADROOM_BYTES,
            ExportResolutionPlanner.requiredExportBytes(hdProject, durationMs = 0L),
        )

        val oneMinuteHd = ExportResolutionPlanner.estimateOutputBytes(hdSpec, 60_000L)
        // 10.192 Mbps * 60s / 8 * 1.08 ~= 82.55 MB
        assertTrue(oneMinuteHd in 75_000_000L..90_000_000L)

        val samePartition = ExportResolutionPlanner.requiredExportBytes(hdProject, durationMs = 60_000L, samePartitionSave = true)
        val externalPartition = ExportResolutionPlanner.requiredExportBytes(hdProject, durationMs = 60_000L, samePartitionSave = false)
        assertEquals(oneMinuteHd * 2L + ExportResolutionPlanner.MIN_EXPORT_HEADROOM_BYTES, samePartition)
        assertEquals(oneMinuteHd + ExportResolutionPlanner.MIN_EXPORT_HEADROOM_BYTES, externalPartition)

        val uhdRequired = ExportResolutionPlanner.requiredExportBytes(uhd60High, durationMs = 60_000L)
        assertTrue(uhdRequired > samePartition)

        // Overflow safety on absurd duration
        val hugeRequired = ExportResolutionPlanner.requiredExportBytes(uhd60High, durationMs = Long.MAX_VALUE)
        assertTrue(hugeRequired > ExportResolutionPlanner.MIN_EXPORT_HEADROOM_BYTES)
    }

    @Test
    fun buildExportFileName_sanitizesSpecialAndBlankTitles() {
        val sanitized = buildExportFileName("My / Cool: Edit?!", 1_700_000_000_000L)
        assertTrue(sanitized.startsWith("My_Cool_Edit_"))
        assertTrue(sanitized.endsWith(".mp4"))
        assertFalse(sanitized.contains('/'))

        val fallback = buildExportFileName("   ///   ", 1_700_000_000_000L)
        assertTrue(fallback.startsWith("ProjectMediaPro_"))
        assertTrue(fallback.endsWith(".mp4"))
    }
}
