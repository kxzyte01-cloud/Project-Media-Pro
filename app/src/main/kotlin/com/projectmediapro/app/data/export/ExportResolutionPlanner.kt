package com.projectmediapro.app.data.export

import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportCodec
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import kotlin.math.roundToInt

/**
 * Pure-JVM export output specification computed from [Project] settings and optional source
 * video dimensions. Guarantees hardware-encoder-safe even dimensions (multiple of 2) across
 * every aspect ratio, preserving portrait/landscape orientation for [CanvasAspect.ORIGINAL].
 */
data class ExportSpec(
    val width: Int,
    val height: Int,
    val frameRate: Int,
    val enforceFrameRate: Boolean,
    val videoBitrateBps: Int,
    val primaryVideoMimeType: String,
    val fallbackVideoMimeType: String,
    val audioMimeType: String = MIME_AAC,
) {
    companion object {
        const val MIME_H264 = "video/avc"
        const val MIME_HEVC = "video/hevc"
        const val MIME_AAC = "audio/mp4a-latm"
    }
}

object ExportResolutionPlanner {

    fun plan(
        project: Project,
        sourceWidth: Int? = null,
        sourceHeight: Int? = null,
    ): ExportSpec {
        val shortEdge = when (project.exportQuality) {
            ExportQuality.HD_720P -> 720
            ExportQuality.FULL_HD_1080P -> 1080
            ExportQuality.QHD_1440P -> 1440
            ExportQuality.UHD_4K -> 2160
        }
        val (rawW, rawH) = when (project.canvasAspect) {
            CanvasAspect.ORIGINAL -> resolveOriginalDimensions(shortEdge, sourceWidth, sourceHeight)
            CanvasAspect.RATIO_16_9 -> (shortEdge * 16 / 9) to shortEdge
            CanvasAspect.RATIO_9_16 -> shortEdge to (shortEdge * 16 / 9)
            CanvasAspect.RATIO_1_1 -> shortEdge to shortEdge
            CanvasAspect.RATIO_4_5 -> shortEdge to (shortEdge * 5 / 4)
        }
        val maxDim = maxOf(rawW, rawH)
        val minDim = minOf(rawW, rawH)
        val (scaledW, scaledH) = when {
            maxDim > 3840 -> {
                val scale = 3840.0 / maxDim.toDouble()
                (rawW * scale).roundToInt() to (rawH * scale).roundToInt()
            }
            minDim in 1..319 -> {
                val scale = 320.0 / minDim.toDouble()
                (rawW * scale).roundToInt() to (rawH * scale).roundToInt()
            }
            else -> rawW to rawH
        }
        val width = alignEven(scaledW.coerceIn(320, 3840))
        val height = alignEven(scaledH.coerceIn(320, 3840))

        val enforceFps = project.exportFrameRate != ExportFrameRate.AUTO
        val fps = when (project.exportFrameRate) {
            ExportFrameRate.AUTO, ExportFrameRate.FPS_30 -> 30
            ExportFrameRate.FPS_60 -> 60
        }

        val baseBps = when (project.exportQuality) {
            ExportQuality.HD_720P -> 5_000_000
            ExportQuality.FULL_HD_1080P -> 10_000_000
            ExportQuality.QHD_1440P -> 18_000_000
            ExportQuality.UHD_4K -> 32_000_000
        }
        val fpsMultiplier = if (fps >= 60) 1.45f else 1.0f
        val bitrateMultiplier = when (project.exportBitrate) {
            ExportBitrate.FAST_SMALL -> 0.65f
            ExportBitrate.STANDARD -> 1.0f
            ExportBitrate.HIGH -> 1.5f
        }
        val codecEfficiency = if (project.exportCodec == ExportCodec.HEVC) 0.78f else 1.0f
        val bitrateBps = (baseBps * fpsMultiplier * bitrateMultiplier * codecEfficiency)
            .roundToInt()
            .coerceIn(1_500_000, 60_000_000)

        val primaryMime = when (project.exportCodec) {
            ExportCodec.HEVC -> ExportSpec.MIME_HEVC
            ExportCodec.H264 -> ExportSpec.MIME_H264
        }

        return ExportSpec(
            width = width,
            height = height,
            frameRate = fps,
            enforceFrameRate = enforceFps,
            videoBitrateBps = bitrateBps,
            primaryVideoMimeType = primaryMime,
            fallbackVideoMimeType = ExportSpec.MIME_H264,
        )
    }

    private fun resolveOriginalDimensions(
        shortEdge: Int,
        sourceWidth: Int?,
        sourceHeight: Int?,
    ): Pair<Int, Int> {
        if (sourceWidth == null || sourceHeight == null || sourceWidth <= 0 || sourceHeight <= 0) {
            return (shortEdge * 16 / 9) to shortEdge
        }
        val ratio = sourceWidth.toDouble() / sourceHeight.toDouble()
        return if (sourceWidth >= sourceHeight) {
            (shortEdge * ratio).roundToInt() to shortEdge
        } else {
            shortEdge to (shortEdge / ratio).roundToInt()
        }
    }

    private fun alignEven(value: Int): Int {
        val aligned = value and 1.inv()
        return aligned.coerceAtLeast(2)
    }
}
