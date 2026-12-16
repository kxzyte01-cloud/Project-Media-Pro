package com.projectmediapro.app.data.export

import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportCodec
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.timelineDurationMs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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

    const val ESTIMATED_AUDIO_BITRATE_BPS: Int = 192_000
    const val MIN_EXPORT_HEADROOM_BYTES: Long = 128L * 1024L * 1024L
    private const val CONTAINER_OVERHEAD_MULTIPLIER: Double = 1.08
    private const val MAX_ESTIMATED_BYTES: Long = Long.MAX_VALUE / 4L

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

    /**
     * Estimates final MP4 size from planned video bitrate + stereo AAC audio + 8% MP4 muxer/VBR
     * overhead so pre-flight checks catch storage exhaustion before spending minutes encoding.
     */
    fun estimateOutputBytes(spec: ExportSpec, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val totalBitsPerSecond = spec.videoBitrateBps.toLong().coerceAtLeast(0L) +
            ESTIMATED_AUDIO_BITRATE_BPS.toLong()
        val seconds = durationMs.toDouble() / 1_000.0
        val estimated = (seconds * totalBitsPerSecond.toDouble() / 8.0) * CONTAINER_OVERHEAD_MULTIPLIER
        if (!estimated.isFinite() || estimated <= 0.0) return 0L
        return if (estimated >= MAX_ESTIMATED_BYTES.toDouble()) {
            MAX_ESTIMATED_BYTES
        } else {
            estimated.roundToLong().coerceAtLeast(0L)
        }
    }

    /**
     * Required free bytes before starting an export. When [samePartitionSave] is true (internal
     * cache + Gallery/MediaStore share `/data`), accounts for 2x the estimated output size while
     * the finished cache MP4 is copied to the final destination, plus [MIN_EXPORT_HEADROOM_BYTES].
     */
    fun requiredExportBytes(
        project: Project,
        durationMs: Long = project.timelineDurationMs(),
        samePartitionSave: Boolean = true,
    ): Long {
        val estimated = estimateOutputBytes(plan(project), durationMs)
        val workingBytes = if (samePartitionSave) estimated * 2L else estimated
        return if (workingBytes > Long.MAX_VALUE - MIN_EXPORT_HEADROOM_BYTES) {
            Long.MAX_VALUE
        } else {
            workingBytes + MIN_EXPORT_HEADROOM_BYTES
        }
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
