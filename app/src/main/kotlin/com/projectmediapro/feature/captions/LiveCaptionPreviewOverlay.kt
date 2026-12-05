package com.projectmediapro.feature.captions

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.RainGlassLayer
import kotlinx.coroutines.flow.StateFlow

/**
 * Draws the live caption preview merged cleanly with caption-scoped Raindrop Glass
 * ([RainGlassLayer.BEHIND_LYRICS] or [RainGlassLayer.OVER_LYRICS]).
 *
 * Leaf composable: playhead ticks invalidate only the draw phase of this Canvas, never
 * recomposing the parent screen. Raindrop Glass draws ONLY when and where captions are visible,
 * keeping backgrounds clean and playback locked at 60 FPS.
 */
@Composable
fun LiveCaptionPreviewOverlay(
    renderer: CaptionCanvasRenderer,
    playheadFlow: StateFlow<Long>,
    beatGlowProvider: (Long) -> Float,
    captionDocument: CaptionDocument? = null,
    rainGlassProvider: (Long) -> RainGlassConfig? = { null },
    modifier: Modifier = Modifier,
) {
    val positionMs by playheadFlow.collectAsStateWithLifecycle()
    val revision by renderer.revision.collectAsStateWithLifecycle()
    val latestBeatProvider by rememberUpdatedState(beatGlowProvider)
    val latestRainProvider by rememberUpdatedState(rainGlassProvider)
    val latestDoc by rememberUpdatedState(captionDocument)
    val rainRenderer = remember { CaptionRainGlassRenderer() }

    Canvas(modifier = modifier.clipToBounds()) {
        val currentMs = positionMs
        @Suppress("UNUSED_VARIABLE")
        val observedRevision = revision
        val w = size.width.toInt()
        val h = size.height.toInt()
        val native = drawContext.canvas.nativeCanvas
        val rainCfg = if (latestDoc?.style?.templateId == CaptionTemplateId.CRIMSON_DOME_RAIN) null else latestRainProvider(currentMs)

        rainRenderer.drawForActiveCaption(
            canvas = native,
            widthPx = w,
            heightPx = h,
            positionMs = currentMs,
            doc = latestDoc,
            config = rainCfg,
            layer = RainGlassLayer.BEHIND_LYRICS,
        )
        renderer.drawFrame(
            canvas = native,
            widthPx = w,
            heightPx = h,
            positionMs = currentMs,
            beatGlow = latestBeatProvider(currentMs),
        )
        rainRenderer.drawForActiveCaption(
            canvas = native,
            widthPx = w,
            heightPx = h,
            positionMs = currentMs,
            doc = latestDoc,
            config = rainCfg,
            layer = RainGlassLayer.OVER_LYRICS,
        )
    }
}
