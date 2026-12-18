package com.projectmediapro.app.playback

import android.graphics.Canvas

/**
 * Bridge that renders the active caption layer into a target [Canvas] for export/shader
 * compositing. Returning false indicates no visible caption frame at [positionMs].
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

    fun reset() {
        frontIndex = -1
        nextIndex = 0
    }
}
