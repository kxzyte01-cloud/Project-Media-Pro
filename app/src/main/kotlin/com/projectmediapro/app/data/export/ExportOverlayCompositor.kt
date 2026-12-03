package com.projectmediapro.app.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.playback.CaptionFrameSource
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.feature.captions.CaptionDocument
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Media3 1.4.1 composition-level [BitmapOverlay] compositor burning static images, Chroma Key
 * video PiP, multi-line styled text, and offline captions directly into the exported MP4.
 *
 * Memory & thread-safety invariants:
 * - Internal ping-pong overlay canvas is capped to [MAX_COMPOSITOR_LONG_EDGE] (1920px) so 4K
 *   exports avoid 63+ MiB OOM spikes while GL bilinear filtering scales cleanly to output size.
 * - Blank frames return the unchanged cleared bitmap reference so `BitmapOverlay` skips
 *   `GLUtils.texImage2D` uploads when no overlay/text/caption is visible.
 * - PiP frames use `OPTION_CLOSEST` (never keyframe-only `OPTION_CLOSEST_SYNC`) and scaled
 *   decoding (`getScaledFrameAtTime` on API 27+ / scaled fallback on API 26) to avoid 4K CPU
 *   chroma-key stalls.
 * - `releaseHostResources()` is thread-safe and idempotent for `finally` cleanup on cancel/retry.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ExportOverlayCompositor(
    private val project: Project,
    private val mediaStorage: ProjectMediaStorage,
    widthPx: Int,
    heightPx: Int,
    private val captionDocument: CaptionDocument? = null,
    private val captionFrameSource: CaptionFrameSource? = null,
) : BitmapOverlay() {

    private val overlays: List<Clip> = project.overlayClips()
    private val texts: List<Clip> = project.textClips()
    private val safeW: Int
    private val safeH: Int

    init {
        val rawW = widthPx.coerceAtLeast(2)
        val rawH = heightPx.coerceAtLeast(2)
        val longEdge = max(rawW, rawH)
        val downscale = if (longEdge > MAX_COMPOSITOR_LONG_EDGE) {
            MAX_COMPOSITOR_LONG_EDGE.toFloat() / longEdge.toFloat()
        } else {
            1f
        }
        safeW = (rawW * downscale).roundToInt().coerceAtLeast(2)
        safeH = (rawH * downscale).roundToInt().coerceAtLeast(2)
    }

    private val lock = Any()
    private var hostReleased = false
    private var lastFrameWasBlank = false
    private val fallbackEmptyBitmap: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    private val pingPong = Array(2) { Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888) }
    private val canvases = Array(2) { idx -> Canvas(pingPong[idx]) }
    private var nextBufferIdx = 0

    private val staticImageCache = HashMap<String, Bitmap>()
    private val pipRetrievers = HashMap<String, MediaMetadataRetriever>()
    private val pipLastBucket = HashMap<String, Long>()
    private val pipFrameCache = HashMap<String, Bitmap>()

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        color = Color.WHITE
    }
    private val clipTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val clipShadowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        color = Color.argb(180, 0, 0, 0)
    }
    private val captionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 5, 7, 11)
    }

    init {
        val maxOverlayDim = max(safeW, safeH).coerceAtMost(1080)
        for (clip in overlays) {
            val file = mediaStorage.resolve(clip.mediaUri) ?: continue
            if (!file.exists() || file.length() <= 0L) continue
            if (clip.isVideo) {
                val retriever = MediaMetadataRetriever()
                val ok = runCatching { retriever.setDataSource(file.absolutePath) }.isSuccess
                if (ok) {
                    pipRetrievers[clip.id] = retriever
                } else {
                    runCatching { retriever.release() }
                }
            } else {
                decodeSampledBitmap(file.absolutePath, maxOverlayDim)?.let { bmp ->
                    staticImageCache[clip.id] = bmp
                }
            }
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap = synchronized(lock) {
        if (hostReleased) return fallbackEmptyBitmap

        val timeMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L)
        val activeOverlays = overlays.filter { clip ->
            val start = clip.startTimeMs.coerceAtLeast(0L)
            val dur = TimelineSanitizer.effectiveDurationMs(clip)
            timeMs >= start && timeMs < start + dur
        }
        val activeTexts = texts.filter { clip ->
            val start = clip.startTimeMs.coerceAtLeast(0L)
            val dur = TimelineSanitizer.effectiveDurationMs(clip)
            timeMs >= start && timeMs < start + dur && !clip.textContent.isNullOrBlank()
        }
        val adjustedUs = presentationTimeUs - (captionDocument?.globalOffsetUs ?: 0L)
        val activeCaption = captionDocument?.lines?.firstOrNull {
            adjustedUs >= it.startTimeUs && adjustedUs < it.endTimeUs
        }

        val hasCustomCaption = captionFrameSource != null && captionDocument == null
        val anythingToDraw = activeOverlays.isNotEmpty() ||
            activeTexts.isNotEmpty() ||
            activeCaption != null ||
            hasCustomCaption

        if (!anythingToDraw && lastFrameWasBlank) {
            // Return same already-cleared bitmap ref so Media3 skips GLUtils.texImage2D upload.
            val currentIdx = 1 - nextBufferIdx
            return pingPong[currentIdx]
        }

        val idx = nextBufferIdx
        nextBufferIdx = 1 - nextBufferIdx
        val bitmap = pingPong[idx]
        val canvas = canvases[idx]
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        var drew = false
        for (clip in activeOverlays) {
            val start = clip.startTimeMs.coerceAtLeast(0L)
            val frameBitmap = if (clip.isVideo) {
                resolvePipFrame(clip, timeMs - start)
            } else {
                staticImageCache[clip.id]
            } ?: continue
            drawOverlayBitmap(canvas, clip, frameBitmap)
            drew = true
        }

        for (clip in activeTexts) {
            val content = clip.textContent.trim()
            if (content.isNotEmpty()) {
                drawTextClip(canvas, clip, content)
                drew = true
            }
        }

        if (captionFrameSource != null) {
            if (captionFrameSource.drawFrame(canvas, safeW, safeH, timeMs)) {
                drew = true
            }
        } else if (activeCaption != null && activeCaption.text.isNotBlank()) {
            drawCaptionLine(canvas, activeCaption.text.trim())
            drew = true
        }

        lastFrameWasBlank = !drew
        return bitmap
    }

    /**
     * Thread-safe, idempotent cleanup of host-owned caches and MediaMetadataRetrievers.
     * Note: [pingPong] and [fallbackEmptyBitmap] may still be in use by Media3's GL thread
     * during async cancel, so they are recycled exclusively in [release] under [lock].
     */
    fun releaseHostResources() {
        synchronized(lock) {
            if (hostReleased) return@synchronized
            hostReleased = true
            for (bmp in staticImageCache.values) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            staticImageCache.clear()
            for (bmp in pipFrameCache.values) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            pipFrameCache.clear()
            for (retriever in pipRetrievers.values) {
                runCatching { retriever.release() }
            }
            pipRetrievers.clear()
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseHostResources()
            for (bmp in pingPong) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            if (!fallbackEmptyBitmap.isRecycled) fallbackEmptyBitmap.recycle()
        }
        super.release()
    }

    private fun resolvePipFrame(clip: Clip, localTimelineMs: Long): Bitmap? {
        val retriever = pipRetrievers[clip.id] ?: return null
        val speed = TimelineSanitizer.effectiveSpeed(clip).toDouble()
        val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val trimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val sourceMs = (trimStart + (localTimelineMs * speed).toLong())
            .coerceIn(trimStart, trimEnd.coerceAtLeast(trimStart))
        val bucket = sourceMs / PIP_QUANTIZE_MS

        if (pipLastBucket[clip.id] == bucket) {
            return pipFrameCache[clip.id]
        }

        val targetW = (safeW * clip.overlayWidthFraction.coerceIn(0.15f, 1.0f)).roundToInt().coerceIn(64, 1080)
        val raw = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    sourceMs * 1_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    targetW,
                    targetW,
                )
            } else {
                retriever.getFrameAtTime(sourceMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        }.getOrNull() ?: return pipFrameCache[clip.id]

        val sized = if (raw.width > targetW) {
            val scaledH = ((raw.height.toFloat() / raw.width.toFloat().coerceAtLeast(1f)) * targetW)
                .roundToInt().coerceAtLeast(2)
            Bitmap.createScaledBitmap(raw, targetW, scaledH, true).also {
                if (it !== raw && !raw.isRecycled) raw.recycle()
            }
        } else {
            raw
        }

        val chroma = clip.chromaKey
        val processed = if (chroma.enabled) {
            applyCpuYCbCrChromaKey(sized, chroma).also {
                if (it !== sized && !sized.isRecycled) sized.recycle()
            }
        } else {
            sized
        }

        pipFrameCache.put(clip.id, processed)?.let { old ->
            if (old !== processed && !old.isRecycled) old.recycle()
        }
        pipLastBucket[clip.id] = bucket
        return processed
    }

    private fun drawOverlayBitmap(canvas: Canvas, clip: Clip, bmp: Bitmap) {
        val widthFrac = clip.overlayWidthFraction.coerceIn(0.1f, 1.0f)
        val targetW = safeW * widthFrac
        val aspect = bmp.width.toFloat().coerceAtLeast(1f) / bmp.height.toFloat().coerceAtLeast(1f)
        val targetH = targetW / aspect
        val cx = clip.overlayCenterX.coerceIn(0f, 1f) * safeW
        val cy = clip.overlayCenterY.coerceIn(0f, 1f) * safeH
        val dst = RectF(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)
        canvas.drawBitmap(bmp, null, dst, imagePaint)
    }

    private fun drawTextClip(canvas: Canvas, clip: Clip, content: String) {
        val style = clip.textStyle
        val scaleFactor = safeW / 360f
        val textSizePx = ((style?.fontSizeSp ?: 20f).coerceIn(12f, 64f)) * scaleFactor
        clipTextPaint.textSize = textSizePx
        clipTextPaint.color = style?.textColorArgb?.toInt() ?: Color.WHITE
        clipShadowPaint.textSize = textSizePx

        val maxLayoutW = (safeW * clip.overlayWidthFraction.coerceIn(0.25f, 0.95f)).roundToInt().coerceAtLeast(64)
        val layout = StaticLayout.Builder.obtain(content, 0, content.length, clipTextPaint, maxLayoutW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val shadowLayout = StaticLayout.Builder.obtain(content, 0, content.length, clipShadowPaint, maxLayoutW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

        val cx = clip.overlayCenterX.coerceIn(0.05f, 0.95f) * safeW
        val cy = clip.overlayCenterY.coerceIn(0.05f, 0.95f) * safeH
        val left = cx - maxLayoutW / 2f
        val top = cy - layout.height / 2f
        val shadowOff = (2f * scaleFactor).coerceAtLeast(1f)

        canvas.save()
        canvas.translate(left + shadowOff, top + shadowOff)
        shadowLayout.draw(canvas)
        canvas.restore()

        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawCaptionLine(canvas: Canvas, text: String) {
        val scaleFactor = safeW / 360f
        val textSizePx = (18f * scaleFactor).coerceIn(20f, 76f)
        captionPaint.textSize = textSizePx

        val maxLayoutW = (safeW - (36f * scaleFactor).roundToInt()).coerceAtLeast(64)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, captionPaint, maxLayoutW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

        var maxLineW = 0f
        for (i in 0 until layout.lineCount) {
            maxLineW = max(maxLineW, layout.getLineWidth(i))
        }
        val padX = 16f * scaleFactor
        val padY = 8f * scaleFactor
        val cx = safeW * 0.5f
        val cy = safeH * 0.84f
        val top = cy - layout.height * 0.5f
        val rect = RectF(
            (cx - maxLineW / 2f - padX).coerceAtLeast(16f),
            top - padY,
            (cx + maxLineW / 2f + padX).coerceAtMost(safeW - 16f),
            top + layout.height + padY,
        )
        val radius = 10f * scaleFactor
        canvas.drawRoundRect(rect, radius, radius, captionBgPaint)

        canvas.save()
        canvas.translate(cx - maxLayoutW / 2f, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /** CPU BT.601 YCbCr chroma key matching [ChromaKeyGlEffect] for exported PiP video frames. */
    private fun applyCpuYCbCrChromaKey(src: Bitmap, config: ChromaKeyConfig): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val argb = config.keyColorArgb()
        val kr = ((argb shr 16) and 0xFF) / 255f
        val kg = ((argb shr 8) and 0xFF) / 255f
        val kb = (argb and 0xFF) / 255f
        val keyCb = -0.168736f * kr - 0.331264f * kg + 0.500000f * kb
        val keyCr = 0.500000f * kr - 0.418688f * kg - 0.081312f * kb
        val keyChroma = max(kr, max(kg, kb)) - min(kr, min(kg, kb))

        val sim = config.similarity.coerceAtLeast(0.01f)
        val smoothW = config.smoothness.coerceAtLeast(0.005f)
        val spillStrength = config.spillSuppression.coerceIn(0f, 1f)
        val greenKey = kg >= kr && kg >= kb
        val blueKey = !greenKey && kb >= kr && kb >= kg

        for (i in pixels.indices) {
            val px = pixels[i]
            val origA = ((px ushr 24) and 0xFF) / 255f
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f

            val cb = -0.168736f * r - 0.331264f * g + 0.500000f * b
            val cr = 0.500000f * r - 0.418688f * g - 0.081312f * b
            val dCb = cb - keyCb
            val dCr = cr - keyCr
            val dist = sqrt(dCb * dCb + dCr * dCr)

            val mask = smoothstep(sim, sim + smoothW, dist)
            val spillMask = (1f - smoothstep(sim, sim + smoothW * 2.5f + 0.12f, dist)).coerceIn(0f, 1f)
            val spillAmt = spillStrength * spillMask
            if (keyChroma > 0.05f && spillAmt > 0.001f) {
                if (greenKey) {
                    val lim = max(r, b)
                    g += (min(g, lim) - g) * spillAmt
                } else if (blueKey) {
                    val lim = max(r, g)
                    b += (min(b, lim) - b) * spillAmt
                } else {
                    val lim = max(g, b)
                    r += (min(r, lim) - r) * spillAmt
                }
            }

            val outA = (mask * origA).coerceIn(0f, 1f)
            val aInt = (outA * 255f).roundToInt().coerceIn(0, 255)
            val rInt = (r * 255f).roundToInt().coerceIn(0, 255)
            val gInt = (g * 255f).roundToInt().coerceIn(0, 255)
            val bInt = (b * 255f).roundToInt().coerceIn(0, 255)
            pixels[i] = (aInt shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = abs(edge1 - edge0).coerceAtLeast(0.0001f)
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun decodeSampledBitmap(path: String, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimPx || bounds.outHeight / sampleSize > maxDimPx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeFile(path, opts)
    }

    companion object {
        private const val PIP_QUANTIZE_MS = 33L
        private const val MAX_COMPOSITOR_LONG_EDGE = 1920

        fun hasOverlayContent(project: Project, captionDocument: CaptionDocument?): Boolean =
            project.overlayClips().isNotEmpty() ||
                project.textClips().isNotEmpty() ||
                (captionDocument != null && captionDocument.lines.isNotEmpty())
    }
}
