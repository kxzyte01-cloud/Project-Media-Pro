package com.projectmediapro.feature.captions

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/**
 * Draws the live caption preview on top of the video surface.
 *
 * This is a leaf composable: the playhead is collected here and only ever read inside the
 * draw lambda, so a playhead tick invalidates the draw phase of this Canvas alone and never
 * recomposes the parent screen. The renderer's [CaptionCanvasRenderer.revision] is read the
 * same way, so editing the document or style while paused redraws the frozen frame instead
 * of leaving stale (or missing) captions.
 */
@Composable
fun LiveCaptionPreviewOverlay(
    renderer: CaptionCanvasRenderer,
    playheadFlow: StateFlow<Long>,
    beatGlowProvider: (Long) -> Float,
    modifier: Modifier = Modifier
) {
    val positionMs by playheadFlow.collectAsStateWithLifecycle()
    val revision by renderer.revision.collectAsStateWithLifecycle()
    val latestBeatProvider by rememberUpdatedState(beatGlowProvider)

    Canvas(modifier = modifier.clipToBounds()) {
        val currentMs = positionMs
        @Suppress("UNUSED_VARIABLE")
        val observedRevision = revision
        renderer.drawFrame(
            canvas = drawContext.canvas.nativeCanvas,
            widthPx = size.width.toInt(),
            heightPx = size.height.toInt(),
            positionMs = currentMs,
            beatGlow = latestBeatProvider(currentMs)
        )
    }
}
