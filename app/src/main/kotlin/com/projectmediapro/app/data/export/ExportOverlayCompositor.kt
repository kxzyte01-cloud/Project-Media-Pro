package com.projectmediapro.app.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.editor.ClipMaskBitmapHelper
import com.projectmediapro.app.editor.BrushStrokeCanvasRenderer
import com.projectmediapro.app.editor.MorphShapeCanvasRenderer
import com.projectmediapro.app.playback.CaptionFrameSource
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipAnimationEvaluator
import com.projectmediapro.core.model.KeyframeInterpolator
import com.projectmediapro.core.model.OverlayBlendMode
import com.projectmediapro.core.model.OverlayVisualStyle
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TextAlignment
import com.projectmediapro.core.model.TextFontFamily
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.news.NewsCanvasRenderer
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
    private val onHostRelease: (() -> Unit)? = null,
    maxCompositorLongEdge: Int = MAX_COMPOSITOR_LONG_EDGE,
) : BitmapOverlay() {

    private val overlays: List<Clip> = project.overlayClips()
    private val texts: List<Clip> = project.textClips()
    private val safeW: Int
    private val safeH: Int

    init {
        val rawW = widthPx.coerceAtLeast(2)
        val rawH = heightPx.coerceAtLeast(2)
        val capLongEdge = maxCompositorLongEdge.coerceIn(720, 2160)
        val longEdge = max(rawW, rawH)
        val downscale = if (longEdge > capLongEdge) {
            capLongEdge.toFloat() / longEdge.toFloat()
        } else {
            1f
        }
        safeW = (rawW * downscale).roundToInt().coerceAtLeast(2)
        safeH = (rawH * downscale).roundToInt().coerceAtLeast(2)
    }

    private val lock = Any()
    private val newsRenderer = NewsCanvasRenderer().apply { refreshSystemClockAnchor() }
    private val fontsRootPrefix: String? = runCatching {
        val fontsDir = java.io.File(mediaStorage.rootDirectory().parentFile ?: mediaStorage.rootDirectory(), "fonts").canonicalFile
        val p = fontsDir.path
        if (p.endsWith(java.io.File.separator)) p else "$p${java.io.File.separator}"
    }.getOrNull()
    private val morphShapeRenderer = MorphShapeCanvasRenderer()
    private val brushStrokeRenderer = BrushStrokeCanvasRenderer()
    private var scratchPixels = IntArray(0)
    private var scratchDists = FloatArray(0)
    private var scratchBaseMasks = FloatArray(0)
    private var hostReleased = false
    private var lastFrameWasBlank = false
    private var lastRenderedPtsUs: Long = Long.MIN_VALUE
    private var lastRenderedBitmap: Bitmap? = null
    private val fallbackEmptyBitmap: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    private val pingPong = Array(2) { Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888) }
    private val canvases = Array(2) { idx -> Canvas(pingPong[idx]) }
    private var nextBufferIdx = 0

    private val staticImageCache = LinkedHashMap<String, Bitmap>(8, 0.75f, true)
    private val failedStaticDecode = HashSet<String>()
    private var staticCacheBytes = 0L
    private val pipRetrievers = HashMap<String, MediaMetadataRetriever>()
    private val pipLastBucket = HashMap<String, Long>()
    private val pipFrameCache = HashMap<String, Bitmap>()
    private val customFontCache = HashMap<String, Typeface>()
    private val failedCustomFontPaths = HashSet<String>()

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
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
        for (clip in overlays) {
            if (clip.isMorphShape || clip.isBrushStroke) continue
            if (!clip.isVideo) continue
            val file = mediaStorage.resolve(clip.mediaUri) ?: continue
            if (!file.exists() || file.length() <= 0L) continue
            val retriever = MediaMetadataRetriever()
            val ok = runCatching { retriever.setDataSource(file.absolutePath) }.isSuccess
            if (ok) {
                pipRetrievers[clip.id] = retriever
            } else {
                runCatching { retriever.release() }
            }
        }
    }

    /**
     * Decodes a non-video overlay's still image (capped at [MAX_STATIC_OVERLAY_DIM] on the long
     * edge) and pre-applies CPU chroma-key + blend-mode preprocessing, mirroring the eager
     * pipeline previously done in [init] but now invoked lazily per clip so aggregate decoded
     * bitmap memory stays bounded by [trimStaticOverlayCache] on 4 GB RAM target devices.
     */
    private fun decodeStaticOverlay(clip: Clip): Bitmap? {
        if (clip.id in failedStaticDecode) return null
        val maxOverlayDim = max(safeW, safeH).coerceAtMost(MAX_STATIC_OVERLAY_DIM)
        val file = mediaStorage.resolve(clip.mediaUri)
        if (file == null || !file.exists() || file.length() <= 0L) {
            failedStaticDecode.add(clip.id)
            return null
        }
        val bmp = decodeSampledBitmap(file.absolutePath, maxOverlayDim)
        if (bmp == null) {
            failedStaticDecode.add(clip.id)
            return null
        }
        val keyed = if (clip.chromaKey.enabled) {
            applyCpuYCbCrChromaKey(bmp, clip.chromaKey).also {
                if (it !== bmp && !bmp.isRecycled) bmp.recycle()
            }
        } else {
            bmp
        }
        val blendMode = clip.overlayStyle?.sanitized()?.blendMode ?: OverlayBlendMode.NORMAL
        val styled = if (blendMode != OverlayBlendMode.NORMAL) {
            applyOverlayBlendMode(keyed, blendMode).also {
                if (it !== keyed && !keyed.isRecycled) keyed.recycle()
            }
        } else {
            keyed
        }
        return styled
    }

    private fun getStaticOverlay(clip: Clip): Bitmap? {
        staticImageCache[clip.id]?.let { return it }
        val decoded = decodeStaticOverlay(clip) ?: return null
        staticImageCache.put(clip.id, decoded)?.let { old ->
            staticCacheBytes -= old.byteCount
            if (!old.isRecycled) old.recycle()
        }
        staticCacheBytes += decoded.byteCount
        trimStaticOverlayCache(keepId = clip.id)
        return decoded
    }

    private fun trimStaticOverlayCache(keepId: String?) {
        while (staticCacheBytes > MAX_STATIC_CACHE_BYTES || staticImageCache.size > MAX_STATIC_CACHE_ENTRIES) {
            val eldestEntry = staticImageCache.entries.firstOrNull() ?: break
            val eldestId = eldestEntry.key
            if (eldestId == keepId) break
            val eldest = staticImageCache.remove(eldestId) ?: break
            staticCacheBytes -= eldest.byteCount
            if (!eldest.isRecycled) eldest.recycle()
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap = synchronized(lock) {
        if (hostReleased) return fallbackEmptyBitmap
        val cached = lastRenderedBitmap
        if (presentationTimeUs == lastRenderedPtsUs && cached != null && !cached.isRecycled) {
            return cached
        }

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
        // Only scan caption lines when the frame-source path is unavailable: when captionFrameSource
        // is non-null it always renders captions, so the per-frame firstOrNull scan is dead work.
        val activeCaption = if (captionFrameSource == null) {
            captionDocument?.lines?.firstOrNull {
                adjustedUs >= it.startTimeUs && adjustedUs < it.endTimeUs
            }
        } else {
            null
        }

        val hasActiveNews = project.newsOverlays.any { item ->
            val start = item.startTimeMs.coerceAtLeast(0L)
            timeMs in start..item.endTimeMs
        }
        val anythingToDraw = activeOverlays.isNotEmpty() ||
            activeTexts.isNotEmpty() ||
            activeCaption != null ||
            captionFrameSource != null ||
            hasActiveNews

        if (!anythingToDraw && lastFrameWasBlank) {
            // Return same already-cleared bitmap ref so Media3 skips GLUtils.texImage2D upload.
            val currentIdx = 1 - nextBufferIdx
            val same = pingPong[currentIdx]
            lastRenderedPtsUs = presentationTimeUs
            lastRenderedBitmap = same
            return same
        }

        val idx = nextBufferIdx
        nextBufferIdx = 1 - nextBufferIdx
        val bitmap = pingPong[idx]
        val canvas = canvases[idx]
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        var drew = false
        for (clip in activeOverlays) {
            val start = clip.startTimeMs.coerceAtLeast(0L)
            val dur = TimelineSanitizer.effectiveDurationMs(clip)
            val elapsed = (timeMs - start).coerceAtLeast(0L)
            if (clip.isMorphShape) {
                drawMorphShapeOverlay(canvas, clip, elapsed, dur)
                drew = true
                continue
            }
            if (clip.isBrushStroke) {
                drawBrushStrokeOverlay(canvas, clip, elapsed, dur)
                drew = true
                continue
            }
            val frameBitmap = if (clip.isVideo) {
                resolvePipFrame(clip, elapsed)
            } else {
                getStaticOverlay(clip)
            } ?: continue
            drawOverlayBitmap(canvas, clip, frameBitmap, elapsed, dur)
            drew = true
        }

        for (clip in activeTexts) {
            val content = clip.textContent.trim()
            if (content.isNotEmpty()) {
                val start = clip.startTimeMs.coerceAtLeast(0L)
                val dur = TimelineSanitizer.effectiveDurationMs(clip)
                drawTextClip(canvas, clip, content, (timeMs - start).coerceAtLeast(0L), dur)
                drew = true
            }
        }

        if (project.newsOverlays.isNotEmpty()) {
            val captionsActive = captionDocument != null && captionDocument.lines.isNotEmpty()
            if (newsRenderer.drawAll(canvas, project.newsOverlays, safeW, safeH, timeMs, captionsActive)) {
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

        if (!drew && lastFrameWasBlank) {
            nextBufferIdx = idx
            val same = pingPong[1 - idx]
            lastRenderedPtsUs = presentationTimeUs
            lastRenderedBitmap = same
            return same
        }
        lastFrameWasBlank = !drew
        lastRenderedPtsUs = presentationTimeUs
        lastRenderedBitmap = bitmap
        return bitmap
    }

    /**
     * Thread-safe, idempotent cleanup of host-owned caches, ping-pong buffers, and
     * MediaMetadataRetrievers. Must be called only after Media3 Transformer has finished or
     * drained cancel on the main looper. [fallbackEmptyBitmap] (1x1 px) is intentionally kept
     * unrecycled so any late [getBitmap] call after [hostReleased] never receives a recycled bitmap.
     */
    fun releaseHostResources() {
        synchronized(lock) {
            if (hostReleased) return@synchronized
            hostReleased = true
            lastRenderedPtsUs = Long.MIN_VALUE
            lastRenderedBitmap = null
            runCatching { onHostRelease?.invoke() }
            for (bmp in staticImageCache.values) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            staticImageCache.clear()
            staticCacheBytes = 0L
            for (bmp in pipFrameCache.values) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            pipFrameCache.clear()
            for (retriever in pipRetrievers.values) {
                runCatching { retriever.release() }
            }
            pipRetrievers.clear()
            failedStaticDecode.clear()
            customFontCache.clear()
            failedCustomFontPaths.clear()
            for (bmp in pingPong) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            scratchPixels = IntArray(0)
            scratchDists = FloatArray(0)
            scratchBaseMasks = FloatArray(0)
        }
    }

    /**
     * Media3 1.4.1 calls [release] on every GL effect-graph rebuild across multi-clip sequences.
     * Release only Media3's GL texture handle via [super.release]; host bitmaps and caption
     * renderers stay alive until [releaseHostResources] runs after Transformer completes/cancels.
     */
    override fun release() {
        synchronized(lock) {
            lastRenderedPtsUs = Long.MIN_VALUE
            lastRenderedBitmap = null
        }
        super.release()
    }

    private fun resolvePipFrame(clip: Clip, localTimelineMs: Long): Bitmap? {
        val retriever = pipRetrievers[clip.id] ?: return null
        val speed = TimelineSanitizer.effectiveSpeed(clip)
        val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
        val trimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
        val sourceOffsetMs = if (clip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = localTimelineMs,
                sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip).coerceAtLeast(1L),
                baseSpeed = speed,
                preset = clip.speedRamp,
            )
        } else {
            (localTimelineMs * speed.toDouble()).toLong()
        }
        val sourceMs = (trimStart + sourceOffsetMs)
            .coerceIn(trimStart, trimEnd.coerceAtLeast(trimStart))
        val bucket = sourceMs / PIP_QUANTIZE_MS

        if (pipLastBucket[clip.id] == bucket) {
            return pipFrameCache[clip.id]
        }

        val targetW = (safeW * clip.overlayWidthFraction.coerceIn(Clip.MIN_OVERLAY_WIDTH_FRACTION, Clip.MAX_OVERLAY_WIDTH_FRACTION))
            .roundToInt()
            .coerceIn(64, 1080)
        val raw = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val metaRot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val (dispW, dispH) = if (metaRot == 90 || metaRot == 270) metaH to metaW else metaW to metaH
                val targetH = if (dispW > 0 && dispH > 0) {
                    ((targetW.toFloat() * dispH.toFloat()) / dispW.toFloat()).roundToInt().coerceIn(64, 1920)
                } else {
                    targetW
                }
                retriever.getScaledFrameAtTime(
                    sourceMs * 1_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    targetW,
                    targetH,
                )
            } else {
                // shortcut: API 26 lacks getScaledFrameAtTime (API 27+); catch OOM and fall back to cached frame if 4K PiP exceeds RAM.
                retriever.getFrameAtTime(sourceMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        } ?: run {
            // Negative-cache this bucket so a persistently failing decode (e.g. OOM on a 4K PiP
            // via the API-26 unscaled path) is not retried on every subsequent frame in the bucket.
            // Return the already-processed cached frame directly so we never re-run chroma-key/blend or recycle it.
            pipLastBucket[clip.id] = bucket
            return pipFrameCache[clip.id]
        }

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
        val keyed = if (chroma.enabled) {
            applyCpuYCbCrChromaKey(sized, chroma).also {
                if (it !== sized && !sized.isRecycled) sized.recycle()
            }
        } else {
            sized
        }
        val blendMode = clip.overlayStyle?.sanitized()?.blendMode ?: OverlayBlendMode.NORMAL
        val processed = if (blendMode != OverlayBlendMode.NORMAL) {
            applyOverlayBlendMode(keyed, blendMode).also {
                if (it !== keyed && !keyed.isRecycled) keyed.recycle()
            }
        } else {
            keyed
        }

        pipFrameCache.put(clip.id, processed)?.let { old ->
            if (old !== processed && !old.isRecycled) old.recycle()
        }
        pipLastBucket[clip.id] = bucket
        return processed
    }


    private fun drawMorphShapeOverlay(
        canvas: Canvas,
        clip: Clip,
        elapsedMs: Long,
        durationMs: Long,
    ) {
        val morphConfig = clip.morphShape ?: return
        val baseResolved = KeyframeInterpolator.evaluateAtTime(
            baseCenterX = clip.overlayCenterX,
            baseCenterY = clip.overlayCenterY,
            keyframes = clip.keyframes,
            elapsedTime = elapsedMs,
            totalDuration = durationMs,
        )
        val resolved = ClipAnimationEvaluator.combineWithOverlay(
            base = baseResolved,
            anim = ClipAnimationEvaluator.evaluate(clip.animation, elapsedMs, durationMs),
        )
        val style = clip.overlayStyle?.sanitized()
        val combinedOpacity = (resolved.opacity * (style?.opacity ?: 1f)).coerceIn(0f, 1f)
        if (combinedOpacity <= 0.005f) return

        val widthFrac = clip.overlayWidthFraction.coerceIn(
            Clip.MIN_OVERLAY_WIDTH_FRACTION,
            Clip.MAX_OVERLAY_WIDTH_FRACTION,
        )
        val diameterPx = (safeW * widthFrac * resolved.scale).coerceAtLeast(2f)
        val cx = resolved.centerX.coerceIn(-0.5f, 1.5f) * safeW
        val cy = resolved.centerY.coerceIn(-0.5f, 1.5f) * safeH
        val dst = RectF(
            cx - diameterPx * 0.5f,
            cy - diameterPx * 0.5f,
            cx + diameterPx * 0.5f,
            cy + diameterPx * 0.5f,
        )

        val maskBmp = if (clip.hasActiveMask) {
            ClipMaskBitmapHelper.getOrCreateMask(clip.mask, diameterPx, diameterPx)
        } else {
            null
        }
        canvas.save()
        if (abs(resolved.rotationDegrees) > 0.01f) {
            canvas.rotate(resolved.rotationDegrees, cx, cy)
        }
        val maskLayerId = if (maskBmp != null) {
            val id = canvas.saveLayer(dst, null)
            canvas.clipRect(dst)
            id
        } else {
            -1
        }

        morphShapeRenderer.drawMorphShape(
            canvas = canvas,
            config = morphConfig,
            centerX = cx,
            centerY = cy,
            diameterPx = diameterPx,
            elapsedMs = elapsedMs,
            durationMs = durationMs,
            opacity = combinedOpacity,
            extraRotationDeg = clip.rotationDegrees.toFloat(),
            flipHorizontal = clip.flipHorizontal,
            flipVertical = clip.flipVertical,
        )

        if (maskBmp != null && maskLayerId >= 0) {
            canvas.drawBitmap(maskBmp, null, dst, maskPaint)
            canvas.restoreToCount(maskLayerId)
        }
        canvas.restore()
    }

    private fun drawBrushStrokeOverlay(
        canvas: Canvas,
        clip: Clip,
        elapsedMs: Long,
        durationMs: Long,
    ) {
        val brushConfig = clip.brushStroke ?: return
        val baseResolved = KeyframeInterpolator.evaluateAtTime(
            baseCenterX = clip.overlayCenterX,
            baseCenterY = clip.overlayCenterY,
            keyframes = clip.keyframes,
            elapsedTime = elapsedMs,
            totalDuration = durationMs,
        )
        val resolved = ClipAnimationEvaluator.combineWithOverlay(
            base = baseResolved,
            anim = ClipAnimationEvaluator.evaluate(clip.animation, elapsedMs, durationMs),
        )
        val style = clip.overlayStyle?.sanitized()
        val combinedOpacity = (resolved.opacity * (style?.opacity ?: 1f)).coerceIn(0f, 1f)
        if (combinedOpacity <= 0.005f) return

        val widthFrac = clip.overlayWidthFraction.coerceIn(
            Clip.MIN_OVERLAY_WIDTH_FRACTION,
            Clip.MAX_OVERLAY_WIDTH_FRACTION,
        )
        val drawW = (safeW * widthFrac * resolved.scale).coerceAtLeast(2f)
        val drawH = (safeH * widthFrac * resolved.scale).coerceAtLeast(2f)
        val cx = resolved.centerX.coerceIn(-0.5f, 1.5f) * safeW
        val cy = resolved.centerY.coerceIn(-0.5f, 1.5f) * safeH
        val dst = RectF(
            cx - drawW * 0.5f,
            cy - drawH * 0.5f,
            cx + drawW * 0.5f,
            cy + drawH * 0.5f,
        )

        val maskBmp = if (clip.hasActiveMask) {
            ClipMaskBitmapHelper.getOrCreateMask(clip.mask, drawW, drawH)
        } else {
            null
        }
        canvas.save()
        if (abs(resolved.rotationDegrees) > 0.01f) {
            canvas.rotate(resolved.rotationDegrees, cx, cy)
        }
        val maskLayerId = if (maskBmp != null) {
            val id = canvas.saveLayer(dst, null)
            canvas.clipRect(dst)
            id
        } else {
            -1
        }
        val alphaLayerId = if (combinedOpacity < 0.995f) {
            canvas.saveLayerAlpha(dst, (combinedOpacity * 255f).roundToInt().coerceIn(0, 255))
        } else {
            -1
        }

        canvas.save()
        if (clip.rotationDegrees != 0) {
            canvas.rotate(clip.rotationDegrees.toFloat(), cx, cy)
        }
        if (clip.flipHorizontal || clip.flipVertical) {
            canvas.scale(
                if (clip.flipHorizontal) -1f else 1f,
                if (clip.flipVertical) -1f else 1f,
                cx,
                cy,
            )
        }
        canvas.translate(dst.left, dst.top)
        brushStrokeRenderer.drawBrushConfig(
            canvas = canvas,
            config = brushConfig,
            widthPx = drawW,
            heightPx = drawH,
            elapsedMs = elapsedMs,
            durationMs = durationMs,
            opacity = 1f,
        )
        canvas.restore()

        if (alphaLayerId >= 0) {
            canvas.restoreToCount(alphaLayerId)
        }
        if (maskBmp != null && maskLayerId >= 0) {
            canvas.drawBitmap(maskBmp, null, dst, maskPaint)
            canvas.restoreToCount(maskLayerId)
        }
        canvas.restore()
    }

    private fun drawOverlayBitmap(
        canvas: Canvas,
        clip: Clip,
        bmp: Bitmap,
        elapsedMs: Long,
        durationMs: Long,
    ) {
        val baseResolved = KeyframeInterpolator.evaluateAtTime(
            baseCenterX = clip.overlayCenterX,
            baseCenterY = clip.overlayCenterY,
            keyframes = clip.keyframes,
            elapsedTime = elapsedMs,
            totalDuration = durationMs,
        )
        val resolved = ClipAnimationEvaluator.combineWithOverlay(
            base = baseResolved,
            anim = ClipAnimationEvaluator.evaluate(clip.animation, elapsedMs, durationMs),
        )
        val style = clip.overlayStyle?.sanitized()
        val combinedOpacity = (resolved.opacity * (style?.opacity ?: 1f)).coerceIn(0f, 1f)
        if (combinedOpacity <= 0.005f) return

        val safeCrop = clip.crop?.sanitized()?.takeUnless { it.isIdentity }
        val srcRect = if (safeCrop != null && bmp.width > 1 && bmp.height > 1) {
            val left = (safeCrop.left * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
            val top = (safeCrop.top * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
            val right = (safeCrop.right * bmp.width).roundToInt().coerceIn(left + 1, bmp.width)
            val bottom = (safeCrop.bottom * bmp.height).roundToInt().coerceIn(top + 1, bmp.height)
            android.graphics.Rect(left, top, right, bottom)
        } else {
            null
        }
        val effectiveW = (srcRect?.width() ?: bmp.width).toFloat().coerceAtLeast(1f)
        val effectiveH = (srcRect?.height() ?: bmp.height).toFloat().coerceAtLeast(1f)
        val widthFrac = clip.overlayWidthFraction.coerceIn(Clip.MIN_OVERLAY_WIDTH_FRACTION, Clip.MAX_OVERLAY_WIDTH_FRACTION)
        val targetW = safeW * widthFrac * resolved.scale
        val aspect = effectiveW / effectiveH
        val targetH = targetW / aspect
        val cx = resolved.centerX.coerceIn(-0.5f, 1.5f) * safeW
        val cy = resolved.centerY.coerceIn(-0.5f, 1.5f) * safeH
        val dst = RectF(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)
        val cornerPx = (style?.cornerRadiusFraction ?: 0f) * min(targetW, targetH) * 0.5f

        val prevAlpha = imagePaint.alpha
        imagePaint.alpha = (combinedOpacity * 255f).roundToInt().coerceIn(0, 255)
        canvas.save()
        val totalRotation = resolved.rotationDegrees + clip.rotationDegrees.toFloat()
        if (abs(totalRotation) > 0.01f) {
            canvas.rotate(totalRotation, cx, cy)
        }
        if (clip.flipHorizontal || clip.flipVertical) {
            canvas.scale(
                if (clip.flipHorizontal) -1f else 1f,
                if (clip.flipVertical) -1f else 1f,
                cx,
                cy,
            )
        }
        val borderPx = (style?.borderWidthFraction ?: 0f) * min(targetW, targetH)
        val maskBmp = if (clip.hasActiveMask) {
            ClipMaskBitmapHelper.getOrCreateMask(clip.mask, targetW, targetH)
        } else {
            null
        }
        val maskLayerId = if (maskBmp != null) {
            val id = canvas.saveLayer(dst, null)
            canvas.clipRect(dst)
            id
        } else {
            -1
        }
        if (cornerPx > 0.5f) {
            canvas.save()
            val clipPath = Path().apply { addRoundRect(dst, cornerPx, cornerPx, Path.Direction.CW) }
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, srcRect, dst, imagePaint)
            canvas.restore()
        } else {
            canvas.drawBitmap(bmp, srcRect, dst, imagePaint)
        }
        if (borderPx > 0.5f && style != null) {
            val borderArgb = style.borderColorArgb.toInt()
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = borderPx
                color = borderArgb
                alpha = ((Color.alpha(borderArgb) / 255f) * combinedOpacity * 255f).roundToInt().coerceIn(0, 255)
            }
            val inset = borderPx * 0.5f
            val borderRect = RectF(
                dst.left + inset,
                dst.top + inset,
                (dst.right - inset).coerceAtLeast(dst.left + inset),
                (dst.bottom - inset).coerceAtLeast(dst.top + inset),
            )
            if (cornerPx > 0.5f) {
                val innerCorner = (cornerPx - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(borderRect, innerCorner, innerCorner, borderPaint)
            } else {
                canvas.drawRect(borderRect, borderPaint)
            }
        }
        if (maskBmp != null && maskLayerId >= 0) {
            canvas.drawBitmap(maskBmp, null, dst, maskPaint)
            canvas.restoreToCount(maskLayerId)
        }
        canvas.restore()
        imagePaint.alpha = prevAlpha
    }

    private fun drawTextClip(
        canvas: Canvas,
        clip: Clip,
        content: String,
        elapsedMs: Long,
        durationMs: Long,
    ) {
        val baseResolved = KeyframeInterpolator.evaluateAtTime(
            baseCenterX = clip.overlayCenterX,
            baseCenterY = clip.overlayCenterY,
            keyframes = clip.keyframes,
            elapsedTime = elapsedMs,
            totalDuration = durationMs,
        )
        val resolved = ClipAnimationEvaluator.combineWithOverlay(
            base = baseResolved,
            anim = ClipAnimationEvaluator.evaluate(clip.animation, elapsedMs, durationMs),
        )
        if (resolved.opacity <= 0.005f) return

        val style = clip.textStyle?.sanitized()
        val scaleFactor = safeW / 360f
        val textSizePx = ((style?.fontSizeSp ?: 20f).coerceIn(12f, 64f)) * scaleFactor
        val typefaceStyle = when {
            (style?.isBold ?: true) && (style?.isItalic == true) -> Typeface.BOLD_ITALIC
            style?.isBold ?: true -> Typeface.BOLD
            style?.isItalic == true -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val customPath = style?.customFontPath
        val customBase = if (!customPath.isNullOrBlank() && customPath !in failedCustomFontPaths) {
            customFontCache[customPath] ?: runCatching {
                val f = java.io.File(customPath).canonicalFile
                val allowedPrefix = fontsRootPrefix
                if (f.isFile && allowedPrefix != null && f.path.startsWith(allowedPrefix)) {
                    Typeface.createFromFile(f)
                } else {
                    null
                }
            }.getOrNull()?.also { customFontCache[customPath] = it }
                ?: run {
                    failedCustomFontPaths.add(customPath)
                    null
                }
        } else {
            null
        }
        val baseFamily = customBase ?: when (style?.fontFamily ?: TextFontFamily.SANS) {
            TextFontFamily.SANS -> Typeface.SANS_SERIF
            TextFontFamily.SERIF -> Typeface.SERIF
            TextFontFamily.MONOSPACE -> Typeface.MONOSPACE
            TextFontFamily.CONDENSED -> Typeface.create("sans-serif-condensed", typefaceStyle)
        }
        val resolvedTypeface = Typeface.create(baseFamily, typefaceStyle)
        val alphaInt = (resolved.opacity * 255f).roundToInt().coerceIn(0, 255)
        val layoutAlign = when (style?.alignment ?: TextAlignment.CENTER) {
            TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }

        clipTextPaint.typeface = resolvedTypeface
        clipTextPaint.textSize = textSizePx
        clipTextPaint.letterSpacing = style?.letterSpacingEm ?: 0f
        val textArgb = style?.textColorArgb?.toInt() ?: Color.WHITE
        clipTextPaint.color = textArgb
        clipTextPaint.alpha = ((Color.alpha(textArgb) / 255f) * alphaInt).roundToInt().coerceIn(0, 255)

        val maxLayoutW = (safeW * clip.overlayWidthFraction.coerceIn(0.25f, 0.95f)).roundToInt().coerceAtLeast(64)
        val layout = StaticLayout.Builder.obtain(content, 0, content.length, clipTextPaint, maxLayoutW)
            .setAlignment(layoutAlign)
            .setIncludePad(false)
            .build()

        val cx = resolved.centerX.coerceIn(-0.5f, 1.5f) * safeW
        val cy = resolved.centerY.coerceIn(-0.5f, 1.5f) * safeH
        val left = cx - maxLayoutW / 2f
        val top = cy - layout.height / 2f

        canvas.save()
        val totalTextRotation = resolved.rotationDegrees + clip.rotationDegrees.toFloat()
        if (abs(totalTextRotation) > 0.01f) {
            canvas.rotate(totalTextRotation, cx, cy)
        }
        if (abs(resolved.scale - 1f) > 0.005f) {
            canvas.scale(resolved.scale, resolved.scale, cx, cy)
        }

        if (style?.hasBackground == true) {
            val padX = 12f * scaleFactor
            val padY = 8f * scaleFactor
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.backgroundColorArgb.toInt()
                alpha = ((Color.alpha(style.backgroundColorArgb.toInt()) / 255f) * alphaInt).roundToInt().coerceIn(0, 255)
            }
            var minLineLeft = Float.POSITIVE_INFINITY
            var maxLineRight = Float.NEGATIVE_INFINITY
            for (i in 0 until layout.lineCount) {
                minLineLeft = min(minLineLeft, layout.getLineLeft(i))
                maxLineRight = max(maxLineRight, layout.getLineRight(i))
            }
            val contentLeft = if (minLineLeft.isFinite()) left + minLineLeft else left
            val contentRight = if (maxLineRight.isFinite()) left + maxLineRight else left + maxLayoutW
            val bgRect = RectF(contentLeft - padX, top - padY, contentRight + padX, top + layout.height + padY)
            canvas.drawRoundRect(bgRect, 8f * scaleFactor, 8f * scaleFactor, bgPaint)
        }

        if (style?.hasShadow != false) {
            clipShadowPaint.typeface = resolvedTypeface
            clipShadowPaint.textSize = textSizePx
            clipShadowPaint.letterSpacing = style?.letterSpacingEm ?: 0f
            clipShadowPaint.alpha = (alphaInt * 0.72f).roundToInt().coerceIn(0, 255)
            val shadowLayout = StaticLayout.Builder.obtain(content, 0, content.length, clipShadowPaint, maxLayoutW)
                .setAlignment(layoutAlign)
                .setIncludePad(false)
                .build()
            val shadowOff = (2f * scaleFactor).coerceAtLeast(1f)
            canvas.save()
            canvas.translate(left + shadowOff, top + shadowOff)
            shadowLayout.draw(canvas)
            canvas.restore()
        }

        val strokePx = (style?.strokeWidthFraction ?: 0f) * textSizePx
        if (strokePx > 0.5f && style != null) {
            val strokePaint = TextPaint(clipTextPaint).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = strokePx
                strokeJoin = Paint.Join.ROUND
                val strokeArgb = style.strokeColorArgb.toInt()
                color = strokeArgb
                alpha = ((Color.alpha(strokeArgb) / 255f) * alphaInt).roundToInt().coerceIn(0, 255)
            }
            val strokeLayout = StaticLayout.Builder.obtain(content, 0, content.length, strokePaint, maxLayoutW)
                .setAlignment(layoutAlign)
                .setIncludePad(false)
                .build()
            canvas.save()
            canvas.translate(left, top)
            strokeLayout.draw(canvas)
            canvas.restore()
        }

        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        canvas.restore()
    }

    private fun drawCaptionLine(canvas: Canvas, text: String) {
        val style = captionDocument?.style
        val geom = ExportCaptionGeometry.resolveFallback(style, safeW, safeH)
        val scaleFactor = safeW / 360f
        captionPaint.textSize = geom.textSizePx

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
        val cx = geom.centerX
        val cy = geom.centerY
        val top = cy - layout.height * 0.5f
        val rect = RectF(
            (cx - maxLineW / 2f - padX).coerceAtLeast(16f),
            top - padY,
            (cx + maxLineW / 2f + padX).coerceAtMost(safeW - 16f),
            top + layout.height + padY,
        )
        val radius = 10f * scaleFactor
        canvas.save()
        if (abs(geom.rotationDegrees) >= 0.05f) {
            canvas.rotate(geom.rotationDegrees, cx, cy)
        }
        canvas.drawRoundRect(rect, radius, radius, captionBgPaint)
        canvas.translate(cx - maxLayoutW / 2f, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /** CPU BT.601 YCbCr chroma key matching [ChromaKeyGlEffect] for exported PiP video frames. */
    private fun applyCpuYCbCrChromaKey(src: Bitmap, config: ChromaKeyConfig): Bitmap {
        val safeCfg = config.sanitized()
        val w = src.width
        val h = src.height
        val pixelCount = w * h
        if (scratchPixels.size < pixelCount) scratchPixels = IntArray(pixelCount)
        val pixels = scratchPixels
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val argb = safeCfg.keyColorArgb()
        val kr = ((argb shr 16) and 0xFF) / 255f
        val kg = ((argb shr 8) and 0xFF) / 255f
        val kb = (argb and 0xFF) / 255f
        val keyCb = -0.168736f * kr - 0.331264f * kg + 0.500000f * kb
        val keyCr = 0.500000f * kr - 0.418688f * kg - 0.081312f * kb
        val keyChroma = max(kr, max(kg, kb)) - min(kr, min(kg, kb))

        val sim = safeCfg.similarity.coerceAtLeast(0.01f)
        val smoothW = safeCfg.smoothness.coerceAtLeast(0.005f)
        val spillStrength = safeCfg.spillSuppression.coerceIn(0f, 1f)
        val edgeChoke = safeCfg.edgeChoke.coerceIn(-1f, 1f)
        val edgeFeather = safeCfg.edgeFeather.coerceIn(0f, 1f)
        val refineMatte = abs(edgeChoke) > 0.001f || edgeFeather > 0.001f
        val greenKey = kg >= kr && kg >= kb
        val blueKey = !greenKey && kb >= kr && kb >= kg

        val baseMasks = if (refineMatte) {
            if (scratchBaseMasks.size < pixelCount) scratchBaseMasks = FloatArray(pixelCount)
            scratchBaseMasks
        } else {
            null
        }
        if (scratchDists.size < pixelCount) scratchDists = FloatArray(pixelCount)
        val dists = scratchDists
        for (i in 0 until pixelCount) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            val cb = -0.168736f * r - 0.331264f * g + 0.500000f * b
            val cr = 0.500000f * r - 0.418688f * g - 0.081312f * b
            val dCb = cb - keyCb
            val dCr = cr - keyCr
            val dist = sqrt(dCb * dCb + dCr * dCr)
            dists[i] = dist
            if (baseMasks != null) {
                baseMasks[i] = smoothstep(sim, sim + smoothW, dist)
            }
        }

        val stepPx = if (refineMatte) {
            (1f + edgeFeather * 3.5f + abs(edgeChoke) * 2.0f).roundToInt().coerceAtLeast(1)
        } else {
            1
        }

        for (y in 0 until h) {
            val rowOff = y * w
            val yPlus = (y + stepPx).coerceIn(0, h - 1) * w
            val yMinus = (y - stepPx).coerceIn(0, h - 1) * w
            for (x in 0 until w) {
                val i = rowOff + x
                val px = pixels[i]
                val origA = ((px ushr 24) and 0xFF) / 255f
                var r = ((px ushr 16) and 0xFF) / 255f
                var g = ((px ushr 8) and 0xFF) / 255f
                var b = (px and 0xFF) / 255f
                val dist = dists[i]

                var mask = baseMasks?.get(i) ?: smoothstep(sim, sim + smoothW, dist)
                if (baseMasks != null) {
                    val xPlus = (x + stepPx).coerceIn(0, w - 1)
                    val xMinus = (x - stepPx).coerceIn(0, w - 1)
                    val m0 = baseMasks[yPlus + xPlus]
                    val m1 = baseMasks[yPlus + xMinus]
                    val m2 = baseMasks[yMinus + xPlus]
                    val m3 = baseMasks[yMinus + xMinus]
                    if (edgeChoke < -0.001f) {
                        val eroded = min(mask, min(min(m0, m1), min(m2, m3)))
                        mask += (eroded - mask) * (-edgeChoke).coerceIn(0f, 1f)
                    } else if (edgeChoke > 0.001f) {
                        val dilated = max(mask, max(max(m0, m1), max(m2, m3)))
                        mask += (dilated - mask) * edgeChoke.coerceIn(0f, 1f)
                    }
                    if (edgeFeather > 0.001f) {
                        val avgM = (mask * 2f + m0 + m1 + m2 + m3) * 0.1666667f
                        mask += (avgM - mask) * edgeFeather.coerceIn(0f, 1f)
                    }
                }

                val spillMask = (1f - smoothstep(sim, sim + smoothW * 2.5f + 0.12f, dist)).coerceIn(0f, 1f)
                val spillAmt = spillStrength * spillMask
                if (keyChroma > 0.05f && spillAmt > 0.001f) {
                    val origLuma = 0.299f * r + 0.587f * g + 0.114f * b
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
                    val newLuma = 0.299f * r + 0.587f * g + 0.114f * b
                    val lumaDelta = (origLuma - newLuma) * 0.55f
                    r = (r + lumaDelta).coerceIn(0f, 1f)
                    g = (g + lumaDelta).coerceIn(0f, 1f)
                    b = (b + lumaDelta).coerceIn(0f, 1f)
                }

                val outA = (mask * origA).coerceIn(0f, 1f)
                val aInt = (outA * 255f).roundToInt().coerceIn(0, 255)
                val rInt = (r * 255f).roundToInt().coerceIn(0, 255)
                val gInt = (g * 255f).roundToInt().coerceIn(0, 255)
                val bInt = (b * 255f).roundToInt().coerceIn(0, 255)
                pixels[i] = (aInt shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
            }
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

    private fun applyOverlayBlendMode(src: Bitmap, mode: OverlayBlendMode): Bitmap {
        if (mode == OverlayBlendMode.NORMAL) return src
        val w = src.width
        val h = src.height
        val pixelCount = w * h
        if (scratchPixels.size < pixelCount) scratchPixels = IntArray(pixelCount)
        val pixels = scratchPixels
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in 0 until pixelCount) {
            pixels[i] = OverlayVisualStyle.transformPixel(pixels[i], mode)
        }
        val out = if (src.isMutable && src.config == Bitmap.Config.ARGB_8888) {
            src
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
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
        val raw = try {
            BitmapFactory.decodeFile(path, opts)
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        return applyExifOrientation(path, raw)
    }

    private fun applyExifOrientation(path: String, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (transformed !== bitmap && !bitmap.isRecycled) bitmap.recycle()
            transformed
        }.getOrDefault(bitmap)
    }

    companion object {
        private const val PIP_QUANTIZE_MS = 33L
        private const val MAX_COMPOSITOR_LONG_EDGE = 1920

        // Lazy static-overlay LRU bounds (4 GB RAM target): at most 16 decoded overlay bitmaps and
        // 32 MB aggregate before the least-recently-used entries are recycled.
        private const val MAX_STATIC_OVERLAY_DIM = 1080
        private const val MAX_STATIC_CACHE_ENTRIES = 16
        private const val MAX_STATIC_CACHE_BYTES = 32L * 1024L * 1024L

        fun hasOverlayContent(project: Project, captionDocument: CaptionDocument?): Boolean =
            project.overlayClips().isNotEmpty() ||
                project.textClips().isNotEmpty() ||
                project.newsOverlays.isNotEmpty() ||
                (captionDocument != null && captionDocument.lines.isNotEmpty())
    }
}

internal data class FallbackCaptionGeometry(
    val textSizePx: Float,
    val centerX: Float,
    val centerY: Float,
    val rotationDegrees: Float = 0f,
)

/**
 * Pure JVM-safe caption geometry resolver shared by [ExportOverlayCompositor] and unit tests
 * without triggering [androidx.media3.effect.BitmapOverlay] / OpenGL static initialization.
 */
internal object ExportCaptionGeometry {
    fun resolveFallback(
        style: CaptionStyle?,
        widthPx: Int,
        heightPx: Int,
    ): FallbackCaptionGeometry {
        val scaleFactor = widthPx / 360f
        val fontScale = (if (style != null && style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.4f, 2.5f)
        val xFrac = (if (style != null && style.xFraction.isFinite()) style.xFraction else 0.5f).coerceIn(0.05f, 0.95f)
        val yFrac = (if (style != null && style.yFraction.isFinite()) style.yFraction else 0.84f).coerceIn(0.05f, 0.95f)
        val rot = if (style != null && style.rotationDegrees.isFinite()) style.rotationDegrees else 0f
        return FallbackCaptionGeometry(
            textSizePx = (18f * scaleFactor * fontScale).coerceIn(14f, 160f),
            centerX = widthPx * xFrac,
            centerY = heightPx * yFrac,
            rotationDegrees = rot,
        )
    }
}
