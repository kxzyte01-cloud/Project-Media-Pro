package com.projectmediapro.app.playback

import android.graphics.Canvas

/**
 * Bridge that renders the active caption layer into a target [Canvas] for export/shader
 * compositing. Returning false indicates no visible caption frame at [positionMs].
 */
fun interface CaptionFrameSource {
    fun drawFrame(canvas: Canvas, widthPx: Int, heightPx: Int, positionMs: Long): Boolean
}

