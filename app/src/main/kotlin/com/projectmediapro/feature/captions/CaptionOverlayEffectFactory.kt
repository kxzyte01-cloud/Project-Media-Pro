package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import com.google.common.collect.ImmutableList
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsOverlayLayout

/**
 * Pure-JVM visual equality comparator for [CaptionFrameState].
 */
internal object CaptionFrameVisualEquality {

    fun isVisuallyIdentical(
        previous: CaptionFrameState?,
        current: CaptionFrameState,
    ): Boolean {
        if (previous == null) return false
        if (!previous.hasVisibleContent && !current.hasVisibleContent) return true
        if (previous.hasVisibleContent != current.hasVisibleContent) return false
        if (current.style.rainFontEnabled) return false
        when (current.style.templateId) {
            CaptionTemplateId.KINETIC_GRUNGE,
            CaptionTemplateId.EDITORIAL_SCRATCH,
            CaptionTemplateId.BLACKOUT_KINETIC,
            CaptionTemplateId.COLD_INVERT,
            CaptionTemplateId.KINETIC_COLLAGE,
            CaptionTemplateId.CRIMSON_ZINE,
            CaptionTemplateId.MONITOR_CONTRAST,
            CaptionTemplateId.POV_CRIMSON_MASK,
            CaptionTemplateId.DARK_AGE_IDE,
            CaptionTemplateId.ACID_WATER_REFLECT,
            CaptionTemplateId.WINE_CREAM_SERIF,
            CaptionTemplateId.MAUVE_ZINE_SPLIT,
            -> return false
            else -> Unit
        }
        val usesSongProgress = current.style.templateId == CaptionTemplateId.MUSIC_PLAYER ||
            current.style.templateId == CaptionTemplateId.CODE_POEM
        val songProgressMatches = !usesSongProgress ||
            previous.songProgressFraction == current.songProgressFraction
        return previous.activeLineId == current.activeLineId &&
            previous.lineAlpha == current.lineAlpha &&
            previous.showCursor == current.showCursor &&
            previous.activeLineIndex == current.activeLineIndex &&
            previous.totalLines == current.totalLines &&
            previous.previousLineText == current.previousLineText &&
            previous.nextLineText == current.nextLineText &&
            songProgressMatches &&
            previous.style == current.style &&
            previous.words == current.words
    }
}

/**
 * Media3 1.4.1 [CanvasOverlay] that renders animated lyrics/captions on every export frame.
 *
 * Unlike [androidx.media3.effect.BitmapOverlay] (which caches a single static texture from frame 0),
 * [CanvasOverlay] invokes [onDraw] per video frame and uploads the updated overlay texture to GL.
 */
@OptIn(UnstableApi::class)
class CaptionBitmapOverlay(
    private val document: CaptionDocument,
    private val newsOverlays: List<NewsOverlayItem> = emptyList(),
) : CanvasOverlay(/* useInputFrameSize = */ true) {

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val width = canvas.width
        val height = canvas.height
        if (width <= 1 || height <= 1) return

        val frameState = CaptionFrameEvaluator.evaluate(document, presentationTimeUs)
        if (!frameState.hasVisibleContent) return

        val occupiedBands = NewsOverlayLayout.occupiedBandsAt(
            overlays = newsOverlays,
            timeMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L),
            isPortrait = height > width,
        )
        CaptionCanvasRenderer.render(
            canvas = canvas,
            widthPx = width.toFloat(),
            heightPx = height.toFloat(),
            frameState = frameState,
            occupiedBands = occupiedBands,
        )
    }
}

object CaptionOverlayEffectFactory {

    @OptIn(UnstableApi::class)
    fun createOverlay(
        document: CaptionDocument?,
        newsOverlays: List<NewsOverlayItem> = emptyList(),
    ): TextureOverlay? {
        if (document == null || document.lines.isEmpty()) return null
        return CaptionBitmapOverlay(document, newsOverlays)
    }

    @OptIn(UnstableApi::class)
    fun create(document: CaptionDocument?): Effect? {
        val overlay = createOverlay(document) ?: return null
        val overlays: ImmutableList<TextureOverlay> = ImmutableList.of(overlay)
        return OverlayEffect(overlays)
    }
}
