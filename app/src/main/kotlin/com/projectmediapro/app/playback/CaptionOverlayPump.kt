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
@androidx.annotation.OptIn(UnstableApi::class)
class CaptionOverlayPump(
    private val overlay: BitmapOverlay,
    private val maxSidePx: Int = 1080,
) {
    private var source: CaptionFrameSource? = null
    private var bitmaps: Array<Bitmap>? = null
    private var canvases: Array<Canvas>? = null
    private val selector = PingPongSelector()
    private var widthPx = 0
    private var heightPx = 0


    val isAttached: Boolean get() = source != null && bitmaps != null


    fun attach(source: CaptionFrameSource, widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        val longSide = maxOf(widthPx, heightPx)
        val scale = if (longSide > maxSidePx) maxSidePx.toFloat() / longSide else 1f
        val w = (widthPx * scale).toInt().coerceAtLeast(2)
        val h = (heightPx * scale).toInt().coerceAtLeast(2)
        if (this.source === source && this.widthPx == w && this.heightPx == h && bitmaps != null) return
        recycleBuffers()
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
        if (!changed) return false
        val bitmap = requireNotNull(bitmaps)[index]
        overlay.setBitmap(bitmap)
        selector.commitSubmitted()
        return true
    }


    fun detach() {
        source = null
        recycleBuffers()
    }


    fun release() {
        detach()
    }


    private fun recycleBuffers() {
        val buffers = bitmaps ?: return
        for (bitmap in buffers) {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        bitmaps = null
        canvases = null
    }
}
