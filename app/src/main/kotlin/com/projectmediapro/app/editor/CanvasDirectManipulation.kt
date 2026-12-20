package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.feature.captions.CaptionStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure, unit-testable coordinate mapping, z-order hit testing, snapping, and transform math
 * for direct on-canvas manipulation of all renderable layers (PiP video, images/stickers,
 * morph shapes, brush strokes, text overlays, captions, and broadcast news graphics).
 *
 * All persisted transforms remain normalized 0..1 project-canvas fractions on the existing
 * models ([Clip], [CaptionStyle], [NewsOverlayItem.motion]) — no parallel transform system.
 */
data class CanvasViewportMetrics(
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val cropLeftFrac: Float = 0f,
    val cropTopFrac: Float = 0f,
    val cropWidthFrac: Float = 1f,
    val cropHeightFrac: Float = 1f,
)

data class CanvasPoint(
    val x: Float,
    val y: Float,
)

enum class CanvasHandleKind {
    NONE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    ROTATE,
    DELETE,
}

sealed interface CanvasTransformTarget {
    data class OverlayClip(val clipId: String) : CanvasTransformTarget
    data class TextClip(val clipId: String) : CanvasTransformTarget
    data object CaptionLayer : CanvasTransformTarget
    data class NewsOverlay(val overlayId: String) : CanvasTransformTarget
}

/**
 * Normalized (0..1 canvas space) bounding box of a visible layer at the current playhead.
 * Used both for topmost-first hit testing and for rendering the selection chrome.
 */
data class CanvasHitBox(
    val target: CanvasTransformTarget,
    val centerX: Float,
    val centerY: Float,
    val widthFraction: Float,
    val heightFraction: Float,
    val rotationDegrees: Float,
    val scale: Float = 1f,
    val allowMoveAndScale: Boolean = true,
)

/**
 * Transient in-gesture transform override applied smoothly at 60fps in the preview stage
 * before committing a single undoable mutation at gesture end.
 */
data class CanvasLiveOverride(
    val target: CanvasTransformTarget,
    val centerX: Float,
    val centerY: Float,
    val sizeValue: Float, // widthFraction for Overlay/Text; fontSizeScale for Caption; scale for News
    val rotationDegrees: Float,
)

data class SnapGuideResult(
    val centerX: Float,
    val centerY: Float,
    val rotationDegrees: Float,
    val snappedVerticalLine: Float? = null,
    val snappedHorizontalLine: Float? = null,
    val snappedRotation: Boolean = false,
) {
    val anySnapped: Boolean
        get() = snappedVerticalLine != null || snappedHorizontalLine != null || snappedRotation
}

data class HandlePositions(
    val topLeft: CanvasPoint,
    val topRight: CanvasPoint,
    val bottomLeft: CanvasPoint,
    val bottomRight: CanvasPoint,
    val rotate: CanvasPoint,
    val delete: CanvasPoint,
)

object CanvasDirectManipulation {

    const val POSITION_SNAP_THRESHOLD = 0.02f
    const val ROTATION_SNAP_THRESHOLD_DEG = 4f
    const val EDGE_MARGIN_FRAC = 0.08f

    const val MIN_TEXT_WIDTH_FRAC = 0.25f
    const val MAX_TEXT_WIDTH_FRAC = 0.95f
    const val MIN_NEWS_SCALE = 0.4f
    const val MAX_NEWS_SCALE = 2.5f

    private val VERTICAL_SNAP_LINES = floatArrayOf(EDGE_MARGIN_FRAC, 0.5f, 1f - EDGE_MARGIN_FRAC)
    private val HORIZONTAL_SNAP_LINES = floatArrayOf(EDGE_MARGIN_FRAC, 0.5f, 1f - EDGE_MARGIN_FRAC)
    private val ROTATION_SNAP_ANGLES = floatArrayOf(0f, 90f, 180f, 270f, 360f)

    /**
     * Computes the fitted preview viewport inside a container of size
     * ([containerWidthPx] x [containerHeightPx]) for a project canvas of [canvasAspectRatio].
     *
     * - When [cropMode] is false (default letterbox/pillarbox fit): bars appear outside
     *   `[leftPx..leftPx+widthPx, topPx..topPx+heightPx]` and `crop*Frac` stays `0..1`.
     * - When [cropMode] is true (center-crop fill): viewport fills the container while
     *   `cropLeftFrac/cropTopFrac/cropWidthFrac/cropHeightFrac` capture the visible sub-rect.
     */
    fun computeFittedViewport(
        containerWidthPx: Float,
        containerHeightPx: Float,
        canvasAspectRatio: Float,
        cropMode: Boolean = false,
    ): CanvasViewportMetrics {
        val safeW = containerWidthPx.coerceAtLeast(1f)
        val safeH = containerHeightPx.coerceAtLeast(1f)
        val safeCanvasRatio = canvasAspectRatio.coerceIn(0.1f, 10f)
        val containerRatio = safeW / safeH

        if (!cropMode) {
            return if (containerRatio > safeCanvasRatio) {
                // Pillarbox: full height, centered horizontally
                val vpH = safeH
                val vpW = vpH * safeCanvasRatio
                val left = (safeW - vpW) * 0.5f
                CanvasViewportMetrics(leftPx = left, topPx = 0f, widthPx = vpW, heightPx = vpH)
            } else {
                // Letterbox: full width, centered vertically
                val vpW = safeW
                val vpH = vpW / safeCanvasRatio
                val top = (safeH - vpH) * 0.5f
                CanvasViewportMetrics(leftPx = 0f, topPx = top, widthPx = vpW, heightPx = vpH)
            }
        } else {
            return if (containerRatio > safeCanvasRatio) {
                // Top and bottom cropped off
                val visibleH = (safeCanvasRatio / containerRatio).coerceIn(0.05f, 1f)
                CanvasViewportMetrics(
                    leftPx = 0f,
                    topPx = 0f,
                    widthPx = safeW,
                    heightPx = safeH,
                    cropLeftFrac = 0f,
                    cropTopFrac = (1f - visibleH) * 0.5f,
                    cropWidthFrac = 1f,
                    cropHeightFrac = visibleH,
                )
            } else {
                // Left and right cropped off
                val visibleW = (containerRatio / safeCanvasRatio).coerceIn(0.05f, 1f)
                CanvasViewportMetrics(
                    leftPx = 0f,
                    topPx = 0f,
                    widthPx = safeW,
                    heightPx = safeH,
                    cropLeftFrac = (1f - visibleW) * 0.5f,
                    cropTopFrac = 0f,
                    cropWidthFrac = visibleW,
                    cropHeightFrac = 1f,
                )
            }
        }
    }

    /**
     * Pure screen-to-canvas coordinate mapping.
     * Maps a pointer in container pixels to normalized project-canvas coordinates (0..1).
     */
    fun mapScreenToCanvas(
        screenX: Float,
        screenY: Float,
        viewport: CanvasViewportMetrics,
    ): CanvasPoint {
        val normX = (screenX - viewport.leftPx) / viewport.widthPx.coerceAtLeast(1f)
        val normY = (screenY - viewport.topPx) / viewport.heightPx.coerceAtLeast(1f)
        val canvasX = viewport.cropLeftFrac + normX * viewport.cropWidthFrac
        val canvasY = viewport.cropTopFrac + normY * viewport.cropHeightFrac
        return CanvasPoint(x = canvasX, y = canvasY)
    }

    /**
     * Inverse mapping from normalized project-canvas coordinates (0..1) to container pixels.
     */
    fun mapCanvasToScreen(
        canvasX: Float,
        canvasY: Float,
        viewport: CanvasViewportMetrics,
    ): CanvasPoint {
        val normX = (canvasX - viewport.cropLeftFrac) / viewport.cropWidthFrac.coerceAtLeast(1e-4f)
        val normY = (canvasY - viewport.cropTopFrac) / viewport.cropHeightFrac.coerceAtLeast(1e-4f)
        return CanvasPoint(
            x = viewport.leftPx + normX * viewport.widthPx,
            y = viewport.topPx + normY * viewport.heightPx,
        )
    }

    /**
     * Converts a pixel drag delta into a normalized canvas delta.
     */
    fun mapScreenDeltaToCanvasDelta(
        deltaXPx: Float,
        deltaYPx: Float,
        viewport: CanvasViewportMetrics,
    ): CanvasPoint = CanvasPoint(
        x = (deltaXPx / viewport.widthPx.coerceAtLeast(1f)) * viewport.cropWidthFrac,
        y = (deltaYPx / viewport.heightPx.coerceAtLeast(1f)) * viewport.cropHeightFrac,
    )

    /** Normalizes any angle in degrees into `[0f, 360f)`. */
    fun normalizeAngleDegrees(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        var norm = degrees % 360f
        if (norm < 0f) norm += 360f
        return if (norm >= 359.999f) 0f else norm
    }

    /**
     * Rotated point-in-box hit test in screen pixels.
     * [boxesBottomToTop] is ordered in draw order (last element is topmost).
     * Returns the topmost hit box, or null if empty canvas space was tapped.
     */
    fun hitTestTopmost(
        screenX: Float,
        screenY: Float,
        boxesBottomToTop: List<CanvasHitBox>,
        viewport: CanvasViewportMetrics,
        minTouchSlopPx: Float = 16f,
    ): CanvasHitBox? {
        for (i in boxesBottomToTop.lastIndex downTo 0) {
            val box = boxesBottomToTop[i]
            if (isPointInsideBox(screenX, screenY, box, viewport, minTouchSlopPx)) {
                return box
            }
        }
        return null
    }

    fun isPointInsideBox(
        screenX: Float,
        screenY: Float,
        box: CanvasHitBox,
        viewport: CanvasViewportMetrics,
        touchSlopPx: Float = 16f,
    ): Boolean {
        val center = mapCanvasToScreen(box.centerX, box.centerY, viewport)
        val halfW = (box.widthFraction * viewport.widthPx * 0.5f).coerceAtLeast(24f) + touchSlopPx
        val halfH = (box.heightFraction * viewport.heightPx * 0.5f).coerceAtLeast(24f) + touchSlopPx
        val dx = screenX - center.x
        val dy = screenY - center.y
        val rad = (-box.rotationDegrees * PI / 180.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val localX = dx * cosR - dy * sinR
        val localY = dx * sinR + dy * cosR
        return abs(localX) <= halfW && abs(localY) <= halfH
    }

    /**
     * Computes screen-space handle positions for a selected [CanvasHitBox], clamping the
     * rotate and delete handles inside `[safeInsetPx, stageDim - safeInsetPx]` so they
     * remain visible and never overlap system insets in portrait or landscape.
     */
    fun computeHandlePositions(
        box: CanvasHitBox,
        viewport: CanvasViewportMetrics,
        rotateStemPx: Float,
        safeInsetPx: Float,
    ): HandlePositions {
        val center = mapCanvasToScreen(box.centerX, box.centerY, viewport)
        val halfW = (box.widthFraction * viewport.widthPx * 0.5f).coerceAtLeast(24f)
        val halfH = (box.heightFraction * viewport.heightPx * 0.5f).coerceAtLeast(24f)
        val rad = box.rotationDegrees * PI / 180.0
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()

        fun rotated(lx: Float, ly: Float): CanvasPoint = CanvasPoint(
            x = center.x + lx * cosR - ly * sinR,
            y = center.y + lx * sinR + ly * cosR,
        )

        val minX = viewport.leftPx + safeInsetPx
        val maxX = (viewport.leftPx + viewport.widthPx - safeInsetPx).coerceAtLeast(minX)
        val minY = viewport.topPx + safeInsetPx
        val maxY = (viewport.topPx + viewport.heightPx - safeInsetPx).coerceAtLeast(minY)

        fun clampSafe(pt: CanvasPoint): CanvasPoint = CanvasPoint(
            x = pt.x.coerceIn(minX, maxX),
            y = pt.y.coerceIn(minY, maxY),
        )

        val tl = clampSafe(rotated(-halfW, -halfH))
        val tr = clampSafe(rotated(halfW, -halfH))
        val bl = clampSafe(rotated(-halfW, halfH))
        val br = clampSafe(rotated(halfW, halfH))

        // Prefer bottom-center stem; flip to top-center if bottom would collide with edge
        val rawBottomRotate = rotated(0f, halfH + rotateStemPx)
        val rotatePt = if (rawBottomRotate.y > maxY) {
            clampSafe(rotated(0f, -(halfH + rotateStemPx)))
        } else {
            clampSafe(rawBottomRotate)
        }

        // Delete badge sits slightly outside top-left or top-right (inset-clamped)
        val rawDelete = rotated(halfW + rotateStemPx * 0.55f, -(halfH + rotateStemPx * 0.55f))
        val deletePt = clampSafe(rawDelete)

        return HandlePositions(
            topLeft = tl,
            topRight = tr,
            bottomLeft = bl,
            bottomRight = br,
            rotate = rotatePt,
            delete = deletePt,
        )
    }

    /**
     * Hit-tests the handles of the currently selected box with a minimum radius of
     * [handleHitRadiusPx] (caller passes >= 24dp in px so total diameter >= 48dp).
     */
    fun hitTestHandle(
        screenX: Float,
        screenY: Float,
        handles: HandlePositions,
        handleHitRadiusPx: Float,
        allowResize: Boolean = true,
    ): CanvasHandleKind {
        val candidates = if (allowResize) {
            listOf(
                CanvasHandleKind.DELETE to handles.delete,
                CanvasHandleKind.ROTATE to handles.rotate,
                CanvasHandleKind.TOP_LEFT to handles.topLeft,
                CanvasHandleKind.TOP_RIGHT to handles.topRight,
                CanvasHandleKind.BOTTOM_LEFT to handles.bottomLeft,
                CanvasHandleKind.BOTTOM_RIGHT to handles.bottomRight,
            )
        } else {
            listOf(
                CanvasHandleKind.DELETE to handles.delete,
                CanvasHandleKind.ROTATE to handles.rotate,
            )
        }
        var bestKind = CanvasHandleKind.NONE
        var bestDist = handleHitRadiusPx
        for ((kind, pt) in candidates) {
            val d = hypot(screenX - pt.x, screenY - pt.y)
            if (d <= bestDist) {
                bestDist = d
                bestKind = kind
            }
        }
        return bestKind
    }

    /**
     * Applies center-X / center-Y / edge-margin position snapping and cardinal rotation snapping.
     */
    fun applySnapGuides(
        rawCenterX: Float,
        rawCenterY: Float,
        rawRotationDegrees: Float,
        snapPosition: Boolean = true,
        snapRotation: Boolean = true,
    ): SnapGuideResult {
        var cx = rawCenterX
        var cy = rawCenterY
        var vLine: Float? = null
        var hLine: Float? = null

        if (snapPosition) {
            for (target in VERTICAL_SNAP_LINES) {
                if (abs(rawCenterX - target) <= POSITION_SNAP_THRESHOLD) {
                    cx = target
                    vLine = target
                    break
                }
            }
            for (target in HORIZONTAL_SNAP_LINES) {
                if (abs(rawCenterY - target) <= POSITION_SNAP_THRESHOLD) {
                    cy = target
                    hLine = target
                    break
                }
            }
        }

        var rot = normalizeAngleDegrees(rawRotationDegrees)
        var snappedRot = false
        if (snapRotation) {
            for (angle in ROTATION_SNAP_ANGLES) {
                if (abs(rot - angle) <= ROTATION_SNAP_THRESHOLD_DEG) {
                    rot = if (angle >= 360f) 0f else angle
                    snappedRot = true
                    break
                }
            }
        }

        return SnapGuideResult(
            centerX = cx,
            centerY = cy,
            rotationDegrees = rot,
            snappedVerticalLine = vLine,
            snappedHorizontalLine = hLine,
            snappedRotation = snappedRot,
        )
    }

    /** Clamps center X/Y to the exact bounds used by sliders and [ExportOverlayCompositor]. */
    fun clampCenter(target: CanvasTransformTarget, centerX: Float, centerY: Float): CanvasPoint =
        when (target) {
            is CanvasTransformTarget.OverlayClip,
            is CanvasTransformTarget.TextClip,
            is CanvasTransformTarget.NewsOverlay -> CanvasPoint(
                x = centerX.coerceIn(0.0f, 1.0f),
                y = centerY.coerceIn(0.0f, 1.0f),
            )
            CanvasTransformTarget.CaptionLayer -> CanvasPoint(
                x = centerX.coerceIn(CaptionStyle.MIN_X_FRACTION, CaptionStyle.MAX_X_FRACTION),
                y = centerY.coerceIn(CaptionStyle.MIN_Y_FRACTION, CaptionStyle.MAX_Y_FRACTION),
            )
        }

    /** Clamps size/scale to the exact bounds used by sliders and [ExportOverlayCompositor]. */
    fun clampSizeValue(target: CanvasTransformTarget, rawSize: Float): Float =
        when (target) {
            is CanvasTransformTarget.OverlayClip -> rawSize.coerceIn(
                Clip.MIN_OVERLAY_WIDTH_FRACTION,
                Clip.MAX_OVERLAY_WIDTH_FRACTION,
            )
            is CanvasTransformTarget.TextClip -> rawSize.coerceIn(
                MIN_TEXT_WIDTH_FRAC,
                MAX_TEXT_WIDTH_FRAC,
            )
            CanvasTransformTarget.CaptionLayer -> rawSize.coerceIn(
                CaptionStyle.MIN_FONT_SIZE_SCALE,
                CaptionStyle.MAX_FONT_SIZE_SCALE,
            )
            is CanvasTransformTarget.NewsOverlay -> rawSize.coerceIn(
                MIN_NEWS_SCALE,
                MAX_NEWS_SCALE,
            )
        }

    /**
     * Pure drag-to-move transform calculation (with snap guides and target-exact clamping).
     */
    fun applyDrag(
        target: CanvasTransformTarget,
        startCenterX: Float,
        startCenterY: Float,
        deltaXPx: Float,
        deltaYPx: Float,
        viewport: CanvasViewportMetrics,
        currentSizeValue: Float,
        currentRotationDegrees: Float,
    ): Pair<CanvasLiveOverride, SnapGuideResult> {
        val delta = mapScreenDeltaToCanvasDelta(deltaXPx, deltaYPx, viewport)
        val clamped = clampCenter(target, startCenterX + delta.x, startCenterY + delta.y)
        val snapped = applySnapGuides(
            rawCenterX = clamped.x,
            rawCenterY = clamped.y,
            rawRotationDegrees = currentRotationDegrees,
            snapPosition = true,
            snapRotation = false,
        )
        val finalCenter = clampCenter(target, snapped.centerX, snapped.centerY)
        return CanvasLiveOverride(
            target = target,
            centerX = finalCenter.x,
            centerY = finalCenter.y,
            sizeValue = clampSizeValue(target, currentSizeValue),
            rotationDegrees = currentRotationDegrees,
        ) to snapped
    }

    /**
     * Pure combined 2-finger pinch + twist + pan calculation.
     */
    fun applyPinchRotatePan(
        target: CanvasTransformTarget,
        currentCenterX: Float,
        currentCenterY: Float,
        currentSizeValue: Float,
        currentRotationDegrees: Float,
        zoomFactor: Float,
        rotationDeltaDegrees: Float,
        panDeltaXPx: Float,
        panDeltaYPx: Float,
        viewport: CanvasViewportMetrics,
    ): Pair<CanvasLiveOverride, SnapGuideResult> {
        val delta = mapScreenDeltaToCanvasDelta(panDeltaXPx, panDeltaYPx, viewport)
        val clampedCenter = clampCenter(target, currentCenterX + delta.x, currentCenterY + delta.y)
        val nextSize = clampSizeValue(target, currentSizeValue * zoomFactor.coerceIn(0.5f, 2.0f))
        val rawRot = currentRotationDegrees + rotationDeltaDegrees
        val snapped = applySnapGuides(
            rawCenterX = clampedCenter.x,
            rawCenterY = clampedCenter.y,
            rawRotationDegrees = rawRot,
            snapPosition = abs(panDeltaXPx) > 0.5f || abs(panDeltaYPx) > 0.5f,
            snapRotation = abs(rotationDeltaDegrees) > 0.1f,
        )
        val finalCenter = clampCenter(target, snapped.centerX, snapped.centerY)
        return CanvasLiveOverride(
            target = target,
            centerX = finalCenter.x,
            centerY = finalCenter.y,
            sizeValue = nextSize,
            rotationDegrees = snapped.rotationDegrees,
        ) to snapped
    }

    /**
     * Pure aspect-locked corner-handle resize calculation.
     * Scales proportionally to the ratio of pointer distance from center vs initial distance.
     */
    fun applyCornerResize(
        target: CanvasTransformTarget,
        centerX: Float,
        centerY: Float,
        startSizeValue: Float,
        startPointerDistPx: Float,
        currentPointerDistPx: Float,
        currentRotationDegrees: Float,
    ): CanvasLiveOverride {
        val ratio = (currentPointerDistPx / startPointerDistPx.coerceAtLeast(12f)).coerceIn(0.2f, 4.0f)
        return CanvasLiveOverride(
            target = target,
            centerX = centerX,
            centerY = centerY,
            sizeValue = clampSizeValue(target, startSizeValue * ratio),
            rotationDegrees = currentRotationDegrees,
        )
    }

    /**
     * Pure rotation-handle drag calculation around the box's screen-space center.
     */
    fun applyRotateHandle(
        target: CanvasTransformTarget,
        centerX: Float,
        centerY: Float,
        sizeValue: Float,
        boxCenterScreenX: Float,
        boxCenterScreenY: Float,
        startPointerX: Float,
        startPointerY: Float,
        currentPointerX: Float,
        currentPointerY: Float,
        startRotationDegrees: Float,
    ): Pair<CanvasLiveOverride, SnapGuideResult> {
        val startAngle = atan2(startPointerY - boxCenterScreenY, startPointerX - boxCenterScreenX)
        val curAngle = atan2(currentPointerY - boxCenterScreenY, currentPointerX - boxCenterScreenX)
        val deltaDeg = ((curAngle - startAngle) * 180.0 / PI).toFloat()
        val snapped = applySnapGuides(
            rawCenterX = centerX,
            rawCenterY = centerY,
            rawRotationDegrees = startRotationDegrees + deltaDeg,
            snapPosition = false,
            snapRotation = true,
        )
        return CanvasLiveOverride(
            target = target,
            centerX = centerX,
            centerY = centerY,
            sizeValue = sizeValue,
            rotationDegrees = snapped.rotationDegrees,
        ) to snapped
    }

    /** Rounds normalized float rotation to the integer degrees stored on [Clip.rotationDegrees]. */
    fun toClipRotationDegrees(degrees: Float): Int =
        normalizeAngleDegrees(degrees).roundToInt() % 360
}
