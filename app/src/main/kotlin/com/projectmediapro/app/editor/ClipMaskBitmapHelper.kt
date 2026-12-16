package com.projectmediapro.app.editor

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.projectmediapro.core.model.ClipMaskEvaluator
import com.projectmediapro.core.model.ClipMaskStack
import kotlin.math.roundToInt

/**
 * Lightweight LRU-cached ARGB_8888 mask bitmap generator for Overlay & Still-Image preview/export.
 * Caps mask resolution at 160 px on the long edge (<= 100 KB per bitmap, <= 1.6 MB total cache)
 * and caches both [Bitmap] (Canvas export) and [ImageBitmap] (Compose preview) to avoid per-frame
 * allocations at 60 FPS on 4 GB RAM devices while matching [ClipMaskEvaluator] 1:1.
 */
object ClipMaskBitmapHelper {

    private const val MAX_MASK_DIM_PX = 160
    private const val MAX_CACHE_ENTRIES = 16

    private data class CacheKey(
        val stack: ClipMaskStack,
        val widthBucket: Int,
        val heightBucket: Int,
    )

    private class CacheEntry(
        val bitmap: Bitmap,
        val imageBitmap: ImageBitmap,
    )

    private val cache = object : LruCache<CacheKey, CacheEntry>(MAX_CACHE_ENTRIES) {}

    fun getOrCreateMask(
        stack: ClipMaskStack?,
        targetWidthPx: Float,
        targetHeightPx: Float,
    ): Bitmap? = getOrCreateEntry(stack, targetWidthPx, targetHeightPx)?.bitmap

    fun getOrCreateImageBitmap(
        stack: ClipMaskStack?,
        targetWidthPx: Float,
        targetHeightPx: Float,
    ): ImageBitmap? = getOrCreateEntry(stack, targetWidthPx, targetHeightPx)?.imageBitmap

    private fun getOrCreateEntry(
        stack: ClipMaskStack?,
        targetWidthPx: Float,
        targetHeightPx: Float,
    ): CacheEntry? {
        if (stack == null || stack.isIdentity) return null
        val safeW = targetWidthPx.takeIf { it.isFinite() && it > 1f } ?: 160f
        val safeH = targetHeightPx.takeIf { it.isFinite() && it > 1f } ?: 160f
        val aspect = (safeW / safeH).coerceIn(0.2f, 5.0f)

        val maskW: Int
        val maskH: Int
        if (aspect >= 1f) {
            maskW = MAX_MASK_DIM_PX
            maskH = (MAX_MASK_DIM_PX / aspect).roundToInt().coerceIn(24, MAX_MASK_DIM_PX)
        } else {
            maskH = MAX_MASK_DIM_PX
            maskW = (MAX_MASK_DIM_PX * aspect).roundToInt().coerceIn(24, MAX_MASK_DIM_PX)
        }

        // Fast-path lookup on already-sanitized stack before allocating a new sanitized copy
        val rawKey = CacheKey(stack, maskW, maskH)
        synchronized(cache) {
            val hit = cache.get(rawKey)
            if (hit != null && !hit.bitmap.isRecycled) return hit
        }

        val safe = stack.sanitized()
        if (safe.layers.isEmpty()) return null
        val safeKey = CacheKey(safe, maskW, maskH)
        synchronized(cache) {
            val hit = cache.get(safeKey)
            if (hit != null && !hit.bitmap.isRecycled) return hit
        }

        val pixels = IntArray(maskW * maskH)
        val invW = 1f / maskW.toFloat()
        val invH = 1f / maskH.toFloat()
        val maskAspect = maskW.toFloat() / maskH.toFloat()
        var idx = 0
        for (y in 0 until maskH) {
            val v = (y + 0.5f) * invH
            for (x in 0 until maskW) {
                val u = (x + 0.5f) * invW
                val alpha = (ClipMaskEvaluator.evaluateAlpha(safe, u, v, maskAspect) * 255f)
                    .roundToInt()
                    .coerceIn(0, 255)
                // Straight ARGB white with evaluated alpha; Bitmap.createBitmap premultiplies into ARGB_8888 for DST_IN.
                pixels[idx++] = (alpha shl 24) or 0x00FFFFFF
            }
        }
        val bmp = Bitmap.createBitmap(pixels, maskW, maskH, Bitmap.Config.ARGB_8888)
        val entry = CacheEntry(bmp, bmp.asImageBitmap())
        synchronized(cache) {
            cache.put(safeKey, entry)
        }
        return entry
    }

    fun clearCache() {
        synchronized(cache) {
            cache.evictAll()
        }
    }
}
