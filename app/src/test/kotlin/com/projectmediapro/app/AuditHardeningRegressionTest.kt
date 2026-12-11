package com.projectmediapro.app

import com.projectmediapro.app.data.export.ExportResolutionPlanner
import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.app.playback.dsp.AudioDspChain
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionLine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditHardeningRegressionTest {

    @Test
    fun exportResolutionPlanner_scalesUltraTallAndUltraWideProportionallyAt4K() {
        val tallSpec = ExportResolutionPlanner.plan(
            project = Project(
                id = "p-tall",
                title = "Tall 20:9",
                exportQuality = ExportQuality.UHD_4K,
                canvasAspect = CanvasAspect.ORIGINAL,
            ),
            sourceWidth = 1080,
            sourceHeight = 2400,
        )
        assertEquals(3840, tallSpec.height)
        assertEquals(1728, tallSpec.width)
        assertEquals(0, tallSpec.width % 2)
        assertEquals(0, tallSpec.height % 2)

        val wideSpec = ExportResolutionPlanner.plan(
            project = Project(
                id = "p-wide",
                title = "Wide 21:9",
                exportQuality = ExportQuality.UHD_4K,
                canvasAspect = CanvasAspect.ORIGINAL,
            ),
            sourceWidth = 2520,
            sourceHeight = 1080,
        )
        assertEquals(3840, wideSpec.width)
        assertEquals(1646, wideSpec.height)
        assertEquals(0, wideSpec.width % 2)
        assertEquals(0, wideSpec.height % 2)
    }

    @Test
    fun audioDspConfig_autoDuckDisablesPassthroughAndRampsSmoothlyFromUnity() {
        val cfg = AudioDspConfig(autoDuckEnabled = true, duckTargetGain = 1.0f)
        assertFalse(cfg.isPassthrough)

        val chain = AudioDspChain(
            sampleRate = 48_000,
            channelCount = 1,
            initialConfig = AudioDspConfig(autoDuckEnabled = true, duckTargetGain = 0.25f),
        )
        val inBuf = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder()).apply {
            putShort((0.5f * 32767f).toInt().toShort())
            flip()
        }
        val outBuf = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder())
        chain.processFrame(inBuf, outBuf, 0L)
        outBuf.flip()
        val firstGain = outBuf.short.toFloat() / 32768f / 0.5f
        assertTrue("First ducked sample must start near unity instead of snapping to 0.25 (was $firstGain)", firstGain > 0.9f)
        assertTrue("First ducked sample must not exceed unity (was $firstGain)", abs(firstGain) <= 1.01f)
    }

    @Test
    fun playbackMapper_appliesCaptionGlobalOffsetToSpeechWindows() {
        val project = Project(id = "p-duck", title = "Duck Offset")
        val captions = CaptionDocument(
            projectId = project.id,
            lines = listOf(
                CaptionLine(text = "Shifted out", startTimeUs = 0L, endTimeUs = 400_000L),
                CaptionLine(text = "Shifted line", startTimeUs = 2_000_000L, endTimeUs = 3_500_000L),
            ),
            globalOffsetUs = -500_000L,
        )
        val timeline = EditorPlaybackMapper.buildPlaybackTimeline(
            project = project,
            clipFilePaths = emptyMap(),
            overlayFilePaths = emptyMap(),
            captionDocument = captions,
        )
        assertEquals(1, timeline.speechWindows.size)
        assertEquals(1_500L, timeline.speechWindows[0].startMs)
        assertEquals(3_000L, timeline.speechWindows[0].endMs)
    }
}
