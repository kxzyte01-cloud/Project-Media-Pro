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
