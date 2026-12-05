package com.projectmediapro.feature.news

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.model.NewsOverlayItem
import kotlinx.coroutines.flow.StateFlow

/**
 * Draw-only leaf composable rendering live broadcast News Overlays over the video stage.
 * Collects [playheadFlow] strictly inside this leaf scope so 60 Hz playback never recomposes
 * the parent editor screen.
 */
@Composable
fun LiveNewsPreviewOverlay(
    overlays: List<NewsOverlayItem>,
    playheadFlow: StateFlow<Long>,
    captionsActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val renderer = remember { NewsCanvasRenderer() }
    val positionMs by playheadFlow.collectAsStateWithLifecycle()

    Canvas(modifier = modifier.clipToBounds()) {
        renderer.drawAll(
            canvas = drawContext.canvas.nativeCanvas,
            overlays = overlays,
            widthPx = size.width.toInt(),
            heightPx = size.height.toInt(),
            positionMs = positionMs,
            captionsActive = captionsActive,
        )
    }
}
