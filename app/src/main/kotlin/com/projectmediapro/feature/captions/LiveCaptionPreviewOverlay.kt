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
 * Draws the live kinetic caption preview on top of the GPU video surface.
 *
 * Full-screen optical raindrop refraction and highlight bloom run directly on the GPU via
 * `RainGlassGlEffect` and `GlowGlEffect` in `StudioPlaybackEngine` and `Media3VideoExporter`.
 * Leaf composable: playhead ticks invalidate only the draw phase of this Canvas, never
 * recomposing the parent screen.
 */
@Composable
fun LiveCaptionPreviewOverlay(
    renderer: CaptionCanvasRenderer,
    playheadFlow: StateFlow<Long>,
    beatGlowProvider: (Long) -> Float,
    modifier: Modifier = Modifier,
) {
    val positionMs by playheadFlow.collectAsStateWithLifecycle()
    val revision by renderer.revision.collectAsStateWithLifecycle()
    val latestBeatProvider by rememberUpdatedState(beatGlowProvider)

    Canvas(modifier = modifier.clipToBounds()) {
        val currentMs = positionMs
        @Suppress("UNUSED_VARIABLE")
        val observedRevision = revision
        val w = size.width.toInt()
        val h = size.height.toInt()
        val native = drawContext.canvas.nativeCanvas

        renderer.drawFrame(
            canvas = native,
            widthPx = w,
            heightPx = h,
            positionMs = currentMs,
            beatGlow = latestBeatProvider(currentMs),
        )
    }
}
