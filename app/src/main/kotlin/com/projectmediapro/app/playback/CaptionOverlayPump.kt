package com.projectmediapro.app.playback


import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay


/**
 * Chunk-5 bridge: renders the caption layer (Qwen's CaptionCanvasRenderer + dance engine)
 * into a Bitmap when Rain Glass runs IN FRONT of lyrics. Returning false skips the upload.
 */
fun interface CaptionFrameSource {
    fun drawFrame(canvas: Canvas, widthPx: Int, heightPx: Int, positionMs: Long): Boolean
}


/** Pure ping-pong index state machine: the buffer just submitted is never the next draw target. */
class PingPongSelector {
    var frontIndex: Int = -1
        private set
    var nextIndex: Int = 0
        private set


    fun beginDraw(): Int = nextIndex


    fun commitSubmitted() {
        frontIndex = nextIndex
        nextIndex = 1 - nextIndex
    }
}


/**
 * Double-buffered BitmapOverlay pump (Media3 1.4.1 has no CanvasOverlay). Two reusable ARGB
 * bitmaps alternate; a bitmap is never recycled or redrawn while GL may still be sampling the
 * previously submitted one. Bitmaps are recycled only in [release], after the player released.
 */
/** Concrete [BitmapOverlay] whose active bitmap can be swapped atomically from the main thread. */
@androidx.annotation.OptIn(UnstableApi::class)
class MutableBitmapOverlay : BitmapOverlay() {
    @Volatile
    private var emptyBitmap: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Volatile
    private var currentBitmap: Bitmap = emptyBitmap

    fun setBitmap(bitmap: Bitmap) {
        if (!bitmap.isRecycled) currentBitmap = bitmap
    }

    fun clear() {
        currentBitmap = safeEmptyBitmap()
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val active = currentBitmap
        return if (!active.isRecycled) active else safeEmptyBitmap()
    }

    override fun release() {
        // Media3 calls release() on every effect-graph rebuild; keep emptyBitmap alive for reuse.
        currentBitmap = safeEmptyBitmap()
        super.release()
    }

    fun destroy() {
        val old = emptyBitmap
        currentBitmap = old
        if (!old.isRecycled) old.recycle()
    }

    private fun safeEmptyBitmap(): Bitmap {
        val bmp = emptyBitmap
        if (!bmp.isRecycled) return bmp
        val fresh = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        emptyBitmap = fresh
        return fresh
    }
}


@androidx.annotation.OptIn(UnstableApi::class)
class CaptionOverlayPump(
    private val overlay: MutableBitmapOverlay,
    private val maxSidePx: Int = 720,
) {
    private var source: CaptionFrameSource? = null
    private var bitmaps: Array<Bitmap>? = null
    private var canvases: Array<Canvas>? = null
    private val selector = PingPongSelector()
    private var widthPx = 0
    private var heightPx = 0
    private var hasContent = false


    val isAttached: Boolean get() = source != null && bitmaps != null


    fun attach(source: CaptionFrameSource, widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        val longSide = maxOf(widthPx, heightPx)
        val scale = if (longSide > maxSidePx) maxSidePx.toFloat() / longSide else 1f
        val w = (widthPx * scale).toInt().coerceAtLeast(2)
        val h = (heightPx * scale).toInt().coerceAtLeast(2)
        if (this.source === source && this.widthPx == w && this.heightPx == h && bitmaps != null) return
        overlay.clear()
        bitmaps = null
        canvases = null
        hasContent = false
        this.source = source
        this.widthPx = w
        this.heightPx = h
        bitmaps = Array(2) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
        canvases = Array(2) { idx -> Canvas(requireNotNull(bitmaps)[idx]) }
    }


    /** Returns true when a new caption frame was submitted to the overlay. */
    fun pump(positionMs: Long): Boolean {
        val src = source ?: return false
        val buffers = canvases ?: return false
        val index = selector.beginDraw()
        val canvas = buffers[index]
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val changed = src.drawFrame(canvas, widthPx, heightPx, positionMs)
        if (!changed) {
            if (!hasContent) return false
            val bitmap = requireNotNull(bitmaps)[index]
            overlay.setBitmap(bitmap)
            selector.commitSubmitted()
            hasContent = false
            return true
        }
        val bitmap = requireNotNull(bitmaps)[index]
        overlay.setBitmap(bitmap)
        selector.commitSubmitted()
        hasContent = true
        return true
    }


    fun detach() {
        source = null
        overlay.clear()
        bitmaps = null
        canvases = null
        hasContent = false
    }


    fun release() {
        source = null
        overlay.clear()
        recycleBuffers()
        overlay.destroy()
    }


    private fun recycleBuffers() {
        overlay.clear()
        val buffers = bitmaps ?: return
        for (bitmap in buffers) {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        bitmaps = null
        canvases = null
    }
}
